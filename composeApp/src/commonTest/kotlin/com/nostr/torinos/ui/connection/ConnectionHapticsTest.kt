package com.nostr.torinos.ui.connection

import com.nostr.torinos.ui.components.HapticCue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ConnectionHapticsTest {
    private val graph = ConnectionGraph.start("me").expand("me", listOf("a" to 3, "b" to 2)).graph
        .let { it.expand("a", listOf("x" to 1)).graph }

    @Test
    fun tappingSomeoneThatExpandsTurnsOn() {
        assertEquals(HapticCue.ToggleOn, connectionTapCue("b", graph, loading = emptySet()))
    }

    @Test
    fun tappingSomeoneAlreadyExpandedOnlySelectsSilently() {
        assertNull(connectionTapCue("a", graph, loading = emptySet()))
    }

    @Test
    fun tappingWhileLoadingOrSomeoneNotOnTheMapIsSilent() {
        assertNull(connectionTapCue("b", graph, loading = setOf("b")))
        assertNull(connectionTapCue("nobody", graph, loading = emptySet()))
    }

    @Test
    fun theCardButtonTurnsOnOrOff() {
        assertEquals(HapticCue.ToggleOff, connectionToggleCue("a", graph, loading = emptySet()))
        assertEquals(HapticCue.ToggleOn, connectionToggleCue("b", graph, loading = emptySet()))
        assertNull(connectionToggleCue("b", graph, loading = setOf("b")))
    }
}
