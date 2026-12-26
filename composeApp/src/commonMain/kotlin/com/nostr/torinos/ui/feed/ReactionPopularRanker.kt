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

internal enum class RankingStatus {
    /** 仮の並び。まだ読んでいる。 */
    Loading,
    /** つながるリレーから、数える期間の分がそろった。 */
    Complete,
    /** そろわないまま読むのをやめた。 */
    Partial,
}

/** 人気順の並び。[version] は並びが変わるたびに増える。 */
internal data class ReactionRanking(
    val version: Int,
    val eventIds: List<String>,
    val status: RankingStatus = RankingStatus.Complete,
)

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
 * 最初に届いた分ですぐに仮の並びを出し、直近 [WINDOW_SECONDS] 秒の分がそろったら並べ直す。
 * 決めた並びは更新・履歴の作り直し・時間が経ってからの開き直しまで変えない。
 * 読んでいる途中で動かないよう、出ている並びを入れ替えるのは一覧の先頭にいるときだけにする。
 */
internal class ReactionPopularRanker(
    private val scope: CoroutineScope,
    private val state: StateFlow<UiState>,
    private val rank: (state: UiState, since: Long) -> List<String>,
    /** 並べる投稿がまだ届ききっていない。 */
    private val isIncomplete: (UiState) -> Boolean,
    private val progress: (since: Long) -> WindowProgress,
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

    /**
     * 3時間分がそろうまで読んで並べる。時間内にそろわなければ、届いた分を出したまま続ける。
     * 途中の並びで決めてしまうと、更新するまで数件しか出ないままになる（実機で1件だけになった、2026-12-26）。
     */
    private suspend fun settle() {
        val since = nowSeconds() - WINDOW_SECONDS
        if (_ranking.value == null) {
            // ライブの1件だけが先に届くことがある。少なすぎる間は少し待ってから出す。
            withTimeoutOrNull(FIRST_WAIT_MILLIS) { state.first { rank(it, since).size >= MIN_FIRST_NOTES } }
            rank(state.value, since).takeIf { it.isNotEmpty() }?.let { firstIds ->
                publish(firstIds, RankingStatus.Loading)
                // まとめて読むと取り込みが重い。先に、仮の並びを画面に描かせる。
                delay(FIRST_FRAME_MILLIS)
            }
        }
        repeat(MAX_ROUNDS) { round ->
            withTimeoutOrNull(ROUND_MILLIS) {
                loadWindow(since)
                awaitQuiet(since)
            }
            val isLoaded = progress(since).isLoaded
            if (_ranking.value != null) atTop.first { it }
            val ids = rank(state.value, since)
            when {
                isLoaded -> {
                    isStale = false
                    rankedAt = nowSeconds()
                    publish(ids, RankingStatus.Complete)
                    return
                }
                // 読めるだけ読んだ。決め直しの印は残し、開き直したらまた読む。
                round == MAX_ROUNDS - 1 -> publish(ids, RankingStatus.Partial)
                // まだ何も届いていないのを「投稿がない」と見せない。
                ids.isNotEmpty() -> publish(ids, _ranking.value?.status ?: RankingStatus.Loading)
            }
        }
    }

    private fun publish(eventIds: List<String>, status: RankingStatus) {
        val current = _ranking.value
        // 並びが同じなら版を進めない。進めると一覧を先頭へ戻す。
        val nextVersion = if (current?.eventIds == eventIds) current.version else ++version
        _ranking.value = ReactionRanking(nextVersion, eventIds, status)
    }

    /** つながるリレーがすべて [since] まで届くまで、続きを頼む。 */
    private suspend fun loadWindow(since: Long) {
        var requested = 0
        while (true) {
            val current = progress(since)
            if (current.isLoaded) return
            if (current.idle > 0 && requested < MAX_REQUESTS_PER_ROUND) {
                requested++
                loadThrough(since)
            }
            delay(PROGRESS_CHECK_MILLIS)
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
        /** 1回の待ち時間。そろわなければ、届いた分で並べ直して続ける。 */
        const val ROUND_MILLIS = 6_000L
        const val MAX_ROUNDS = 10
        const val MAX_REQUESTS_PER_ROUND = 20
        const val PROGRESS_CHECK_MILLIS = 100L
        const val MIN_FIRST_NOTES = 5
        const val FIRST_WAIT_MILLIS = 1_500L
        const val FIRST_FRAME_MILLIS = 400L
        const val QUIET_MILLIS = 300L
        const val INCOMPLETE_QUIET_MILLIS = 1_500L
    }
}

/**
 * 人気順の一覧に出す状態。並びが決まるまでは読み込み中として見せる。
 * 続きの読み込みと新着の案内は新着順のものなので出さない。取得できていない履歴の案内は、つながるリレーから
 * 期間の分がそろっていれば出さない（つながらないリレーが1つあるだけで、いつも出てしまうため）。
 */
internal fun UiState.rankedBy(ranking: ReactionRanking?): UiState {
    val isComplete = ranking?.status == RankingStatus.Complete
    val base = copy(
        newPostCount = 0,
        canLoadMore = false,
        isLoadingMore = ranking == null || ranking.status == RankingStatus.Loading,
        stalledRelayCount = if (isComplete) 0 else stalledRelayCount,
        awaitingAuthRelayCount = if (isComplete) 0 else awaitingAuthRelayCount,
        pendingGapCount = if (isComplete) 0 else pendingGapCount,
        coverageGapCount = if (isComplete) 0 else coverageGapCount,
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
