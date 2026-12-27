package com.nostr.torinos.ui.profile

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.network.RelayOutcome
import com.nostr.torinos.network.RelayTarget
import com.nostr.torinos.network.SubscriptionSession
import com.nostr.torinos.network.SubscriptionSignal
import com.nostr.torinos.network.SubscriptionSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class FollowerPagerTest {
    private val a = "wss://a.example"
    private val b = "wss://b.example"
    private val specs = mutableListOf<SubscriptionSpec>()
    private val asked get() = specs.map { (it.target as RelayTarget.Explicit).urls.single() }
    private var closed = 0

    @Test
    fun stopsAtTheFirstRelayThatHasFollowers() = runTest {
        val pager = pager(page(event("1", 30)), page(event("1", 30), event("2", 20)))
        val ids = linkedSetOf<String>()

        assertTrue(pager.loadNext { ids += it.id })
        assertEquals(listOf(a), asked)
        assertFalse(pager.isTruncated)
        assertTrue(pager.hasMore)

        assertTrue(pager.loadNext { ids += it.id })
        assertEquals(listOf(a, b), asked)
        assertEquals(setOf("1", "2"), ids)
        assertEquals(2, closed)
    }

    @Test
    fun finishesATruncatedRelayBeforeAskingTheNext() = runTest {
        val pager = pager(page(event("1", 30), event("2", 20)), page(event("2", 20)), page(event("3", 10)))

        pager.loadNext {}
        assertTrue(pager.isTruncated)
        pager.loadNext {}
        assertEquals(20, specs[1].filters.single().until)
        assertFalse(pager.isTruncated)
        pager.loadNext {}

        assertEquals(listOf(a, a, b), asked)
        assertFalse(pager.hasMore)
    }

    @Test
    fun skipsEmptyAndSilentRelays() = runTest {
        val pager = pager(emptyList(), page(event("1", 30)))

        assertTrue(pager.loadNext {})
        assertEquals(listOf(a, b), asked)
        assertEquals(5_000, currentTime)
        assertFalse(pager.hasMore)
    }

    @Test
    fun onlyTheFirstPageUsesTheCountingSize() = runTest {
        val pager = pager(page(event("1", 30), event("2", 20), event("3", 10)), page(event("4", 5)), firstPageSize = 3)

        pager.loadNext {}
        assertTrue(pager.isTruncated)
        pager.loadNext {}

        assertEquals(listOf(3, 2), specs.map { it.filters.single().limit })
    }

    @Test
    fun reportsWhenNoRelayAnswers() = runTest {
        assertFalse(pager(emptyList(), emptyList()).loadNext {})
        assertEquals(2, closed)
    }

    @Test
    fun countAndListShareOneFetch() = runTest {
        val counts = FollowerCountStore(readStorage = { null }, writeStorage = { _, _ -> })
        val collection = FollowerCollection("me", pager(page(event("1", 30))), counts)

        collection.loadFirst()
        collection.loadFirst()

        assertEquals(1, specs.size)
        assertEquals(setOf("p1"), collection.state.value.followers.keys)
        assertEquals(1, counts.counts.value.getValue("me").count)
    }

    @Test
    fun recentResultIsReusedUntilItExpiresOrIsRenewed() {
        var now = 0L
        val collections = FollowerCollections(
            create = { FollowerCollection(it, pager()) },
            createForCounting = { FollowerCollection(it, pager()) },
            now = { now },
        )
        val first = collections.renew("me")
        assertSame(first, collections.recent("me"))
        now = 10 * 60 * 1_000L
        val second = collections.recent("me")
        assertNotSame(first, second)
        assertNotSame(second, collections.renew("me"))
    }

    /** 空のページは、何も返さないリレー。 */
    private fun pager(vararg pages: List<SubscriptionSignal.Event>, firstPageSize: Int = 2): FollowerPager {
        val remaining = ArrayDeque(pages.toList())
        return FollowerPager(
            pubkey = "me",
            targetRelays = { listOf(a, b) },
            open = { spec -> specs += spec; FakeSession(spec, remaining.removeFirst()) },
            maxLimit = { null },
            pageSize = 2,
            firstPageSize = firstPageSize,
        )
    }

    private inner class FakeSession(spec: SubscriptionSpec, events: List<SubscriptionSignal.Event>) : SubscriptionSession {
        private val relay = (spec.target as RelayTarget.Explicit).urls.single()
        private val channel = Channel<SubscriptionSignal>(Channel.UNLIMITED)
        override val id = spec.id
        override val signals: Flow<SubscriptionSignal> = channel.receiveAsFlow()
        init {
            events.forEach { channel.trySend(it.copy(relayUrl = relay)) }
            if (events.isNotEmpty()) complete(RelayOutcome.Eose)
        }
        private fun complete(outcome: RelayOutcome) {
            channel.trySend(SubscriptionSignal.FetchCompleted(mapOf(relay to outcome), outcome == RelayOutcome.TimedOut))
        }
        override suspend fun update(filters: List<NostrFilter>, target: RelayTarget) = Unit
        override suspend fun finishPendingRelays() = complete(RelayOutcome.TimedOut)
        override suspend fun close() { closed++ }
    }

    private fun page(vararg events: SubscriptionSignal.Event) = events.toList()
    private fun event(id: String, at: Long) = SubscriptionSignal.Event(
        "", NostrEvent(id = id, pubkey = "p$id", createdAt = at, kind = 3, tags = emptyList(), content = "", sig = ""), false,
    )
}
