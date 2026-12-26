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
    private val since get() = now - ReactionPopularRanker.WINDOW_SECONDS
    private val state = MutableStateFlow(UiState())
    private var loads = 0
    private var incomplete = false
    private var onLoad: () -> Unit = {}

    private fun note(id: String) =
        NostrEvent(id = id, pubkey = "p", createdAt = 1, kind = 1, tags = emptyList(), content = id, sig = "s")

    private fun ready(vararg ids: String, through: Long? = since) = UiState(
        events = ids.map(::note),
        isInitialLoad = false,
        initialFeedState = InitialFeedState.ContentReady,
        canLoadMore = true,
        historyRevealedThrough = through,
    )

    /** 並びは ID の順に決まるものとして、いつ決めるかだけを見る。 */
    private fun TestScope.ranker() = ReactionPopularRanker(
        scope = backgroundScope,
        state = state,
        rank = { s, _ -> s.events.map { it.id }.sorted() },
        isIncomplete = { incomplete },
        loadThrough = { loads++; onLoad() },
        nowSeconds = { now },
    )

    private fun TestScope.quiet() {
        advanceTimeBy(ReactionPopularRanker.FIRST_FRAME_MILLIS + ReactionPopularRanker.QUIET_MILLIS + 1)
        runCurrent()
    }

    @Test
    fun waitsForTheInitialLoadAndForNotesToSettle() = runTest {
        val ranker = ranker()
        ranker.start()
        advanceTimeBy(20_000)
        assertNull(ranker.ranking.value)

        // 最初に届いた分はすぐ出し、落ち着いたら一度だけ並べ直す。
        state.value = ready("b")
        runCurrent()
        assertEquals(listOf("b"), ranker.ranking.value?.eventIds)
        advanceTimeBy(300)
        state.value = ready("b", "a")
        advanceTimeBy(300)
        assertEquals(listOf("b"), ranker.ranking.value?.eventIds)
        quiet()
        assertEquals(listOf("a", "b"), ranker.ranking.value?.eventIds)
        assertEquals(0, loads)
    }

    @Test
    fun loadsOlderPagesUntilTheWindowIsCovered() = runTest {
        state.value = ready("a", through = since + 200)
        onLoad = {
            val s = state.value
            state.value = s.copy(
                historyRevealedThrough = s.historyRevealedThrough!! - 100,
                historyRequestGeneration = s.historyRequestGeneration + 1,
            )
        }
        val ranker = ranker()
        ranker.start()
        runCurrent()
        quiet()
        assertEquals(2, loads)
        assertEquals(listOf("a"), ranker.ranking.value?.eventIds)
    }

    @Test
    fun ranksWhatArrivedWhenARelayNeverAnswers() = runTest {
        state.value = ready("a", through = since + 200).copy(isLoadingMore = true)
        val ranker = ranker()
        ranker.start()
        runCurrent()
        state.value = ready("a", "b", through = since + 200).copy(isLoadingMore = true)
        advanceTimeBy(ReactionPopularRanker.FIRST_FRAME_MILLIS + ReactionPopularRanker.MAX_SETTLE_MILLIS - 1)
        assertEquals(listOf("a"), ranker.ranking.value?.eventIds)
        advanceTimeBy(2)
        runCurrent()
        assertEquals(listOf("a", "b"), ranker.ranking.value?.eventIds)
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
        quiet()
        advanceTimeBy(700)
        // 0.7秒以上あいて届いた投稿も入れる。
        state.value = ready("b", "a")
        advanceTimeBy(700)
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
        runCurrent()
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
}
