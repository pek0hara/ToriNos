package com.nostr.torinos.ui.components

import com.nostr.torinos.model.*

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.border
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.layout.offset
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import com.nostr.torinos.crypto.isWebPlatform
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.ReactionOption
import com.nostr.torinos.account.LocalAccountSession
import com.nostr.torinos.network.DisplayPreferencesStore
import com.nostr.torinos.ui.feed.FeedViewModel
import androidx.compose.runtime.collectAsState
import com.nostr.torinos.util.StartupTrace
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NoteTimeline(
    state: FeedViewModel.UiState,
    ownPubkey: String?,
    onUserClick: (String) -> Unit,
    onLoadMore: () -> Unit,
    onLoadMoreExplicitly: () -> Unit = onLoadMore,
    onLoadNewerStored: () -> Unit = {},
    onRetryHistory: () -> Unit = {},
    onResetHistory: () -> Unit = {},
    onLike: (eventId: String, authorPubkey: String) -> Unit,
    onUnlike: (eventId: String) -> Unit,
    onEmojiReact: (eventId: String, authorPubkey: String, option: ReactionOption) -> Unit,
    onEmojiUnreact: (eventId: String, option: ReactionOption) -> Unit,
    onDelete: (eventId: String) -> Unit,
    modifier: Modifier = Modifier,
    onReply: ((event: NostrEvent, preview: String) -> Unit)? = null,
    onOpenReplies: (eventId: String) -> Unit = {},
    onOpenLikes: (eventId: String) -> Unit = {},
    onOpenReposts: (eventId: String) -> Unit = {},
    onRefreshReactions: ((eventId: String) -> Unit)? = null,
    onRepost: (NostrEvent) -> Unit,
    onUnrepost: (eventId: String) -> Unit,
    onReport: (event: NostrEvent, reason: String, detail: String) -> Unit,
    onHashtagClick: ((tag: String) -> Unit)? = null,
    emptyText: String = "ポストがありません",
    scrollToTopRequest: Int = 0,
    resetToTopRequest: Int = 0,
    /** 投稿したばかりの投稿を見える位置まで出す（届くまで待つ）。 */
    showPostRequest: com.nostr.torinos.ui.feed.ShowPostRequest? = null,
    /**
     * 最初に見せる投稿（当時のタイムライン。docs/timeline-at-post-design.md T4）。[stageInitialEvents] のとき、
     * この投稿が一覧に入るまでスケルトンのまま待ち、入ったらその位置で一覧を出す。
     */
    initialPostId: String? = null,
    /** [initialPostId] を探す読み込みが終わった（届かないとわかった）。待つのをやめて先頭から出す。 */
    initialPostSearchDone: Boolean = true,
    listState: LazyListState? = null,
    isRefreshing: Boolean = false,
    onRefresh: (() -> Unit)? = null,
    emptyStateDelayMillis: Long = 0L,
    eventEnterFadeMillis: Int = 0,
    stageInitialEvents: Boolean = false,
    initialEventQuietMillis: Long = 200L,
    initialEventMaxWaitMillis: Long = 500L,
    header: LazyListScope.() -> Unit = {},
    onAtTopChanged: (Boolean) -> Unit = {},
    // 状態の受け手(ViewModel)が替わったとき、リストが使い回されていても現在の先頭判定を渡し直すためのキー。
    atTopReportKey: Any? = null,
    /**
     * リストに重ねて描かれるトップバーの見えている割合（0〜1）。スクロール中に毎フレーム変わるため、
     * コンポーズ中には読まず、配置・描画のラムダの中でだけ読む。
     */
    topOverlayVisibility: () -> Float = { 1f },
    /** リストに重ねて描かれるバーの分の余白。上側は[topOverlayVisibility]の割合だけ見えている。 */
    contentPadding: PaddingValues = PaddingValues(),
    /** 起動からの表示時間を計るときの名前。ホームのフィードだけに付ける。 */
    startupTraceName: String? = null,
) {
    val muteStore = LocalAccountSession.current?.muteStore
    val mutedPubkeys = muteStore?.mutedPubkeys?.collectAsState()?.value.orEmpty()
    val timelineListState = listState ?: rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
    val coroutineScope = rememberCoroutineScope()

    // listStateは呼び出し元(FeedScreen)でviewModelの切り替えをまたいで使い回されるため、
    // このeffect自体はtimelineListStateにしか依存させず、常に最新のonAtTopChangedを
    // rememberUpdatedStateで読む。ここをキーに含めて再起動する形にすると、
    // 新しいラムダは再コンポーズのたびに新しいインスタンスとして生成されるため、
    // viewModelが変わっていなくても毎回購読し直してしまう。
    val currentOnAtTopChanged = rememberUpdatedState(onAtTopChanged)
    LaunchedEffect(timelineListState, atTopReportKey) {
        snapshotFlow {
            timelineListState.firstVisibleItemIndex == 0 && timelineListState.firstVisibleItemScrollOffset == 0
        }
            .distinctUntilChanged()
            .collect { atTop -> currentOnAtTopChanged.value(atTop) }
    }
    // 先頭で届いた新着も数えられている。一覧が動かず、その投稿が見えているなら数を消す。
    val currentNewPostCount = rememberUpdatedState(state.newPostCount)
    LaunchedEffect(timelineListState, atTopReportKey) {
        snapshotFlow { currentNewPostCount.value > 0 && timelineListState.isShowingTop() }
            .collectLatest { seen ->
                if (!seen) return@collectLatest
                // 投稿が並び、位置が決まるのを待つ。上に隠れたのなら、この間に取り消される。
                delay(NewPostsSeenDelayMillis)
                currentOnAtTopChanged.value(true)
            }
    }
    var handledScrollToTopRequest by rememberSaveable {
        mutableStateOf(scrollToTopRequest)
    }
    var isEmptyMessageVisible by remember(emptyStateDelayMillis) {
        mutableStateOf(emptyStateDelayMillis <= 0L)
    }
    val initialReveal = remember(resetToTopRequest, stageInitialEvents) {
        InitialEventReveal(staged = stageInitialEvents)
    }
    var hasInitialEventBatchStarted by remember(resetToTopRequest, stageInitialEvents) {
        mutableStateOf(false)
    }
    var initialEventRevealRequest by remember(resetToTopRequest, stageInitialEvents) {
        mutableIntStateOf(0)
    }

    LaunchedEffect(state.isInitialLoad, state.events.isEmpty(), emptyStateDelayMillis) {
        if (emptyStateDelayMillis <= 0L) {
            isEmptyMessageVisible = true
            return@LaunchedEffect
        }
        if (state.isInitialLoad || state.events.isNotEmpty()) {
            isEmptyMessageVisible = false
            return@LaunchedEffect
        }
        isEmptyMessageVisible = false
        delay(emptyStateDelayMillis)
        isEmptyMessageVisible = true
    }

    LaunchedEffect(
        state.initialFeedState,
        state.events.isEmpty(),
        resetToTopRequest,
        stageInitialEvents,
    ) {
        if (
            !stageInitialEvents ||
            initialReveal.isContentComposed ||
            state.initialFeedState == FeedViewModel.InitialFeedState.Loading ||
            state.events.isNotEmpty()
        ) {
            return@LaunchedEffect
        }
        if (state.initialFeedState == FeedViewModel.InitialFeedState.Empty) {
            delay(emptyStateDelayMillis)
        }
        initialReveal.showNow()
    }

    LaunchedEffect(
        state.events.size,
        state.events.firstOrNull()?.id,
        resetToTopRequest,
        stageInitialEvents,
    ) {
        if (!stageInitialEvents || initialReveal.isContentComposed || state.events.isEmpty()) {
            return@LaunchedEffect
        }
        hasInitialEventBatchStarted = true
        delay(initialEventQuietMillis)
        startupTraceName?.let { StartupTrace.mark("$it.revealRequest") { "quiet events=${state.events.size}" } }
        initialEventRevealRequest++
    }

    LaunchedEffect(
        hasInitialEventBatchStarted,
        resetToTopRequest,
        stageInitialEvents,
    ) {
        if (!stageInitialEvents || !hasInitialEventBatchStarted || initialReveal.isContentComposed) {
            return@LaunchedEffect
        }
        delay(initialEventMaxWaitMillis)
        if (!initialReveal.isContentComposed) {
            startupTraceName?.let { StartupTrace.mark("$it.revealRequest") { "maxWait events=${state.events.size}" } }
            initialEventRevealRequest++
        }
    }

    // 最初に見せる投稿（docs/timeline-at-post-design.md T4）。済んだら戻ってきたときにまた動かさない。
    var isInitialPostHandled by rememberSaveable(initialPostId) { mutableStateOf(initialPostId == null) }
    val initialPostIndex = if (initialPostId == null || isInitialPostHandled) {
        -1
    } else {
        state.events.indexOfFirst { it.id == initialPostId }
    }
    var isInitialPostHoldExpired by remember(initialPostId) { mutableStateOf(false) }
    LaunchedEffect(initialPostId) {
        if (initialPostId == null) return@LaunchedEffect
        delay(InitialPostHoldMillis)
        isInitialPostHoldExpired = true
    }
    // 対象が届くまで一覧を出さない。先頭を見せてから飛ぶと、飛ぶまでの時差が見える。
    val holdsRevealForInitialPost = stageInitialEvents &&
        !isInitialPostHandled &&
        initialPostIndex < 0 &&
        !initialPostSearchDone &&
        !isInitialPostHoldExpired
    val currentEventsForScroll = rememberUpdatedState(state)
    // 対象へ飛んだあと、しばらく対象を先頭に保つ。
    var followsInitialPost by remember(initialPostId) { mutableStateOf(false) }
    suspend fun scrollToPostIndex(index: Int) {
        // 一覧の頭の「新しい履歴を表示」の分をずらす。
        val target = index + if (currentEventsForScroll.value.hasNewerStoredEvents) 1 else 0
        // 行を足した直後は前の行数で丸められるので、配置に行数が出るまで待つ。
        kotlinx.coroutines.withTimeoutOrNull(1_000L) {
            snapshotFlow { timelineListState.layoutInfo.totalItemsCount }.first { it > target }
        }
        // 行数は配置の途中で届くので、配置を終えてから動かす（配置の中で動かすと例外になる）。
        withFrameNanos { }
        timelineListState.scrollToItem(target)
        followsInitialPost = true
    }

    LaunchedEffect(initialEventRevealRequest, resetToTopRequest, stageInitialEvents, holdsRevealForInitialPost) {
        if (!stageInitialEvents || initialEventRevealRequest <= 0 || holdsRevealForInitialPost) return@LaunchedEffect
        // 合図の重複や、スクロールがユーザー操作で打ち切られても、表示は必ず完了させる。
        initialReveal.reveal {
            withFrameNanos { }
            startupTraceName?.let { StartupTrace.mark("$it.composedFrame") }
            val postIndex = if (isInitialPostHandled) {
                -1
            } else {
                currentEventsForScroll.value.events.indexOfFirst { it.id == initialPostId }
            }
            if (postIndex >= 0) {
                isInitialPostHandled = true
                scrollToPostIndex(postIndex)
            } else {
                timelineListState.scrollToItem(0)
            }
            startupTraceName?.let { StartupTrace.mark("$it.scrolledToTop") }
        }
    }

    if (startupTraceName != null) {
        // 投稿が画面に描かれた最初のフレーム。段階表示の待ちを含む、利用者から見た表示時刻。
        LaunchedEffect(initialReveal.isContentVisible, state.events.isEmpty()) {
            if (!initialReveal.isContentVisible || state.events.isEmpty()) return@LaunchedEffect
            withFrameNanos { }
            StartupTrace.mark("$startupTraceName.firstFrameWithEvents") {
                "events=${state.events.size} visibleItems=${timelineListState.layoutInfo.visibleItemsInfo.size}"
            }
        }
    }

    LaunchedEffect(
        timelineListState,
        state.canLoadMore,
        state.hasOlderStoredEvents,
        state.requiresExplicitLoadMore,
        state.isLoadingMore,
        state.historyRequestGeneration,
        state.events.size,
    ) {
        if ((!state.canLoadMore && !state.hasOlderStoredEvents) || state.isLoadingMore ||
            state.requiresExplicitLoadMore) return@LaunchedEffect

        snapshotFlow {
            val layoutInfo = timelineListState.layoutInfo
            val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            lastVisible >= layoutInfo.totalItemsCount - LoadMoreAheadCount
        }
            .distinctUntilChanged()
            .filter { it }
            .collect { onLoadMore() }
    }

    val prefetchPlatformContext = LocalPlatformContext.current
    val prefetchedImageUrls = remember { mutableSetOf<String>() }
    LaunchedEffect(timelineListState, state.events) {
        snapshotFlow {
            timelineListState.layoutInfo.visibleItemsInfo.lastOrNull()?.key as? String
        }
            .distinctUntilChanged()
            .collect { lastVisibleEventId ->
                if (!DisplayPreferencesStore.showImagePreviews.value) return@collect
                val lastIndex = lastVisibleEventId
                    ?.let { id -> state.events.indexOfFirst { it.id == id } }
                    ?.takeIf { it >= 0 }
                    ?: return@collect
                val imageLoader = SingletonImageLoader.get(prefetchPlatformContext)
                prefetchCandidateEvents(state.events, lastIndex, ImagePrefetchAheadCount).forEach { event ->
                    val images = state.parsedContents[event.id]?.images ?: return@forEach
                    val request = firstImagePreviewRequest(prefetchPlatformContext, images) ?: return@forEach
                    if (prefetchedImageUrls.add(request.data.toString())) {
                        imageLoader.enqueue(request)
                        // セッションが長く続いてもSet自体が際限なく肥大化しないよう上限で古い記録から破棄する。
                        while (prefetchedImageUrls.size > PrefetchedImageUrlCacheLimit) {
                            prefetchedImageUrls.remove(prefetchedImageUrls.first())
                        }
                    }
                }
            }
    }

    var isScrollSettled by remember { mutableStateOf(!timelineListState.isScrollInProgress) }
    LaunchedEffect(timelineListState) {
        snapshotFlow { timelineListState.isScrollInProgress }
            .collectLatest { scrolling ->
                if (scrolling) {
                    isScrollSettled = false
                } else {
                    delay(ScrollSettleDebounceMillis)
                    isScrollSettled = true
                }
            }
    }

    LaunchedEffect(scrollToTopRequest) {
        if (scrollToTopRequest > handledScrollToTopRequest) {
            handledScrollToTopRequest = scrollToTopRequest
            timelineListState.animateScrollToItem(0)
        }
    }

    // 一覧を作ったときにすでにあった要求は扱わない（戻ってきたときに動かない）。
    var handledShowPostRequest by rememberSaveable { mutableStateOf(showPostRequest?.sequence ?: 0) }
    val currentState = rememberUpdatedState(state)
    val currentReveal = rememberUpdatedState(initialReveal)
    LaunchedEffect(showPostRequest) {
        val request = showPostRequest ?: return@LaunchedEffect
        if (request.sequence <= handledShowPostRequest) return@LaunchedEffect
        handledShowPostRequest = request.sequence
        // 投稿を表示するまで待つ。スケルトンだけの一覧を動かすと、そこで止まって対象の投稿まで届かず、
        // 消えていくスケルトンの絵が投稿の後ろに残ることがある（docs/timeline-at-post-design.md T4）。
        snapshotFlow { currentReveal.value.isContentVisible }.first { it }
        // 先頭へ戻ると、読んでいる間に止めていた新着が一覧に出る。自分の投稿はその中に入る。
        timelineListState.animateScrollToItem(0)
        val index = kotlinx.coroutines.withTimeoutOrNull(ShowPostWaitMillis) {
            snapshotFlow { currentState.value.events.indexOfFirst { it.id == request.eventId } }.first { it >= 0 }
        } ?: return@LaunchedEffect
        // 一覧の頭の「新しい履歴を表示」の分をずらす。
        val leading = if (currentState.value.hasNewerStoredEvents) 1 else 0
        timelineListState.animateScrollToItem(index + leading)
    }

    // 対象が届く前に一覧を出したとき（待ちきれなかった・段階表示でない）は、届いたところで飛ぶ。
    LaunchedEffect(initialPostId) {
        if (initialPostId == null || isInitialPostHandled) return@LaunchedEffect
        snapshotFlow { currentReveal.value.isContentVisible }.first { it }
        if (isInitialPostHandled) return@LaunchedEffect
        val index = kotlinx.coroutines.withTimeoutOrNull(ShowPostWaitMillis) {
            snapshotFlow { currentState.value.events.indexOfFirst { it.id == initialPostId } }.first { it >= 0 }
        }
        if (isInitialPostHandled) return@LaunchedEffect
        isInitialPostHandled = true
        if (index != null) scrollToPostIndex(index)
    }

    // 対象が一覧の末尾近くだと先頭まで上げられず、手前で止まる（上の分が先に届いたとき。2026-12-12 iPhone 実機で
    // 3行ずれた）。下の投稿が届くたびに対象へ寄せ直す。利用者が一覧を動かしたら、そこでやめる。
    LaunchedEffect(followsInitialPost) {
        if (!followsInitialPost) return@LaunchedEffect
        val postId = initialPostId ?: return@LaunchedEffect
        val follow = launch {
            snapshotFlow {
                val index = currentEventsForScroll.value.events.indexOfFirst { it.id == postId }
                val row = if (index < 0) -1 else index + if (currentEventsForScroll.value.hasNewerStoredEvents) 1 else 0
                row to timelineListState.layoutInfo.totalItemsCount
            }.collect { (row, total) ->
                if (row < 0 || total <= row || timelineListState.firstVisibleItemIndex == row) return@collect
                // 行数は配置の途中で届くので、配置を終えてから動かす。
                withFrameNanos { }
                timelineListState.scrollToItem(row)
            }
        }
        kotlinx.coroutines.withTimeoutOrNull(InitialPostFollowMillis) {
            timelineListState.interactionSource.interactions
                .first { it is androidx.compose.foundation.interaction.DragInteraction.Start }
        }
        follow.cancel()
        followsInitialPost = false
    }

    LaunchedEffect(resetToTopRequest) {
        if (resetToTopRequest > 0) {
            timelineListState.scrollToItem(0)
        }
    }

    // Rebuilt every composition but held in one State, so items keep the same lambdas (see NoteListActions).
    val actions = rememberUpdatedState(
        NoteListActions(
            onUserClick = onUserClick,
            onLike = onLike,
            onUnlike = onUnlike,
            onEmojiReact = onEmojiReact,
            onEmojiUnreact = onEmojiUnreact,
            onDelete = onDelete,
            onReply = onReply,
            onOpenReplies = onOpenReplies,
            onOpenLikes = onOpenLikes,
            onOpenReposts = onOpenReposts,
            onRefreshReactions = onRefreshReactions,
            onRepost = onRepost,
            onUnrepost = onUnrepost,
            onReport = onReport,
            onHashtagClick = onHashtagClick,
            onMuteUser = { muteStore?.mute(it) },
            onUnmuteUser = { muteStore?.unmute(it) },
        ),
    )

    @Composable
    fun TimelineList(listModifier: Modifier) {
        val presentedState = when {
            !initialReveal.isContentComposed -> state.copy(
                events = emptyList(),
                isInitialLoad = true,
                initialFeedState = FeedViewModel.InitialFeedState.Loading,
            )
            stageInitialEvents &&
                state.events.isEmpty() &&
                state.initialFeedState == FeedViewModel.InitialFeedState.Empty &&
                !isEmptyMessageVisible -> state.copy(
                    isInitialLoad = true,
                    initialFeedState = FeedViewModel.InitialFeedState.Slow,
                )
            else -> state
        }
        // 点滅は読み込み中の間だけ、一覧に1つだけ動かす。
        val showsSkeleton = timelinePlaceholder(
            hasEvents = presentedState.events.isNotEmpty(),
            initialFeedState = presentedState.initialFeedState,
        ) == TimelinePlaceholder.Skeleton
        val skeletonPulse = if (showsSkeleton) rememberSkeletonPulse() else null
        androidx.compose.runtime.CompositionLocalProvider(com.nostr.torinos.ui.article.LocalMatometrSelectionEnabled provides true) {
        LazyColumn(
            state = timelineListState,
            modifier = listModifier,
            contentPadding = contentPadding,
        ) {
            header()
            if (state.hasNewerStoredEvents) {
                item(key = "feed-newer-stored") {
                    TextButton(onClick = onLoadNewerStored) { Text("新しい履歴を表示") }
                }
            }

            noteListItems(
                state = presentedState,
                skeletonPulse = skeletonPulse,
                ownPubkey = ownPubkey,
                actions = actions,
                mutedPubkeys = mutedPubkeys,
                emptyText = emptyText,
                emptyContent = {
                    AnimatedVisibility(
                        visible = isEmptyMessageVisible,
                        enter = fadeIn(),
                    ) {
                        EmptyTimelineMessage(emptyText)
                    }
                },
                eventContentVisible = initialReveal.isContentVisible,
                eventEnterFadeMillis = eventEnterFadeMillis,
                deferWebViewLoad = !isScrollSettled,
            )
            if (state.requiresExplicitLoadMore && (state.canLoadMore || state.hasOlderStoredEvents)) {
                item(key = "feed-explicit-more") {
                    TextButton(onClick = onLoadMoreExplicitly) { Text("さらに読み込む") }
                }
            }
            // 読み込み中は進捗表示だけにする。取得が終われば解消することが多く、先に出すと止まって見える。
            if (!state.isLoadingMore && (state.storageFailure || state.localHistoryLimitReached ||
                    state.stalledRelayCount > 0 || state.pendingGapCount > 0 || state.coverageGapCount > 0)) {
                item(key = "feed-history-status") {
                    androidx.compose.foundation.layout.Column(Modifier.padding(16.dp)) {
                        if (state.storageFailure) Text("履歴を保存できませんでした")
                        if (state.localHistoryLimitReached) Text("端末で保持できる履歴の上限に達しました")
                        if (state.awaitingAuthRelayCount > 0) Text("認証待ちのリレーがあります")
                        if (state.stalledRelayCount > state.awaitingAuthRelayCount || state.pendingGapCount > 0)
                            Text("一部の履歴を取得できていません")
                        if (state.coverageGapCount > 0) Text("同じ時刻の投稿に未取得の範囲があります")
                        if (state.storageFailure || state.stalledRelayCount > state.awaitingAuthRelayCount ||
                            state.pendingGapCount > 0) {
                            // 保持上限は過去方向の取得だけを止める。離れていた間の差分の取り直しは上限中でもできる。
                            TextButton(
                                onClick = onRetryHistory,
                                enabled = !state.localHistoryLimitReached || state.pendingGapCount > 0,
                            ) { Text("再試行") }
                        }
                        if (state.localHistoryLimitReached) {
                            TextButton(onClick = onResetHistory) { Text("履歴をリセット") }
                        }
                    }
                }
            }
        }
    }

    }

    // 重ねて描かれたバーのうち、いま見えている下端。インジケーターやボタンはその下に出す。
    // 値は配置時に読み、スクロール中にこの画面を再コンポーズしない。
    val topPadding = contentPadding.calculateTopPadding()
    fun Density.visibleTopInsetPx(extra: Dp = 0.dp): Int =
        (topPadding * topOverlayVisibility().coerceIn(0f, 1f) + extra).roundToPx()
    // ボタンを出すかどうかは、見える／見えないが切り替わったときだけ再コンポーズする。
    val isTopOverlayVisible by remember(topOverlayVisibility) {
        derivedStateOf { topOverlayVisibility() > 0f }
    }
    Box(modifier = modifier) {
        // ブラウザではプルで更新が動かないため、Web 版では付けない。
        if (onRefresh != null && !isWebPlatform) {
            val pullToRefreshState = rememberPullToRefreshState()
            PullToRefreshBox(
                isRefreshing = isRefreshing,
                onRefresh = onRefresh,
                modifier = Modifier.fillMaxSize(),
                state = pullToRefreshState,
                indicator = {
                    PullToRefreshDefaults.Indicator(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .offset { IntOffset(0, visibleTopInsetPx()) },
                        isRefreshing = isRefreshing,
                        state = pullToRefreshState,
                    )
                },
            ) {
                TimelineList(Modifier.fillMaxSize())
            }
        } else {
            TimelineList(Modifier.fillMaxSize())
        }

        val isShowingTop by remember(timelineListState) { derivedStateOf { timelineListState.isShowingTop() } }
        if (state.newPostCount > 0 && isTopOverlayVisible && !isShowingTop) {
            NewPostsButton(
                count = state.newPostCount,
                pubkeys = state.newPostPubkeys,
                profiles = state.profiles,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .offset { IntOffset(0, visibleTopInsetPx(extra = 8.dp)) }
                    .graphicsLayer { alpha = topOverlayVisibility().coerceIn(0f, 1f) },
                onClick = {
                    coroutineScope.launch { timelineListState.scrollToItem(0) }
                },
            )
        }
    }
}

