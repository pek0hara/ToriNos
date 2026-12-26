package com.nostr.torinos.network.outbox

import com.nostr.torinos.model.NostrEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class RelayListFetcherTest {
    private var clock = 1_000_000L

    private fun relayList(pubkey: String, createdAt: Long, vararg tags: List<String>) =
        NostrEvent("id-$pubkey-$createdAt", pubkey, createdAt, 10002, tags.toList(), "", "")

    @Test
    fun fetchesOnlyUnknownPeopleAndSavesTheNewestVersion() = runTest {
        val store = MemoryStore()
        store.events["known"] = relayList("known", 10)
        val requested = mutableListOf<List<String>>()
        val fetcher = RelayListFetcher(store, fetchBatch = { pubkeys ->
            requested += pubkeys
            RelayListBatch(
                events = listOf(
                    relayList("new", 5, listOf("r", "wss://old")),
                    relayList("new", 9, listOf("r", "wss://latest")),
                    // 頼んでいない人や別の種類は捨てる。
                    relayList("stranger", 9),
                    NostrEvent("note", "new", 20, 1, emptyList(), "", ""),
                ),
                conclusive = true,
            )
        }, now = { clock })
        // この起動で一度確かめた人は、24時間は取り直さない。
        fetcher.fetchMissing(listOf("known"))
        requested.clear()

        fetcher.fetchMissing(listOf("known", "new"))

        assertEquals(listOf(listOf("new")), requested)
        assertEquals(9, store.events["new"]?.createdAt)
        assertNull(store.events["stranger"])
    }

    @Test
    fun peopleWithoutAListAreRememberedOnlyWhenTheAnswerIsConclusive() = runTest {
        val store = MemoryStore()
        var conclusive = false
        var calls = 0
        val fetcher = RelayListFetcher(store, fetchBatch = { calls++; RelayListBatch(emptyList(), conclusive) }, now = { clock })

        fetcher.fetchMissing(listOf("none"))
        // 答えがそろっていないので「無い」と決めない。次の機会に取り直す。
        assertNull(store.absent["none"])
        assertEquals(emptyMap(), fetcher.known(listOf("none")))

        conclusive = true
        fetcher.fetchMissing(listOf("none"))
        assertEquals(clock, store.absent["none"])
        assertEquals(mapOf("none" to null), fetcher.known(listOf("none")))

        // 24時間は取り直さない。
        fetcher.fetchMissing(listOf("none"))
        assertEquals(2, calls)
        clock += 24 * 60 * 60
        fetcher.fetchMissing(listOf("none"))
        assertEquals(3, calls)
    }

    @Test
    fun savedListIsCheckedAgainOncePerRun() = runTest {
        val store = MemoryStore()
        store.events["a"] = relayList("a", 10)
        var calls = 0
        val fetcher = RelayListFetcher(store, fetchBatch = { calls++; RelayListBatch(emptyList(), conclusive = true) }, now = { clock })

        assertEquals(mapOf("a" to store.events["a"]), fetcher.known(listOf("a")))
        fetcher.fetchMissing(listOf("a"))
        fetcher.fetchMissing(listOf("a"))

        assertEquals(1, calls)
        // 前に持っていたリストは、届かなかっただけで消さない。
        assertEquals(10, store.events["a"]?.createdAt)
        assertNull(store.absent["a"])
    }

    @Test
    fun splitsIntoBatches() = runTest {
        val requested = mutableListOf<Int>()
        val fetcher = RelayListFetcher(MemoryStore(), fetchBatch = { requested += it.size; RelayListBatch(emptyList(), true) },
            now = { clock }, batchSize = 2)

        fetcher.fetchMissing(listOf("a", "b", "c", "d", "e"))

        assertEquals(listOf(2, 2, 1), requested)
    }

    @Test
    fun samePersonIsNotFetchedTwiceAtTheSameTime() = runTest {
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val fetcher = RelayListFetcher(MemoryStore(), fetchBatch = {
            calls++
            gate.await()
            RelayListBatch(listOf(relayList("a", 1)), true)
        }, now = { clock })

        val first = launch { fetcher.fetchMissing(listOf("a")) }
        runCurrent()
        val second = launch { fetcher.fetchMissing(listOf("a")) }
        runCurrent()
        assertTrue(second.isActive, "取得中の人は待ち合わせる")
        gate.complete(Unit)
        first.join()
        second.join()

        assertEquals(1, calls)
    }

    @Test
    fun failedBatchDoesNotStopTheOthers() = runTest {
        val store = MemoryStore()
        val fetcher = RelayListFetcher(store, fetchBatch = { pubkeys ->
            if ("a" in pubkeys) error("落ちた")
            RelayListBatch(listOf(relayList("b", 1)), true)
        }, now = { clock }, batchSize = 1)

        fetcher.fetchMissing(listOf("a", "b"))

        assertEquals(1, store.events["b"]?.createdAt)
        assertNull(store.absent["a"])
    }

    @Test
    fun cancelledFetchReleasesTheBatchesNotStartedYet() = runTest {
        val store = MemoryStore()
        var blocks = true
        val fetcher = RelayListFetcher(store, fetchBatch = { pubkeys ->
            if (blocks) CompletableDeferred<Unit>().await()
            RelayListBatch(pubkeys.map { relayList(it, 1) }, true)
        }, now = { clock }, batchSize = 1)

        // 1人目の取得中にやめる（アカウントの切り替えなど）。2人目はまだ始めていない。
        val first = launch { fetcher.fetchMissing(listOf("a", "b")) }
        runCurrent()
        val waiting = launch { fetcher.fetchMissing(listOf("b")) }
        runCurrent()
        first.cancel()
        runCurrent()
        assertTrue(waiting.isCompleted, "待っていた取得を残さない")

        blocks = false
        val retry = launch { fetcher.fetchMissing(listOf("a", "b")) }
        runCurrent()
        assertTrue(retry.isCompleted)
        assertEquals(setOf("a", "b"), store.events.keys)
        waiting.cancel()
        retry.cancel()
    }

    private class MemoryStore : RelayListStore {
        val events = mutableMapOf<String, NostrEvent>()
        val absent = mutableMapOf<String, Long>()
        override suspend fun load(pubkey: String) = events[pubkey]
        override suspend fun save(event: NostrEvent) {
            val current = events[event.pubkey]
            if (current == null || event.createdAt > current.createdAt) events[event.pubkey] = event
            absent.remove(event.pubkey)
        }
        override suspend fun absentSince(pubkey: String) = absent[pubkey]
        override suspend fun markAbsent(pubkey: String, at: Long) { absent[pubkey] = at }
    }
}
