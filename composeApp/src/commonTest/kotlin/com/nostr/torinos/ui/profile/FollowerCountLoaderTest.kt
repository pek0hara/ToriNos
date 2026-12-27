package com.nostr.torinos.ui.profile

import com.nostr.torinos.network.EventCounter
import com.nostr.torinos.network.RelayOutcome
import com.nostr.torinos.network.RelayTarget
import com.nostr.torinos.network.SubscriptionSession
import com.nostr.torinos.network.SubscriptionSignal
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrFilter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class FollowerCountLoaderTest {
    private val store = FollowerCountStore(readStorage = { null }, writeStorage = { _, _ -> })
    private var fetches = 0

    @Test
    fun usesTheLargestCountWithoutFetchingFollowers() = runTest {
        val loader = loader(mapOf("a" to 900L, "b" to 42_893L, "unsupported" to null))
        loader.start()
        advanceUntilIdle()

        assertEquals(42_893, store.counts.value.getValue("me").count)
        assertFalse(store.counts.value.getValue("me").limited)
        assertFalse(loader.state.value.isLoading)
        assertEquals(0, fetches)
    }

    @Test
    fun silentRelaysAreCutOffAndTheOthersAreUsed() = runTest {
        loader(mapOf("a" to 10L, "silent" to SILENT)).start()
        advanceUntilIdle()

        assertEquals(10, store.counts.value.getValue("me").count)
        // 1つ答えた後は、残りを少しだけ待つ。
        assertEquals(1_500, currentTime)
        assertEquals(0, fetches)
    }

    @Test
    fun fetchesFollowersWhenNoRelayCounts() = runTest {
        store.record("me", 50, limited = false)
        loader(mapOf("unsupported" to null, "empty" to 0L)).start()
        advanceUntilIdle()

        assertEquals(1, fetches)
        // 数え直しなので、前より少なくても書く。
        assertEquals(1, store.counts.value.getValue("me").count)
    }

    @Test
    fun openingTheProfileCountsOnRelays() = runTest {
        val loader = loader(mapOf("a" to 900L))
        loader.countOnOpen()
        advanceUntilIdle()

        assertEquals(900, store.counts.value.getValue("me").count)
        assertFalse(loader.state.value.isLoading)
    }

    @Test
    fun openingTheProfileNeverFetchesFollowers() = runTest {
        val loader = loader(mapOf("unsupported" to null, "empty" to 0L))
        loader.countOnOpen()
        advanceUntilIdle()

        assertEquals(0, fetches)
        assertEquals(null, store.counts.value["me"])
        assertFalse(loader.state.value.isLoading)

        // 取れなかったときは、押せば取って数える。
        loader.start()
        advanceUntilIdle()
        assertEquals(1, fetches)
        assertEquals(1, store.counts.value.getValue("me").count)
    }

    @Test
    fun openingTheProfileAgainSoonKeepsTheCount() = runTest {
        store.record("me", 50, limited = false)
        loader(mapOf("a" to 900L)).countOnOpen()
        advanceUntilIdle()

        assertEquals(50, store.counts.value.getValue("me").count)
    }

    @Test
    fun openingTheListDoesNotLowerTheCount() = runTest {
        store.record("me", 42_893, limited = false)
        collection().loadFirst()
        assertEquals(42_893, store.counts.value.getValue("me").count)
    }

    private fun TestScope.loader(counts: Map<String, Long?>) = FollowerCountLoader(
        launch = { block -> launch(block = block) },
        pubkey = "me",
        newCollection = ::collection,
        counter = EventCounter(
            targetRelays = { counts.keys },
            supportsCount = { counts[it] != null },
            count = { url, _ -> counts[url].takeIf { it != SILENT } ?: awaitCancellation() },
        ),
        store = store,
    )

    private fun collection() = FollowerCollection(
        pubkey = "me",
        pager = FollowerPager("me", targetRelays = { listOf("a") }, open = { fetches++; FakeSession }, maxLimit = { null }),
        store = store,
    )

    private object FakeSession : SubscriptionSession {
        private val follower =
            NostrEvent(id = "1", pubkey = "p1", createdAt = 1, kind = 3, tags = emptyList(), content = "", sig = "")
        override val id = "s"
        override val signals: Flow<SubscriptionSignal> = flowOf(
            SubscriptionSignal.Event("a", follower, false),
            SubscriptionSignal.FetchCompleted(mapOf("a" to RelayOutcome.Eose), timedOut = false),
        )
        override suspend fun update(filters: List<NostrFilter>, target: RelayTarget) = Unit
        override suspend fun close() = Unit
    }

    private companion object {
        const val SILENT = -1L
    }
}
