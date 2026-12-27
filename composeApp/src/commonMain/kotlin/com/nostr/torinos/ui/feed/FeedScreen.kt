package com.nostr.torinos.ui.feed

import com.nostr.torinos.model.POLL_EVENT_KIND
import com.nostr.torinos.ui.components.HeaderAccountAvatarSize
import com.nostr.torinos.ui.components.AppTab
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.HorizontalDivider
import com.nostr.torinos.ui.components.HeaderDropdownMenu
import com.nostr.torinos.ui.components.HeaderDropdownMenuItem
import com.nostr.torinos.ui.components.HeaderDropdownMenuToggleItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import com.nostr.torinos.ui.components.AppTopBar
import com.nostr.torinos.ui.components.HeaderSelectorButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.zIndex
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import com.nostr.torinos.account.accountSessionViewModel
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrProfile
import com.nostr.torinos.account.LocalAccountSession
import com.nostr.torinos.network.DisplayPreferencesStore
import com.nostr.torinos.network.RelayInformationRepository
import com.nostr.torinos.network.RelayStore
import com.nostr.torinos.ui.components.NoteSkeletonList
import com.nostr.torinos.ui.components.NoteTimeline
import com.nostr.torinos.ui.components.RelaySelector
import com.nostr.torinos.ui.profile.AvatarCircle
import com.nostr.torinos.ui.profile.rememberCachedProfiles
import com.nostr.torinos.util.StartupTrace
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import androidx.compose.runtime.withFrameNanos

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedScreen(
    onOpenSettings: () -> Unit = {},
    onLogin: () -> Unit = {},
    onOpenRelaySettings: () -> Unit = {},
    onOpenNotifications: () -> Unit = {},
    onUserClick: (pubkey: String) -> Unit = {},
    onOpenProfile: () -> Unit = {},
    onReply: ((event: NostrEvent, preview: String) -> Unit)? = null,
    onOpenReplies: (eventId: String) -> Unit = {},
    onOpenLikes: (eventId: String) -> Unit = {},
    onOpenReposts: (eventId: String) -> Unit = {},
    onOpenSearch: (query: String) -> Unit = {},
    ownPubkey: String? = null,
    accountResetKey: Int = 0,
    ownProfile: NostrProfile? = null,
    isAccountLoaded: Boolean = true,
    scrollToTopRequest: Int = 0,
    scrollToTopTargetTab: FeedTab = FeedTab.Following,
    /** 投稿したばかりの自分の投稿を、開いているタブで見える位置まで出す。 */
    showPostRequest: ShowPostRequest? = null,
    onCurrentFeedTabChanged: (FeedTab) -> Unit = {},
    requestedFeedTab: FeedTab = FeedTab.Following,
    feedTabChangeRequest: Int = 0,
    followingListState: LazyListState? = null,
    globalListState: LazyListState? = null,
    hasNotifications: Boolean = false,
    longBackgroundResetRequest: Int = 0,
    /** トップバーとボトムバーで共有する折りたたみ量。値はコンポーズ中に読まない。 */
    chromeState: FeedChromeState = remember { FeedChromeState() },
    /** 下部バーの裏までリストを描くための下側の余白。下部バーはリストに重ねて描かれる。 */
    bottomContentPadding: Dp = 0.dp,
    /**
     * false の間はクロームの折りたたみ更新を止め、表示状態（fraction 0）に固定する。
     * 簡易投稿欄が開いている間、入力欄とボトムナビがスクロールで動かないようにするために使う。
     */
    chromeCollapseEnabled: Boolean = true,
    /** null = グローバルフィード、非null = 特定ユーザーのポスト */
    authorPubkey: String? = null,
) {
    val relays by RelayStore.relays.collectAsState(
        initial = RelayStore.defaults.filter { it.enabled }.map { it.url },
    )
    val selectedFollowingRelayUrl by RelayStore.selectedFollowingRelayUrl.collectAsState()
    val selectedGlobalRelayUrl by RelayStore.selectedGlobalRelayUrl.collectAsState()
    val effectiveGlobalRelayUrl = selectedGlobalRelayUrl ?: relays.firstOrNull()
    val accountSession = LocalAccountSession.current
    val followedPubkeys = accountSession?.followRepository?.followedPubkeys?.collectAsState()?.value.orEmpty()
    val isFollowListLoaded = accountSession?.followRepository?.loaded?.collectAsState()?.value ?: true
    val mutedPubkeys = accountSession?.muteStore?.mutedPubkeys?.collectAsState()?.value.orEmpty()
    var showRelayMenu by remember { mutableStateOf(false) }
    if (authorPubkey == null) {
        LaunchedEffect(Unit) { StartupTrace.mark("feedScreen.composed") }
        LaunchedEffect(ownPubkey) {
            if (ownPubkey != null) StartupTrace.mark("feedScreen.accountReady")
        }
    }
    var feedTab by rememberSaveable(accountResetKey, authorPubkey) { mutableStateOf(FeedTab.Following) }
    var followingFeedMode by rememberSaveable(accountResetKey, authorPubkey) {
        mutableStateOf(FollowingFeedMode.Following)
    }
    // 反応タブの並べ方。人気順を初めに出す（docs/reaction-feed-design.md 第4版）。
    var reactionOrder by rememberSaveable(accountResetKey, authorPubkey) { mutableStateOf(ReactionFeedOrder.Popular) }
    var handledScrollToTopRequest by remember { mutableStateOf(scrollToTopRequest) }
    val latestReactionListState = rememberSaveable(accountResetKey, saver = LazyListState.Saver) { LazyListState() }
    val popularReactionListState = rememberSaveable(accountResetKey, saver = LazyListState.Saver) { LazyListState() }
    // 並べ方ごとに、読んでいた位置を別に持つ。
    val reactionListState = when (reactionOrder) {
        ReactionFeedOrder.Popular -> popularReactionListState
        ReactionFeedOrder.Latest -> latestReactionListState
    }
    val isLoggedOutMainFeed = authorPubkey == null && isAccountLoaded && ownPubkey == null
    val visibleFeedTabs = if (isLoggedOutMainFeed) listOf(FeedTab.Global) else FeedTab.entries
    val savedVisibleFeedTab = if (feedTab in visibleFeedTabs) feedTab else FeedTab.Global
    val pagerState = rememberPagerState(
        initialPage = visibleFeedTabs.indexOf(savedVisibleFeedTab).coerceAtLeast(0),
        pageCount = { visibleFeedTabs.size },
    )
    val coroutineScope = rememberCoroutineScope()
    val visibleFeedTab = visibleFeedTabs.getOrElse(pagerState.currentPage) { savedVisibleFeedTab }
    // スワイプ中は遷移元だけを購読し、ページが確定してから遷移先へ切り替える。
    val subscriptionFeedTab = visibleFeedTabs.getOrElse(pagerState.settledPage) { savedVisibleFeedTab }

    // フォローのユーザーの列と絞り込み（docs/feed-user-bar-design.md）。
    val userBar: FeedUserBarViewModel = accountSessionViewModel(key = "feed-user-bar-${ownPubkey ?: "anonymous"}") {
        FeedUserBarViewModel()
    }
    val userLists = accountSession?.feedUserLists?.lists?.collectAsState()?.value ?: FeedUserLists()
    val showUserBarSetting by DisplayPreferencesStore.showFeedUserBar.collectAsState()
    // 列と絞り込みを使えるのは、ログイン中のフォローのフィードだけ（U1）。
    val canFilterFollowing = authorPubkey == null && ownPubkey != null && accountSession != null &&
        followingFeedMode == FollowingFeedMode.Following
    val barEligible = remember(followedPubkeys, mutedPubkeys, ownPubkey) {
        followedPubkeys - mutedPubkeys - listOfNotNull(ownPubkey).toSet()
    }
    val shownFavorites = remember(userLists, barEligible) { userLists.favorites.filter { it in barEligible } }
    val followingFilter = if (canFilterFollowing) {
        userBar.filter.normalized(shownFavorites, barEligible)
    } else {
        FollowingFilter.All
    }
    if (isFollowListLoaded) {
        LaunchedEffect(followingFilter) { if (userBar.filter != followingFilter) userBar.select(followingFilter) }
    }
    val isUserBarEnabled = canFilterFollowing && showUserBarSetting
    val userBarOrder = remember(userLists.pinned, userBar.latestPostAt, barEligible, followingFilter) {
        feedUserBarOrder(
            pinned = userLists.pinned,
            latestPostAt = userBar.latestPostAt,
            eligible = barEligible,
            selected = (followingFilter as? FollowingFilter.Person)?.pubkey,
        )
    }
    val currentFollowingListState = when (followingFilter) {
        FollowingFilter.All -> followingListState
        is FollowingFilter.Favorites -> userBar.favoritesListState
        is FollowingFilter.Person -> userBar.personListState
    }
    val userSeen = accountSession?.feedUserSeen?.seen?.collectAsState()?.value
    // お気に入りを見ている間は、列もお気に入りの人だけにする（U21）。
    val barFavorites = shownFavorites.takeIf { followingFilter.favoritesScope != null }
    val barPeople = remember(userBarOrder, barFavorites) {
        (barFavorites ?: (userBarOrder.pinned + userBarOrder.recent)).toSet()
    }
    val unreadUsers = remember(userSeen, userBar.latestPostAt, barPeople) {
        barPeople.filterTo(mutableSetOf()) { pubkey ->
            userSeen != null && userBar.latestPostAt[pubkey]?.let { userSeen.isUnread(pubkey, it) } == true
        }
    }
    // 絞り込んだ直後に、取得済みの投稿を先に出すために使う。
    var everyoneViewModel by remember { mutableStateOf<FeedViewModel?>(null) }
    var showFavoritesSheet by remember { mutableStateOf(false) }
    var reorderSheet by remember { mutableStateOf<ReorderSheet?>(null) }
    val userBarSnackbar = remember { SnackbarHostState() }

    // 投稿したら全員に戻してから、その投稿を見せる（U16）。一覧は作られた時点の要求を扱わないので、
    // 全員の一覧が出てから要求を渡す。
    var deliveredShowPostRequest by remember { mutableStateOf(showPostRequest) }
    LaunchedEffect(showPostRequest) {
        if (showPostRequest?.sequence == deliveredShowPostRequest?.sequence) return@LaunchedEffect
        if (visibleFeedTab == FeedTab.Following && userBar.filter != FollowingFilter.All) {
            userBar.select(FollowingFilter.All)
            repeat(2) { withFrameNanos { } }
        }
        deliveredShowPostRequest = showPostRequest
    }

    fun hideUserBar(offerUndo: Boolean) {
        val previous = userBar.filter
        userBar.select(previous.afterBarHidden())
        DisplayPreferencesStore.setShowFeedUserBar(false)
        if (!offerUndo) return
        coroutineScope.launch {
            userBarSnackbar.currentSnackbarData?.dismiss()
            val result = userBarSnackbar.showSnackbar(
                message = "「フォロー ▾」から戻せます",
                actionLabel = "元に戻す",
                duration = SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed) {
                DisplayPreferencesStore.setShowFeedUserBar(true)
                userBar.select(previous)
            }
        }
    }

    fun setFeedTab(tab: FeedTab) {
        val nextTab = if (isLoggedOutMainFeed && tab == FeedTab.Following) FeedTab.Global else tab
        val page = visibleFeedTabs.indexOf(nextTab)
        if (page >= 0) {
            coroutineScope.launch {
                pagerState.animateScrollToPage(page)
            }
        }
    }

    LaunchedEffect(accountResetKey, authorPubkey, visibleFeedTabs) {
        val targetTab = if (feedTab in visibleFeedTabs) feedTab else FeedTab.Global
        val targetPage = visibleFeedTabs.indexOf(targetTab).coerceAtLeast(0)
        if (pagerState.currentPage != targetPage) {
            pagerState.scrollToPage(targetPage)
        }
        if (feedTab != targetTab) {
            feedTab = targetTab
        }
        onCurrentFeedTabChanged(targetTab)
    }

    LaunchedEffect(pagerState, visibleFeedTabs) {
        snapshotFlow { pagerState.currentPage }.collect { page ->
            val tab = visibleFeedTabs.getOrNull(page) ?: return@collect
            if (feedTab != tab) {
                feedTab = tab
                onCurrentFeedTabChanged(tab)
            }
        }
    }

    LaunchedEffect(feedTabChangeRequest) {
        if (feedTabChangeRequest > 0 && authorPubkey == null) {
            val requestedTab = if (requestedFeedTab in visibleFeedTabs) requestedFeedTab else FeedTab.Global
            val requestedPage = visibleFeedTabs.indexOf(requestedTab).coerceAtLeast(0)
            pagerState.animateScrollToPage(requestedPage)
        }
    }

    LaunchedEffect(scrollToTopRequest) {
        if (scrollToTopRequest <= handledScrollToTopRequest) return@LaunchedEffect
        handledScrollToTopRequest = scrollToTopRequest
        when {
            authorPubkey != null -> Unit
            scrollToTopTargetTab == FeedTab.Following -> currentFollowingListState?.animateScrollToItem(0)
            scrollToTopTargetTab == FeedTab.Global -> globalListState?.animateScrollToItem(0)
            scrollToTopTargetTab == FeedTab.Reactions -> reactionListState.animateScrollToItem(0)
        }
    }

    val selectedFeedRelayUrl = when {
        authorPubkey != null -> effectiveGlobalRelayUrl
        visibleFeedTab == FeedTab.Following -> null
        // 反応タブはリレーを選ばない（読み込み用のリレー全部から取る）。
        visibleFeedTab == FeedTab.Reactions -> null
        else -> effectiveGlobalRelayUrl
    }
    val canSelectAllRelays = authorPubkey == null && visibleFeedTab == FeedTab.Following
    val activeRelayUrl = selectedFeedRelayUrl
    var selectedRelayName by remember(selectedFeedRelayUrl) { mutableStateOf<String?>(null) }
    LaunchedEffect(selectedFeedRelayUrl) {
        selectedRelayName = selectedFeedRelayUrl
            ?.let { RelayInformationRepository.fetch(it).getOrNull()?.name }
            ?.trim()
            ?.takeIf(String::isNotEmpty)
    }
    val topBarTitle = when {
        authorPubkey != null -> selectedRelayName ?: selectedFeedRelayUrl?.relayDisplayName() ?: "—"
        // ヘッダーには、そのタブで切り替えられるもの（いま見ているもの）を出す。
        // フォローはリレーを絞れないので、リレーではなくフォロー／ミュートフィードを出す。
        visibleFeedTab == FeedTab.Following && followingFeedMode == FollowingFeedMode.Muted -> "ミュートフィード"
        followingFilter is FollowingFilter.Favorites && visibleFeedTab == FeedTab.Following -> "お気に入り"
        followingFilter is FollowingFilter.Person && visibleFeedTab == FeedTab.Following ->
            rememberCachedProfiles(listOf(followingFilter.pubkey))[followingFilter.pubkey]?.bestName
                ?: followingFilter.pubkey.take(8)
        visibleFeedTab == FeedTab.Following -> "フォロー"
        visibleFeedTab == FeedTab.Reactions -> reactionOrder.label
        else -> selectedRelayName ?: selectedFeedRelayUrl?.relayDisplayName() ?: "—"
    }
    val feedBackgroundColor = MaterialTheme.colorScheme.background
    val feedContentColor = MaterialTheme.colorScheme.onBackground
    val activeListState = when {
        authorPubkey != null -> null
        visibleFeedTab == FeedTab.Following -> currentFollowingListState
        visibleFeedTab == FeedTab.Reactions -> reactionListState
        else -> globalListState
    }
    val density = LocalDensity.current
    // クロームはリストに重ねて描き、translationYで隠す。高さを変えないのでリストの位置は動かない。
    // ユーザーの列は一部のタブにしか出ないので、列を除いた高さを測る。全体を測って共通の余白にすると、
    // タブをスワイプするたびに一覧が動く。
    var baseTopBarHeightPx by remember { mutableIntStateOf(0) }
    val isUserBarVisible = isUserBarEnabled && visibleFeedTab == FeedTab.Following
    val topBarHeightPx = if (baseTopBarHeightPx > 0 && isUserBarVisible) {
        baseTopBarHeightPx + with(density) { FeedUserBarHeight.roundToPx() }
    } else {
        baseTopBarHeightPx
    }
    val chromeVisibility: () -> Float = remember(chromeState) { { chromeState.visibility } }
    val chromeSettleAnimation = remember { Animatable(0f) }
    val chromeSettleJob = remember { mutableStateOf<Job?>(null) }
    var chromeBehaviorState by remember { mutableStateOf(FeedChromeBehaviorState()) }
    val currentTopBarHeightPx = rememberUpdatedState(topBarHeightPx)
    val currentChromeCollapseEnabled = rememberUpdatedState(chromeCollapseEnabled)

    fun settleChrome(targetFraction: Float) {
        if (!currentChromeCollapseEnabled.value) return
        chromeSettleJob.value?.cancel()
        chromeSettleJob.value = coroutineScope.launch {
            val fraction = chromeState.collapseFraction
            if (fraction == targetFraction) return@launch
            chromeSettleAnimation.snapTo(fraction)
            chromeSettleAnimation.animateTo(
                targetValue = targetFraction,
                animationSpec = tween(ChromeSettleAnimationMillis),
            ) {
                chromeState.collapseFraction = value
            }
        }
    }

    val selectionCoordinator = LocalAccountSession.current?.matometrSelection
    val chromeNestedScrollConnection = remember(authorPubkey, activeListState, chromeState) {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                val collapseDistancePx = currentTopBarHeightPx.value
                if (
                    selectionCoordinator?.state?.value?.active == true ||
                    !currentChromeCollapseEnabled.value ||
                    authorPubkey != null ||
                    activeListState == null ||
                    collapseDistancePx <= 0 ||
                    consumed.y == 0f
                ) {
                    return Offset.Zero
                }
                val reduce = when (source) {
                    NestedScrollSource.UserInput -> ::reduceFeedChromeUserScroll
                    // 慣性中もクロームを内容と一緒に動かす。止めると途中の透明度のまま内容に重なって残る。
                    NestedScrollSource.SideEffect -> ::reduceFeedChromeFlingScroll
                    else -> return Offset.Zero
                }
                // 指が触れている間は寄せない。寄せるのはonPostFlingだけ。
                chromeSettleJob.value?.cancel()
                val decision = reduce(
                    chromeBehaviorState,
                    -consumed.y,
                    chromeState.collapseFraction,
                    collapseDistancePx,
                    activeListState.chromeMaxFraction(collapseDistancePx),
                    FeedChromeCollapseLatchEnabled,
                )
                chromeBehaviorState = decision.state
                if (decision.nextFraction != chromeState.collapseFraction) {
                    chromeState.collapseFraction = decision.nextFraction
                }
                return Offset.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                if (!currentChromeCollapseEnabled.value || selectionCoordinator?.state?.value?.active == true) return Velocity.Zero
                val decision = reduceFeedChromePostFling(
                    state = chromeBehaviorState,
                    currentFraction = chromeState.collapseFraction,
                    isAtTop = activeListState?.isAtAbsoluteTop() == true,
                    maxFraction = activeListState?.chromeMaxFraction(currentTopBarHeightPx.value) ?: 1f,
                )
                chromeBehaviorState = decision.state
                decision.targetFraction?.let(::settleChrome)
                return Velocity.Zero
            }
        }
    }

    // 停止時は、実行中の寄せアニメーションとジェスチャー状態を捨てて表示状態へ戻す。
    // 見た目のfractionだけを0にして、背後の状態機械を動かし続けない。
    // 再開時は表示状態から始め、直前の収納率は復元しない。
    LaunchedEffect(chromeCollapseEnabled) {
        if (!chromeCollapseEnabled) {
            chromeSettleJob.value?.cancel()
            chromeBehaviorState = FeedChromeBehaviorState()
            chromeState.collapseFraction = 0f
        }
    }

    LaunchedEffect(activeListState, authorPubkey) {
        // 旧タブで始まった寄せアニメーションが、新しいタブの上限を越えて書き込まないようにする。
        chromeSettleJob.value?.cancel()
        chromeBehaviorState = reduceFeedChromeContextChanged(chromeBehaviorState)
        if (authorPubkey != null || activeListState == null) {
            chromeState.collapseFraction = 0f
            return@LaunchedEffect
        }

        snapshotFlow {
            activeListState.isAtAbsoluteTop()
        }.collect { atTop ->
            val decision = reduceFeedChromeAtTopChanged(
                state = chromeBehaviorState,
                currentFraction = chromeState.collapseFraction,
                isAtTop = atTop,
            )
            chromeBehaviorState = decision.state
            decision.targetFraction?.let(::settleChrome)
        }
    }

    // 慣性や先頭移動など、指以外でリストが先頭へ近づいたときも、クロームの下に空白を出さない。
    LaunchedEffect(activeListState, authorPubkey, topBarHeightPx) {
        if (authorPubkey != null || activeListState == null || topBarHeightPx <= 0) return@LaunchedEffect
        snapshotFlow { activeListState.chromeMaxFraction(topBarHeightPx) }
            .collect { maxFraction ->
                if (chromeState.collapseFraction > maxFraction) {
                    chromeSettleJob.value?.cancel()
                    chromeState.collapseFraction = maxFraction
                }
            }
    }

    val matometr = com.nostr.torinos.account.LocalAccountSession.current?.matometrSelection?.state?.collectAsState()?.value
    val selectionActive = matometr?.active == true
    LaunchedEffect(selectionActive) { if (selectionActive) { chromeSettleJob.value?.cancel(); chromeState.collapseFraction = 0f } }
    val topBarHeight = with(density) { baseTopBarHeightPx.toDp() }
    val timelineContentPadding = PaddingValues(top = topBarHeight, bottom = bottomContentPadding)
    val followingContentPadding = PaddingValues(
        top = topBarHeight + if (isUserBarEnabled) FeedUserBarHeight else 0.dp,
        bottom = bottomContentPadding,
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(feedBackgroundColor),
    ) {
                Column(
                    modifier = Modifier
                        .zIndex(1f)
                        .fillMaxWidth()
                        .graphicsLayer {
                            val fraction = if (selectionActive) 0f else chromeState.collapseFraction
                            translationY = -size.height * fraction
                            alpha = 1f - fraction
                        }
                        .background(feedBackgroundColor),
                ) {
                Column(modifier = Modifier.onSizeChanged { baseTopBarHeightPx = it.height }) {
                AppTopBar(
                    title = {
                        if (canSelectAllRelays || (authorPubkey == null && visibleFeedTab == FeedTab.Reactions)) {
                            Box {
                                HeaderSelectorButton(onClickLabel = "フィードメニュー", onClick = { showRelayMenu = true }) {
                                    Column(modifier = Modifier.weight(1f, fill = false)) {
                                        Text(
                                            text = topBarTitle,
                                            // 他の画面のリレー名と同じく、通常の投稿の本文と同じ大きさにする。
                                            fontSize = MaterialTheme.typography.bodyMedium.fontSize,
                                            // 下にリレー数を重ねても60dpのバーに収まるよう、タイトル用の高い行間を引き継がない。
                                            lineHeight = MaterialTheme.typography.bodyMedium.fontSize * 1.25f,
                                            color = feedContentColor,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        // 読み込み用のリレー全部から取るタブ（フォロー・反応）は、その数を添える。
                                        val subtitle = when {
                                            // 反応の人気順は、代わりに数える期間を添える。
                                            visibleFeedTab == FeedTab.Reactions && reactionOrder == ReactionFeedOrder.Popular ->
                                                "直近3時間"
                                            visibleFeedTab == FeedTab.Reactions -> "${relays.size}リレー"
                                            followingFeedMode != FollowingFeedMode.Following -> null
                                            followingFilter is FollowingFilter.Favorites -> "${shownFavorites.size}人"
                                            followingFilter is FollowingFilter.Person -> "この人の投稿"
                                            else -> "${relays.size}リレー"
                                        }
                                        if (subtitle != null) {
                                            Text(
                                                text = subtitle,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                    Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                                        Icon(
                                            Icons.Default.ArrowDropDown,
                                            contentDescription = null,
                                            tint = feedContentColor,
                                        )
                                    }
                                }
                                HeaderDropdownMenu(
                                    expanded = showRelayMenu,
                                    onDismissRequest = { showRelayMenu = false },
                                ) {
                                    // フォローのタブだけ、フォロー／ミュートフィードを切り替えられる。
                                    if (canSelectAllRelays) {
                                        HeaderDropdownMenuItem(
                                            label = "フォロー",
                                            selected = followingFeedMode == FollowingFeedMode.Following &&
                                                followingFilter == FollowingFilter.All,
                                            onClick = {
                                                followingFeedMode = FollowingFeedMode.Following
                                                userBar.select(FollowingFilter.All)
                                                RelayStore.setSelectedFollowingRelayUrl(null)
                                                showRelayMenu = false
                                            },
                                        )
                                        HeaderDropdownMenuItem(
                                            label = "お気に入り",
                                            selected = followingFilter is FollowingFilter.Favorites,
                                            onClick = {
                                                showRelayMenu = false
                                                if (shownFavorites.isEmpty()) {
                                                    showFavoritesSheet = true
                                                } else {
                                                    followingFeedMode = FollowingFeedMode.Following
                                                    userBar.select(FollowingFilter.Favorites(fromMenu = true))
                                                }
                                            },
                                        )
                                        HeaderDropdownMenuItem(
                                            label = "ミュートフィード",
                                            selected = followingFeedMode == FollowingFeedMode.Muted,
                                            onClick = {
                                                followingFeedMode = FollowingFeedMode.Muted
                                                userBar.select(FollowingFilter.All)
                                                RelayStore.setSelectedFollowingRelayUrl(null)
                                                showRelayMenu = false
                                            },
                                        )
                                        HorizontalDivider(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                            color = MaterialTheme.colorScheme.outlineVariant,
                                        )
                                        HeaderDropdownMenuToggleItem(
                                            label = "ユーザーの列を表示",
                                            checked = showUserBarSetting,
                                            onCheckedChange = { show ->
                                                showRelayMenu = false
                                                if (show) {
                                                    DisplayPreferencesStore.setShowFeedUserBar(true)
                                                } else {
                                                    hideUserBar(offerUndo = false)
                                                }
                                            },
                                        )
                                    } else {
                                        // 反応のタブは、並べ方を切り替えられる。
                                        ReactionFeedOrder.entries.forEach { order ->
                                            HeaderDropdownMenuItem(
                                                label = order.label,
                                                selected = reactionOrder == order,
                                                onClick = {
                                                    reactionOrder = order
                                                    showRelayMenu = false
                                                },
                                            )
                                        }
                                        HorizontalDivider(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                                            color = MaterialTheme.colorScheme.outlineVariant,
                                        )
                                    }
                                    HeaderDropdownMenuItem(
                                        label = "リレー設定",
                                        leadingIcon = {
                                            Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                                        },
                                        onClick = {
                                            showRelayMenu = false
                                            onOpenRelaySettings()
                                        },
                                    )
                                }
                            }
                        } else {
                            RelaySelector(
                                relays = relays,
                                selectedRelayUrl = selectedFeedRelayUrl,
                                onRelaySelected = RelayStore::setSelectedGlobalRelayUrl,
                                onOpenRelaySettings = onOpenRelaySettings,
                                selectedRelayName = selectedRelayName,
                                showSelectedRelayUrl = true,
                            )
                        }
                    },
                    navigationIcon = {
                        if (authorPubkey == null && ownPubkey != null) {
                            com.nostr.torinos.ui.components.HeaderAccountButton(onClick = onOpenProfile) {
                                AvatarCircle(
                                    pubkey = ownPubkey,
                                    name = ownProfile?.bestName,
                                    pictureUrl = ownProfile?.picture,
                                    size = HeaderAccountAvatarSize,
                                )
                            }
                        } else if (authorPubkey == null) {
                            com.nostr.torinos.ui.components.GuestAccountButton(onLogin = onLogin, onOpenSettings = onOpenSettings)
                        }
                    },
                    actions = {
                        com.nostr.torinos.ui.article.MatometrStartButton()
                        if (authorPubkey == null) {
                            IconButton(onClick = { onOpenSearch("") }) {
                                Icon(
                                    Icons.Default.Search,
                                    contentDescription = "検索",
                                    tint = feedContentColor,
                                )
                            }
                            if (ownPubkey != null) {
                                IconButton(onClick = onOpenNotifications) {
                                    Box(modifier = Modifier.size(24.dp)) {
                                        Icon(
                                            Icons.Default.Notifications,
                                            contentDescription = "通知",
                                            tint = feedContentColor,
                                        )
                                        if (hasNotifications) {
                                            Box(
                                                modifier = Modifier
                                                    .align(Alignment.TopEnd)
                                                    .size(8.dp)
                                                    .background(Color.White, CircleShape)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    },
                )
                com.nostr.torinos.ui.article.MatometrSelectionBar()
                if (authorPubkey == null) {
                    FeedTabRow(
                        tabs = visibleFeedTabs,
                        selectedTab = visibleFeedTab,
                        onTabSelected = { setFeedTab(it) },
                    )
                }
                }
                if (isUserBarVisible) {
                    FeedUserBar(
                        order = userBarOrder,
                        onRecentReorder = userBar::updateRecent,
                        shownRecent = userBar.shownRecent,
                        profiles = rememberFeedUserBarProfiles(barPeople),
                        filter = followingFilter,
                        favorites = userLists.favorites.toSet(),
                        favoritesOnly = barFavorites,
                        unread = unreadUsers,
                        onSelectFavorites = {
                            if (shownFavorites.isEmpty()) {
                                showFavoritesSheet = true
                            } else {
                                userBar.toggleFavorites()
                            }
                        },
                        onSelectPerson = userBar::togglePerson,
                        onSetFavorite = { pubkey, favorite -> accountSession.feedUserLists.setFavorite(pubkey, favorite) },
                        onSetPinned = { pubkey, pinned -> accountSession.feedUserLists.setPinned(pubkey, pinned) },
                        onOpenProfile = onUserClick,
                        onEditFavorites = { showFavoritesSheet = true },
                        onReorderFavorites = { reorderSheet = ReorderSheet(isFavorites = true, returnsToEditor = false) },
                        onReorderPinned = { reorderSheet = ReorderSheet(isFavorites = false, returnsToEditor = false) },
                        onHide = { hideUserBar(offerUndo = true) },
                    )
                }
            }

        val timelineModifier = Modifier
            .background(feedBackgroundColor)
            .nestedScroll(chromeNestedScrollConnection)

        if (authorPubkey != null) {
            FeedTimelinePane(
                viewModelKey = "profile-$authorPubkey-${activeRelayUrl ?: "all"}",
                authorPubkey = authorPubkey,
                authorPubkeys = listOf(authorPubkey),
                relayUrl = activeRelayUrl,
                includeRepostsInFeed = false,
                hashtag = null,
                ownPubkey = ownPubkey,
                onUserClick = onUserClick,
                modifier = timelineModifier,
                contentPadding = timelineContentPadding,
                topOverlayVisibility = chromeVisibility,
                onReply = onReply,
                onOpenReplies = onOpenReplies,
                onOpenLikes = onOpenLikes,
                onOpenReposts = onOpenReposts,
                onHashtagClick = null,
                scrollToTopRequest = scrollToTopRequest,
                longBackgroundResetRequest = longBackgroundResetRequest,
            )
        } else {
            HorizontalPager(
                state = pagerState,
                modifier = timelineModifier.fillMaxSize(),
            ) { page ->
                when (visibleFeedTabs[page]) {
                    FeedTab.Following -> {
                        val followingAuthors = when (followingFeedMode) {
                            // 自分の投稿もフォローのフィードに出す（投稿したあと、そこで確かめられるように）。
                            FollowingFeedMode.Following -> (followedPubkeys + listOfNotNull(ownPubkey)).distinct().sorted()
                            FollowingFeedMode.Muted -> mutedPubkeys.sorted()
                        }
                        if (followingFeedMode == FollowingFeedMode.Following && !isFollowListLoaded) {
                            LaunchedEffect(Unit) { StartupTrace.mark("Following.waitFollowList") }
                            // 一覧の読み込み中と同じスケルトンにし、一覧へ切り替わっても見た目を変えない。
                            NoteSkeletonList(
                                contentPadding = followingContentPadding,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            val ownerKey = ownPubkey ?: "anonymous"
                            // 絞り込み中も全員用の購読は続け、列の並びを新しく保つ。一覧だけを出さない。
                            FeedTimelinePane(
                                // 著者一覧はキーに含めない。フォロー更新は同じViewModelへ流し込む。
                                viewModelKey = "global-${FeedTab.Following.name}-${followingFeedMode.name}-all-$ownerKey",
                                authorPubkey = null,
                                authorPubkeys = followingAuthors,
                                relayUrl = null,
                                includeRepostsInFeed = followingFeedMode == FollowingFeedMode.Following,
                                hashtag = null,
                                filterMutedUsers = followingFeedMode == FollowingFeedMode.Following,
                                startupTraceName = if (followingFeedMode == FollowingFeedMode.Following) "Following" else null,
                                outboxRouting = followingFeedMode == FollowingFeedMode.Following,
                                shareFollowedReplies = followingFeedMode == FollowingFeedMode.Following,
                                ownPubkey = ownPubkey,
                                onUserClick = onUserClick,
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = followingContentPadding,
                                topOverlayVisibility = chromeVisibility,
                                onReply = onReply,
                                onOpenReplies = onOpenReplies,
                                onOpenLikes = onOpenLikes,
                                onOpenReposts = onOpenReposts,
                                onHashtagClick = { tag -> onOpenSearch("#$tag") },
                                listState = followingListState,
                                showTimeline = followingFilter == FollowingFilter.All,
                                onEventsChanged = if (canFilterFollowing) userBar::onEvents else null,
                                onPostsSeen = accountSession?.feedUserSeen?.takeIf { canFilterFollowing }?.let { store ->
                                    { posts -> store.markSeen(posts, people = null) }
                                },
                                onViewModel = { everyoneViewModel = it },
                                showPostRequest = deliveredShowPostRequest.takeIf { visibleFeedTab == FeedTab.Following },
                                onRefresh = {
                                    if (followingFeedMode == FollowingFeedMode.Following) {
                                        accountSession?.followRepository?.refresh()
                                    }
                                },
                                isActive = subscriptionFeedTab == FeedTab.Following,
                                longBackgroundResetRequest = longBackgroundResetRequest,
                            )
                            if (followingFilter != FollowingFilter.All) {
                                // 1人用は人ごとに分けない。見た人の数だけ ViewModel が残るのを防ぐ。
                                val filterKey = if (followingFilter is FollowingFilter.Person) "person" else "favorites"
                                androidx.compose.runtime.key(filterKey) {
                                    FeedTimelinePane(
                                        viewModelKey = "following-$filterKey-$ownerKey",
                                        authorPubkey = null,
                                        authorPubkeys = when (followingFilter) {
                                            is FollowingFilter.Person -> listOf(followingFilter.pubkey)
                                            else -> shownFavorites.sorted()
                                        },
                                        hideUntilAuthorsApplied = true,
                                        seedViewModel = everyoneViewModel,
                                        onPostsSeen = accountSession?.feedUserSeen?.let { store ->
                                            { posts ->
                                                val people = when (followingFilter) {
                                                    is FollowingFilter.Person -> setOf(followingFilter.pubkey)
                                                    else -> shownFavorites.toSet()
                                                }
                                                store.markSeen(posts, people)
                                            }
                                        },
                                        relayUrl = null,
                                        includeRepostsInFeed = true,
                                        hashtag = null,
                                        outboxRouting = true,
                                        ownPubkey = ownPubkey,
                                        onUserClick = onUserClick,
                                        modifier = Modifier.fillMaxSize(),
                                        contentPadding = followingContentPadding,
                                        topOverlayVisibility = chromeVisibility,
                                        onReply = onReply,
                                        onOpenReplies = onOpenReplies,
                                        onOpenLikes = onOpenLikes,
                                        onOpenReposts = onOpenReposts,
                                        onHashtagClick = { tag -> onOpenSearch("#$tag") },
                                        listState = currentFollowingListState,
                                        isActive = subscriptionFeedTab == FeedTab.Following,
                                        longBackgroundResetRequest = longBackgroundResetRequest,
                                    )
                                }
                            }
                        }
                    }

                    FeedTab.Global -> {
                        val ownerKey = ownPubkey ?: "anonymous"
                        FeedTimelinePane(
                            viewModelKey = "global-${FeedTab.Global.name}-" +
                                "${effectiveGlobalRelayUrl ?: "all"}-all-false-$ownerKey",
                            authorPubkey = null,
                            authorPubkeys = null,
                            relayUrl = effectiveGlobalRelayUrl,
                            includeRepostsInFeed = false,
                            hashtag = null,
                            startupTraceName = "Global",
                            ownPubkey = ownPubkey,
                            onUserClick = onUserClick,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = timelineContentPadding,
                            topOverlayVisibility = chromeVisibility,
                            onReply = onReply,
                            onOpenReplies = onOpenReplies,
                            onOpenLikes = onOpenLikes,
                            onOpenReposts = onOpenReposts,
                            onHashtagClick = { tag -> onOpenSearch("#$tag") },
                            listState = globalListState,
                            showPostRequest = deliveredShowPostRequest.takeIf { visibleFeedTab == FeedTab.Global },
                            isActive = subscriptionFeedTab == FeedTab.Global,
                            longBackgroundResetRequest = longBackgroundResetRequest,
                        )
                    }

                    FeedTab.Reactions -> {
                        if (accountSession == null || ownPubkey == null || !isFollowListLoaded) {
                            NoteSkeletonList(
                                contentPadding = timelineContentPadding,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            FeedTimelinePane(
                                viewModelKey = "reaction-${FeedTab.Reactions.name}-$ownPubkey",
                                authorPubkey = null,
                                // 自分の反応も並びに入れる（F9）。表示済みの投稿は自分の反応では動かさない（F10）。
                                authorPubkeys = (followedPubkeys + ownPubkey).distinct().sorted(),
                                relayUrl = null,
                                includeRepostsInFeed = false,
                                hashtag = null,
                                reactionTimeline = true,
                                // 並べ方は同じ ViewModel の見せ方だけを変える。切り替えても取り直さない。
                                popularReactions = reactionOrder == ReactionFeedOrder.Popular,
                                shareFollowedReplies = true,
                                startupTraceName = "Reactions",
                                ownPubkey = ownPubkey,
                                onUserClick = onUserClick,
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = timelineContentPadding,
                                topOverlayVisibility = chromeVisibility,
                                onReply = onReply,
                                onOpenReplies = onOpenReplies,
                                onOpenLikes = onOpenLikes,
                                onOpenReposts = onOpenReposts,
                                onHashtagClick = { tag -> onOpenSearch("#$tag") },
                                listState = reactionListState,
                                isActive = subscriptionFeedTab == FeedTab.Reactions,
                                longBackgroundResetRequest = longBackgroundResetRequest,
                            )
                        }
                    }
                }
            }
        }
        SnackbarHost(
            hostState = userBarSnackbar,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = bottomContentPadding),
        )
    }

    if (showFavoritesSheet) {
        FavoriteUsersSheet(
            followed = barEligible,
            favorites = userLists.favorites,
            pinned = userLists.pinned,
            syncFailed = accountSession?.feedUserLists?.syncFailed?.collectAsState()?.value == true,
            onSetFavorite = { pubkey, favorite -> accountSession?.feedUserLists?.setFavorite(pubkey, favorite) },
            onSetPinned = { pubkey, pinned -> accountSession?.feedUserLists?.setPinned(pubkey, pinned) },
            onReorderFavorites = {
                showFavoritesSheet = false
                reorderSheet = ReorderSheet(isFavorites = true, returnsToEditor = true)
            }.takeIf { shownFavorites.size > 1 },
            onReorderPinned = {
                showFavoritesSheet = false
                reorderSheet = ReorderSheet(isFavorites = false, returnsToEditor = true)
            }.takeIf { userBarOrder.pinned.size > 1 },
            onDismiss = { showFavoritesSheet = false },
        )
    }
    reorderSheet?.let { sheet ->
        ReorderUsersSheet(
            title = if (sheet.isFavorites) "お気に入りの並べ替え" else "固定の並べ替え",
            users = if (sheet.isFavorites) shownFavorites else userBarOrder.pinned,
            onReorder = { users ->
                accountSession?.feedUserLists?.let { store ->
                    if (sheet.isFavorites) store.reorderFavorites(users) else store.reorderPinned(users)
                }
            },
            onDismiss = {
                reorderSheet = null
                // 編集画面から開いたときは、編集に戻す。
                showFavoritesSheet = sheet.returnsToEditor
            },
        )
    }
}

@Composable
private fun FeedTabRow(
    tabs: List<FeedTab>,
    selectedTab: FeedTab,
    onTabSelected: (FeedTab) -> Unit,
) {
    PrimaryTabRow(
        selectedTabIndex = tabs.indexOf(selectedTab).coerceAtLeast(0),
        containerColor = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
        tabs.forEach { tab ->
            AppTab(
                selected = selectedTab == tab,
                onClick = { onTabSelected(tab) },
                label = tab.label,
                selectedContentColor = MaterialTheme.colorScheme.onBackground,
            )
        }
    }
}

@Composable
internal fun FeedTimelinePane(
    viewModelKey: String,
    authorPubkey: String?,
    authorPubkeys: List<String>?,
    relayUrl: String?,
    includeRepostsInFeed: Boolean,
    hashtag: String?,
    filterMutedUsers: Boolean = true,
    /** 起動からの表示時間を計るときの名前。ホームのフィードだけに付ける。 */
    startupTraceName: String? = null,
    /** 反応タブ（docs/reaction-feed-design.md 第2版）。 */
    reactionTimeline: Boolean = false,
    /** 反応タブを、直近3時間に反応した人の多い順で出す（docs/reaction-feed-design.md 第4版）。 */
    popularReactions: Boolean = false,
    /** 投稿者ごとに取得先のリレーを割り当てる（docs/feed-outbox-assignment-design.md）。 */
    outboxRouting: Boolean = false,
    /** 返信を反応タブと受け渡す（docs/reaction-feed-design.md 第3版 G10）。 */
    shareFollowedReplies: Boolean = false,
    ownPubkey: String?,
    onUserClick: (String) -> Unit,
    modifier: Modifier,
    contentPadding: PaddingValues,
    topOverlayVisibility: () -> Float,
    onReply: ((event: NostrEvent, preview: String) -> Unit)?,
    onOpenReplies: (eventId: String) -> Unit,
    onOpenLikes: (eventId: String) -> Unit,
    onOpenReposts: (eventId: String) -> Unit,
    onHashtagClick: ((tag: String) -> Unit)?,
    scrollToTopRequest: Int = 0,
    listState: LazyListState? = null,
    showPostRequest: ShowPostRequest? = null,
    onRefresh: (() -> Unit)? = null,
    isActive: Boolean = true,
    longBackgroundResetRequest: Int = 0,
    /** 当時のタイムライン（docs/timeline-at-post-design.md）。この時刻から過去へ読み、新着は取らない。 */
    historyUntil: Long? = null,
    /** 当時のタイムラインで、[historyUntil] からこの時刻までを別に取って上に足す（T4 第2版）。 */
    historyNewerUntil: Long? = null,
    /**
     * 一覧の一番古い投稿がこの時刻より古くなるまで、続きを自動で読む（当時のタイムラインで、対象の投稿まで
     * 届かせるため。docs/timeline-at-post-design.md T4）。読むのは [AUTO_LOAD_OLDER_MAX_PAGES] ページまで。
     */
    loadOlderThan: Long? = null,
    /** 最初に見せる投稿（当時のタイムライン。docs/timeline-at-post-design.md T4）。届くまで一覧を出さずに待つ。 */
    initialPostId: String? = null,
    /** false の間は一覧を出さず、購読だけを続ける（ユーザーの列での絞り込み中の、全員用のフィード）。 */
    showTimeline: Boolean = true,
    /** 一覧の投稿が変わるたびに呼ぶ。 */
    onEventsChanged: ((List<NostrEvent>) -> Unit)? = null,
    /** 著者を差し替えるまでスケルトンにする。使い回す ViewModel に残る、前の人の投稿を見せない。 */
    hideUntilAuthorsApplied: Boolean = false,
    /** 最初の投稿が届くまで、このフィードが持つ該当者の投稿を出す。その間の操作もこちらへ渡す。 */
    seedViewModel: FeedViewModel? = null,
    /** 画面に出た投稿。[listState] を渡したときだけ呼ぶ。 */
    onPostsSeen: ((List<NostrEvent>) -> Unit)? = null,
    onViewModel: ((FeedViewModel) -> Unit)? = null,
) {
    val viewModel: FeedViewModel = accountSessionViewModel(
        key = viewModelKey,
    ) { accountSession ->
        FeedViewModel(
            accountSession = accountSession,
            authorPubkey = authorPubkey,
            authorPubkeys = authorPubkeys,
            relayUrl = relayUrl,
            autoStart = false,
            includeRepostsInFeed = includeRepostsInFeed,
            hashtag = hashtag,
            filterMutedUsers = filterMutedUsers,
            startupTraceName = startupTraceName,
            reactionTimeline = reactionTimeline,
            feedEventKinds = setOf(1, POLL_EVENT_KIND),
            historyUntil = historyUntil,
            historyNewerUntil = historyNewerUntil,
            outboxRouting = outboxRouting,
            shareFollowedReplies = shareFollowedReplies,
        )
    }
    if (startupTraceName != null) {
        LaunchedEffect(Unit) { StartupTrace.mark("$startupTraceName.paneComposed") }
    }
    // 続きを自動で読み終えた（[loadOlderThan] より前まで届いた・読めるだけ読んだ）。
    var isAutoLoadOlderDone by remember(viewModel, loadOlderThan) { mutableStateOf(loadOlderThan == null) }
    if (loadOlderThan != null) {
        LaunchedEffect(viewModel, loadOlderThan) {
            var requested = 0
            viewModel.state
                .map { state ->
                    // リポストは元の投稿の時刻を持つので、一覧の位置の目安にしない。
                    val oldestAt = state.events.lastOrNull { it.id !in state.repostedByPubkeys }?.createdAt
                    AutoLoadOlderState(state.isInitialLoad, state.isLoadingMore, state.canLoadMore, oldestAt)
                }
                .distinctUntilChanged()
                .collect { s ->
                    if (s.initialLoad || s.loadingMore) return@collect
                    if (
                        !s.canLoadMore || s.oldestAt == null ||
                        s.oldestAt < loadOlderThan || requested >= AUTO_LOAD_OLDER_MAX_PAGES
                    ) {
                        isAutoLoadOlderDone = true
                        return@collect
                    }
                    requested++
                    viewModel.loadMore()
                }
        }
    }
    if (onViewModel != null) androidx.compose.runtime.SideEffect { onViewModel(viewModel) }
    val state by viewModel.state.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    var resetToTopRequest by remember(viewModel) { mutableIntStateOf(0) }
    var shouldStageInitialEvents by remember(viewModel) {
        mutableStateOf(viewModel.state.value.isInitialLoad)
    }

    var areAuthorsApplied by remember(viewModel, authorPubkeys) { mutableStateOf(viewModel.hasAuthors(authorPubkeys)) }
    LaunchedEffect(viewModel, authorPubkeys) {
        if (viewModel.updateAuthors(authorPubkeys)) {
            shouldStageInitialEvents = true
            resetToTopRequest++
        }
        areAuthorsApplied = true
    }
    if (onEventsChanged != null) {
        LaunchedEffect(state.events) { onEventsChanged(state.events) }
    }
    if (!showTimeline) {
        LaunchedEffect(viewModel) {
            // 出し直したときに、最初の読み込みと同じ段階表示で先頭へ動かさない（U15）。
            shouldStageInitialEvents = viewModel.state.value.isInitialLoad
            // 一覧を作り直すと、過去に出した「先頭へ戻す」要求がもう一度効いてしまうので捨てる。
            resetToTopRequest = 0
            // 隠れている間の新着を「新しい投稿 N件」に数える。出し直すと、一覧が実際の位置を伝え直す。
            viewModel.setAtTop(false)
        }
    }

    LaunchedEffect(state.engagementError) {
        val error = state.engagementError ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(error)
        viewModel.consumeEngagementError()
    }

    if (isActive) {
        LifecycleStartEffect(viewModel, longBackgroundResetRequest) {
            if (viewModel.resetToLatest(longBackgroundResetRequest)) {
                shouldStageInitialEvents = true
                resetToTopRequest++
            }
            viewModel.startSubscriptions()
            onStopOrDispose {
                viewModel.stopSubscriptions()
            }
        }
    }

    if (!showTimeline) return
    val waitsForFirstPosts = !areAuthorsApplied || (state.events.isEmpty() && state.isInitialLoad)
    val seed = if (seedViewModel != null && waitsForFirstPosts) {
        val everyone by seedViewModel.state.collectAsState()
        remember(everyone, authorPubkeys) { everyone.seedFor(authorPubkeys.orEmpty().toSet()) }
    } else {
        null
    }
    if (hideUntilAuthorsApplied && !areAuthorsApplied && seed == null) {
        NoteSkeletonList(contentPadding = contentPadding, modifier = Modifier.fillMaxSize())
        return
    }
    val popularRanking by viewModel.popularRanking.collectAsState()
    if (isActive && popularReactions) {
        LifecycleStartEffect(viewModel) {
            viewModel.startPopularRanking()
            onStopOrDispose { viewModel.stopPopularRanking() }
        }
    }
    if (popularReactions && listState != null) {
        // 並びを決め直したら先頭から見せる。一覧は先頭にいた投稿を追うので、配置の前に位置を指定する。
        var shownRankingVersion by remember(viewModel) { mutableStateOf(viewModel.popularRanking.value?.version) }
        SideEffect {
            val version = popularRanking?.version
            if (version != null && version != shownRankingVersion) {
                shownRankingVersion = version
                listState.requestScrollToItem(0)
            }
        }
    }
    val shownState = seed ?: if (popularReactions) {
        remember(state, popularRanking) { state.rankedBy(popularRanking) }
    } else {
        state
    }
    val shownViewModel = if (seed != null && seedViewModel != null) seedViewModel else viewModel
    // 先に出したら、本来の投稿に替わるときは段階表示をしない。出ている一覧が一度消えるため。
    var wasSeeded by remember(viewModel, authorPubkeys) { mutableStateOf(false) }
    if (seed != null) wasSeeded = true
    if (seedViewModel != null && listState != null) {
        // 本来の投稿に替わるとき、先頭にいたら先頭のままにする。何もしないと、増えた新しい投稿が上に隠れる。
        val seededLastTime = remember(viewModel) { booleanArrayOf(false) }
        androidx.compose.runtime.SideEffect {
            if (seededLastTime[0] && seed == null && listState.isAtAbsoluteTop()) listState.requestScrollToItem(0)
            seededLastTime[0] = seed != null
        }
    }
    if (onPostsSeen != null && listState != null && isActive) {
        val currentEvents = rememberUpdatedState(shownState.events)
        val currentOnPostsSeen = rememberUpdatedState(onPostsSeen)
        val density = LocalDensity.current
        val bottomPaddingPx = with(density) { contentPadding.calculateBottomPadding().roundToPx() }
        val minVisiblePx = with(density) { SeenMinVisibleHeight.roundToPx() }
        LaunchedEffect(listState, bottomPaddingPx) {
            snapshotFlow {
                val info = listState.layoutInfo
                // ヘッダーの下に隠れている分は、見たことにしない（offset はヘッダーの下端が0）。
                info.visibleItemsInfo.filter { item ->
                    val top = item.offset.coerceAtLeast(0)
                    val bottom = (item.offset + item.size).coerceAtMost(info.viewportEndOffset - bottomPaddingPx)
                    bottom - top >= minOf(minVisiblePx, item.size)
                }.mapNotNullTo(mutableSetOf()) { it.key as? String }
            }
                .distinctUntilChanged()
                .collect { ids -> currentOnPostsSeen.value(currentEvents.value.filter { it.id in ids }) }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // 並べ方を切り替えたら、一覧の内部の状態（段階表示など）を引き継がない。
        key(popularReactions) {
            NoteTimeline(
                state = shownState,
                emptyText = if (popularReactions) "直近3時間に反応された投稿はありません" else "ポストがありません",
                ownPubkey = ownPubkey,
                onUserClick = onUserClick,
                onLoadMore = viewModel::loadMore,
                onLoadMoreExplicitly = viewModel::loadMoreExplicitly,
                onLoadNewerStored = viewModel::loadNewerStored,
                onRetryHistory = viewModel::retryHistory,
                onResetHistory = {
                    viewModel.resetHistory()
                    shouldStageInitialEvents = true
                    resetToTopRequest++
                },
                onLike = shownViewModel::react,
                onUnlike = shownViewModel::unreact,
                onEmojiReact = shownViewModel::reactWithEmoji,
                onEmojiUnreact = shownViewModel::unreactWithEmoji,
                onDelete = shownViewModel::deleteEvent,
                modifier = modifier,
                contentPadding = contentPadding,
                topOverlayVisibility = topOverlayVisibility,
                onReply = onReply,
                onOpenReplies = onOpenReplies,
                onOpenLikes = onOpenLikes,
                onOpenReposts = onOpenReposts,
                onRefreshReactions = shownViewModel::refreshReactions,
                onRepost = shownViewModel::repost,
                onUnrepost = shownViewModel::unrepost,
                onReport = shownViewModel::reportEvent,
                onHashtagClick = onHashtagClick,
                scrollToTopRequest = scrollToTopRequest,
                resetToTopRequest = resetToTopRequest,
                showPostRequest = showPostRequest,
                initialPostId = initialPostId,
                initialPostSearchDone = isAutoLoadOlderDone,
                listState = listState,
                isRefreshing = shownState.isRefreshing,
                emptyStateDelayMillis = 500L,
                eventEnterFadeMillis = 150,
                stageInitialEvents = shouldStageInitialEvents && !wasSeeded,
                // 新着の件数は新着順の位置で数える。
                onAtTopChanged = { atTop ->
                    if (popularReactions) viewModel.setPopularAtTop(atTop) else viewModel.setAtTop(atTop)
                },
                atTopReportKey = viewModel,
                startupTraceName = startupTraceName,
                onRefresh = {
                    onRefresh?.invoke()
                    viewModel.refresh()
                },
            )
        }
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = contentPadding.calculateBottomPadding()),
        )
    }
}

private data class AutoLoadOlderState(
    val initialLoad: Boolean,
    val loadingMore: Boolean,
    val canLoadMore: Boolean,
    val oldestAt: Long?,
)

private const val AUTO_LOAD_OLDER_MAX_PAGES = 10

/** 投稿がこの高さだけ見えたら、見たことにする。 */
private val SeenMinVisibleHeight = 40.dp

/** 投稿したばかりの投稿を一覧で見せる要求。[sequence] は要求ごとに増やす。 */
data class ShowPostRequest(val sequence: Int, val eventId: String)

enum class FeedTab(val label: String) {
    Following("フォロー"),
    Global("グローバル"),
    /** フォロー中の人が反応した投稿（docs/reaction-feed-design.md）。ログイン中だけ出す。 */
    Reactions("反応"),
}

private data class ReorderSheet(val isFavorites: Boolean, val returnsToEditor: Boolean)

private enum class FollowingFeedMode {
    Following,
    Muted,
}

private const val ChromeSettleAnimationMillis = 140

private fun LazyListState.isAtAbsoluteTop(): Boolean =
    firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset == 0

/** 先頭の項目が見えている間は、その位置からクロームを隠せる量の上限を求める。 */
private fun LazyListState.chromeMaxFraction(collapseDistancePx: Int): Float {
    val first = layoutInfo.visibleItemsInfo.firstOrNull()
    val scrolledFromTopPx = when {
        first == null -> 0
        first.index != 0 -> null
        else -> (-first.offset).coerceAtLeast(0)
    }
    return feedChromeMaxFraction(scrolledFromTopPx, collapseDistancePx)
}

private fun String.relayDisplayName(): String =
    removePrefix("wss://").removePrefix("ws://").trimEnd('/')
