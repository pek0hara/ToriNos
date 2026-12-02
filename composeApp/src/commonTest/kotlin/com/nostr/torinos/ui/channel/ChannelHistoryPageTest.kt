package com.nostr.torinos.ui.channel

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.network.FetchStopReason
import com.nostr.torinos.network.FiniteFetchResult
import com.nostr.torinos.network.RelayOutcome
import com.nostr.torinos.network.RelayPageObservation
import com.nostr.torinos.network.RetryDisposition
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ChannelHistoryPageTest {
    private val message = NostrEvent("ab".repeat(32), "cd".repeat(32), 100, 42, emptyList(), "本文", "sig")

    private fun result(outcomes: Map<String, RelayOutcome>, stop: FetchStopReason = FetchStopReason.SettleExpired) =
        FiniteFetchResult(
            expectedRelays = outcomes.keys,
            eventsById = mapOf(message.id to message),
            sourceRelays = mapOf(message.id to setOf("wss://answers.example")),
            relays = outcomes.mapValues { (_, outcome) -> RelayPageObservation(outcome, emptySet(), null, false) },
            stopReason = stop,
        )

    @Test fun onePageIsCompleteOnceAnyRelayFinishedAndOnlyRetryableRelaysAreRetried() {
        val page = channelHistoryPage(result(mapOf(
            "wss://answers.example" to RelayOutcome.Eose,
            "wss://silent.example" to RelayOutcome.TimedOut,
            "wss://gone.example" to RelayOutcome.Unavailable("DNS"),
            "wss://auth.example" to RelayOutcome.Closed("auth-required: x", RetryDisposition.RetryAfterAuth),
        )), listOf(message))
        assertTrue(page.complete)
        assertEquals(listOf(message), page.events)
        // A relay that wants authentication would refuse again, so it is not asked again.
        assertEquals(setOf("wss://silent.example", "wss://gone.example"), page.retryRelays)
    }

    @Test fun aPageNoRelayFinishedStaysIncomplete() {
        val page = channelHistoryPage(result(mapOf(
            "wss://silent.example" to RelayOutcome.TimedOut,
            "wss://gone.example" to RelayOutcome.Unavailable("DNS"),
        ), FetchStopReason.DeadlineExpired), emptyList())
        assertFalse(page.complete)
        assertEquals(setOf("wss://silent.example", "wss://gone.example"), page.retryRelays)
    }

    @Test fun aPageEveryRelayFinishedHasNothingToRetry() {
        val page = channelHistoryPage(result(mapOf("wss://answers.example" to RelayOutcome.Eose),
            FetchStopReason.AllRelaysFinished), listOf(message))
        assertTrue(page.complete)
        assertTrue(page.retryRelays.isEmpty())
    }
}
