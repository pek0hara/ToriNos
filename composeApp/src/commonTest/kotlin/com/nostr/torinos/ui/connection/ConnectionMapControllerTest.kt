package com.nostr.torinos.ui.connection

import com.nostr.torinos.interaction.InteractionCount
import com.nostr.torinos.interaction.InteractionStats
import com.nostr.torinos.interaction.InteractionSummary
import com.nostr.torinos.interaction.InteractionType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConnectionMapControllerTest {
    private val me = "me"

    private fun summary(subject: String, vararg people: Pair<String, Int>, fetchedAt: Long = 1L) = InteractionSummary(
        subject = subject,
        byPerson = people.associate { (p, n) ->
            p to InteractionStats(mapOf(InteractionType.Like to InteractionCount(outgoing = n)), lastAt = n.toLong())
        },
        fetchedAtMillis = fetchedAt,
        complete = true,
    )

    private class FakeStore {
        val summaries = MutableStateFlow<Map<String, InteractionSummary>>(emptyMap())
        val requests = mutableListOf<String>()
        fun put(summary: InteractionSummary) = summaries.update { it + (summary.subject to summary) }
    }

    private fun TestScope.controller(
        store: FakeStore,
        muted: Set<String> = emptySet(),
        searchUsers: suspend (String) -> List<String> = { emptyList() },
    ) = ConnectionMapController(
        root = me,
        scope = backgroundScope,
        observe = { subject -> store.summaries.map { it[subject] } },
        request = { store.requests += it },
        muted = MutableStateFlow(muted),
        searchUsers = searchUsers,
    )

    @Test
    fun startRequestsTheCenterAndExpandsWhenTheSummaryArrives() = runTest {
        val store = FakeStore()
        val controller = controller(store)
        controller.start()
        runCurrent()
        assertEquals(listOf(me), store.requests)
        assertTrue(me in controller.state.value.loading)
        assertEquals(listOf(me), controller.state.value.graph.nodes)

        store.put(summary(me, "a" to 5, "b" to 3))
        runCurrent()
        assertEquals(listOf(me, "a", "b"), controller.state.value.graph.nodes)
        assertTrue(controller.state.value.loading.isEmpty())
    }

    @Test
    fun savedSummaryExpandsAtOnce() = runTest {
        val store = FakeStore()
        store.put(summary(me, "a" to 5))
        val controller = controller(store)
        controller.start()
        runCurrent()
        assertEquals(listOf(me, "a"), controller.state.value.graph.nodes)
    }

    @Test
    fun partialSummaryDoesNotExpand() = runTest {
        val store = FakeStore()
        val controller = controller(store)
        controller.start()
        store.put(summary(me, "a" to 5, fetchedAt = 0))
        runCurrent()
        assertEquals(listOf(me), controller.state.value.graph.nodes)
        assertTrue(me in controller.state.value.loading)
    }

    @Test
    fun mutedPeopleAreLeftOut() = runTest {
        val store = FakeStore()
        store.put(summary(me, "a" to 5, "m" to 9))
        val controller = controller(store, muted = setOf("m"))
        controller.start()
        runCurrent()
        assertEquals(listOf(me, "a"), controller.state.value.graph.nodes)
    }

    @Test
    fun tappingSomeoneExpandsThenCollapses() = runTest {
        val store = FakeStore()
        store.put(summary(me, "a" to 5))
        store.put(summary("a", "x" to 2))
        val controller = controller(store)
        controller.start()
        runCurrent()
        controller.tap("a")
        runCurrent()
        assertEquals(listOf(me, "a", "x"), controller.state.value.graph.nodes)
        assertEquals(listOf(me, "a"), store.requests)

        controller.tap("a")
        runCurrent()
        assertEquals(listOf(me, "a"), controller.state.value.graph.nodes)
    }

    @Test
    fun tappingWhileLoadingIsIgnored() = runTest {
        val store = FakeStore()
        store.put(summary(me, "a" to 5))
        val controller = controller(store)
        controller.start()
        runCurrent()
        controller.tap("a")
        controller.tap("a")
        runCurrent()
        assertEquals(listOf(me, "a"), store.requests)
        assertTrue("a" in controller.state.value.loading)
    }

    @Test
    fun noConnectionsShowsANotice() = runTest {
        val store = FakeStore()
        store.put(summary(me, "a" to 5))
        store.put(summary("a"))
        val controller = controller(store)
        controller.start()
        runCurrent()
        controller.tap("a")
        runCurrent()
        assertEquals(ConnectionMapNotice.NoConnections, controller.state.value.notice)
        controller.consumeNotice()
        assertNull(controller.state.value.notice)
    }

    @Test
    fun givesUpAfterTimeout() = runTest {
        val store = FakeStore()
        val controller = controller(store)
        controller.start()
        runCurrent()
        advanceTimeBy(ConnectionMapController.FETCH_TIMEOUT_MS + 1)
        runCurrent()
        assertTrue(controller.state.value.loading.isEmpty())
        assertEquals(ConnectionMapNotice.FetchFailed, controller.state.value.notice)
    }

    @Test
    fun laterRefreshDoesNotRebuildTheMap() = runTest {
        val store = FakeStore()
        store.put(summary(me, "a" to 5))
        val controller = controller(store)
        controller.start()
        runCurrent()
        store.put(summary(me, "z" to 50, fetchedAt = 2L))
        runCurrent()
        assertEquals(listOf(me, "a"), controller.state.value.graph.nodes)
    }

    @Test
    fun rootRankingIsKeptForCandidates() = runTest {
        val store = FakeStore()
        store.put(summary(me, "a" to 5, "b" to 3))
        val controller = controller(store)
        controller.start()
        runCurrent()
        assertEquals(listOf("a" to 5, "b" to 3), controller.state.value.rootRanked)
    }

    @Test
    fun addingSomeoneOnTheMapOnlyFocusesThem() = runTest {
        val store = FakeStore()
        store.put(summary(me, "a" to 5))
        val controller = controller(store)
        controller.start()
        runCurrent()
        controller.add("a")
        val graph = controller.state.value.graph
        assertEquals(listOf(me, "a"), graph.nodes)
        assertEquals("a", controller.state.value.focus?.pubkey)
        controller.add("a")
        assertEquals(2, controller.state.value.focus?.serial)
    }

    @Test
    fun addingSomeoneIInteractedWithStillStartsWithoutLinesAndExpands() = runTest {
        val store = FakeStore()
        store.put(summary(me, "a" to 5, "b" to 3, "c" to 2, "d" to 2, "e" to 2, "z" to 1))
        val controller = controller(store)
        controller.start()
        runCurrent()
        controller.add("z")
        runCurrent()
        val graph = controller.state.value.graph
        assertTrue(graph.edges.none { it.connects(me, "z") })
        assertTrue("z" in controller.state.value.loading)
        assertEquals(listOf(me, "z"), store.requests)
        assertEquals("z", controller.state.value.focus?.pubkey)
    }

    @Test
    fun addingAStrangerExpandsThem() = runTest {
        val store = FakeStore()
        store.put(summary(me, "a" to 5))
        store.put(summary("z", "y" to 4, "a" to 1))
        val controller = controller(store)
        controller.start()
        runCurrent()
        controller.add("z")
        runCurrent()
        val graph = controller.state.value.graph
        assertEquals(listOf(me, "a", "z", "y"), graph.nodes)
        assertTrue("z" in graph.pinned)
        assertTrue(graph.edges.any { it.from == "z" && it.to == "a" })
        assertEquals(listOf(me, "z"), store.requests)
    }

    @Test
    fun removingAnAddedPerson() = runTest {
        val store = FakeStore()
        store.put(summary(me, "a" to 5))
        store.put(summary("z", "y" to 4))
        val controller = controller(store)
        controller.start()
        runCurrent()
        controller.add("z")
        runCurrent()
        controller.remove("z")
        assertEquals(listOf(me, "a"), controller.state.value.graph.nodes)
    }

    @Test
    fun relaySearchWaitsForTypingToStopAndKeepsOnlyTheLatest() = runTest {
        val store = FakeStore()
        val asked = mutableListOf<String>()
        val controller = controller(store, searchUsers = { q -> asked += q; listOf("hit-$q") })
        controller.setQuery("a")
        advanceTimeBy(100)
        controller.setQuery("al")
        advanceTimeBy(ConnectionMapController.SEARCH_DEBOUNCE_MS + 1)
        runCurrent()
        assertEquals(listOf("al"), asked)
        assertEquals(listOf("hit-al"), controller.state.value.searchResults)
        assertEquals("al", controller.state.value.query)

        controller.setQuery("")
        runCurrent()
        assertTrue(controller.state.value.searchResults.isEmpty())
    }
}
