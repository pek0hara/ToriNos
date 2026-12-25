package com.nostr.torinos.interaction

import com.nostr.torinos.model.NostrEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class InteractionStatsStoreTest {
    private val me = hex(1)
    private val alice = hex(2)
    private val bob = hex(3)
    private val myPost = hex(100)

    private fun like(id: Int, from: String, to: String) =
        NostrEvent(hex(id), from, 50, 7, listOf(listOf("e", myPost), listOf("p", to)), "+", "")

    private class FakeSource(var events: List<NostrEvent> = emptyList(), var complete: Boolean = true) : InteractionSource {
        var fetches = 0
        var gate: CompletableDeferred<Unit>? = null
        var authors: Map<String, String> = emptyMap()
        val resolveRequests = mutableListOf<Set<String>>()

        override suspend fun fetch(subject: String, since: Long, onEvent: (NostrEvent) -> Unit): InteractionFetchResult {
            fetches++
            events.forEach(onEvent)
            gate?.await()
            return InteractionFetchResult(events, complete)
        }

        override suspend fun resolveAuthors(ids: Set<String>): Map<String, String> {
            resolveRequests += ids
            return authors.filterKeys { it in ids }
        }
    }

    private class Clock(var now: Long = 1_000_000_000L)

    private fun TestScope.store(
        source: FakeSource,
        storage: MutableMap<String, String>,
        clock: Clock,
        maxStored: Int = 50,
        keyPrefix: String = "interaction_stats_v1",
    ) = InteractionStatsStore(
        source = source,
        scope = backgroundScope,
        readStorage = { storage[it] },
        writeStorage = { key, value -> if (value == null) storage.remove(key) else storage[key] = value },
        nowMillis = { clock.now },
        maxStoredSubjects = maxStored,
        keyPrefix = keyPrefix,
    )

    @Test
    fun anotherKeyPrefixKeepsTheStoresApart() = runTest {
        val storage = mutableMapOf<String, String>()
        val clock = Clock()
        val connections = store(FakeSource(listOf(like(11, me, bob))), storage, clock, keyPrefix = "connection_window_v1")
        connections.request(me)
        runCurrent()
        assertTrue(storage.keys.isNotEmpty())
        assertTrue(storage.keys.all { it.startsWith("connection_window_v1_") }, storage.keys.toString())

        val stats = store(FakeSource(), storage, clock)
        stats.loadSaved(me)
        runCurrent()
        assertTrue(me !in stats.summaries.value)
    }

    @Test
    fun fetchesOnceAndReusesAFreshResult() = runTest {
        val source = FakeSource(listOf(like(10, alice, me), like(11, me, bob)))
        val clock = Clock()
        val store = store(source, mutableMapOf(), clock)

        store.request(me)
        runCurrent()
        val summary = store.summaries.value.getValue(me)
        assertEquals(listOf(alice, bob), summary.ranked.map { it.first })
        assertTrue(summary.complete)

        store.request(me)
        runCurrent()
        assertEquals(1, source.fetches)

        clock.now += InteractionStatsStore.STALE_MS
        store.request(me)
        runCurrent()
        assertEquals(2, source.fetches)
    }

    @Test
    fun incompleteResultIsKeptAsLongAsACompleteOne() = runTest {
        val source = FakeSource(listOf(like(10, alice, me)), complete = false)
        val clock = Clock()
        val store = store(source, mutableMapOf(), clock)

        store.request(me)
        runCurrent()
        assertFalse(store.summaries.value.getValue(me).complete)

        // 答えないリレーがあるたびに取り直さないよう、少しの間は使う。
        store.request(me)
        runCurrent()
        assertEquals(1, source.fetches)

        clock.now += InteractionStatsStore.STALE_MS
        store.request(me)
        runCurrent()
        assertEquals(2, source.fetches)
    }

    @Test
    fun anIncompleteFetchWithLessDataKeepsTheSavedResult() {
        runTest {
            val storage = mutableMapOf<String, String>()
            val clock = Clock()
            val source = FakeSource(listOf(like(10, alice, me), like(11, bob, me)))
            val store = store(source, storage, clock)
            store.request(me)
            runCurrent()

            // リレーが答えず、何も届かなかった。
            source.events = emptyList()
            source.complete = false
            clock.now += InteractionStatsStore.STALE_MS
            store.request(me)
            runCurrent()

            assertEquals(listOf(alice, bob).sorted(), store.summaries.value.getValue(me).ranked.map { it.first }.sorted())
            // 時刻を進めていないので、次もまた取りに行く。
            store.request(me)
            runCurrent()
            assertEquals(3, source.fetches)
        }
    }

    @Test
    fun requestsWhileFetchingShareOneFetch() = runTest {
        val source = FakeSource(listOf(like(10, alice, me))).apply { gate = CompletableDeferred() }
        val store = store(source, mutableMapOf(), Clock())

        store.request(me)
        runCurrent()
        assertEquals(setOf(me), store.loading.value)
        store.request(me, force = true)
        runCurrent()
        source.gate!!.complete(Unit)
        runCurrent()

        assertEquals(1, source.fetches)
        assertEquals(emptySet(), store.loading.value)
    }

    @Test
    fun savedResultIsReadBackWithoutFetching() = runTest {
        val storage = mutableMapOf<String, String>()
        val clock = Clock()
        val first = store(FakeSource(listOf(like(10, alice, me))), storage, clock)
        first.request(me)
        runCurrent()

        val source = FakeSource()
        val second = store(source, storage, clock)
        second.request(me)
        runCurrent()

        assertEquals(0, source.fetches)
        assertEquals(listOf(alice), second.summaries.value.getValue(me).ranked.map { it.first })
    }

    @Test
    fun loadSavedReadsOnlyWhatIsStoredEvenIfStale() = runTest {
        val storage = mutableMapOf<String, String>()
        val clock = Clock()
        val first = store(FakeSource(listOf(like(10, alice, me))), storage, clock)
        first.request(me)
        runCurrent()

        clock.now += InteractionStatsStore.STALE_MS * 10
        val source = FakeSource()
        val second = store(source, storage, clock)
        second.loadSaved(me)
        second.loadSaved(bob)
        runCurrent()

        assertEquals(0, source.fetches)
        assertEquals(listOf(alice), second.summaries.value.getValue(me).ranked.map { it.first })
        assertTrue(bob !in second.summaries.value)
    }

    @Test
    fun keepsOnlyTheMostRecentSubjectsButNeverThePinnedOne() = runTest {
        val storage = mutableMapOf<String, String>()
        val store = store(FakeSource(listOf(like(10, alice, me))), storage, Clock(), maxStored = 2)
        store.pinnedSubjects = setOf(me)

        listOf(me, alice, bob, hex(4)).forEach {
            store.request(it)
            runCurrent()
        }

        val savedSubjects = storage.keys.filter { it.startsWith("interaction_stats_v1_") && !it.endsWith("index") }
            .map { it.removePrefix("interaction_stats_v1_") }.toSet()
        assertEquals(setOf(me, bob, hex(4)), savedSubjects)
    }

    @Test
    fun asksForUnknownReplyTargetsAndCountsThemOnceKnown() = runTest {
        val alicePost = hex(200)
        val reply = NostrEvent(hex(10), me, 50, 1, listOf(listOf("e", alicePost, "", "reply"), listOf("p", alice), listOf("p", bob)), "", "")
        val source = FakeSource(listOf(reply)).apply { authors = mapOf(alicePost to alice) }
        val store = store(source, mutableMapOf(), Clock())

        store.request(me)
        runCurrent()

        assertEquals(listOf(setOf(alicePost)), source.resolveRequests)
        assertEquals(listOf(alice), store.summaries.value.getValue(me).ranked.map { it.first })
    }

    @Test
    fun showsPartialRankingOnlyWhenNothingIsSaved() = runTest {
        val source = FakeSource(listOf(like(10, alice, me))).apply { gate = CompletableDeferred() }
        val store = store(source, mutableMapOf(), Clock())

        store.request(me)
        runCurrent()
        assertNull(store.summaries.value[me])
        advanceTimeBy(300)
        runCurrent()
        val partial = store.summaries.value.getValue(me)
        assertEquals(0, partial.fetchedAtMillis)
        assertEquals(listOf(alice), partial.ranked.map { it.first })

        source.gate!!.complete(Unit)
        runCurrent()
        assertTrue(store.summaries.value.getValue(me).fetchedAtMillis > 0)
    }

    private fun hex(n: Int): String = n.toString(16).padStart(64, '0')
}
