package com.nostr.torinos.ui.connection

import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ConnectionLayoutTest {
    private val me = "me"

    private fun ConnectionLayout.distance(a: String, b: String): Float {
        val p = position(a)!!
        val q = position(b)!!
        return hypot(p.x - q.x, p.y - q.y)
    }

    private fun ConnectionLayout.settle(steps: Int = 600): Float {
        var moved = 0f
        repeat(steps) { moved = step() }
        return moved
    }

    @Test
    fun centerStaysAtOrigin() {
        val graph = ConnectionGraph.start(me).expand(me, listOf("a" to 3, "b" to 2)).graph
        val layout = ConnectionLayout()
        layout.sync(graph)
        layout.settle()
        assertEquals(LayoutPoint(0f, 0f), layout.position(me))
    }

    @Test
    fun newPersonIsPlacedNearTheOneWhoReachedOut() {
        val first = ConnectionGraph.start(me).expand(me, listOf("a" to 3)).graph
        val layout = ConnectionLayout()
        layout.sync(first)
        layout.settle()
        layout.sync(first.expand("a", listOf("x" to 1)).graph)
        val d = layout.distance("a", "x")
        assertTrue(d <= layout.springLength * 1.5f, "distance=$d")
    }

    @Test
    fun connectedPairSettlesNearSpringLength() {
        val graph = ConnectionGraph.start(me).expand(me, listOf("a" to 1)).graph
        val layout = ConnectionLayout()
        layout.sync(graph)
        layout.settle()
        val d = layout.distance(me, "a")
        assertTrue(d in layout.springLength * 0.7f..layout.springLength * 1.6f, "distance=$d")
    }

    @Test
    fun siblingsSpreadApart() {
        val graph = ConnectionGraph.start(me).expand(me, listOf("a" to 2, "b" to 1)).graph
        val layout = ConnectionLayout()
        layout.sync(graph)
        layout.settle()
        assertTrue(layout.distance("a", "b") > layout.springLength * 0.8f)
    }

    @Test
    fun motionDiesDown() {
        val graph = ConnectionGraph.start(me).expand(me, (1..5).map { "p$it" to it }).graph
        val layout = ConnectionLayout()
        layout.sync(graph)
        assertTrue(layout.settle() < ConnectionLayout.SETTLED)
    }

    @Test
    fun removedPeopleAreDropped() {
        val graph = ConnectionGraph.start(me).expand(me, listOf("a" to 1)).graph
        val layout = ConnectionLayout()
        layout.sync(graph)
        layout.sync(graph.collapse(me))
        assertEquals(null, layout.position("a"))
        assertEquals(setOf(me), layout.positions().keys)
    }

    @Test
    fun personWithoutConnectionsIsPlacedAwayFromTheCenter() {
        val graph = ConnectionGraph.start(me).expand(me, listOf("a" to 1)).graph.addPerson("z")!!
        val layout = ConnectionLayout()
        layout.sync(graph)
        assertTrue(layout.distance(me, "z") > layout.springLength * 2f)
        layout.sync(graph.expand("z", listOf("y" to 1)).graph)
        assertTrue(layout.distance("z", "y") <= layout.springLength * 1.5f)
    }
}
