package com.nostr.torinos.ui.connection

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConnectionDisplayTest {
    private val graph = ConnectionGraph.start("me").expand("me", listOf("a" to 3, "b" to 2)).graph
        .let { it.expand("a", listOf("x" to 1, "b" to 1)).graph }

    @Test
    fun iconsShrinkWithTheZoomDownToAFloor() {
        assertEquals(1f, connectionNodeScale(zoom = 1.4f))
        assertEquals(0.8f, connectionNodeScale(zoom = 0.8f))
        assertEquals(0.55f, connectionNodeScale(zoom = 0.3f))
    }

    @Test
    fun namesShowWhenZoomedInEnough() {
        assertTrue(connectionShowsLabel("x", zoom = 0.8f, graph = graph, selected = null))
        assertFalse(connectionShowsLabel("x", zoom = 0.5f, graph = graph, selected = null))
    }

    @Test
    fun theCenterAndTheSelectedNeighbourhoodKeepTheirNamesWhenZoomedOut() {
        assertTrue(connectionShowsLabel("me", zoom = 0.4f, graph = graph, selected = null))
        assertTrue(connectionShowsLabel("a", zoom = 0.4f, graph = graph, selected = "a"))
        assertTrue(connectionShowsLabel("x", zoom = 0.4f, graph = graph, selected = "a"))
        assertFalse(connectionShowsLabel("x", zoom = 0.4f, graph = graph, selected = "b"))
    }

    @Test
    fun focusIsTheSelectedPersonAndTheirLines() {
        assertNull(connectionFocusPeople(graph, selected = null))
        assertEquals(setOf("a", "me", "x", "b"), connectionFocusPeople(graph, selected = "a"))
        assertEquals(setOf("x", "a"), connectionFocusPeople(graph, selected = "x"))
    }

    @Test
    fun fitsEveryoneOrJustTheSelectedNeighbourhood() {
        val positions = graph.nodes.withIndex().associate { (i, pubkey) -> pubkey to LayoutPoint(i.toFloat(), 0f) }
        assertEquals(positions.values.toList(), connectionFitPoints(positions, graph, selected = null).toList())
        assertEquals(setOf("x", "a"), connectionFitPoints(positions, graph, selected = "x").let { points ->
            positions.filterValues { it in points }.keys
        })
    }
}
