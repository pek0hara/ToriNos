package com.nostr.torinos.pin

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.network.RelayOutcome
import com.nostr.torinos.network.RelayTarget
import com.nostr.torinos.network.SubscriptionSession
import com.nostr.torinos.network.SubscriptionSignal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest

/** ほかの人の kind 10001 は、全部のリレーを待たずに届いた版から出す。 */
class PinListStreamTest {
    private val author = "f".repeat(64)
    private val other = "e".repeat(64)

    @Test
    fun emitsEachNewerVersionAsItArrives() = runTest {
        val times = mutableListOf<Long>()
        val session = FakeSession(flow {
            emit(SubscriptionSignal.Event("fast", list("v1", 100), false))
            delay(3_000)
            emit(SubscriptionSignal.Event("slow", list("old", 50), false))
            emit(SubscriptionSignal.Event("slow", list("v2", 200), false))
            emit(SubscriptionSignal.FetchCompleted(mapOf("fast" to RelayOutcome.Eose, "slow" to RelayOutcome.Eose), false))
        })

        val ids = streamNewestPinList(author, "s", open = { session })
            .map { times += currentTime; it.id }
            .toList()

        assertEquals(listOf("v1", "v2"), ids)
        assertEquals(0L, times.first())
        assertTrue(session.closed)
    }

    @Test
    fun ignoresOtherAuthorsAndKinds() = runTest {
        val session = FakeSession(flow {
            emit(SubscriptionSignal.Event("r", list("x", 300, pubkey = other), false))
            emit(SubscriptionSignal.Event("r", list("y", 300, kind = 1), false))
            emit(SubscriptionSignal.Event("r", list("ok", 100), false))
            emit(SubscriptionSignal.FetchCompleted(mapOf("r" to RelayOutcome.Eose), false))
        })

        assertEquals(listOf("ok"), streamNewestPinList(author, "s", open = { session }).map { it.id }.toList())
    }

    @Test
    fun stopsWhenTheFetchTimesOut() = runTest {
        val session = FakeSession(flow {
            emit(SubscriptionSignal.Event("r", list("v1", 100), false))
            awaitCancellation()
        })

        assertEquals(listOf("v1"), streamNewestPinList(author, "s", open = { session }).map { it.id }.toList())
        assertTrue(session.closed)
    }

    private fun list(id: String, createdAt: Long, pubkey: String = author, kind: Int = KIND_PINNED_NOTES) =
        NostrEvent(id, pubkey, createdAt, kind, emptyList(), "", "sig")

    private class FakeSession(override val signals: Flow<SubscriptionSignal>) : SubscriptionSession {
        override val id = "test"
        var closed = false
        override suspend fun update(filters: List<NostrFilter>, target: RelayTarget) = Unit
        override suspend fun close() { closed = true }
    }
}
