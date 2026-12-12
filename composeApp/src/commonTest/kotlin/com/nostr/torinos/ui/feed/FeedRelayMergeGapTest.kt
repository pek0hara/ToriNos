package com.nostr.torinos.ui.feed

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.network.RelayOutcome
import com.nostr.torinos.network.RelayTarget
import com.nostr.torinos.network.SubscriptionBehavior
import com.nostr.torinos.network.SubscriptionSession
import com.nostr.torinos.network.SubscriptionSignal
import com.nostr.torinos.network.SubscriptionSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Clock

/**
 * 複数リレーのマージで投稿が抜けないかを、手持ちデータに従って応答する疑似リレーで確かめる。
 *
 * リレー A は投稿がまばらで、30 件で遠くまで遡る。リレー B は投稿が密で、30 件では
 * 少ししか遡らない。両方の和集合を「正解」とし、フィードの表示と突き合わせる。
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class FeedRelayMergeGapTest {
    @kotlin.test.BeforeTest
    fun clearSharedEngagementStore() = com.nostr.torinos.engagement.EngagementStore.shared.clearForTest()

    private val newest = Clock.System.now().epochSeconds - 3_600
    private val sparseEvents = (0 until 40).map { event("a-$it", newest - it * 300L) }
    private val denseEvents = (0 until 100).map { event("b-$it", newest - 5 - it * 10L) }
    private val truth = (sparseEvents + denseEvents).sortedByDescending { it.createdAt }
    /** relay-b と同じ時刻に投稿があるリレー。どちらも「もっと読む」の問い合わせ先になる。 */
    private val otherDenseEvents = (0 until 100).map { event("c-$it", newest - 5 - it * 10L) }

    @Test
    fun loadingToTheEndShowsEveryEventFromEveryRelay() = runTest {
        val relays = SimulatedRelays(mapOf("relay-a" to sparseEvents, "relay-b" to denseEvents))
        val controller = FeedController(computeDispatcher = Dispatchers.Unconfined, scope = backgroundScope, subscriptions = relays)
        settle(relays)

        loadToTheEnd(controller, relays)

        assertNoMissing(controller)
        controller.close()
    }

    @Test
    fun firstPageHasNoHoleAboveItsOldestVisibleEvent() = runTest {
        val relays = SimulatedRelays(mapOf("relay-a" to sparseEvents, "relay-b" to denseEvents))
        val controller = FeedController(computeDispatcher = Dispatchers.Unconfined, scope = backgroundScope, subscriptions = relays)
        settle(relays)

        val shown = controller.state.value.events
        val oldestShown = shown.minOf { it.createdAt }
        val expected = truth.filter { it.createdAt >= oldestShown }.map { it.id }.toSet()
        val missing = expected - shown.map { it.id }.toSet()
        assertEquals(
            emptySet(),
            missing,
            "表示中の最古 (${newest - oldestShown}s 前) より新しいのに表示されていない投稿: ${missing.size} 件",
        )
        controller.close()
    }

    @Test
    fun loadingToTheEndAfterTabSwitchShowsEveryEventFromEveryRelay() = runTest {
        val relays = SimulatedRelays(mapOf("relay-a" to sparseEvents, "relay-b" to denseEvents))
        val controller = FeedController(computeDispatcher = Dispatchers.Unconfined, scope = backgroundScope, subscriptions = relays)
        settle(relays)

        // タブを離れて戻る
        controller.stopSubscriptions()
        settle(relays)
        controller.startSubscriptions()
        settle(relays)

        loadToTheEnd(controller, relays)

        assertNoMissing(controller)
        controller.close()
    }

    @Test
    fun pageInterruptedByTabSwitchIsFetchedAgainAfterResume() = runTest {
        val relays = SimulatedRelays(mapOf("relay-a" to sparseEvents, "relay-b" to denseEvents))
        val controller = FeedController(computeDispatcher = Dispatchers.Unconfined, scope = backgroundScope, subscriptions = relays)
        settle(relays)

        // 次ページの応答前にタブを離れ、取得途中のページを捨てる
        relays.held += setOf("relay-a", "relay-b")
        controller.loadMore()
        runCurrent()
        controller.stopSubscriptions()
        runCurrent()
        relays.held.clear()
        controller.startSubscriptions()
        settle(relays)

        loadToTheEnd(controller, relays)

        assertNoMissing(controller)
        controller.close()
    }

    @Test
    fun lateRelayCatchesUpToTheRevealedRangeWithoutLoadMore() = runTest {
        val relays = SimulatedRelays(mapOf("relay-a" to sparseEvents, "relay-b" to denseEvents))
        relays.held += "relay-b"
        val controller = FeedController(computeDispatcher = Dispatchers.Unconfined, scope = backgroundScope, subscriptions = relays)
        // relay-b が応答しないまま猶予が過ぎ、relay-a の範囲で表示が進む
        settle(relays)
        val oldestShown = controller.state.value.events.minOf { it.createdAt }

        relays.held.clear()
        settle(relays)

        val shownIds = controller.state.value.events.map { it.id }.toSet()
        val missing = truth.filter { it.createdAt >= oldestShown && it.id !in shownIds }
        assertEquals(emptyList(), missing.map { it.id }, "遅れたリレーが表示済みの範囲を埋めていない")
        controller.close()
    }

    @Test
    fun relayWhoseConnectionFailedDoesNotDelayTheFirstPage() = runTest {
        val relays = SimulatedRelays(mapOf("relay-a" to sparseEvents, "relay-b" to denseEvents))
        relays.held += "relay-b"
        relays.connectionFailed += "relay-b"
        val controller = FeedController(computeDispatcher = Dispatchers.Unconfined, scope = backgroundScope, subscriptions = relays)
        runCurrent()
        relays.serveFeedFetches()
        runCurrent()
        // 応答待ちの猶予（2秒）より前
        advanceTimeBy(500)
        runCurrent()

        assertTrue(
            controller.state.value.events.isNotEmpty(),
            "接続に失敗したリレーを待って、最初の表示が遅れている",
        )
        controller.close()
    }

    @Test
    fun stillConnectingOrSlowRelayHoldsTheFirstPageWithinTheGrace() = runTest {
        val relays = SimulatedRelays(mapOf("relay-a" to sparseEvents, "relay-b" to denseEvents))
        relays.held += "relay-b"
        val controller = FeedController(computeDispatcher = Dispatchers.Unconfined, scope = backgroundScope, subscriptions = relays)
        runCurrent()
        relays.serveFeedFetches()
        runCurrent()
        advanceTimeBy(500)
        runCurrent()

        // 接続中・接続済みのリレーは今まで通り猶予の間は待つ（先に深い投稿を出して引っ込めない）。
        // 接続の途中を「つながっていない」と扱うと、数ミリ秒の差で外れて後から投稿が挟まる。
        assertTrue(controller.state.value.events.isEmpty(), "応答待ちのリレーを待たずに表示している")
        controller.close()
    }

    @Test
    fun relayRecoveredAfterTheFirstPageCatchesUpWithoutHoles() = runTest {
        val relays = SimulatedRelays(mapOf("relay-a" to sparseEvents, "relay-b" to denseEvents))
        relays.held += "relay-b"
        relays.connectionFailed += "relay-b"
        val controller = FeedController(computeDispatcher = Dispatchers.Unconfined, scope = backgroundScope, subscriptions = relays)
        runCurrent()
        relays.serveFeedFetches()
        runCurrent()
        advanceTimeBy(500)
        runCurrent()
        val oldestShown = controller.state.value.events.minOf { it.createdAt }

        relays.connectionFailed.clear()
        relays.held.clear()
        settle(relays)

        val shownIds = controller.state.value.events.map { it.id }.toSet()
        val missing = truth.filter { it.createdAt >= oldestShown && it.id !in shownIds }
        assertEquals(emptyList(), missing.map { it.id }, "後からつながったリレーが表示済みの範囲を埋めていない")
        controller.close()
    }

    @Test
    fun relaySlowOnThePreviousPageDoesNotDelayTheNextPage() = runTest {
        val relays = SimulatedRelays(mapOf("relay-b" to denseEvents, "relay-c" to otherDenseEvents))
        val controller = FeedController(computeDispatcher = Dispatchers.Unconfined, scope = backgroundScope, subscriptions = relays)
        settle(relays)
        makeRelayLate(controller, relays, "relay-c")
        val shownBefore = controller.state.value.events.size

        // relay-c は前のページで猶予を過ぎて応答した。今回も応答しないが、待たずに表示する
        relays.held += "relay-c"
        controller.loadMore()
        runCurrent()
        relays.serveFeedFetches()
        runCurrent()
        advanceTimeBy(100)
        runCurrent()

        assertTrue(
            controller.state.value.events.size > shownBefore,
            "前のページで遅れたリレーを、次のページでも猶予いっぱい待っている",
        )
        controller.close()
    }

    @Test
    fun relayThatAnsweredInTimeAgainIsWaitedFor() = runTest {
        val relays = SimulatedRelays(mapOf("relay-b" to denseEvents, "relay-c" to otherDenseEvents))
        val controller = FeedController(computeDispatcher = Dispatchers.Unconfined, scope = backgroundScope, subscriptions = relays)
        settle(relays)
        makeRelayLate(controller, relays, "relay-c")
        // 次のページでは猶予内に応答した
        controller.loadMore()
        settle(relays)
        val shownBefore = controller.state.value.events.size

        relays.held += "relay-c"
        controller.loadMore()
        runCurrent()
        relays.serveFeedFetches()
        runCurrent()
        advanceTimeBy(100)
        runCurrent()

        assertEquals(
            shownBefore,
            controller.state.value.events.size,
            "猶予内に応答するようになったリレーを待たずに表示している",
        )
        controller.close()
    }

    @Test
    fun whenEveryRelayWasLateTheyAreStillWaitedFor() = runTest {
        val relays = SimulatedRelays(mapOf("relay-b" to denseEvents, "relay-c" to otherDenseEvents))
        val controller = FeedController(computeDispatcher = Dispatchers.Unconfined, scope = backgroundScope, subscriptions = relays)
        settle(relays)
        makeRelayLate(controller, relays, "relay-b", "relay-c")
        val shownBefore = controller.state.value.events.size

        // 全リレーが遅れたことがあるなら、どれかを待たないと深く遡ったリレーだけで表示が進んでしまう
        relays.held += "relay-c"
        controller.loadMore()
        runCurrent()
        relays.serveFeedFetches()
        runCurrent()
        advanceTimeBy(100)
        runCurrent()

        assertEquals(
            shownBefore,
            controller.state.value.events.size,
            "全リレーが遅れたことがあるとき、応答待ちのリレーを待たずに表示している",
        )
        controller.close()
    }

    /** 次のページで [late] のリレーが猶予を過ぎてから応答する。 */
    private fun TestScope.makeRelayLate(controller: FeedController, relays: SimulatedRelays, vararg late: String) {
        relays.held += late
        controller.loadMore()
        runCurrent()
        relays.serveFeedFetches()
        runCurrent()
        advanceTimeBy(3_000)
        runCurrent()
        relays.held -= late.toSet()
        settle(relays)
    }

    @Test
    fun unresponsiveRelayAfterResumeDoesNotStallLoadMore() = runTest {
        val relays = SimulatedRelays(mapOf("relay-a" to sparseEvents, "relay-b" to denseEvents))
        val controller = FeedController(computeDispatcher = Dispatchers.Unconfined, scope = backgroundScope, subscriptions = relays)
        settle(relays)

        // relay-b が応答しなくなった状態でタブを切り替え、戻ってから続きを読む
        relays.held += "relay-b"
        controller.loadMore()
        settle(relays)
        controller.stopSubscriptions()
        runCurrent()
        controller.startSubscriptions()
        settle(relays)
        val shownBefore = controller.state.value.events.size

        controller.loadMore()
        settle(relays)

        assertTrue(
            controller.state.value.events.size > shownBefore,
            "応答しないリレーに境界が止められ、続きが表示されない",
        )
        controller.close()
    }

    @Test
    fun relayAddedLaterDoesNotBlockLoadMore() = runTest {
        val manyDenseEvents = (0 until 300).map { event("b-$it", newest - 5 - it * 10L) }
        val relays = SimulatedRelays(mapOf("relay-a" to sparseEvents, "relay-b" to manyDenseEvents))
        val controller = FeedController(computeDispatcher = Dispatchers.Unconfined, scope = backgroundScope, subscriptions = relays)
        settle(relays)
        repeat(3) {
            controller.loadMore()
            settle(relays)
        }
        val shownBefore = controller.state.value.events.size

        // 追加されたリレーは最新から取り直すが、応答が遅くても既存リレーの続きは止めない
        relays.held += "relay-c"
        relays.add("relay-c", emptyList())
        runCurrent()
        controller.loadMore()
        runCurrent()
        relays.serveFeedFetches()
        runCurrent()

        assertTrue(
            controller.state.value.events.size > shownBefore,
            "後から追加したリレーに境界が止められ、続きが表示されない",
        )
        controller.close()
    }

    @Test
    fun postsWhileAwayBeyondOnePageAreAllShownAfterResume() = runTest {
        val relays = SimulatedRelays(mapOf("relay-a" to sparseEvents, "relay-b" to denseEvents))
        val controller = FeedController(computeDispatcher = Dispatchers.Unconfined, scope = backgroundScope, subscriptions = relays)
        settle(relays)

        controller.stopSubscriptions()
        runCurrent()
        val whileAway = postsWhileAway()
        relays.append("relay-b", whileAway)
        controller.startSubscriptions()
        settle(relays)

        assertAllShown(controller, whileAway)
        controller.close()
    }

    @Test
    fun manualRefreshShowsEveryPostSinceTheNewestShown() = runTest {
        val relays = SimulatedRelays(mapOf("relay-a" to sparseEvents, "relay-b" to denseEvents))
        val controller = FeedController(computeDispatcher = Dispatchers.Unconfined, scope = backgroundScope, subscriptions = relays)
        settle(relays)
        repeat(2) {
            controller.loadMore()
            settle(relays)
        }

        val whileAway = postsWhileAway()
        relays.append("relay-b", whileAway)
        controller.refresh()
        settle(relays)

        assertAllShown(controller, whileAway)
        // 更新前に読み込んでいた範囲の続きも、抜けなく読める
        loadToTheEnd(controller, relays)
        assertNoMissing(controller)
        controller.close()
    }

    @Test
    fun resumeSyncInterruptedByAnotherTabSwitchIsCompletedLater() = runTest {
        val relays = SimulatedRelays(mapOf("relay-a" to sparseEvents, "relay-b" to denseEvents))
        val controller = FeedController(computeDispatcher = Dispatchers.Unconfined, scope = backgroundScope, subscriptions = relays)
        settle(relays)

        controller.stopSubscriptions()
        runCurrent()
        val whileAway = postsWhileAway()
        relays.append("relay-b", whileAway)
        // 復帰直後の同期が 1 ページ返ったところで、またタブを離れる
        controller.startSubscriptions()
        runCurrent()
        relays.serveFeedFetches()
        runCurrent()
        relays.held += "relay-b"
        relays.serveFeedFetches()
        runCurrent()
        controller.stopSubscriptions()
        runCurrent()
        relays.held.clear()
        controller.startSubscriptions()
        settle(relays)

        assertAllShown(controller, whileAway)
        controller.close()
    }

    @Test
    fun refreshIndicatorStaysUntilTheSyncCompletes() = runTest {
        val relays = SimulatedRelays(mapOf("relay-a" to sparseEvents, "relay-b" to denseEvents))
        val controller = FeedController(computeDispatcher = Dispatchers.Unconfined, scope = backgroundScope, subscriptions = relays)
        settle(relays)

        relays.held += setOf("relay-a", "relay-b")
        controller.refresh()
        runCurrent()
        assertTrue(controller.state.value.isRefreshing, "差分取得の完了前に更新表示が消えた")

        relays.held.clear()
        settle(relays)
        assertFalse(controller.state.value.isRefreshing)
        controller.close()
    }

    @Test
    fun repeatedTabSwitchesDuringSyncLeaveNoHole() = runTest {
        val relays = SimulatedRelays(mapOf("relay-a" to sparseEvents, "relay-b" to denseEvents))
        val controller = FeedController(computeDispatcher = Dispatchers.Unconfined, scope = backgroundScope, subscriptions = relays)
        settle(relays)

        controller.stopSubscriptions()
        runCurrent()
        val whileAway = postsWhileAway()
        relays.append("relay-b", whileAway)
        // 差分取得が 1 ページ進むたびにタブを離れて戻る
        repeat(5) {
            controller.startSubscriptions()
            runCurrent()
            relays.serveFeedFetches()
            runCurrent()
            relays.held += "relay-b"
            relays.serveFeedFetches()
            runCurrent()
            controller.stopSubscriptions()
            runCurrent()
            relays.held.clear()
            advanceTimeBy(10_000)
        }
        controller.startSubscriptions()
        settle(relays)

        assertAllShown(controller, whileAway)
        controller.close()
    }

    @Test
    fun futureDatedPostDoesNotSuppressResumeSync() = runTest {
        val relays = SimulatedRelays(mapOf("relay-a" to sparseEvents, "relay-b" to denseEvents))
        val controller = FeedController(computeDispatcher = Dispatchers.Unconfined, scope = backgroundScope, subscriptions = relays)
        settle(relays)
        // 時計のずれた投稿がライブで届く
        relays.liveSessions().forEach { session ->
            session.emit(
                SubscriptionSignal.Event(
                    "relay-a",
                    event("future", Clock.System.now().epochSeconds + 86_400),
                    isLive = true,
                ),
            )
        }
        settle(relays)

        controller.stopSubscriptions()
        runCurrent()
        val whileAway = postsWhileAway()
        relays.append("relay-b", whileAway)
        controller.startSubscriptions()
        settle(relays)

        assertAllShown(controller, whileAway)
        controller.close()
    }

    @Test
    fun postsDuringLiveOutageOfOneRelayAreFetchedAfterItResumes() = runTest {
        val relays = SimulatedRelays(mapOf("relay-a" to sparseEvents, "relay-b" to denseEvents))
        val controller = FeedController(computeDispatcher = Dispatchers.Unconfined, scope = backgroundScope, subscriptions = relays)
        settle(relays)
        val fetchesBefore = relays.feedFetchTargets().size

        // relay-b のライブ配信が途切れている間に投稿され、再送 REQ では件数上限で届かなかった分
        val duringOutage = postsWhileAway()
        relays.append("relay-b", duringOutage)
        val interruptedAt = duringOutage.minOf { it.createdAt } - 30
        // 再送 REQ は新しい 30 件までしか返らなかった
        val replayed = duringOutage.sortedByDescending { it.createdAt }.take(30)
        relays.liveSessions().forEach { session ->
            replayed.forEach { session.emit(SubscriptionSignal.Event("relay-b", it, isLive = false)) }
            session.emit(SubscriptionSignal.Resumed("relay-b", interruptedAt, replayed.last().createdAt))
        }
        settle(relays)

        assertAllShown(controller, duringOutage)
        // 取り直すのは途切れたリレーだけ
        assertEquals(
            setOf<RelayTarget>(RelayTarget.Single("relay-b")),
            relays.feedFetchTargets().drop(fetchesBefore).toSet(),
        )
        controller.close()
    }

    @Test
    fun hugeLiveGapOfOneRelayDoesNotResetTheFeedBeingRead() = runTest {
        val relays = SimulatedRelays(mapOf("relay-a" to sparseEvents, "relay-b" to denseEvents))
        val controller = FeedController(computeDispatcher = Dispatchers.Unconfined, scope = backgroundScope, subscriptions = relays)
        settle(relays)
        repeat(2) {
            controller.loadMore()
            settle(relays)
        }
        val shownBefore = controller.state.value.events.map { it.id }.toSet()

        // 途切れている間に上限を超える投稿があった
        val now = Clock.System.now().epochSeconds
        val duringOutage = (0 until 700).map { event("burst-$it", now - 10 - it) }
        relays.append("relay-b", duringOutage)
        relays.liveSessions().forEach { session ->
            session.emit(SubscriptionSignal.Resumed("relay-b", now - 2_000, now - 10))
        }
        // 自動で続くページを上限まで応答し続ける
        repeat(10) { settle(relays) }
        assertTrue(relays.feedFetchTargets().size > 20, "上限に届くまで取得が続いていない")

        val shownAfter = controller.state.value.events.map { it.id }.toSet()
        assertEquals(emptySet(), shownBefore - shownAfter, "読んでいた一覧が消えた")
        controller.close()
    }

    @Test
    fun repostRevealedLaterKeepsItsRepostedByAndCount() = runTest {
        // relay-a: フォローしている人が、古い投稿を最近リポストした
        val original = NostrEvent(
            id = "original",
            pubkey = "someone",
            createdAt = newest - 50_000,
            kind = 1,
            tags = emptyList(),
            content = "original",
            sig = "signature",
        )
        val repost = NostrEvent(
            id = "repost",
            pubkey = "reposter",
            createdAt = newest - 2,
            kind = 6,
            tags = listOf(listOf("e", original.id), listOf("p", original.pubkey)),
            content = Json.encodeToString(NostrEvent.serializer(), original),
            sig = "signature",
        )
        val relays = SimulatedRelays(mapOf("relay-a" to sparseEvents + repost, "relay-b" to denseEvents))
        val controller = FeedController(
            computeDispatcher = Dispatchers.Unconfined,
            includeRepostsInFeed = true,
            validateEmbeddedEvent = { true },
            scope = backgroundScope,
            subscriptions = relays,
        )
        // relay-a が先に返り、relay-b の応答で表示範囲が決まる
        relays.held += "relay-b"
        runCurrent()
        relays.serveFeedFetches()
        runCurrent()
        relays.held.clear()
        settle(relays)

        val state = controller.state.value
        assertTrue(state.events.any { it.id == original.id }, "リポストされた投稿が表示されていない")
        assertEquals("reposter", state.repostedByPubkeys[original.id], "「がリポスト」の表示が消えた")
        assertEquals(1, state.repostCounts[original.id], "リポスト数が消えた")
        controller.close()
    }

    @Test
    fun quoteCardAndReactionsReceivedBeforeRevealAreKept() = runTest {
        val quoted = NostrEvent(
            id = "quoted",
            pubkey = "quoted-author",
            createdAt = newest - 90_000,
            kind = 1,
            tags = emptyList(),
            content = "quoted",
            sig = "signature",
        )
        // 表示範囲より古く、しばらく隠れている投稿
        val hidden = NostrEvent(
            id = "hidden",
            pubkey = "author",
            createdAt = newest - 50_000,
            kind = 1,
            tags = listOf(listOf("q", quoted.id)),
            content = "quote",
            sig = "signature",
        )
        // relay-a は最初のページで隠れる投稿まで返し、relay-b の浅い範囲で表示範囲が決まる
        val relays = SimulatedRelays(mapOf("relay-a" to sparseEvents.take(5) + hidden, "relay-b" to denseEvents))
        relays.heldEngagementTargets += hidden.id
        val controller = FeedController(computeDispatcher = Dispatchers.Unconfined, scope = backgroundScope, subscriptions = relays)
        relays.held += "relay-b"
        // リアクション取得の開始 (500ms) は待つが、遅延扱いの猶予 (1 秒) は過ぎないようにする
        repeat(3) {
            runCurrent()
            relays.serveFeedFetches()
            runCurrent()
            advanceTimeBy(300)
        }
        runCurrent()

        // 隠れている間に、引用先とリアクションが届く
        relays.deliverToEventStream("quot-", quoted)
        val reaction = NostrEvent(
            id = "reaction",
            pubkey = "fan",
            createdAt = newest,
            kind = 7,
            tags = listOf(listOf("e", hidden.id), listOf("p", hidden.pubkey)),
            content = "+",
            sig = "signature",
        )
        relays.deliverToEngagementFetch(hidden.id, reaction, relay = "relay-a")
        runCurrent()
        assertTrue(controller.state.value.events.none { it.id == hidden.id }, "前提: まだ隠れている")

        relays.held.clear()
        settle(relays)
        loadToTheEnd(controller, relays)

        val state = controller.state.value
        assertTrue(state.events.any { it.id == hidden.id })
        assertEquals(quoted, state.quotedEvents[quoted.id], "引用カードが消えた")
        assertEquals(1, state.reactionCounts[hidden.id], "リアクション数が消えた")
        controller.close()
    }

    @Test
    fun quoteRequestInterruptedByStopIsSentAgainAfterResume() = runTest {
        val quoted = NostrEvent(
            id = "9".repeat(64),
            pubkey = "quoted-author",
            createdAt = newest - 90_000,
            kind = 1,
            tags = emptyList(),
            content = "quoted",
            sig = "signature",
        )
        val quoting = NostrEvent(
            id = "quoting",
            pubkey = "author",
            createdAt = newest + 10,
            kind = 1,
            tags = listOf(listOf("q", quoted.id)),
            content = "quote",
            sig = "signature",
        )
        val relays = SimulatedRelays(mapOf("relay-a" to listOf(quoting) + sparseEvents, "relay-b" to denseEvents))
        val controller = FeedController(computeDispatcher = Dispatchers.Unconfined, scope = backgroundScope, subscriptions = relays)
        settle(relays)
        assertTrue(controller.state.value.events.any { it.id == quoting.id }, "前提: 引用した投稿が表示されている")
        assertTrue(relays.legacySubscribes.any { (id, filter) -> id.startsWith("quot-") && filter.ids?.contains(quoted.id) == true })

        // 引用先が届く前にアプリが裏に回り、購読が閉じられる
        controller.stopSubscriptions()
        runCurrent()
        relays.legacySubscribes.clear()
        controller.startSubscriptions()
        settle(relays)

        assertTrue(
            relays.legacySubscribes.any { (id, filter) -> id.startsWith("quot-") && filter.ids?.contains(quoted.id) == true },
            "復帰後に引用先を取りに行っていない",
        )
        relays.deliverToEventStream("quot-", quoted)
        runCurrent()
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(quoted, controller.state.value.quotedEvents[quoted.id], "引用カードが出ない")
        controller.close()
    }

    @Test
    fun failingRelayDoesNotKeepResumeSyncAlive() = runTest {
        val relays = SimulatedRelays(mapOf("relay-a" to sparseEvents, "relay-b" to denseEvents))
        val controller = FeedController(computeDispatcher = Dispatchers.Unconfined, scope = backgroundScope, subscriptions = relays)
        settle(relays)

        controller.stopSubscriptions()
        runCurrent()
        relays.append("relay-a", postsWhileAway())
        relays.failing += "relay-b"
        controller.startSubscriptions()
        repeat(10) { settle(relays) }
        val syncFetchesToFailingRelay = relays.syncFetchCount("relay-b")
        repeat(10) { settle(relays) }

        assertEquals(syncFetchesToFailingRelay, relays.syncFetchCount("relay-b"), "失敗が続くリレーへの差分取得が終わらない")
        controller.close()
    }

    @Test
    fun loadMoreSpinnerStopsWhileOnlyARetryingRelayHasMore() = runTest {
        val relays = SimulatedRelays(mapOf("relay-a" to sparseEvents, "relay-b" to denseEvents.take(10)))
        val controller = FeedController(computeDispatcher = Dispatchers.Unconfined, scope = backgroundScope, subscriptions = relays)
        settle(relays)

        // 続きがあるのは relay-a だけで、その relay-a が失敗し続ける
        relays.failing += "relay-a"
        repeat(3) {
            controller.loadMore()
            settle(relays)
        }

        assertFalse(controller.state.value.isLoadingMore, "再試行待ちのリレーしかないのに読み込み中のまま")
        // 回復したら、続きを読める
        relays.failing.clear()
        repeat(5) { settle(relays) }
        loadToTheEnd(controller, relays)
        assertTrue(controller.state.value.events.any { it.id == "a-35" })
        controller.close()
    }

    @Test
    fun refreshAfterFailedInitialLoadClearsIndicatorWhenDone() = runTest {
        // 投稿が届けばその時点で更新表示は消えるので、取り直しても空のフィードで確かめる
        val relays = SimulatedRelays(mapOf("relay-a" to emptyList(), "relay-b" to emptyList()))
        relays.failing += setOf("relay-a", "relay-b")
        val controller = FeedController(computeDispatcher = Dispatchers.Unconfined, scope = backgroundScope, subscriptions = relays)
        runCurrent()
        relays.serveFeedFetches()
        runCurrent()
        controller.stopSubscriptions()
        runCurrent()

        relays.failing.clear()
        controller.refresh()
        runCurrent()
        assertTrue(controller.state.value.isRefreshing)
        relays.serveFeedFetches()
        runCurrent()
        advanceTimeBy(100)
        runCurrent()

        assertEquals(FeedViewModel.InitialFeedState.Empty, controller.state.value.initialFeedState)
        assertFalse(controller.state.value.isRefreshing, "取得が終わっても更新表示が残っている")
        controller.close()
    }

    @Test
    fun resumeDoesNotReopenSyncItIsAboutToReplace() = runTest {
        val relays = SimulatedRelays(mapOf("relay-a" to sparseEvents, "relay-b" to denseEvents))
        val controller = FeedController(computeDispatcher = Dispatchers.Unconfined, scope = backgroundScope, subscriptions = relays)
        settle(relays)

        // 差分取得が relay-b の応答待ちのまま、もう一度タブを離れて戻る
        controller.stopSubscriptions()
        runCurrent()
        relays.held += "relay-b"
        controller.startSubscriptions()
        settle(relays)
        controller.stopSubscriptions()
        runCurrent()
        relays.held.clear()
        val wastedBefore = relays.unansweredClosedFeedFetches()
        advanceTimeBy(10_000)
        controller.startSubscriptions()
        runCurrent()
        relays.serveFeedFetches()
        runCurrent()

        assertEquals(wastedBefore, relays.unansweredClosedFeedFetches(), "応答前に閉じる REQ を送った")
        controller.close()
    }

    @Test
    fun finishedLiveGapRecoveryDoesNotCountTowardTheNextOne() = runTest {
        val relays = SimulatedRelays(mapOf("relay-a" to sparseEvents, "relay-b" to denseEvents))
        val controller = FeedController(computeDispatcher = Dispatchers.Unconfined, scope = backgroundScope, subscriptions = relays)
        settle(relays)
        val now = Clock.System.now().epochSeconds

        val first = (0 until 400).map { event("first-$it", now - 10 - it) }
        relays.append("relay-b", first)
        relays.liveSessions().forEach { it.emit(SubscriptionSignal.Resumed("relay-b", now - 1_000, now - 10)) }
        repeat(10) { settle(relays) }

        val second = (0 until 200).map { event("second-$it", now - 2_000 - it) }
        relays.append("relay-a", second)
        relays.liveSessions().forEach { it.emit(SubscriptionSignal.Resumed("relay-a", now - 2_300, now - 2_000)) }
        repeat(10) { settle(relays) }

        assertAllShown(controller, second)
        controller.close()
    }

    /** 最後に表示した投稿より新しく、1 ページ (30 件) を超える投稿。 */
    private fun postsWhileAway(): List<NostrEvent> {
        val now = Clock.System.now().epochSeconds
        return (0 until 80).map { event("away-$it", now - 10 - it * 20L) }
    }

    private fun assertAllShown(controller: FeedController, expected: List<NostrEvent>) {
        val shownIds = controller.state.value.events.map { it.id }.toSet()
        val missing = expected.filter { it.id !in shownIds }
        assertEquals(
            emptyList(),
            missing.map { it.id },
            "離れていた間の投稿のうち表示されていないもの: ${missing.size} 件 / ${expected.size} 件",
        )
    }

    @Test
    fun relayReturningShortPagesDoesNotLoseOlderEvents() = runTest {
        val relays = SimulatedRelays(mapOf("relay-a" to sparseEvents, "relay-b" to denseEvents))
        relays.maxResponseSize = 20
        val controller = FeedController(computeDispatcher = Dispatchers.Unconfined, scope = backgroundScope, subscriptions = relays)
        settle(relays)
        loadToTheEnd(controller, relays)
        assertNoMissing(controller)
        controller.close()
    }

    @Test
    fun failedGapRemainsRecoverableAfterOtherRelayAdvances() = runTest {
        val now = Clock.System.now().epochSeconds
        val relays = SimulatedRelays(mapOf("relay-a" to listOf(event("initial", now - 100)), "relay-b" to emptyList()))
        val controller = FeedController(computeDispatcher = Dispatchers.Unconfined, scope = backgroundScope, subscriptions = relays)
        settle(relays)
        controller.stopSubscriptions()
        runCurrent()
        val missing = event("only-on-b", now - 50)
        relays.append("relay-b", listOf(missing))
        relays.failing += "relay-b"
        relays.append("relay-a", listOf(event("new-on-a", now - 10)))
        controller.startSubscriptions()
        repeat(10) { settle(relays) }
        assertTrue(controller.state.value.pendingGapCount > 0)
        assertFalse(controller.state.value.events.any { it.id == missing.id })
        val attempts = relays.syncFetchCount("relay-b")
        repeat(3) { settle(relays) }
        assertEquals(attempts, relays.syncFetchCount("relay-b"))
        relays.failing.clear()
        controller.retryHistory()
        repeat(10) { settle(relays) }
        assertTrue(controller.state.value.events.any { it.id == missing.id })
        assertEquals(0, controller.state.value.pendingGapCount)
        controller.close()
    }

    private fun TestScope.settle(relays: SimulatedRelays) {
        repeat(5) {
            runCurrent()
            relays.serveFeedFetches()
            runCurrent()
            advanceTimeBy(3_000)
            runCurrent()
        }
    }

    private fun TestScope.loadToTheEnd(controller: FeedController, relays: SimulatedRelays) {
        repeat(50) {
            if (!controller.state.value.canLoadMore) return
            controller.loadMore()
            settle(relays)
        }
    }

    private fun assertNoMissing(controller: FeedController) {
        val shownIds = controller.state.value.events.map { it.id }.toSet()
        val missing = truth.filter { it.id !in shownIds }
        assertEquals(
            emptyList(),
            missing.map { "${it.id}(${newest - it.createdAt}s前)" },
            "表示されていない投稿: ${missing.size} 件 / 全 ${truth.size} 件",
        )
    }

    /** フィード取得の REQ に、各リレーの手持ちデータから newest-first で応答する。 */
    private class SimulatedRelays(initialStores: Map<String, List<NostrEvent>>) : FeedSubscriptionGateway {
        private val stores = initialStores.toMutableMap()
        private val enabledUrls = MutableStateFlow(stores.keys.toSet())
        private val sessions = mutableListOf<Session>()
        private val served = mutableSetOf<Session>()
        /** 応答を保留するリレー。保留中の REQ は解除後に応答する。 */
        val held = mutableSetOf<String>()
        /** 取得に失敗する（タイムアウトする）リレー。 */
        val failing = mutableSetOf<String>()
        /** 接続に失敗して再試行を待っているリレー。 */
        val connectionFailed = mutableSetOf<String>()

        override fun isRelayConnectionFailing(url: String): Boolean = url in connectionFailed
        var maxResponseSize: Int? = null

        /** 応答する前に閉じられたフィード取得。無駄に送られた REQ の数。 */
        fun unansweredClosedFeedFetches(): Int = sessions.count { session ->
            session.spec.behavior is SubscriptionBehavior.Fetch && session.closed && session !in served &&
                session.spec.filters.all { it.isFeedFilter() }
        }

        /** これらの投稿を対象に含むリアクション取得には応答しない（テストから直接届ける）。 */
        val heldEngagementTargets = mutableSetOf<String>()

        override val readableRelayUrls: Flow<Set<String>> = enabledUrls

        fun append(url: String, events: List<NostrEvent>) {
            stores[url] = stores.getValue(url) + events
        }

        fun add(url: String, events: List<NostrEvent>) {
            stores[url] = events
            enabledUrls.value = stores.keys.toSet()
        }

        private val eventStreams = mutableMapOf<String, MutableSharedFlow<NostrEvent>>()

        override fun events(subscriptionId: String): Flow<NostrEvent> =
            eventStreams.getOrPut(subscriptionId) { MutableSharedFlow(extraBufferCapacity = 64) }

        /** 引用先などの個別取得の結果を、指定した接頭辞の購読へ届ける。 */
        fun deliverToEventStream(idPrefix: String, event: NostrEvent) {
            eventStreams.filterKeys { it.startsWith(idPrefix) }.values.forEach { assertTrue(it.tryEmit(event)) }
        }

        /** [targetId] を対象にしたリアクション取得のセッションへイベントを届ける。 */
        fun deliverToEngagementFetch(targetId: String, event: NostrEvent, relay: String) {
            val targets = sessions.filter { session ->
                session.spec.behavior is SubscriptionBehavior.Fetch && !session.closed &&
                    session.spec.filters.any { filter -> filter.kinds == listOf(7) && filter.eTags?.contains(targetId) == true }
            }
            assertTrue(targets.isNotEmpty(), "リアクション取得のセッションがない")
            targets.forEach { it.emit(SubscriptionSignal.Event(relay, event, isLive = false)) }
        }

        override suspend fun targetRelayUrls(target: RelayTarget): Set<String> = urlsOf(target)

        private fun urlsOf(target: RelayTarget): Set<String> = when (target) {
            RelayTarget.AllEnabled -> stores.keys.toSet()
            is RelayTarget.Single -> setOf(target.url).intersect(stores.keys)
            is RelayTarget.Explicit -> target.urls.intersect(stores.keys)
        }

        fun syncFetchCount(url: String): Int = sessions.count { session ->
            "-sync-" in session.spec.id && session.spec.target == RelayTarget.Single(url)
        }

        fun feedFetchTargets(): List<RelayTarget> =
            sessions.filter { it.spec.behavior is SubscriptionBehavior.Fetch && it.spec.filters.all { f -> f.isFeedFilter() } }
                .map { it.spec.target }

        fun liveSessions(): List<Session> =
            sessions.filter { it.spec.behavior is SubscriptionBehavior.Live && !it.closed && it.spec.id.startsWith("feed-") }

        override suspend fun open(spec: SubscriptionSpec): SubscriptionSession =
            Session(spec).also(sessions::add)

        /** 互換 API の購読要求（引用先の取得など）。購読 ID と送ったフィルター。 */
        val legacySubscribes = mutableListOf<Pair<String, NostrFilter>>()

        override suspend fun subscribe(subscriptionId: String, filter: NostrFilter, target: RelayTarget): Set<String> {
            legacySubscribes += subscriptionId to filter
            return emptySet()
        }

        override fun close(subscriptionId: String) = Unit

        /** フィード以外の取得（リアクションなど）は、空のまま完了させる。 */
        private fun serveOtherFetches() {
            sessions
                .filter { it.spec.behavior is SubscriptionBehavior.Fetch && it !in served && !it.closed }
                .filterNot { session -> session.spec.filters.all { it.isFeedFilter() } }
                .filterNot { session ->
                    session.spec.filters.any { filter -> filter.eTags.orEmpty().any { it in heldEngagementTargets } }
                }
                .forEach { session ->
                    served += session
                    val urls = urlsOf(session.spec.target)
                    urls.forEach { session.emit(SubscriptionSignal.Eose(it)) }
                    session.emit(
                        SubscriptionSignal.FetchCompleted(
                            outcomes = urls.associateWith { RelayOutcome.Eose },
                            timedOut = false,
                        ),
                    )
                }
        }

        fun serveFeedFetches() {
            serveOtherFetches()
            sessions
                .filter { it.spec.behavior is SubscriptionBehavior.Fetch && it !in served && !it.closed }
                .filter { session -> session.spec.filters.all { it.isFeedFilter() } }
                .filter { session -> urlsOf(session.spec.target).none { it in held } }
                .forEach { session ->
                    served += session
                    val urls = urlsOf(session.spec.target)
                    if (urls.any { it in failing }) {
                        session.emit(
                            SubscriptionSignal.FetchCompleted(
                                outcomes = urls.associateWith { url ->
                                    if (url in failing) RelayOutcome.TimedOut else RelayOutcome.Eose
                                },
                                timedOut = true,
                            ),
                        )
                        return@forEach
                    }
                    urls.forEach { url ->
                        query(stores.getValue(url), session.spec.filters).forEach { event ->
                            session.emit(SubscriptionSignal.Event(url, event, isLive = false))
                        }
                        session.emit(SubscriptionSignal.Eose(url))
                    }
                    session.emit(
                        SubscriptionSignal.FetchCompleted(
                            outcomes = urls.associateWith { RelayOutcome.Eose },
                            timedOut = false,
                        ),
                    )
                }
        }

        private fun query(store: List<NostrEvent>, filters: List<NostrFilter>): List<NostrEvent> =
            filters.flatMap { filter ->
                store
                    .filter { event ->
                        (filter.kinds?.contains(event.kind) ?: true) &&
                            (filter.since?.let { event.createdAt >= it } ?: true) &&
                            (filter.until?.let { event.createdAt <= it } ?: true)
                    }
                    .sortedByDescending { it.createdAt }
                    .take(minOf(filter.limit ?: RELAY_DEFAULT_LIMIT, maxResponseSize ?: Int.MAX_VALUE))
            }.distinctBy { it.id }

        private fun NostrFilter.isFeedFilter(): Boolean =
            ids == null && eTags == null && qTags == null && rootEventTags == null && kinds?.contains(1) == true
    }

    private class Session(val spec: SubscriptionSpec) : SubscriptionSession {
        private val channel = Channel<SubscriptionSignal>(Channel.UNLIMITED)
        override val id: String = spec.id
        override val signals: Flow<SubscriptionSignal> = channel.receiveAsFlow()
        var closed = false

        fun emit(signal: SubscriptionSignal) {
            channel.trySend(signal)
        }

        override suspend fun update(filters: List<NostrFilter>, target: RelayTarget) = Unit

        override suspend fun close() {
            closed = true
        }
    }

    private fun event(id: String, createdAt: Long) = NostrEvent(
        id = id,
        pubkey = "author",
        createdAt = createdAt,
        kind = 1,
        tags = emptyList(),
        content = id,
        sig = "signature",
    )

    private companion object {
        const val RELAY_DEFAULT_LIMIT = 500
    }
}
