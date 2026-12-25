package com.nostr.torinos.ui.connection

import com.nostr.torinos.interaction.DirectedPair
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
        findBots: suspend (Collection<String>) -> Set<String> = { emptySet() },
        fetchLinks: suspend (List<String>) -> Map<DirectedPair, Int> = { emptyMap() },
    ) = ConnectionMapController(
        root = me,
        scope = backgroundScope,
        observe = { subject -> store.summaries.map { it[subject] } },
        request = { store.requests += it },
        muted = MutableStateFlow(muted),
        searchUsers = searchUsers,
        findBots = findBots,
        fetchLinks = fetchLinks,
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
    fun picksTheFivePeopleSentToMostOftenNotTheMostRecent() = runTest {
        val store = FakeStore()
        val byPerson = (1..5).associate { i ->
            "often$i" to InteractionStats(mapOf(InteractionType.Reply to InteractionCount(outgoing = 10 + i)), lastAt = i.toLong())
        } + ("fresh" to InteractionStats(mapOf(InteractionType.Reply to InteractionCount(outgoing = 1)), lastAt = 100))
        store.put(InteractionSummary(me, byPerson, fetchedAtMillis = 1L, complete = true))
        val controller = controller(store)
        controller.start()
        runCurrent()
        assertEquals(listOf(me, "often5", "often4", "often3", "often2", "often1"), controller.state.value.graph.nodes)
    }

    @Test
    fun botsAreLeftOutAndTheNextPersonFillsTheSpot() = runTest {
        val store = FakeStore()
        store.put(summary(me, "a" to 9, "bot" to 8, "b" to 7, "c" to 6, "d" to 5, "e" to 4, "f" to 3))
        val asked = mutableListOf<Collection<String>>()
        val controller = controller(store, findBots = { pubkeys -> asked += pubkeys; setOf("bot") })
        controller.start()
        runCurrent()
        assertEquals(listOf(me, "a", "b", "c", "d", "e"), controller.state.value.graph.nodes)
        assertTrue("bot" in asked.single())
        assertTrue(me !in asked.single())
    }

    @Test
    fun keepsTheWindowsOfExpandedPeople() = runTest {
        val store = FakeStore()
        store.put(summary(me, "a" to 5))
        store.put(summary("a", "x" to 2))
        val controller = controller(store)
        controller.start()
        runCurrent()
        controller.tap("a")
        runCurrent()
        assertEquals(setOf(me, "a"), controller.state.value.windows.keys)
        assertEquals(store.summaries.value["a"], controller.state.value.windows["a"])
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
    fun tappingSelectsAndExpandsSomeoneNotYetExpanded() = runTest {
        val store = FakeStore()
        store.put(summary(me, "a" to 5))
        store.put(summary("a", "x" to 2))
        val controller = controller(store)
        controller.start()
        runCurrent()
        controller.tap("a")
        runCurrent()
        assertEquals("a", controller.state.value.selected)
        assertEquals(listOf(me, "a", "x"), controller.state.value.graph.nodes)
        assertEquals(listOf(me, "a"), store.requests)
    }

    @Test
    fun tappingSomeoneExpandedOnlySelectsThem() = runTest {
        val store = FakeStore()
        store.put(summary(me, "a" to 5, "b" to 4))
        store.put(summary("a", "x" to 2))
        val controller = controller(store)
        controller.start()
        runCurrent()
        controller.tap("a")
        runCurrent()
        controller.tap("b")
        controller.tap("a")
        runCurrent()
        assertEquals("a", controller.state.value.selected)
        assertTrue("a" in controller.state.value.graph.expanded)
        assertTrue("x" in controller.state.value.graph.nodes)
    }

    @Test
    fun toggleCollapsesAndExpandsAgain() = runTest {
        val store = FakeStore()
        store.put(summary(me, "a" to 5))
        store.put(summary("a", "x" to 2))
        val controller = controller(store)
        controller.start()
        runCurrent()
        controller.tap("a")
        runCurrent()

        controller.toggle("a")
        runCurrent()
        assertEquals(listOf(me, "a"), controller.state.value.graph.nodes)
        assertEquals("a", controller.state.value.selected)

        controller.toggle("a")
        runCurrent()
        assertEquals(listOf(me, "a", "x"), controller.state.value.graph.nodes)
    }

    @Test
    fun selectionEndsWhenTheSelectedPersonDisappears() = runTest {
        val store = FakeStore()
        store.put(summary(me, "a" to 5))
        store.put(summary("a", "x" to 2))
        val controller = controller(store)
        controller.start()
        runCurrent()
        controller.tap("a")
        runCurrent()
        controller.tap("x")
        runCurrent()
        assertEquals("x", controller.state.value.selected)
        // a を閉じると x は中心からたどれなくなって消える。
        controller.toggle("a")
        runCurrent()
        assertNull(controller.state.value.selected)
    }

    @Test
    fun clearSelection() = runTest {
        val store = FakeStore()
        store.put(summary(me, "a" to 5))
        val controller = controller(store)
        controller.start()
        runCurrent()
        controller.tap("a")
        controller.clearSelection()
        assertNull(controller.state.value.selected)
    }

    @Test
    fun tappingWhileLoadingOnlySelects() = runTest {
        val store = FakeStore()
        store.put(summary(me, "a" to 5))
        val controller = controller(store)
        controller.start()
        runCurrent()
        controller.tap("a")
        controller.tap("a")
        controller.toggle("a")
        runCurrent()
        assertEquals(listOf(me, "a"), store.requests)
        assertTrue("a" in controller.state.value.loading)
        assertEquals("a", controller.state.value.selected)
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
    fun laterRefreshUpdatesTheCountsOnly() = runTest {
        val store = FakeStore()
        store.put(summary(me, "a" to 5))
        store.put(summary("a", "x" to 2))
        val controller = controller(store)
        controller.start()
        runCurrent()
        controller.tap("a")
        runCurrent()
        val graph = controller.state.value.graph
        assertEquals(0, connectionSentCount("a", me, controller.state.value.windows))

        // 取得の途中の集計では差し替えない。
        store.put(summary("a", "x" to 2, me to 1, fetchedAt = 0L))
        runCurrent()
        assertEquals(0, connectionSentCount("a", me, controller.state.value.windows))

        store.put(summary("a", "x" to 2, me to 3, fetchedAt = 2L))
        runCurrent()
        assertEquals(3, connectionSentCount("a", me, controller.state.value.windows))
        assertEquals(graph, controller.state.value.graph)
    }

    @Test
    fun peopleAroundTheCenterAreLinkedWithoutTapping() = runTest {
        val store = FakeStore()
        store.put(summary(me, "a" to 5, "b" to 4, "c" to 3))
        val asked = mutableListOf<List<String>>()
        val controller = controller(store, fetchLinks = { people ->
            asked += people
            mapOf(DirectedPair("a", "b") to 7, DirectedPair("b", "a") to 3, DirectedPair("a", "c") to 9)
        })
        controller.start()
        runCurrent()
        assertEquals(listOf(listOf("a", "b", "c")), asked)
        val graph = controller.state.value.graph
        assertEquals(listOf(me, "a", "b", "c"), graph.nodes)
        assertTrue(graph.edges.any { it.connects("a", "b") && it.link })
        assertTrue(graph.edges.none { it.connects("a", "c") })
        assertEquals(setOf(me), graph.expanded)
    }

    @Test
    fun expandMoreAddsTheNextFiveAndLinksThem() = runTest {
        val store = FakeStore()
        val people = (1..12).map { "p$it" to 20 - it }.toTypedArray()
        store.put(summary(me, *people))
        val linked = mutableListOf<List<String>>()
        val controller = controller(store, findBots = { asked -> asked.filter { it == "p7" }.toSet() }, fetchLinks = { asked ->
            linked += asked
            if ("p8" in asked) mapOf(DirectedPair("p1", "p8") to 12) else emptyMap()
        })
        controller.start()
        runCurrent()
        // p7 は Bot なので、残りは 11 人から 5 人を引いた 6 人。
        assertEquals(listOf(me, "p1", "p2", "p3", "p4", "p5"), controller.state.value.graph.nodes)
        assertEquals(6, controller.state.value.remaining[me])

        controller.expandMore(me)
        runCurrent()
        val graph = controller.state.value.graph
        assertEquals(listOf(me, "p1", "p2", "p3", "p4", "p5", "p6", "p8", "p9", "p10", "p11"), graph.nodes)
        assertEquals(10, linked.last().size)
        assertTrue(graph.edges.any { it.connects("p1", "p8") && it.link })
        assertEquals(1, controller.state.value.remaining[me])

        controller.expandMore(me)
        runCurrent()
        assertEquals("p12", controller.state.value.graph.nodes.last())
        assertEquals(0, controller.state.value.remaining[me])
        controller.expandMore(me)
        assertTrue(controller.state.value.loading.isEmpty())
    }

    @Test
    fun collapsingStartsOverFromFive() = runTest {
        val store = FakeStore()
        store.put(summary(me, "a" to 5))
        store.put(summary("a", *(1..8).map { "x$it" to 20 - it }.toTypedArray()))
        val controller = controller(store)
        controller.start()
        runCurrent()
        controller.tap("a")
        runCurrent()
        controller.expandMore("a")
        runCurrent()
        assertEquals(10, controller.state.value.graph.nodes.size)
        controller.toggle("a")
        runCurrent()
        assertEquals(listOf(me, "a"), controller.state.value.graph.nodes)
        controller.toggle("a")
        runCurrent()
        assertEquals(7, controller.state.value.graph.nodes.size)
        assertEquals(3, controller.state.value.remaining["a"])
    }

    @Test
    fun failingToLinkLeavesTheMapAsItIs() = runTest {
        val store = FakeStore()
        store.put(summary(me, "a" to 5, "b" to 4))
        val controller = controller(store, fetchLinks = { error("relay") })
        controller.start()
        runCurrent()
        assertEquals(2, controller.state.value.graph.edges.size)
        assertNull(controller.state.value.notice)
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
        // 検索で選んだ人は、カードで外せるように選んだ状態にする。
        assertEquals("z", controller.state.value.selected)
        controller.remove("z")
        assertEquals(listOf(me, "a"), controller.state.value.graph.nodes)
        assertNull(controller.state.value.selected)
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
