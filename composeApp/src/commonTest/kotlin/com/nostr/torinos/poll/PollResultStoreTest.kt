package com.nostr.torinos.poll

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.PollDetails
import com.nostr.torinos.model.pollDetails
import com.nostr.torinos.ui.components.nextPollSelection
import com.nostr.torinos.ui.components.pollFooterText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PollResultStoreTest {
    private var fetches = 0
    private var now = 50L

    private fun poll(endsAt: Long? = 100) = NostrEvent(
        id = "poll", pubkey = "p", createdAt = 1, kind = 1068, content = "質問", sig = "",
        tags = listOfNotNull(listOf("option", "a", "A"), endsAt?.let { listOf("endsAt", "$it") }),
    )

    private val vote = NostrEvent(
        id = "v", pubkey = "alice", createdAt = 10, kind = 1018, content = "", sig = "",
        tags = listOf(listOf("e", "poll"), listOf("response", "a")),
    )

    @Test
    fun loadingTwiceAsksRelaysOnce() = runTest {
        val gate = CompletableDeferred<PollResponses?>()
        val store = PollResultStore(backgroundScope, fetch = { _, _ -> fetches++; gate.await() }, now = { now })
        store.load(poll())
        store.load(poll(), force = true)
        runCurrent()
        assertEquals(1, fetches)
        assertTrue(store.results.value.getValue("poll").isLoading)

        gate.complete(PollResponses(listOf(vote), truncated = false))
        runCurrent()
        assertEquals(1, store.results.value.getValue("poll").tally?.voterCount)
    }

    @Test
    fun noAnswerIsAFailureAndKeepsThePreviousResult() = runTest {
        var answer: PollResponses? = null
        val store = PollResultStore(backgroundScope, fetch = { _, _ -> fetches++; answer }, now = { now })
        store.load(poll())
        runCurrent()
        assertTrue(store.results.value.getValue("poll").failed)
        assertNull(store.results.value.getValue("poll").tally)

        answer = PollResponses(listOf(vote), truncated = false)
        store.load(poll())
        runCurrent()
        answer = null
        store.load(poll(), force = true)
        runCurrent()
        val result = store.results.value.getValue("poll")
        assertTrue(result.failed)
        assertEquals(1, result.tally?.voterCount)
    }

    @Test
    fun openPollsAreRefreshedOnlyWhenOldAndClosedOnesNever() = runTest {
        val store = PollResultStore(backgroundScope, fetch = { _, _ -> fetches++; PollResponses(listOf(vote), false) }, now = { now })
        store.load(poll()); runCurrent()
        now += 59; store.load(poll()); runCurrent()
        assertEquals(1, fetches)
        now += 1; store.load(poll()); runCurrent()
        assertEquals(2, fetches)
        // 締め切り（100）を過ぎてから集めたので、もう変わらない。
        now += 1_000; store.load(poll(), force = true); runCurrent()
        assertEquals(2, fetches)
    }

    @Test
    fun usesTheFirstReachableRelaysOfThePoll() {
        fun relays(vararg urls: String) = pollRelays(PollDetails(emptyList(), false, null, urls.toList()), limit = 2)
        assertEquals(
            setOf("wss://a.example", "wss://b.example"),
            relays("ws://abc.onion", "not a url", "wss://a.example/", "wss://b.example", "wss://c.example"),
        )
        assertNull(relays("ws://abc.onion/inbox"))
    }

    @Test
    fun footerTellsFailureFromZeroVotes() {
        val poll = PollDetails(emptyList(), allowsMultiple = true, endsAt = 100)
        fun text(result: PollResult?, now: Long) = pollFooterText(poll, result, now) { "T$it" }
        assertEquals("投票・複数選択可・T100 まで", text(null, 50))
        assertEquals("結果を取得できませんでした・複数選択可・T100 まで", text(PollResult(failed = true), 50))
        assertEquals("0人が投票・複数選択可・終了", text(PollResult(tally = com.nostr.torinos.model.PollTally(emptyMap())), 100))
    }

    private fun signer(at: MutableList<Long>): suspend (Long, List<List<String>>) -> NostrEvent = { createdAt, tags ->
        at += createdAt
        NostrEvent(id = "own-$createdAt", pubkey = "me", createdAt = createdAt, kind = 1018, tags = tags, content = "", sig = "")
    }

    /** 送った票はリレーから返ってこなくても数える。投票し直すと、前の票より新しい時刻で置き換わる。 */
    @Test
    fun ownVoteIsCountedAndCanBeReplaced() = runTest {
        val sent = mutableListOf<NostrEvent>()
        val times = mutableListOf<Long>()
        val store = PollResultStore(
            backgroundScope,
            fetch = { _, _ -> fetches++; PollResponses(listOf(vote), truncated = false) },
            publish = { event, _ -> sent += event },
            now = { now },
        )
        val twoOptions = poll().copy(tags = poll().tags + listOf(listOf("option", "b", "B")))
        store.vote(twoOptions, listOf("a"), "me", signer(times)); runCurrent()
        assertEquals(1, fetches)
        assertEquals(mapOf("alice" to listOf("a"), "me" to listOf("a")), store.results.value.getValue("poll").tally?.choices)

        store.vote(twoOptions, listOf("b", "a"), "me", signer(times)); runCurrent()
        assertEquals(listOf(50L, 51L), times)
        // 単一選択なので1つだけ送る。
        assertEquals(1, sent.last().tags.count { it.first() == "response" })
        assertEquals(2, store.results.value.getValue("poll").tally?.voterCount)
        assertEquals(false, store.results.value.getValue("poll").isVoting)
    }

    @Test
    fun failedOrLateVotesAreNotCounted() = runTest {
        val times = mutableListOf<Long>()
        val store = PollResultStore(
            backgroundScope, fetch = { _, _ -> fetches++; null }, publish = { _, _ -> error("送れません") }, now = { now },
        )
        store.vote(poll(), listOf("unknown"), "me", signer(times)); runCurrent()
        assertTrue(store.results.value.isEmpty())

        store.vote(poll(), listOf("a"), "me", signer(times)); runCurrent()
        assertEquals("送れません", store.results.value.getValue("poll").voteError)
        assertNull(store.results.value.getValue("poll").tally)

        now = 101
        store.vote(poll(), listOf("a"), "me", signer(times)); runCurrent()
        assertEquals(1, times.size)
        assertEquals("この投票は締め切られました", store.results.value.getValue("poll").voteError)
        assertEquals(0, fetches)
    }

    @Test
    fun pressingOptionsReplacesOrTogglesTheSelection() {
        assertEquals(setOf("b"), nextPollSelection(setOf("a"), "b", allowsMultiple = false))
        assertEquals(setOf("a", "b"), nextPollSelection(setOf("a"), "b", allowsMultiple = true))
        assertEquals(setOf("b"), nextPollSelection(setOf("a", "b"), "a", allowsMultiple = true))
    }

    @Test
    fun deliveredVoteIsShownEvenWhenResultsCannotBeCollected() = runTest {
        val store = PollResultStore(backgroundScope, fetch = { _, _ -> null }, publish = { _, _ -> }, now = { now })
        store.vote(poll(), listOf("a"), "me", signer(mutableListOf())); runCurrent()
        val result = store.results.value.getValue("poll")
        assertTrue(result.failed)
        assertNull(result.tally)
        assertEquals(listOf("a"), result.choicesOf("poll", poll().pollDetails()!!, "me"))
    }
}
