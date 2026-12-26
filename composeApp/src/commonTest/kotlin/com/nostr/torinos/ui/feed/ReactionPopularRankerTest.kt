package com.nostr.torinos.ui.feed

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.ui.feed.FeedViewModel.InitialFeedState
import com.nostr.torinos.ui.feed.FeedViewModel.UiState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/** docs/reaction-feed-design.md 第4版。 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReactionPopularRankerTest {
    private var now = 100_000L
    private val state = MutableStateFlow(UiState())
    private var loads = 0
    private var incomplete = false
    private var progress = WindowProgress(reached = 1)
    private var onLoad: () -> Unit = {}

    private fun note(id: String) =
        NostrEvent(id = id, pubkey = "p", createdAt = 1, kind = 1, tags = emptyList(), content = id, sig = "s")

    private fun ready(vararg ids: String) = UiState(
        events = ids.map(::note),
        isInitialLoad = false,
        initialFeedState = InitialFeedState.ContentReady,
        canLoadMore = true,
    )

    /** 並びは ID の順に決まるものとして、いつ決めるかだけを見る。 */
    private fun TestScope.ranker() = ReactionPopularRanker(
        scope = backgroundScope,
        state = state,
        rank = { s, _ -> s.events.map { it.id }.sorted() },
        isIncomplete = { incomplete },
        progress = { progress },
        loadThrough = { loads++; onLoad() },
        nowSeconds = { now },
    )

    private fun TestScope.quiet() {
        advanceTimeBy(ReactionPopularRanker.FIRST_WAIT_MILLIS + ReactionPopularRanker.FIRST_FRAME_MILLIS + ReactionPopularRanker.QUIET_MILLIS + 1)
        runCurrent()
    }

    @Test
    fun waitsForTheInitialLoadAndForNotesToSettle() = runTest {
        val ranker = ranker()
        ranker.start()
        advanceTimeBy(20_000)
        assertNull(ranker.ranking.value)

        // 最初に届いた分はすぐ出し、落ち着いたら一度だけ並べ直す。
        state.value = ready("b", "c", "d", "e", "f")
        runCurrent()
        assertEquals(5, ranker.ranking.value?.eventIds?.size)
        advanceTimeBy(300)
        state.value = ready("b", "c", "d", "e", "f", "a")
        advanceTimeBy(300)
        assertEquals(5, ranker.ranking.value?.eventIds?.size)
        quiet()
        assertEquals("a", ranker.ranking.value?.eventIds?.first())
        assertEquals(0, loads)
    }

    @Test
    fun loadsUntilEveryReachableRelayCoversTheWindow() = runTest {
        state.value = ready("a", "b", "c", "d", "e")
        progress = WindowProgress(idle = 2, reached = 1)
        onLoad = { progress = if (loads == 1) WindowProgress(idle = 1, reached = 2) else WindowProgress(reached = 3) }
        val ranker = ranker()
        ranker.start()
        runCurrent()
        // 仮の並びはすぐ出し、読み込み中とする。
        assertEquals(RankingStatus.Loading, ranker.ranking.value?.status)
        advanceTimeBy(2_000)
        assertEquals(2, loads)
        assertEquals(RankingStatus.Complete, ranker.ranking.value?.status)
    }

    @Test
    fun keepsLoadingWhenOnlyAFewArrivedInTime() = runTest {
        // 1件だけで、ほかのリレーは応答待ち。
        state.value = ready("b")
        progress = WindowProgress(fetching = 3, reached = 1)
        val ranker = ranker()
        ranker.start()
        advanceTimeBy(20_000)
        assertEquals(listOf("b"), ranker.ranking.value?.eventIds)
        assertEquals(RankingStatus.Loading, ranker.ranking.value?.status)

        // 遅れて届いたら、更新しなくても並びに入る。
        state.value = ready("b", "a")
        progress = WindowProgress(reached = 4)
        advanceTimeBy(ReactionPopularRanker.ROUND_MILLIS)
        runCurrent()
        assertEquals(listOf("a", "b"), ranker.ranking.value?.eventIds)
        assertEquals(RankingStatus.Complete, ranker.ranking.value?.status)
    }

    @Test
    fun givesUpAsPartialAndTriesAgainWhenReopened() = runTest {
        state.value = ready("a")
        progress = WindowProgress(fetching = 1)
        val ranker = ranker()
        ranker.start()
        advanceTimeBy(ReactionPopularRanker.ROUND_MILLIS * (ReactionPopularRanker.MAX_ROUNDS + 1))
        assertEquals(RankingStatus.Partial, ranker.ranking.value?.status)
        ranker.stop()

        progress = WindowProgress(reached = 1)
        ranker.start()
        quiet()
        assertEquals(RankingStatus.Complete, ranker.ranking.value?.status)
    }

    @Test
    fun keepsTheOrderUntilRefreshed() = runTest {
        state.value = ready("b")
        val ranker = ranker()
        ranker.start()
        quiet()
        val first = ranker.ranking.value

        state.value = ready("b", "a")
        advanceTimeBy(10_000)
        assertEquals(first, ranker.ranking.value)

        ranker.invalidate()
        state.value = ready("b", "a").copy(isRefreshing = true)
        advanceTimeBy(1_000)
        // 更新中は前の並びのまま。
        assertEquals(first, ranker.ranking.value)
        state.value = ready("b", "a")
        quiet()
        assertEquals(listOf("a", "b"), ranker.ranking.value?.eventIds)
        assertTrue(ranker.ranking.value!!.version > first!!.version)
    }

    @Test
    fun waitsLongerWhileNotesAreStillMissing() = runTest {
        state.value = ready("b")
        incomplete = true
        val ranker = ranker()
        ranker.start()
        advanceTimeBy(ReactionPopularRanker.FIRST_WAIT_MILLIS + ReactionPopularRanker.FIRST_FRAME_MILLIS + 1_000)
        // 1秒あいて届いた投稿も入れる。
        state.value = ready("b", "a")
        advanceTimeBy(1_000)
        assertEquals(listOf("b"), ranker.ranking.value?.eventIds)
        advanceTimeBy(ReactionPopularRanker.INCOMPLETE_QUIET_MILLIS)
        runCurrent()
        assertEquals(listOf("a", "b"), ranker.ranking.value?.eventIds)
    }

    @Test
    fun doesNotReorderWhileReadingBelowTheTop() = runTest {
        state.value = ready("b")
        val ranker = ranker()
        ranker.start()
        advanceTimeBy(ReactionPopularRanker.FIRST_WAIT_MILLIS + 1)
        ranker.setAtTop(false)
        state.value = ready("b", "a")
        advanceTimeBy(20_000)
        assertEquals(listOf("b"), ranker.ranking.value?.eventIds)

        ranker.setAtTop(true)
        runCurrent()
        assertEquals(listOf("a", "b"), ranker.ranking.value?.eventIds)
    }

    @Test
    fun reopeningKeepsTheOrderUntilItIsStale() = runTest {
        state.value = ready("b")
        val ranker = ranker()
        ranker.start()
        quiet()
        val first = ranker.ranking.value
        ranker.stop()
        state.value = ready("b", "a")

        ranker.start()
        quiet()
        assertEquals(first, ranker.ranking.value)
        ranker.stop()

        now += ReactionPopularRanker.STALE_SECONDS
        ranker.start()
        quiet()
        assertEquals(listOf("a", "b"), ranker.ranking.value?.eventIds)
    }

    @Test
    fun rebuildingTheHistoryClearsTheOrder() = runTest {
        state.value = ready("a")
        val ranker = ranker()
        ranker.start()
        quiet()
        state.value = UiState()
        runCurrent()
        assertNull(ranker.ranking.value)
        state.value = ready("c")
        quiet()
        assertEquals(listOf("c"), ranker.ranking.value?.eventIds)
    }

    @Test
    fun rankedStateShowsLoadingThenTheRankedNotesOnly() {
        val source = ready("a", "b", "c").copy(newPostCount = 3)
        val loading = source.rankedBy(null)
        assertTrue(loading.isInitialLoad && loading.events.isEmpty())

        val ranked = source.rankedBy(ReactionRanking(1, listOf("c", "gone", "a")))
        assertEquals(listOf("c", "a"), ranked.events.map { it.id })
        assertEquals(0, ranked.newPostCount)
        assertTrue(!ranked.canLoadMore)

        assertEquals(InitialFeedState.Empty, source.rankedBy(ReactionRanking(1, emptyList())).initialFeedState)
    }

    @Test
    fun historyNoticeShowsOnlyWhenTheWindowIsNotCovered() {
        val source = ready("a").copy(stalledRelayCount = 1, pendingGapCount = 1)
        fun shown(status: RankingStatus) = source.rankedBy(ReactionRanking(1, listOf("a"), status))
        // つながらないリレーがあっても、ほかでそろっていれば出さない。
        assertEquals(0, shown(RankingStatus.Complete).run { stalledRelayCount + pendingGapCount })
        // 読んでいる間は「読み込み中」なので、一覧の側で案内を出さない。
        assertTrue(shown(RankingStatus.Loading).isLoadingMore && source.rankedBy(null).isLoadingMore)
        assertEquals(1, shown(RankingStatus.Partial).stalledRelayCount)
        assertTrue(!shown(RankingStatus.Partial).isLoadingMore)
    }
}
