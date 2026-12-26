package com.nostr.torinos.ui.feed

import com.nostr.torinos.ui.feed.FeedViewModel.InitialFeedState
import com.nostr.torinos.ui.feed.FeedViewModel.UiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** 反応タブの並べ方（docs/reaction-feed-design.md 第4版）。 */
internal enum class ReactionFeedOrder(val label: String) {
    /** 直近3時間に反応した人の多い順。 */
    Popular("人気順"),
    /** 最後に反応した時刻の新しい順。 */
    Latest("新着順"),
}

/** 人気順で決めた並び。[version] は決め直すたびに増える。 */
internal data class ReactionRanking(val version: Int, val eventIds: List<String>)

/** 反応した人が1人以上いる投稿を、人数の多い順、同数なら最後の反応が新しい順、それも同じなら ID の順に並べる。 */
internal fun rankByReactors(eventIds: List<String>, tallyOf: (String) -> ReactorTally): List<String> =
    eventIds.map { it to tallyOf(it) }
        .filter { (_, tally) -> tally.count > 0 }
        .sortedWith(
            compareByDescending<Pair<String, ReactorTally>> { it.second.count }
                .thenByDescending { it.second.latestAt }
                .thenBy { it.first },
        )
        .map { it.first }

/**
 * 反応タブの人気順の並びを決める（docs/reaction-feed-design.md 第4版）。取得は新着順と同じ [FeedController] に任せ、
 * 最初に届いた分ですぐに仮の並びを出し、直近 [WINDOW_SECONDS] 秒の分がそろったら一度だけ並べ直す。
 * 決めた並びは更新・履歴の作り直し・時間が経ってからの開き直しまで変えない。
 * 読んでいる途中で動かないよう、出ている並びを入れ替えるのは一覧の先頭にいるときだけにする。
 */
internal class ReactionPopularRanker(
    private val scope: CoroutineScope,
    private val state: StateFlow<UiState>,
    private val rank: (state: UiState, since: Long) -> List<String>,
    /** 並べる投稿がまだ届ききっていない。 */
    private val isIncomplete: (UiState) -> Boolean,
    private val loadThrough: (since: Long) -> Unit,
    private val nowSeconds: () -> Long,
) {
    private val _ranking = MutableStateFlow<ReactionRanking?>(null)
    /** 並びが決まるまでは null。 */
    val ranking: StateFlow<ReactionRanking?> = _ranking.asStateFlow()

    private val requests = MutableStateFlow(0)
    private val atTop = MutableStateFlow(true)
    private var job: Job? = null
    private var isStale = true
    private var rankedAt = 0L
    private var version = 0

    private data class Phase(val isInitialLoad: Boolean, val isRefreshing: Boolean, val request: Int)

    fun start() {
        if (job?.isActive == true) return
        if (nowSeconds() - rankedAt >= STALE_SECONDS || state.value.hasNewerStoredEvents) isStale = true
        job = scope.launch {
            combine(state, requests) { s, request -> Phase(s.isInitialLoad, s.isRefreshing, request) }
                .distinctUntilChanged()
                .collectLatest { phase ->
                    when {
                        phase.isInitialLoad -> {
                            isStale = true
                            _ranking.value = null
                        }
                        phase.isRefreshing -> isStale = true
                        isStale -> settle()
                    }
                }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    fun setAtTop(value: Boolean) {
        atTop.value = value
    }

    /** 次に並べられるときに、並びを決め直す。 */
    fun invalidate() {
        isStale = true
        requests.value++
    }

    private suspend fun settle() {
        val since = nowSeconds() - WINDOW_SECONDS
        if (_ranking.value == null) {
            rank(state.value, since).takeIf { it.isNotEmpty() }?.let { firstIds ->
                publish(firstIds)
                // まとめて読むと取り込みが重い。先に、仮の並びを画面に描かせる。
                delay(FIRST_FRAME_MILLIS)
            }
        }
        // 応答しないリレーがあっても、届いた分で並べる。
        withTimeoutOrNull(MAX_SETTLE_MILLIS) {
            loadWindow(since)
            awaitQuiet(since)
        }
        if (_ranking.value != null) atTop.first { it }
        isStale = false
        rankedAt = nowSeconds()
        val ids = rank(state.value, since)
        if (ids != _ranking.value?.eventIds) publish(ids)
    }

    private fun publish(eventIds: List<String>) {
        _ranking.value = ReactionRanking(++version, eventIds)
    }

    private data class LoadStep(
        val isLoading: Boolean,
        val isComplete: Boolean,
        val generation: Int,
        val revealedThrough: Long?,
    )

    /** 一覧が [since] より前に届くまで、続きを読む。 */
    private suspend fun loadWindow(since: Long) {
        var requested = 0
        state.map { s ->
            LoadStep(
                isLoading = s.isLoadingMore,
                // 保持済みの古い投稿があるなら、一覧に載せられる件数まで読み終えている。
                isComplete = !s.canLoadMore || s.hasOlderStoredEvents ||
                    (s.historyRevealedThrough != null && s.historyRevealedThrough <= since),
                generation = s.historyRequestGeneration,
                revealedThrough = s.historyRevealedThrough,
            )
        }.distinctUntilChanged().first { step ->
            when {
                step.isComplete || (!step.isLoading && requested >= MAX_PAGES) -> true
                step.isLoading -> false
                else -> {
                    requested++
                    loadThrough(since)
                    false
                }
            }
        }
    }

    /** 反応先の投稿はあとから届くので、並びがしばらく変わらなくなるまで待つ。どのリレーにも無い投稿もあるので、待ち切りはしない。 */
    @OptIn(FlowPreview::class)
    private suspend fun awaitQuiet(since: Long) {
        state.map { rank(it, since) to isIncomplete(it) }
            .distinctUntilChanged()
            .debounce { (_, incomplete) -> if (incomplete) INCOMPLETE_QUIET_MILLIS else QUIET_MILLIS }
            .first()
    }

    companion object {
        const val WINDOW_SECONDS = 3 * 60 * 60L
        /** 開き直したとき、これより前に決めた並びは決め直す。 */
        const val STALE_SECONDS = 10 * 60L
        const val MAX_PAGES = 10
        const val FIRST_FRAME_MILLIS = 400L
        const val QUIET_MILLIS = 300L
        const val INCOMPLETE_QUIET_MILLIS = 1_500L
        const val MAX_SETTLE_MILLIS = 10_000L
    }
}

/**
 * 人気順の一覧に出す状態。並びが決まるまでは読み込み中として見せる。
 * 続きの読み込みと新着の案内は新着順のものなので出さない。
 */
internal fun UiState.rankedBy(ranking: ReactionRanking?): UiState {
    val base = copy(
        newPostCount = 0,
        canLoadMore = false,
        isLoadingMore = false,
        requiresExplicitLoadMore = false,
        hasOlderStoredEvents = false,
        hasNewerStoredEvents = false,
    )
    if (ranking == null) {
        return base.copy(events = emptyList(), isInitialLoad = true, initialFeedState = InitialFeedState.Loading)
    }
    val byId = events.associateBy { it.id }
    val ranked = ranking.eventIds.mapNotNull(byId::get)
    return base.copy(
        events = ranked,
        initialFeedState = if (ranked.isEmpty() && initialFeedState == InitialFeedState.ContentReady) {
            InitialFeedState.Empty
        } else {
            initialFeedState
        },
    )
}
