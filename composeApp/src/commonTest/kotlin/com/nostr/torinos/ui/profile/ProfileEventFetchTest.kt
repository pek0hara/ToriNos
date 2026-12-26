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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest

class ProfileEventFetchTest {
    private val relay = "wss://a.example"
    private var opened = 0
    private var closed = 0

    @Test
    fun closesAfterTheRelayAnswers() = runTest {
        val event = NostrEvent(id = "1", pubkey = "p", createdAt = 1, kind = 3, tags = emptyList(), content = "", sig = "")
        val received = mutableListOf<String>()

        fetch({ flowOf(SubscriptionSignal.Event(relay, event, false), done(RelayOutcome.Eose)) }) { received += it.id }

        assertEquals(listOf("1"), received)
        assertEquals(1, opened)
        assertEquals(1, closed)
    }

    @Test
    fun retriesOnlyWhileNoRelayAnswers() = runTest {
        fetch({ flowOf(done(if (opened == 1) RelayOutcome.TimedOut else RelayOutcome.Eose)) }) {}
        assertEquals(2, opened)
        assertEquals(2, closed)
    }

    @Test
    fun givesUpAfterThreeFailures() = runTest {
        fetch({ flowOf(done(RelayOutcome.TimedOut)) }) {}
        assertEquals(3, opened)
        assertEquals(3, closed)
    }

    private suspend fun fetch(signals: () -> Flow<SubscriptionSignal>, onEvent: (NostrEvent) -> Unit) = fetchLatestProfileEvent(
        idPrefix = "uf",
        filter = NostrFilter(kinds = listOf(3), authors = listOf("p"), limit = 1),
        open = { spec -> opened++; FakeSession(spec, signals()) },
        onEvent = onEvent,
    )

    private fun done(outcome: RelayOutcome) =
        SubscriptionSignal.FetchCompleted(mapOf(relay to outcome), timedOut = outcome == RelayOutcome.TimedOut)

    private inner class FakeSession(spec: SubscriptionSpec, override val signals: Flow<SubscriptionSignal>) : SubscriptionSession {
        override val id = spec.id
        override suspend fun update(filters: List<NostrFilter>, target: RelayTarget) = Unit
        override suspend fun close() { closed++ }
    }
}
