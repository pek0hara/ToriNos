package com.nostr.torinos.yo

import com.nostr.torinos.model.NostrEvent
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PendingYoSendsTest {
    private val friend = "b".repeat(64)
    private val event = NostrEvent("d".repeat(64), "a".repeat(64), 1, 7, emptyList(), ":yo:", "sig")

    private class Recorder {
        val sent = mutableListOf<Pair<String, Set<String>>>()
        val states = mutableMapOf<String, YoSendState?>()
    }

    private fun TestScope.pending(recorder: Recorder, result: Result<NostrEvent> = Result.success(event)) = PendingYoSends(
        scope = backgroundScope,
        send = { recipient, relays ->
            recorder.sent += recipient to relays
            result
        },
        windowMillis = 4_000,
        onState = { recipient, state -> recorder.states[recipient] = state },
    )

    @Test
    fun waitsBeforeSending() = runTest {
        val recorder = Recorder()
        val sends = pending(recorder)
        sends.start(friend, setOf("wss://seen.example"))
        runCurrent()
        assertEquals(YoSendState.Waiting, recorder.states[friend])
        advanceTimeBy(3_999)
        runCurrent()
        assertEquals(emptyList(), recorder.sent)
        advanceTimeBy(2)
        runCurrent()
        assertEquals(listOf(friend to setOf("wss://seen.example")), recorder.sent)
        assertEquals(YoSendState.Sent, recorder.states[friend])
    }

    @Test
    fun cancellingWhileWaitingSendsNothing() = runTest {
        val recorder = Recorder()
        val sends = pending(recorder)
        sends.start(friend)
        runCurrent()
        advanceTimeBy(2_000)
        sends.cancel(friend)
        runCurrent()
        assertNull(recorder.states[friend])
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(emptyList(), recorder.sent)
        assertNull(recorder.states[friend])
    }

    @Test
    fun pressingAgainWhileWaitingDoesNotSendTwice() = runTest {
        val recorder = Recorder()
        val sends = pending(recorder)
        sends.start(friend)
        runCurrent()
        advanceTimeBy(1_000)
        sends.start(friend)
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(1, recorder.sent.size)
    }

    @Test
    fun reportsFailure() = runTest {
        val recorder = Recorder()
        val sends = pending(recorder, Result.failure(IllegalStateException("だめ")))
        sends.start(friend)
        advanceTimeBy(4_001)
        runCurrent()
        assertEquals(YoSendState.Failed("だめ"), recorder.states[friend])
    }

    @Test
    fun cancelAfterSendingStartedDoesNothing() = runTest {
        val recorder = Recorder()
        val sends = pending(recorder)
        sends.start(friend)
        advanceTimeBy(4_001)
        runCurrent()
        sends.cancel(friend)
        runCurrent()
        assertEquals(YoSendState.Sent, recorder.states[friend])
    }
}
