package com.nostr.torinos.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PollTest {
    private fun event(kind: Int, vararg tags: List<String>) =
        NostrEvent(id = "1", pubkey = "p", createdAt = 1, kind = kind, tags = tags.toList(), content = "質問", sig = "")

    @Test
    fun readsOptionsInOrder() {
        val poll = event(
            1068,
            listOf("option", "a", "自分で作ったやつ"), listOf("option", "b", "自分で作ってないやつ"),
            listOf("polltype", "singlechoice"), listOf("endsAt", "1798437010"),
        )
        assertEquals(PollDetails(listOf("自分で作ったやつ", "自分で作ってないやつ"), false, 1_798_437_010), poll.pollDetails())
    }

    @Test
    fun ignoresBrokenTagsAndOtherKinds() {
        val poll = event(1068, listOf("option", "a"), listOf("option", "b", " "), listOf("endsAt", "soon"), listOf("polltype", "multiplechoice"))
        assertEquals(PollDetails(emptyList(), true, null), poll.pollDetails())
        assertNull(event(1, listOf("option", "a", "x")).pollDetails())
    }
}
