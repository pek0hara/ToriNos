package com.nostr.torinos.model

import com.nostr.torinos.ui.components.pollVoterGroups
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PollTest {
    private fun event(kind: Int, vararg tags: List<String>) =
        NostrEvent(id = "poll", pubkey = "p", createdAt = 1, kind = kind, tags = tags.toList(), content = "質問", sig = "")

    private fun vote(id: String, voter: String, at: Long, vararg options: String, poll: String = "poll") = NostrEvent(
        id = id, pubkey = voter, createdAt = at, kind = 1018, content = "", sig = "",
        tags = listOf(listOf("e", poll)) + options.map { listOf("response", it) },
    )

    private val single = PollDetails(listOf(PollOption("a", "A"), PollOption("b", "B")), allowsMultiple = false, endsAt = 100)

    @Test
    fun readsOptionsInOrder() {
        val poll = event(
            1068,
            listOf("option", "a", "自分で作ったやつ"), listOf("option", "b", "自分で作ってないやつ"),
            listOf("relay", "wss://yabu.me/"), listOf("polltype", "singlechoice"), listOf("endsAt", "1798437010"),
        )
        assertEquals(
            PollDetails(
                listOf(PollOption("a", "自分で作ったやつ"), PollOption("b", "自分で作ってないやつ")),
                allowsMultiple = false, endsAt = 1_798_437_010, relays = listOf("wss://yabu.me/"),
            ),
            poll.pollDetails(),
        )
    }

    @Test
    fun ignoresBrokenTagsAndOtherKinds() {
        val poll = event(
            1068, listOf("option", "a"), listOf("option", "b", " "), listOf("option", "c", "C"), listOf("option", "c", "重複"),
            listOf("endsAt", "soon"), listOf("polltype", "multiplechoice"),
        )
        assertEquals(PollDetails(listOf(PollOption("c", "C")), allowsMultiple = true, endsAt = null), poll.pollDetails())
        assertNull(event(1, listOf("option", "a", "x")).pollDetails())
    }

    @Test
    fun countsTheLatestVoteOfEachPersonBeforeTheDeadline() {
        val tally = tallyPoll(
            "poll", single,
            listOf(
                vote("1", "alice", 10, "a"),
                vote("2", "alice", 20, "b"),
                vote("3", "alice", 101, "a"), // 締め切り後
                vote("5", "bob", 30, "a"),
                vote("4", "bob", 30, "b"), // 同時刻は ID が小さい方
                vote("6", "carol", 40, "a", poll = "other"),
            ),
        )
        assertEquals(mapOf("alice" to listOf("b"), "bob" to listOf("b")), tally.choices)
        assertEquals(2, tally.votesFor("b"))
        assertEquals(1f, tally.shareOf("b"))
        assertEquals(0, tally.votesFor("a"))
    }

    @Test
    fun choiceTypeDecidesHowManyResponsesCount() {
        val votes = listOf(vote("1", "alice", 10, "a", "b", "b", "unknown"), vote("2", "bob", 10, "unknown"))
        assertEquals(mapOf("alice" to listOf("a")), tallyPoll("poll", single, votes).choices)

        val multiple = tallyPoll("poll", single.copy(allowsMultiple = true), votes)
        assertEquals(mapOf("alice" to listOf("a", "b")), multiple.choices)
        assertEquals(1f, multiple.shareOf("a"))
    }

    @Test
    fun votersAreGroupedByOptionNewestFirst() {
        val poll = single.copy(options = single.options + PollOption("c", "C"), allowsMultiple = true)
        val tally = tallyPoll("poll", poll, listOf(vote("1", "alice", 10, "a"), vote("2", "bob", 30, "a", "c"), vote("3", "carol", 20, "a")))
        assertEquals(
            listOf("A" to listOf("bob", "carol", "alice"), "C" to listOf("bob")),
            pollVoterGroups(poll, tally).map { (option, voters) -> option.label to voters },
        )
    }
}
