package com.nostr.torinos.chat

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OwnProfileSyncGateTest {
    private val relay = "wss://buzz.example"
    private val gate = OwnProfileSyncGate(recheckAfterMillis = 1_000, retryAfterMillis = 100)

    @Test
    fun doesNotRunTwiceAtOnceForTheSameRelay() {
        assertTrue(gate.tryStart(relay, 0))
        assertFalse(gate.tryStart(relay, 5_000))
        assertTrue(gate.tryStart("wss://other.example", 0))
    }

    @Test
    fun rechecksOnlyAfterTheInterval() {
        gate.tryStart(relay, 0)
        gate.finish(relay, confirmed = true, now = 0)
        assertFalse(gate.tryStart(relay, 999))
        assertTrue(gate.tryStart(relay, 1_000))
    }

    @Test
    fun retriesSoonerAfterFailure() {
        gate.tryStart(relay, 0)
        gate.finish(relay, confirmed = false, now = 0)
        assertFalse(gate.tryStart(relay, 99))
        assertTrue(gate.tryStart(relay, 100))
    }

    @Test
    fun forgetAllowsAnImmediateCheck() {
        gate.tryStart(relay, 0)
        gate.finish(relay, confirmed = true, now = 0)
        gate.forget(relay)
        assertTrue(gate.tryStart(relay, 1))
    }

    @Test
    fun onlyMessagesTriggerTheCheck() {
        assertTrue(showsAuthorProfile(GROUP_CHAT_KIND))
        assertTrue(showsAuthorProfile(BUZZ_FORUM_POST_KIND))
        assertTrue(showsAuthorProfile(BUZZ_FORUM_COMMENT_KIND))
        assertFalse(showsAuthorProfile(GROUP_JOIN_REQUEST_KIND))
        assertFalse(showsAuthorProfile(BUZZ_TYPING_KIND))
    }
}
