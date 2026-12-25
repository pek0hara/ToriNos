package com.nostr.torinos.ui.feed

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.network.RelayTarget
import com.nostr.torinos.network.SubscriptionSession
import com.nostr.torinos.network.SubscriptionSignal
import com.nostr.torinos.network.SubscriptionSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlin.test.Test
import kotlin.test.assertEquals

class RelayFeedHistoryPauseTest {
    @Test
    fun pauseSurvivesAWaitingLaneOpeningWhileCollectorsAreCancelled() = runPauseOrClose { it.pause() }

    @Test
    fun closeSurvivesAWaitingLaneOpeningWhileCollectorsAreCancelled() = runPauseOrClose { it.close() }

    /**
     * 同じリレーに2つのレーンがあると、2つ目は1つ目の取得が閉じるまで待つ（[RelayFetchArbiter]）。
     * 画面のスコープ（Main.immediate）では、1つ目の取得を止めるとその場で2つ目が開き、取得の表に足す。
     * 止めている途中の表を書き換えられても落ちないこと（実機で ConcurrentModificationException になった）。
     */
    private fun runPauseOrClose(stop: (RelayFeedHistoryCoordinator) -> Unit) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val gateway = HangingGateway()
            val coordinator = RelayFeedHistoryCoordinator(
                scope = scope,
                subscriptions = gateway,
                idPrefix = "test",
                baseFilters = listOf(NostrFilter(kinds = listOf(1))),
                historyFloor = 1_000L,
                fetchTimeoutMillis = 60_000L,
                pageSize = 10,
                maxPageSize = 100,
                settleDelayMillis = 60_000L,
                onEvent = {},
                onPageCommit = { _, _ -> FeedPageCommitResult.Failed },
                onFlush = {},
                onState = {},
            )
            coordinator.updateLanes(
                linkedMapOf(
                    "wss://a" to FeedRelayLane("wss://a"),
                    "wss://b" to FeedRelayLane("wss://b"),
                    "wss://a#1" to FeedRelayLane("wss://a"),
                ),
            )
            coordinator.start()
            // a と b は開き、a#1 は a が閉じるのを待っている。
            assertEquals(2, gateway.opened.size)

            stop(coordinator)
            // 止めている最中に、待っていたレーンの取得を新しく開かない。
            assertEquals(2, gateway.opened.size)
        } finally {
            scope.cancel()
        }
    }

    private class HangingGateway : FeedSubscriptionGateway {
        val opened = mutableListOf<String>()
        override val readableRelayUrls: Flow<Set<String>> = emptyFlow()
        override fun events(subscriptionId: String): Flow<NostrEvent> = emptyFlow()
        override suspend fun targetRelayUrls(target: RelayTarget): Set<String> = emptySet()
        override suspend fun open(spec: SubscriptionSpec): SubscriptionSession {
            opened += spec.id
            return object : SubscriptionSession {
                override val id = spec.id
                override val signals: Flow<SubscriptionSignal> = flow { awaitCancellation() }
                override suspend fun update(filters: List<NostrFilter>, target: RelayTarget) = Unit
                override suspend fun close() = Unit
            }
        }
        override suspend fun subscribe(subscriptionId: String, filter: NostrFilter, target: RelayTarget) = emptySet<String>()
        override fun close(subscriptionId: String) = Unit
    }
}
