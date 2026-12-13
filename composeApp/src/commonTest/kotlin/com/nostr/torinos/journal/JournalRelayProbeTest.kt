package com.nostr.torinos.journal

import com.nostr.torinos.journal.JournalRelayProbeResult.Empty
import com.nostr.torinos.journal.JournalRelayProbeResult.HasPosts
import com.nostr.torinos.journal.JournalRelayProbeResult.Refused
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.network.RelayOutcome
import com.nostr.torinos.network.RelayTarget
import com.nostr.torinos.network.RetryDisposition
import com.nostr.torinos.network.SubscriptionSession
import com.nostr.torinos.network.SubscriptionSignal
import com.nostr.torinos.network.SubscriptionSpec
import com.nostr.torinos.network.relayListReadOnlyUrls
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TestTimeSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class JournalRelayProbeTest {
    private val A = "wss://a"
    private val B = "wss://b"
    private val C = "wss://c"
    private val D = "wss://d"

    @Test
    fun asksEachRelayForTheNewestJournalEventOfThePerson() = runTest {
        var spec: SubscriptionSpec? = null
        val probe = JournalRelayProbe(openSession = { spec = it; FakeSession(completed(A to RelayOutcome.Eose)) })
        probe.probe(OWNER, listOf(A, B)).toList()
        val opened = spec!!
        assertEquals(RelayTarget.Explicit(setOf(A, B)), opened.target)
        // 投稿とリアクションを別々に最新1件ずつ（リアクションが投稿を押しのけないように、6.2）。
        val (posts, reactions) = opened.filters
        assertEquals(2, opened.filters.size)
        opened.filters.forEach { filter ->
            assertEquals(listOf(OWNER), filter.authors)
            assertEquals(1, filter.limit)
        }
        assertTrue(listOf(1, 6, 16).all { it in posts.kinds.orEmpty() })
        assertEquals(listOf(7), reactions.kinds)
        assertEquals(false, opened.deduplicateEvents)
        assertEquals(false, opened.replayCachedEvents)
    }

    @Test
    fun classifiesEachRelayAndLeavesUnknownOnesOut() = runTest {
        val probe = JournalRelayProbe(openSession = {
            FakeSession(
                SubscriptionSignal.Event(A, post("p1", createdAt = 100), isLive = false),
                SubscriptionSignal.Event(A, post("p2", createdAt = 300), isLive = false),
                SubscriptionSignal.Eose(A),
                SubscriptionSignal.Eose(B),
                SubscriptionSignal.Closed(C, "restricted: members only", RetryDisposition.RetryOnFilterChange),
                completed(
                    A to RelayOutcome.Eose,
                    B to RelayOutcome.Eose,
                    C to RelayOutcome.Closed("restricted: members only", RetryDisposition.RetryOnFilterChange),
                    D to RelayOutcome.TimedOut,
                ),
            )
        })
        val last = probe.probe(OWNER, listOf(A, B, C, D)).toList().last()
        assertEquals(JournalRelayProbeState(mapOf(A to HasPosts(300), B to Empty, C to Refused), isComplete = true), last)
    }

    @Test
    fun keepsTheNewestPostApartFromTheNewestReaction() = runTest {
        val probe = JournalRelayProbe(openSession = {
            FakeSession(
                SubscriptionSignal.Event(A, event("r1", kind = 7, createdAt = 500), isLive = false),
                SubscriptionSignal.Eose(A),
                SubscriptionSignal.Event(B, post("p1", createdAt = 100), isLive = false),
                SubscriptionSignal.Event(B, event("r2", kind = 7, createdAt = 400), isLive = false),
                SubscriptionSignal.Eose(B),
                completed(A to RelayOutcome.Eose, B to RelayOutcome.Eose),
            )
        })
        assertEquals(
            mapOf(A to HasPosts(newestAt = 500, newestPostAt = null), B to HasPosts(newestAt = 400, newestPostAt = 100)),
            probe.probe(OWNER, listOf(A, B)).toList().last().results,
        )
    }

    @Test
    fun retryableClosedAndUnavailableAreUnknown() = runTest {
        val probe = JournalRelayProbe(openSession = {
            FakeSession(
                SubscriptionSignal.Closed(A, "rate-limited: slow down", RetryDisposition.RetryWithBackoff),
                SubscriptionSignal.RelayUnavailable(B, "dns"),
                completed(A to RelayOutcome.Closed("rate-limited: slow down"), B to RelayOutcome.Unavailable("dns")),
            )
        })
        assertEquals(JournalRelayProbeState(emptyMap(), isComplete = true), probe.probe(OWNER, listOf(A, B)).toList().last())
    }

    @Test
    fun authRequiredThatReachesUsIsRefused() = runTest {
        // 認証できた場合はセッションが送り直すので、ここへ届くのは認証できなかったとき。
        val probe = JournalRelayProbe(openSession = {
            FakeSession(
                SubscriptionSignal.Closed(A, "auth-required: sign in", RetryDisposition.RetryAfterAuth),
                completed(A to RelayOutcome.Closed("auth-required: sign in", RetryDisposition.RetryAfterAuth)),
            )
        })
        assertEquals(mapOf(A to Refused), probe.probe(OWNER, listOf(A)).toList().last().results)
    }

    @Test
    fun reportsProgressAsRelaysAnswer() = runTest {
        val probe = JournalRelayProbe(openSession = {
            FakeSession(
                SubscriptionSignal.Event(A, post("p1", createdAt = 100), isLive = false),
                SubscriptionSignal.Eose(B),
                completed(A to RelayOutcome.Eose, B to RelayOutcome.Eose),
            )
        })
        val states = probe.probe(OWNER, listOf(A, B)).toList()
        assertEquals(JournalRelayProbeState(mapOf(A to HasPosts(100)), isComplete = false), states.first { it.results.isNotEmpty() })
        assertTrue(states.last().isComplete)
    }

    @Test
    fun aRelayThatSentEventsButNoEoseStillHasPosts() = runTest {
        val probe = JournalRelayProbe(openSession = {
            FakeSession(
                SubscriptionSignal.Event(A, post("p1", createdAt = 100), isLive = false),
                completed(A to RelayOutcome.TimedOut),
            )
        })
        assertEquals(mapOf(A to HasPosts(100)), probe.probe(OWNER, listOf(A)).toList().last().results)
    }

    @Test
    fun reusesAFinishedProbeForAWhile() = runTest {
        val time = TestTimeSource()
        var opened = 0
        val probe = JournalRelayProbe(
            openSession = { opened++; FakeSession(SubscriptionSignal.Eose(A), completed(A to RelayOutcome.Eose)) },
            timeSource = time,
        )
        probe.probe(OWNER, listOf(A)).toList()
        assertEquals(listOf(JournalRelayProbeState(mapOf(A to Empty), isComplete = true)), probe.probe(OWNER, listOf(A)).toList())
        assertEquals(1, opened)
        // リストが変わったら尋ね直す。
        probe.probe(OWNER, listOf(A, B)).toList()
        assertEquals(2, opened)
        time += 11.minutes
        probe.probe(OWNER, listOf(A, B)).toList()
        assertEquals(3, opened)
    }

    @Test
    fun asksAtMostAFewRelays() = runTest {
        var spec: SubscriptionSpec? = null
        val probe = JournalRelayProbe(openSession = { spec = it; FakeSession(completed()) })
        val urls = (1..20).map { "wss://r$it" }
        probe.probe(OWNER, urls).toList()
        assertEquals(RelayTarget.Explicit(urls.take(JournalRelayProbe.MAX_PROBE_RELAYS).toSet()), spec!!.target)
    }

    @Test
    fun readOnlyUrlsAreTheRelaysMarkedRead() {
        val list = NostrEvent(
            id = "list", pubkey = OWNER, createdAt = 1, kind = 10002, sig = "sig", content = "",
            tags = listOf(
                listOf("r", "wss://both"),
                listOf("r", "wss://inbox/", "read"),
                listOf("r", "wss://outbox", "write"),
            ),
        )
        assertEquals(setOf("wss://inbox"), list.relayListReadOnlyUrls())
    }

    private fun completed(vararg outcomes: Pair<String, RelayOutcome>) =
        SubscriptionSignal.FetchCompleted(outcomes.toMap(), timedOut = false)

    private class FakeSession(vararg signals: SubscriptionSignal) : SubscriptionSession {
        override val id: String = "fake"
        override val signals: Flow<SubscriptionSignal> = flowOf(*signals)
        override suspend fun update(filters: List<NostrFilter>, target: RelayTarget) = Unit
        override suspend fun close() = Unit
    }
}
