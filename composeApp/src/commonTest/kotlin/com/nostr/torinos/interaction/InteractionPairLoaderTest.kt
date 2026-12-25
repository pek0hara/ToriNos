package com.nostr.torinos.interaction

import com.nostr.torinos.model.NostrEvent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class InteractionPairLoaderTest {
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)
    private val c = "c".repeat(64)

    private fun like(id: String, from: String, vararg p: String) = NostrEvent(
        id = id, pubkey = from, createdAt = 1L, kind = 7, tags = p.map { listOf("p", it) }, content = "+", sig = "",
    )

    private class FakeSource(private val events: List<NostrEvent>) : InteractionSource {
        override suspend fun fetch(subject: String, since: Long, onEvent: (NostrEvent) -> Unit) =
            InteractionFetchResult(emptyList(), complete = true)
        override suspend fun resolveAuthors(ids: Set<String>): Map<String, String> = emptyMap()
        override suspend fun fetchAmong(people: List<String>, since: Long) =
            InteractionFetchResult(events, complete = true)
    }

    @Test
    fun countsWhoSentToWhomByTheTargetOnly() = runTest {
        // 2件目は c も p タグに並ぶだけで、反応した相手は b。
        val source = FakeSource(listOf(like("1", a, b), like("2", a, c, b), like("3", b, a)))
        assertEquals(
            mapOf(DirectedPair(a, b) to 2, DirectedPair(b, a) to 1),
            source.loadInteractionsAmong(listOf(a, b, c), since = 0),
        )
    }
}