private fun LazyListState.isShowingTop(): Boolean =
    firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset == 0

private const val NewPostsSeenDelayMillis = 300L

@Composable
private fun NewPostsButton(
    count: Int,
    pubkeys: List<String>,
    profiles: Map<String, com.nostr.torinos.model.NostrProfile>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.height(32.dp).clickable(onClick = onClick),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        tonalElevation = 3.dp,
        shadowElevation = 3.dp,
    ) {
        Row(
            modifier = Modifier.fillMaxHeight().padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Default.KeyboardArrowUp,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(4.dp))
            // だれの投稿かが、押す前にわかるようにする。
            if (pubkeys.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy((-6).dp)) {
                    pubkeys.forEach { pubkey ->
                        val profile = profiles[pubkey]
                        com.nostr.torinos.ui.profile.AvatarCircle(
                            pubkey = pubkey,
                            name = profile?.bestName,
                            pictureUrl = profile?.picture,
                            size = 22,
                            modifier = Modifier.border(1.dp, MaterialTheme.colorScheme.primary, CircleShape),
                        )
                    }
                }
                Spacer(Modifier.width(6.dp))
            }
            Text(
                text = "新しい投稿 ${count.coerceAtMost(99)}${if (count > 99) "+" else ""}件",
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

/**
 * 末尾まで残りこの件数になったら続きを読み込む。1ページ（30件）の3分の1ほど手前で始め、
 * 読み終える前に次のページを届けて、末尾で待たされないようにする。
 */
private const val LoadMoreAheadCount = 10

/** 直近の可視投稿より後ろ、何件先までサムネイル1枚目をプリフェッチするか。 */
private const val ImagePrefetchAheadCount = 3

/** プリフェッチ済みURLの重複防止セットの上限。長時間セッションでの際限ない肥大化を防ぐ。 */
private const val PrefetchedImageUrlCacheLimit = 300

/** スクロール停止からこの時間が経つまでは「停止」とみなさない（短い指の離し直しでの反復開始を防ぐ）。 */
private const val ScrollSettleDebounceMillis = 200L

/**
 * 表示中の最後の投稿より後ろの [aheadCount] 件のうち、画像を先読みしてよい投稿。
 * コンテンツ警告つきの投稿は、利用者が解除するまで画像を表示しないため、先読みで外部ホストへ
 * リクエストを出さない。
 */
internal fun prefetchCandidateEvents(
    events: List<NostrEvent>,
    lastVisibleIndex: Int,
    aheadCount: Int,
): List<NostrEvent> = events
    .drop(lastVisibleIndex + 1)
    .take(aheadCount)
    .filterNot { hasContentWarning(it.tags) }

/** 投稿したばかりの投稿が一覧に届くのを待つ時間。リレーから返ってこなければあきらめる。 */
private const val ShowPostWaitMillis = 15_000L

/**
 * 最初に見せる投稿が届くまで、スケルトンのまま一覧を出さずに待つ上限。過ぎたら先頭から出し、
 * 届いたところで飛ぶ（[ShowPostWaitMillis] まで）。
 */
private const val InitialPostHoldMillis = 8_000L

/** 対象へ飛んだあと、下の投稿が届くたびに対象を先頭へ寄せ直す時間。利用者が一覧を動かせばそこでやめる。 */
private const val InitialPostFollowMillis = 15_000L
