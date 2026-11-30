package com.nostr.torinos.ui.profile

import com.nostr.torinos.ui.components.AppTab
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nostr.torinos.account.accountSessionViewModel
import com.nostr.torinos.account.LocalAccountSession
import com.nostr.torinos.ui.components.NoteTimeline
import com.nostr.torinos.ui.feed.FeedViewModel
import com.nostr.torinos.model.COMMENT_EVENT_KIND
import com.nostr.torinos.model.NostrEvent
import kotlinx.coroutines.delay

private const val DEFERRED_PROFILE_CONTENT_DELAY_MS = 800L

@Composable
fun UserProfileScreen(
    pubkey: String,
    onBack: (() -> Unit)? = null,
    isOwnProfile: Boolean = false,
    ownPubkey: String? = null,
    onUserClick: (String) -> Unit = {},
    onOpenFollowing: (() -> Unit)? = null,
    onOpenFollowers: (() -> Unit)? = null,
    onReply: ((event: NostrEvent, preview: String) -> Unit)? = null,
    onOpenReplies: (eventId: String) -> Unit = {},
    onOpenLikes: (eventId: String) -> Unit = {},
    onOpenReposts: (eventId: String) -> Unit = {},
    onOpenJournal: (() -> Unit)? = null,
    onOpenStatusList: (() -> Unit)? = null,
    longBackgroundResetRequest: Int = 0,
) {
    val ownerKey = ownPubkey ?: "anonymous"
    val accountSession = LocalAccountSession.current
    val viewModel: UserProfileViewModel = viewModel(
        key = "profile-$pubkey-$ownerKey",
    ) {
        UserProfileViewModel(pubkey, accountSession = accountSession)
    }
    val pinnedViewModel: PinnedNotesViewModel = viewModel(key = "pinned-$pubkey-$ownerKey") {
        PinnedNotesViewModel(pubkey, accountSession)
    }
    val pinnedState by pinnedViewModel.state.collectAsState()
    LifecycleStartEffect(pinnedViewModel) {
        pinnedViewModel.onVisible()
        onStopOrDispose { pinnedViewModel.onHidden() }
    }
    var showRelayList by remember(pubkey) { mutableStateOf(false) }
    var selectedTabName by rememberSaveable(pubkey) {
        mutableStateOf(ProfileTimelineTab.Posts.name)
    }
    val selectedTab = ProfileTimelineTab.entries.firstOrNull { it.name == selectedTabName }
        ?: ProfileTimelineTab.Posts
    val feedViewModel: FeedViewModel = accountSessionViewModel(
        key = "user-feed-$pubkey-$ownerKey-${selectedTab.name}",
    ) { accountSession ->
        FeedViewModel(
            accountSession = accountSession,
            authorPubkey = pubkey,
            relayUrl = null,
            autoStart = false,
            includeRepostsInFeed = true,
            includeRepliesInFeed = selectedTab == ProfileTimelineTab.PostsAndReplies,
            filterMutedUsers = false,
            feedEventKinds = if (selectedTab == ProfileTimelineTab.PostsAndReplies) {
                setOf(1, COMMENT_EVENT_KIND)
            } else {
                setOf(1)
            },
        )
    }
    val state by viewModel.state.collectAsState()
    val feedState by feedViewModel.state.collectAsState()
    val mutedPubkeys = accountSession?.muteStore?.mutedPubkeys?.collectAsState()?.value.orEmpty()
    val isMuted = mutedPubkeys.contains(pubkey)
    val snackbarHostState = remember { SnackbarHostState() }
    var deferredContentStarted by remember(pubkey) { mutableStateOf(false) }
    var bannerHeightPx by remember(pubkey) { mutableIntStateOf(0) }
    val profileListState = rememberSaveable(pubkey, saver = LazyListState.Saver) {
        LazyListState()
    }

    LaunchedEffect(viewModel) {
        viewModel.refreshProfile()
    }

    LaunchedEffect(state.profile) {
        val profile = state.profile ?: return@LaunchedEffect
        if (!deferredContentStarted) {
            deferredContentStarted = true
            viewModel.loadFollowingCount()
        }
    }

    LaunchedEffect(pubkey) {
        delay(DEFERRED_PROFILE_CONTENT_DELAY_MS)
        if (!deferredContentStarted) {
            deferredContentStarted = true
            viewModel.loadFollowingCount()
        }
    }

    LaunchedEffect(feedViewModel, state.profile) {
        state.profile?.let { feedViewModel.injectProfile(pubkey, it) }
    }

    if (deferredContentStarted) {
        LifecycleStartEffect(feedViewModel, longBackgroundResetRequest) {
            feedViewModel.resetToLatest(longBackgroundResetRequest)
            feedViewModel.startSubscriptions()
            onStopOrDispose {
                feedViewModel.stopSubscriptions()
            }
        }
    }

    LaunchedEffect(state.followError) {
        if (state.followError != null) {
            snackbarHostState.showSnackbar(state.followError!!)
            viewModel.clearFollowError()
        }
    }

    if (state.askFirstFollow) {
        FirstFollowDialog(
            onStartNewList = viewModel::confirmFirstFollow,
            onUsedElsewhere = viewModel::declineFirstFollow,
        )
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        if (showRelayList) {
            ProfileRelayListDialog(
                relayUrls = state.relayUrls,
                onDismiss = { showRelayList = false },
            )
        }

        val profileHeader: LazyListScope.() -> Unit = {
            item {
                ProfileHeader(
                    pubkey = pubkey,
                    profile = state.profile,
                    linkedProfiles = state.linkedProfiles,
                    isOwnProfile = isOwnProfile,
                    isFollowing = state.isFollowing,
                    isFollowLoading = state.isFollowLoading,
                    canFollow = state.canFollow,
                    isMuted = isMuted,
                    relayUrls = state.relayUrls,
                    generalStatus = state.generalStatus,
                    onOpenStatusList = onOpenStatusList,
                    onOpenJournal = onOpenJournal.takeIf { !isOwnProfile },
                    onFollow = viewModel::follow,
                    onUnfollow = viewModel::unfollow,
                    onMuteToggle = {
                        if (isMuted) accountSession?.muteStore?.unmute(pubkey)
                        else accountSession?.muteStore?.mute(pubkey)
                    },
                    onUserClick = onUserClick,
                    onBack = onBack,
                    showBackButton = false,
                    onBannerHeightChanged = { bannerHeightPx = it },
                )
                HorizontalDivider()
            }

            item {
                ProfileStatsRow(
                    followingCount = state.followingCount,
                    followerDisplay = followerStatDisplay(
                        stored = state.storedFollowerCount ?: state.unsavedFollowerCount,
                        isLoading = state.isFollowersLoading,
                        liveCount = state.followersCount,
                    ),
                    onFetchFollowers = viewModel::loadFollowersCount,
                    relayCount = state.relayUrls.size,
                    onOpenFollowing = onOpenFollowing,
                    onOpenFollowers = onOpenFollowers,
                    onOpenRelays = { showRelayList = true },
                )
                HorizontalDivider()
            }

            item {
                PrimaryTabRow(selectedTabIndex = selectedTab.ordinal) {
                    ProfileTimelineTab.entries.forEach { tab ->
                        AppTab(
                            selected = selectedTab == tab,
                            onClick = { selectedTabName = tab.name },
                            label = tab.label,
                        )
                    }
                }
                HorizontalDivider()
            }
            if (selectedTab == ProfileTimelineTab.Posts) {
                pinnedNotesItems(
                    state = pinnedState,
                    ownPubkey = ownPubkey,
                    onUserClick = onUserClick,
                    onOpenReplies = onOpenReplies,
                    onOpenLikes = onOpenLikes,
                    onOpenReposts = onOpenReposts,
                    onReply = onReply,
                    onUnpinUnusable = pinnedViewModel::unpinUnusable,
                )
            }
        }

        ProfileTimelineWithCollapsingHeader(
            listState = profileListState,
            pubkey = pubkey,
            profile = state.profile,
            onBack = onBack,
            bannerHeightPx = bannerHeightPx,
        ) {
            when (selectedTab) {
                ProfileTimelineTab.Posts -> NoteTimeline(
                    state = feedState,
                    ownPubkey = ownPubkey,
                    onUserClick = onUserClick,
                    onLoadMore = feedViewModel::loadMore,
                    onLike = feedViewModel::react,
                    onUnlike = feedViewModel::unreact,
                    onEmojiReact = feedViewModel::reactWithEmoji,
                    onEmojiUnreact = feedViewModel::unreactWithEmoji,
                    onDelete = feedViewModel::deleteEvent,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding),
                    onReply = onReply,
                    onOpenReplies = onOpenReplies,
                    onOpenLikes = onOpenLikes,
                    onOpenReposts = onOpenReposts,
                    onRepost = feedViewModel::repost,
                    onUnrepost = feedViewModel::unrepost,
                    onReport = feedViewModel::reportEvent,
                    emptyText = "このユーザーのポストはありません",
                    listState = profileListState,
                    header = profileHeader,
                )
                ProfileTimelineTab.PostsAndReplies -> NoteTimeline(
                    state = feedState,
                    ownPubkey = ownPubkey,
                    onUserClick = onUserClick,
                    onLoadMore = feedViewModel::loadMore,
                    onLike = feedViewModel::react,
                    onUnlike = feedViewModel::unreact,
                    onEmojiReact = feedViewModel::reactWithEmoji,
                    onEmojiUnreact = feedViewModel::unreactWithEmoji,
                    onDelete = feedViewModel::deleteEvent,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding),
                    onReply = onReply,
                    onOpenReplies = onOpenReplies,
                    onOpenLikes = onOpenLikes,
                    onOpenReposts = onOpenReposts,
                    onRepost = feedViewModel::repost,
                    onUnrepost = feedViewModel::unrepost,
                    onReport = feedViewModel::reportEvent,
                    emptyText = "このユーザーのポストと返信はありません",
                    listState = profileListState,
                    header = profileHeader,
                )
            }
        }
    }
}
