package com.nostr.torinos.interaction

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class KeepPreviousConnectionWindowTest {
    private fun summary(count: Int, lastAt: Long) = InteractionSummary(
        subject = "a",
        byPerson = mapOf("b" to InteractionStats(mapOf(InteractionType.Like to InteractionCount(outgoing = count)), lastAt)),
        fetchedAtMillis = 1L,
        complete = false,
    )

    @Test
    fun slightlyFewerButNewerReplacesTheOldWindow() {
        assertFalse(keepPreviousConnectionWindow(summary(500, lastAt = 100), summary(490, lastAt = 200)))
    }

    @Test
    fun fewerWithNothingNewKeepsTheOldWindow() {
        assertTrue(keepPreviousConnectionWindow(summary(500, lastAt = 100), summary(490, lastAt = 100)))
    }

    @Test
    fun farFewerKeepsTheOldWindowEvenIfNewer() {
        assertTrue(keepPreviousConnectionWindow(summary(500, lastAt = 100), summary(20, lastAt = 200)))
    }

    @Test
    fun asManyOrMoreReplacesTheOldWindow() {
        assertFalse(keepPreviousConnectionWindow(summary(5, lastAt = 100), summary(5, lastAt = 100)))
    }
}
