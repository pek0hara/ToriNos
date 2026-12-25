package com.nostr.torinos.emoji

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.network.RelayOutcome
import com.nostr.torinos.network.RelayTarget
import com.nostr.torinos.network.SubscriptionSession
import com.nostr.torinos.network.SubscriptionSignal
import com.nostr.torinos.network.SubscriptionSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EmojiDiscoveryTransportTest {
    private val relay = "wss://one.example"
    private val author = "a".repeat(64)
    private val event = NostrEvent("id", author, 1, 10030, emptyList(), "", "sig")
    private val filter = NostrFilter(kinds = listOf(10030), authors = listOf(author), limit = 1)

    @Test
    fun acceptsValidEventsFromEveryRelayWithoutCacheReplay() = runTest {
        var captured: SubscriptionSpec? = null
        val other = event.copy(id = "other-relay")
        val session = fakeSession(listOf(
            SubscriptionSignal.Event("wss://other.example", other, false),
            SubscriptionSignal.Event(relay, event, false),
            SubscriptionSignal.Event(relay, event, false),
            SubscriptionSignal.Event(relay, event.copy(id = "bad-author", pubkey = "b".repeat(64)), false),
            SubscriptionSignal.Event(relay, event.copy(id = "bad-kind", kind = 1), false),
            SubscriptionSignal.Event(relay, event.copy(id = "bad-signature"), false),
            SubscriptionSignal.FetchCompleted(mapOf(relay to RelayOutcome.Eose), false),
        ))
        val transport = EmojiDiscoveryTransport(open = { captured = it; session }, validate = { it.id != "bad-signature" })
        val result = transport.fetch("request", RelayTarget.AllEnabled, listOf(filter))
        assertEquals(RelayTarget.AllEnabled, captured?.target)
        assertEquals(false, captured?.deduplicateEvents)
        assertEquals(false, captured?.replayCachedEvents)
        assertEquals(listOf(other, event), result.events)
        assertTrue(result.complete)
        assertTrue(session.closed)
    }

    @Test
    fun timeoutPreservesPartialEventsAndClosesSession() = runTest {
        val session = fakeSession(listOf(
            SubscriptionSignal.Event(relay, event, false),
            SubscriptionSignal.FetchCompleted(mapOf(relay to RelayOutcome.TimedOut), true),
        ))
        val result = EmojiDiscoveryTransport(open = { session }, validate = { true })
            .fetch("request", RelayTarget.AllEnabled, listOf(filter))
        assertEquals(listOf(event), result.events)
        assertFalse(result.complete)
        assertTrue(session.closed)
    }

    @Test
    fun downRelaysDoNotBlockCompletionButATimeoutDoes() = runTest {
        fun outcomeOf(vararg outcomes: Pair<String, RelayOutcome>) = fakeSession(listOf(
            SubscriptionSignal.FetchCompleted(mapOf(*outcomes), false),
        ))
        suspend fun completeWith(vararg outcomes: Pair<String, RelayOutcome>) =
            EmojiDiscoveryTransport(open = { outcomeOf(*outcomes) }, validate = { true })
                .fetch("request", RelayTarget.AllEnabled, listOf(filter)).complete

        // つながらない・断られたリレーは待っても答えないので数えない。
        assertTrue(completeWith(relay to RelayOutcome.Eose, "wss://down" to RelayOutcome.Unavailable("dns")))
        assertTrue(completeWith(relay to RelayOutcome.Eose, "wss://auth" to RelayOutcome.Closed("auth-required")))
        // 時間切れがあれば「無い」と言い切れない。
        assertFalse(completeWith(relay to RelayOutcome.Eose, "wss://slow" to RelayOutcome.TimedOut))
        // どこも答えなければそろっていない。
        assertFalse(completeWith("wss://down" to RelayOutcome.Unavailable("dns")))
    }

    @Test
    fun relayFiltersArePassedThrough() = runTest {
        var captured: SubscriptionSpec? = null
        val session = fakeSession(listOf(SubscriptionSignal.FetchCompleted(mapOf(relay to RelayOutcome.Eose), false)))
        val perRelay = mapOf(relay to listOf(filter))
        EmojiDiscoveryTransport(open = { captured = it; session }, validate = { true })
            .fetch("request", RelayTarget.Explicit(setOf(relay)), listOf(filter), perRelay)
        assertEquals(perRelay, captured?.relayFilters)
    }

    @Test
    fun cancellationIsNotReportedAsACompletedEmptyList() = runTest {
        val session = fakeSession(emptyList(), cancel = true)
        var cancelled = false
        try {
            EmojiDiscoveryTransport(open = { session }, validate = { true }).fetch("request", RelayTarget.AllEnabled, listOf(filter))
        } catch (_: CancellationException) { cancelled = true }
        assertTrue(cancelled)
        assertTrue(session.closed)
    }

    @Test
    fun exactAddressFiltersRejectCrossProductMatches() {
        val setFilter = NostrFilter(kinds = listOf(30030), authors = listOf(author), dTags = listOf("cats"))
        assertTrue(setFilter.acceptsEmojiDiscoveryEvent(event.copy(kind = 30030, tags = listOf(listOf("d", "cats")))))
        assertFalse(setFilter.acceptsEmojiDiscoveryEvent(event.copy(kind = 30030, tags = listOf(listOf("d", "dogs")))))
    }

    private fun fakeSession(signals: List<SubscriptionSignal>, cancel: Boolean = false) = object : SubscriptionSession {
        var closed = false
        override val id = "request"
        override val signals: Flow<SubscriptionSignal> = flow {
            signals.forEach { emit(it) }
            if (cancel) throw CancellationException("left screen")
        }
        override suspend fun update(filters: List<NostrFilter>, target: RelayTarget) = Unit
        override suspend fun close() { closed = true }
    }
}
