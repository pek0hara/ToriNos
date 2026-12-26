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
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.test.runTest

class FollowerPagerTest {
    private val a = "wss://a.example"
    private val b = "wss://b.example"
    private val specs = mutableListOf<SubscriptionSpec>()
    private var closed = 0

    @Test
    fun continuesOnlyRelaysThatFilledThePageAndClosesEachFetch() = runTest {
        val pages = ArrayDeque(
            listOf(
                listOf(event(a, "1", 30), event(a, "2", 20), event(b, "1", 30), eose(b), eose(a), done(a, b)),
                listOf(event(a, "2", 20), event(a, "3", 10), eose(a), done(a)),
                listOf(event(a, "3", 10), eose(a), done(a)),
            ),
        )
        val pager = pager(pages)
        val ids = linkedSetOf<String>()
        var firstEnds = 0

        pager.loadNext(onFirstEnd = { firstEnds++ }) { ids += it.id }
        assertEquals(1, firstEnds)
        assertTrue(pager.hasMore)
        pager.loadNext { ids += it.id }
        assertEquals(RelayTarget.Explicit(setOf(a)), specs[1].target)
        assertEquals(20, specs[1].relayFilters.getValue(a).single().until)
        assertTrue(pager.hasMore)
        pager.loadNext { ids += it.id }

        assertFalse(pager.hasMore)
        assertEquals(setOf("1", "2", "3"), ids)
        assertEquals(3, closed)
    }

    @Test
    fun stopsAtSilentRelaysButContinuesPartialOnes() = runTest {
        val timedOut = SubscriptionSignal.FetchCompleted(
            mapOf(a to RelayOutcome.TimedOut, b to RelayOutcome.TimedOut), timedOut = true,
        )
        val pager = pager(ArrayDeque(listOf(listOf(event(a, "1", 30), timedOut), listOf(done(a)))))

        pager.loadNext {}
        assertTrue(pager.hasMore)
        pager.loadNext {}

        assertEquals(RelayTarget.Explicit(setOf(a)), specs[1].target)
        assertFalse(pager.hasMore)
    }

    private fun pager(pages: ArrayDeque<List<SubscriptionSignal>>) = FollowerPager(
        pubkey = "me",
        targetRelays = { setOf(a, b) },
        open = { spec -> specs += spec; FakeSession(spec.id, pages.removeFirst().asFlow()) },
        maxLimit = { null },
        pageSize = 2,
    )

    private inner class FakeSession(override val id: String, override val signals: Flow<SubscriptionSignal>) : SubscriptionSession {
        override suspend fun update(filters: List<NostrFilter>, target: RelayTarget) = Unit
        override suspend fun close() { closed++ }
    }

    private fun event(relay: String, id: String, at: Long) = SubscriptionSignal.Event(
        relay, NostrEvent(id = id, pubkey = "p$id", createdAt = at, kind = 3, tags = emptyList(), content = "", sig = ""), false,
    )
    private fun eose(relay: String) = SubscriptionSignal.Eose(relay)
    private fun done(vararg relays: String) =
        SubscriptionSignal.FetchCompleted(relays.associateWith { RelayOutcome.Eose }, timedOut = false)
}
