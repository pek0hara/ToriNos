package com.nostr.torinos.poll

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.PollDetails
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
}
