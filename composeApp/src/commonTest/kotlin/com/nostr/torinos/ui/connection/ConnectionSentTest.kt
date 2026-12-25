package com.nostr.torinos.ui.connection

import com.nostr.torinos.interaction.DirectedPair
import com.nostr.torinos.interaction.InteractionCount
import com.nostr.torinos.interaction.InteractionStats
import com.nostr.torinos.interaction.InteractionSummary
import com.nostr.torinos.interaction.InteractionType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.math.abs

class ConnectionSentTest {
    private fun stats(outgoing: Int, lastAt: Long) =
        InteractionStats(mapOf(InteractionType.Reply to InteractionCount(outgoing = outgoing)), lastAt = lastAt)

    private fun window(subject: String, vararg people: Pair<String, InteractionStats>) =
        InteractionSummary(subject, people.toMap(), fetchedAtMillis = 1L, complete = true)

    @Test
    fun partnersAreOrderedByHowManyWereSent() {
        val byPerson = mapOf("many" to stats(50, lastAt = 100), "recent" to stats(1, lastAt = 300), "mid" to stats(5, lastAt = 200))
        assertEquals(listOf("many" to 50, "mid" to 5, "recent" to 1), sentPartners(byPerson))
    }

    @Test
    fun sameCountFallsBackToTheNewer() {
        val byPerson = mapOf("a" to stats(3, lastAt = 100), "b" to stats(3, lastAt = 200))
        assertEquals(listOf("b", "a"), sentPartners(byPerson).map { it.first })
    }

    @Test
    fun peopleNothingWasSentToAreLeftOut() {
        val byPerson = mapOf("a" to stats(0, lastAt = 100), "b" to stats(2, lastAt = 50))
        assertEquals(listOf("b"), sentPartners(byPerson).map { it.first })
    }

    @Test
    fun sentCountComesFromTheSendersWindowOnly() {
        val windows = mapOf(
            "a" to window("a", "b" to stats(3, lastAt = 100)),
            "b" to window("b", "a" to stats(4, lastAt = 250)),
        )
        assertEquals(3, connectionSentCount(from = "a", to = "b", windows = windows))
        assertEquals(4, connectionSentCount(from = "b", to = "a", windows = windows))
    }

    @Test
    fun sentCountIsZeroWhenNothingWasSentAndUnknownWithoutTheWindow() {
        val windows = mapOf("a" to window("a"))
        assertEquals(0, connectionSentCount(from = "a", to = "b", windows = windows))
        assertNull(connectionSentCount(from = "b", to = "a", windows = windows))
    }

    @Test
    fun incompleteWindowDoesNotClaimZero() {
        val windows = mapOf("a" to window("a", "b" to stats(3, lastAt = 100)).copy(complete = false))
        assertNull(connectionSentCount(from = "a", to = "c", windows = windows))
        assertEquals(3, connectionSentCount(from = "a", to = "b", windows = windows))
    }

    @Test
    fun truncatedWindowDoesNotClaimZero() {
        val windows = mapOf("a" to window("a", "b" to stats(3, lastAt = 100)).copy(truncated = true))
        assertNull(connectionSentCount(from = "a", to = "c", windows = windows))
        assertEquals(3, connectionSentCount(from = "a", to = "b", windows = windows))
    }

    @Test
    fun halfLineGrowsWithTheSquareRootOfWhatWasSent() {
        assertEquals(ConnectionHalfEdge(widthDp = 1.5f, dashed = false), connectionHalfEdge(sent = 1))
        assertEquals(ConnectionHalfEdge(widthDp = 7f, dashed = false), connectionHalfEdge(sent = 100))
        assertEquals(ConnectionHalfEdge(widthDp = 7f, dashed = false), connectionHalfEdge(sent = 400))
        // 25件は 1件と100件の間で、平方根なので真ん中より細い側（1.5 + 5.5 × 4/9）。
        val quarter = connectionHalfEdge(sent = 25).widthDp
        assertTrue(abs(quarter - (1.5f + 5.5f * 4f / 9f)) < 0.001f, "width=$quarter")
    }

    @Test
    fun nothingSentIsAThinSolidLine() {
        assertEquals(ConnectionHalfEdge(widthDp = 1f, dashed = false), connectionHalfEdge(sent = 0))
    }

    @Test
    fun unknownSideIsAThinDashedLine() {
        assertEquals(ConnectionHalfEdge(widthDp = 1f, dashed = true), connectionHalfEdge(sent = null))
    }
}
