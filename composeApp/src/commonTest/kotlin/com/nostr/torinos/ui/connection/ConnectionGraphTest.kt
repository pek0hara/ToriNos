package com.nostr.torinos.ui.connection

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ConnectionGraphTest {
    private val me = "me"

    private fun ranked(vararg names: String) = names.mapIndexed { i, n -> n to (100 - i) }

    @Test
    fun expandAddsTopFiveAsNewNodesWithEdges() {
        val result = ConnectionGraph.start(me).expand(me, ranked("a", "b", "c", "d", "e", "f"))
        assertEquals(listOf(me, "a", "b", "c", "d", "e"), result.graph.nodes)
        assertEquals(setOf("a", "b", "c", "d", "e"), result.graph.edges.map { it.to }.toSet())
        assertTrue(result.graph.edges.all { it.from == me })
        assertEquals(100, result.graph.edges.first { it.to == "a" }.weight)
        assertTrue(me in result.graph.expanded)
        assertFalse(result.limitReached)
    }

    @Test
    fun expandSkipsMutedAndSelf() {
        val result = ConnectionGraph.start(me).expand(me, ranked(me, "a", "muted", "b"), muted = setOf("muted"))
        assertEquals(listOf(me, "a", "b"), result.graph.nodes)
    }

    @Test
    fun personAlreadyOnTheMapOnlyGetsAnEdge() {
        val first = ConnectionGraph.start(me).expand(me, ranked("a", "b")).graph
        val second = first.expand("a", ranked(me, "b", "x")).graph
        assertEquals(listOf(me, "a", "b", "x"), second.nodes)
        // a→me は me→a と同じ糸なので足さない。a→b は新しい糸。
        assertEquals(1, second.edges.count { it.connects(me, "a") })
        assertTrue(second.edges.any { it.from == "a" && it.to == "b" })
        assertTrue(second.edges.any { it.from == "a" && it.to == "x" })
    }

    @Test
    fun nodeLimitStopsAddingPeopleButKeepsEdgesToExistingOnes() {
        val first = ConnectionGraph.start(me).expand(me, ranked("a", "b"), maxNodes = 4).graph
        val result = first.expand("a", ranked("b", "x", "y"), maxNodes = 4)
        assertEquals(listOf(me, "a", "b", "x"), result.graph.nodes)
        assertTrue(result.graph.edges.any { it.from == "a" && it.to == "b" })
        assertTrue(result.limitReached)
    }

    @Test
    fun collapseRemovesPeopleOnlyReachableThroughThatPerson() {
        val graph = ConnectionGraph.start(me)
            .expand(me, ranked("a", "b")).graph
            .expand("a", ranked("x", "b")).graph
            .expand("x", ranked("y")).graph
        val collapsed = graph.collapse("a")
        // x と、x から伸びた y は消える。b は自分からもつながっているので残る。
        assertEquals(listOf(me, "a", "b"), collapsed.nodes)
        assertFalse("a" in collapsed.expanded)
        assertFalse("x" in collapsed.expanded)
        assertTrue(collapsed.edges.none { it.from == "a" })
    }

    @Test
    fun collapseKeepsPeopleConnectedFromSomeoneElse() {
        val graph = ConnectionGraph.start(me)
            .expand(me, ranked("a", "b")).graph
            .expand("a", ranked("x")).graph
            .expand("b", ranked("x")).graph
        val collapsed = graph.collapse("a")
        assertEquals(listOf(me, "a", "b", "x"), collapsed.nodes)
        assertTrue(collapsed.edges.any { it.from == "b" && it.to == "x" })
    }

    @Test
    fun collapsingTheCenterLeavesOnlyTheCenter() {
        val graph = ConnectionGraph.start(me).expand(me, ranked("a", "b")).graph.expand("a", ranked("x")).graph
        val collapsed = graph.collapse(me)
        assertEquals(listOf(me), collapsed.nodes)
        assertTrue(collapsed.edges.isEmpty())
        assertTrue(collapsed.expanded.isEmpty())
    }

    @Test
    fun expandWithNoCandidatesReportsNothingAdded() {
        val result = ConnectionGraph.start(me).expand(me, emptyList())
        assertEquals(0, result.added)
        assertEquals(listOf(me), result.graph.nodes)
    }

    @Test
    fun addedPersonStartsWithoutLines() {
        val graph = ConnectionGraph.start(me).expand(me, ranked("a")).graph
        val added = graph.addPerson("z")!!
        assertEquals(listOf(me, "a", "z"), added.nodes)
        assertTrue(added.edges.none { it.from == "z" || it.to == "z" })
        assertTrue("z" in added.pinned)
    }

    @Test
    fun addedPeopleAndWhatHangsFromThemSurviveCollapsingTheCenter() {
        val expanded = ConnectionGraph.start(me).addPerson("z")!!.expand("z", ranked("y")).graph
        assertEquals(listOf(me, "z", "y"), expanded.collapse(me).nodes)
    }

    @Test
    fun addingSomeoneAlreadyOnTheMapChangesNothing() {
        val graph = ConnectionGraph.start(me).expand(me, ranked("a")).graph
        assertEquals(graph, graph.addPerson("a"))
    }

    @Test
    fun addingBeyondTheLimitIsRefused() {
        val graph = ConnectionGraph.start(me).expand(me, ranked("a")).graph
        assertEquals(null, graph.addPerson("z", maxNodes = 2))
    }

    @Test
    fun removingAnAddedPersonDropsThemAndWhatHungOnlyFromThem() {
        val graph = ConnectionGraph.start(me).expand(me, ranked("a")).graph
            .addPerson("z")!!
            .expand("z", ranked("y", "a")).graph
        val removed = graph.removePerson("z")
        assertEquals(listOf(me, "a"), removed.nodes)
        assertTrue(removed.edges.none { it.from == "z" || it.to == "z" })
        assertFalse("z" in removed.pinned)
        assertFalse("z" in removed.expanded)
    }

    @Test
    fun secondSideKeepsOneLineAndTheLargerCount() {
        val graph = ConnectionGraph.start(me).expand(me, listOf("a" to 7)).graph
            .expand("a", listOf(me to 9, "x" to 2)).graph
        val lines = graph.edges.filter { it.connects(me, "a") }
        assertEquals(1, lines.size)
        assertEquals(9, lines.single().weight)
        // 少ないほうが後から来ても、多いほうのまま。
        val smaller = ConnectionGraph.start(me).expand(me, listOf("a" to 9)).graph
            .expand("a", listOf(me to 7)).graph
        assertEquals(9, smaller.edges.single { it.connects(me, "a") }.weight)
    }

    @Test
    fun linksBetweenPeopleStayWhenOneOfThemIsCollapsed() {
        val linked = ConnectionGraph.start("me").expand("me", listOf("a" to 3, "b" to 2)).graph
            .linkPeople(mapOf(com.nostr.torinos.interaction.DirectedPair("a", "b") to 10))
        val collapsed = linked.expand("a", listOf("b" to 20, "x" to 5)).graph.collapse("a")
        assertEquals(listOf("me", "a", "b"), collapsed.nodes)
        assertEquals(1, collapsed.edges.count { it.connects("a", "b") })
    }
}
