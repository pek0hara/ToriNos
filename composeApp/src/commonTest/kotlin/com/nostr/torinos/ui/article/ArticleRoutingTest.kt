package com.nostr.torinos.ui.article

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.network.FetchStopReason
import com.nostr.torinos.network.FiniteFetchResult
import com.nostr.torinos.network.RelayOutcome
import com.nostr.torinos.network.RelayPageObservation
import com.nostr.torinos.network.RelayTarget
import com.nostr.torinos.network.outbox.RoutedFilters
import com.nostr.torinos.network.SubscriptionSession
import com.nostr.torinos.network.SubscriptionSignal
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ArticleRoutingTest {
    private val byAuthors = NostrFilter(kinds = listOf(30023), authors = listOf("a", "b"), limit = 50)
    private val everyone = NostrFilter(kinds = listOf(30023), limit = 50)

    @Test
    fun onlyEveryoneReadsTheSelectedRelay() {
        assertTrue(ArticleAuthorFilter.All.readsSelectedRelay())
        assertEquals(false, ArticleAuthorFilter.Following.readsSelectedRelay())
        assertEquals(false, ArticleAuthorFilter.Own.readsSelectedRelay())
    }

    @Test
    fun selectedRelayIsAskedAsIsWithoutRouting() = runTest {
        var routed = false
        val result = articlePageRoute(byAuthors, relayUrl = "wss://yabu") { routed = true; error("呼ばない") }

        assertEquals(RelayTarget.Single("wss://yabu"), result.target)
        assertEquals(emptyMap(), result.relayFilters)
        assertEquals(false, routed)
    }

    @Test
    fun authorsWithoutASelectedRelayAreRouted() = runTest {
        val routedFilters = RoutedFilters(listOf(byAuthors), RelayTarget.Explicit(setOf("wss://kojira")),
            mapOf("wss://kojira" to listOf(byAuthors)))
        val result = articlePageRoute(byAuthors, relayUrl = null) { filters ->
            assertEquals(listOf(byAuthors), filters)
            routedFilters
        }

        assertEquals(routedFilters, result)
    }

    @Test
    fun everyoneWithoutASelectedRelayAsksEveryRelay() = runTest {
        val result = articlePageRoute(everyone, relayUrl = null) { error("呼ばない") }

        assertEquals(RelayTarget.AllEnabled, result.target)
        assertTrue(result.relayFilters.isEmpty())
    }

    @Test
    fun nextPageStartsFromTheNewestBoundaryAmongRelaysThatHitTheLimit() {
        // A と C は頼んだ3件を返したので、それより前が欠けているかもしれない。B は取り切った。
        val page = page(
            "wss://a" to observation(count = 3, oldest = 100),
            "wss://b" to observation(count = 1, oldest = 10),
            "wss://c" to observation(count = 3, oldest = 60),
        )

        // 10 から続けると、A の 10〜100 を飛ばしてしまう。
        assertEquals(100, articleNextUntil(page, requested = 3, maxLimit = { null }))
    }

    @Test
    fun aRelayWithFewArticlesDoesNotHoldTheBoundary() {
        // 1件だけ持つリレーを「打ち切られた」と見なすと、毎回その時刻に戻って先へ進めない。
        val page = page(
            "wss://a" to observation(count = 3, oldest = 50),
            "wss://few" to observation(count = 1, oldest = 900),
        )

        assertEquals(50, articleNextUntil(page, requested = 3, maxLimit = { null }))
    }

    @Test
    fun relayMaxLimitLowersTheThreshold() {
        val page = page("wss://small" to observation(count = 2, oldest = 70))

        assertEquals(70, articleNextUntil(page, requested = 3, maxLimit = { 2 }))
    }

    @Test
    fun noNextPageWhenEveryRelayFinished() {
        val page = page("wss://a" to observation(count = 2, oldest = 100))

        assertNull(articleNextUntil(page, requested = 3, maxLimit = { null }))
    }

    @Test
    fun routedPageDoesNotWaitForASilentRelay() = runTest {
        // 振り分けると多くのリレーに聞く。黙ったままのリレーを取得の期限（8秒）まで待つと、毎回それだけ遅れる。
        val channel = Channel<SubscriptionSignal>(Channel.UNLIMITED)
        val session = object : SubscriptionSession {
            override val id = "article"
            override val expectedRelayUrls = setOf("wss://a", "wss://silent")
            override val signals = channel.receiveAsFlow()
            override suspend fun update(filters: List<NostrFilter>, target: RelayTarget) = Unit
            override suspend fun close() { channel.close() }
            override suspend fun finishPendingRelays() {
                channel.send(SubscriptionSignal.FetchCompleted(
                    mapOf("wss://a" to RelayOutcome.Eose, "wss://silent" to RelayOutcome.TimedOut), true,
                ))
            }
        }
        channel.send(SubscriptionSignal.Eose("wss://a"))
        val routed = RoutedFilters(listOf(byAuthors), RelayTarget.Explicit(session.expectedRelayUrls),
            session.expectedRelayUrls.associateWith { listOf(byAuthors) })

        val result = fetchArticleEventPage(routed, open = { session })

        assertEquals(ARTICLE_SETTLE_MS, testScheduler.currentTime)
        assertTrue(result.anyAnswered)
    }

    @Test
    fun aRelayCutOffMidwayHoldsTheBoundary() {
        // 待ち切らずに打ち切ったリレーは、まだ先を持っているかもしれない。件数が少なくても境界にする。
        val page = page(
            "wss://a" to observation(count = 3, oldest = 50),
            "wss://slow" to observation(count = 1, oldest = 80, outcome = RelayOutcome.TimedOut),
            "wss://silent" to observation(count = 0, oldest = null, outcome = RelayOutcome.TimedOut),
        )

        assertEquals(80, articleNextUntil(page, requested = 3, maxLimit = { null }))
    }

    private fun observation(count: Int, oldest: Long?, outcome: RelayOutcome = RelayOutcome.Eose) = RelayPageObservation(
        outcome, (1..count).map { "e$oldest-$it" }.toSet(), oldest, limitMayHaveBeenReached = true,
    )

    private fun page(vararg relays: Pair<String, RelayPageObservation>) = FiniteFetchResult(
        expectedRelays = relays.map { it.first }.toSet(),
        eventsById = relays.flatMap { it.second.receivedIds }
            .associateWith { NostrEvent(it, "author", 10, 30023, emptyList(), "", "sig") },
        sourceRelays = emptyMap(),
        relays = mapOf(*relays),
        stopReason = FetchStopReason.AllRelaysFinished,
    )
}
