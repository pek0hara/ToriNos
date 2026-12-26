package com.nostr.torinos.network

import com.nostr.torinos.model.NostrEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class ProfileEventBatcherTest {
    @Test
    fun appliesReceivedEventsWithoutWaitingForTheFetchToFinish() = runTest {
        val applied = mutableListOf<List<String>>()
        val batcher = ProfileEventBatcher(this, 100) { events -> applied += events.map { it.id } }

        batcher.add(event("a"))
        advanceTimeBy(50)
        batcher.add(event("b"))
        assertEquals(emptyList(), applied)
        advanceTimeBy(51)
        assertEquals(listOf(listOf("a", "b")), applied)

        batcher.add(event("c"))
        advanceTimeBy(101)
        assertEquals(listOf(listOf("a", "b"), listOf("c")), applied)
    }

    @Test
    fun flushAppliesTheRestOnce() = runTest {
        val applied = mutableListOf<List<String>>()
        val batcher = ProfileEventBatcher(this, 100) { events -> applied += events.map { it.id } }

        batcher.add(event("a"))
        batcher.flush()
        batcher.flush()
        advanceUntilIdle()

        assertEquals(listOf(listOf("a")), applied)
    }

    private fun event(id: String) = NostrEvent(
        id = id, pubkey = "p-$id", createdAt = 1, kind = 0, tags = emptyList(), content = "{}", sig = "",
    )
}
