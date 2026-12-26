package com.nostr.torinos.ui.feed

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.network.RelayOutcome
import com.nostr.torinos.network.RelayTarget
import com.nostr.torinos.network.SubscriptionSession
import com.nostr.torinos.network.SubscriptionSignal
import com.nostr.torinos.network.SubscriptionSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 反応タブの人気順が、決めた時刻までまとめて読む（docs/reaction-feed-design.md 第4版）。 */
class RelayFeedHistoryWindowTest {
    @Test
    fun aWindowAsksEveryRelayShortOfItWithALargePage() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            // a は密、b はまばら。最初の10件で a は 991、b は 910 まで届く。
            val gateway = ScriptedGateway(mapOf(
                "wss://a" to (1L..1_000L).map { note("a$it", it) },
                "wss://b" to (10L..1_000L step 10).map { note("b$it", it) },
            ))
            var revealed: Long? = null
            var visible = 1
            val coordinator = RelayFeedHistoryCoordinator(
                scope = scope,
                subscriptions = gateway,
                idPrefix = "test",
                baseFilters = listOf(NostrFilter(kinds = listOf(1))),
                historyFloor = 1_000L,
                fetchTimeoutMillis = 60_000L,
                pageSize = 10,
                maxPageSize = 1_000,
                settleDelayMillis = 60_000L,
                onEvent = {},
                onPageCommit = { _, page ->
                    FeedPageCommitResult.Committed(visibleAdded = visible, added = visible, newlyStored = page.values.sumOf { it.size })
                },
                onReveal = { revealed = it },
                onFlush = {},
                onState = {},
            )
            coordinator.updateRelays(setOf("wss://a", "wss://b"))
            coordinator.start()
            gateway.requests.clear()
            // まとめて読む間は反応先がまだ届かず、どのページも表示0件になる。それでも先へ勝手に読み進めない。
            visible = 0
            val before = revealed!!
            assertTrue(before > 700L)
            assertEquals(WindowProgress(idle = 2), coordinator.windowProgress(700L))

            coordinator.loadMore(HistoryWindow(through = 700L, pageSize = 500))

            assertEquals(listOf("wss://a", "wss://b"), gateway.requests.map { it.first }.sorted())
            assertTrue(gateway.requests.all { it.second == 500 })
            assertTrue(revealed!! <= 700L)
            assertTrue(coordinator.windowProgress(700L).isLoaded)

            // 届いていれば、もう問い合わせない。
            gateway.requests.clear()
            coordinator.loadMore(HistoryWindow(through = 700L, pageSize = 500))
            assertTrue(gateway.requests.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    private fun note(id: String, at: Long) =
        NostrEvent(id = id, pubkey = "p", createdAt = at, kind = 1, tags = emptyList(), content = "", sig = "s")

    private class ScriptedGateway(private val stored: Map<String, List<NostrEvent>>) : FeedSubscriptionGateway {
        val requests = mutableListOf<Pair<String, Int?>>()
        override val readableRelayUrls: Flow<Set<String>> = emptyFlow()
        override fun events(subscriptionId: String): Flow<NostrEvent> = emptyFlow()
        override suspend fun targetRelayUrls(target: RelayTarget): Set<String> = stored.keys
        override suspend fun open(spec: SubscriptionSpec): SubscriptionSession {
            val url = (spec.target as RelayTarget.Single).url
            val filter = spec.filters.single()
            requests += url to filter.limit
            val page = stored.getValue(url).filter { it.createdAt <= (filter.until ?: Long.MAX_VALUE) }
                .sortedByDescending { it.createdAt }.take(filter.limit ?: 500)
            return object : SubscriptionSession {
                override val id = spec.id
                override val signals: Flow<SubscriptionSignal> = flow {
                    page.forEach { emit(SubscriptionSignal.Event(url, it, isLive = false)) }
                    emit(SubscriptionSignal.FetchCompleted(mapOf(url to RelayOutcome.Eose), timedOut = false))
                }
                override suspend fun update(filters: List<NostrFilter>, target: RelayTarget) = Unit
                override suspend fun close() = Unit
            }
        }
        override suspend fun subscribe(subscriptionId: String, filter: NostrFilter, target: RelayTarget) = emptySet<String>()
        override fun close(subscriptionId: String) = Unit
    }
}
