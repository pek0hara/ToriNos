package com.nostr.torinos.ui.profile

import com.nostr.torinos.ui.components.AppTab
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.compose.LifecycleStartEffect
import com.nostr.torinos.account.accountSessionViewModel
import com.nostr.torinos.ui.components.NoteTimeline
import com.nostr.torinos.ui.feed.FeedViewModel
import com.nostr.torinos.ui.status.StatusComposerSheet
import com.nostr.torinos.model.COMMENT_EVENT_KIND
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.status.StatusPublishState

@Composable
fun MyProfileScreen(
    ownPubkey: String,
    onBack: (() -> Unit)? = null,
    onOpenFollowing: () -> Unit = {},
    onOpenFollowers: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onOpenAccountSwitcher: () -> Unit = {},
    onOpenStatus: () -> Unit = {},
    onUserClick: (String) -> Unit = {},
    onReply: ((event: NostrEvent, preview: String) -> Unit)? = null,
    onOpenReplies: (eventId: String) -> Unit = {},
    onOpenLikes: (eventId: String) -> Unit = {},
    onOpenReposts: (eventId: String) -> Unit = {},
    longBackgroundResetRequest: Int = 0,
    viewModel: MyProfileViewModel = accountSessionViewModel(
        key = "my-profile-$ownPubkey",
    ) { accountSession -> MyProfileViewModel(ownPubkey, accountSession) },
) {
    val pinnedViewModel: PinnedNotesViewModel = accountSessionViewModel(
        key = "my-pinned-$ownPubkey",
    ) { accountSession -> PinnedNotesViewModel(ownPubkey, accountSession) }
    val pinnedState by pinnedViewModel.state.collectAsState()
    LifecycleStartEffect(pinnedViewModel) {
        pinnedViewModel.onVisible()
        onStopOrDispose { pinnedViewModel.onHidden() }
    }
    var selectedTabName by rememberSaveable(ownPubkey) {
        mutableStateOf(ProfileTimelineTab.Posts.name)
    }
    val selectedTab = ProfileTimelineTab.entries.firstOrNull { it.name == selectedTabName }
        ?: ProfileTimelineTab.Posts
    // 選択中のタブぶんだけFeedViewModel(内部でFeedControllerも生成)を作る。
    // 両タブぶんを無条件に構築すると、表示していない方のタブの生成コストまで
    // 画面を開く瞬間の同じフレームに乗ってしまう。
    val feedViewModel: FeedViewModel = accountSessionViewModel(
        key = "my-feed-$ownPubkey-${selectedTab.name}",
    ) { accountSession ->
        FeedViewModel(
            accountSession = accountSession,
            authorPubkey = ownPubkey,
            autoStart = false,
            includeRepostsInFeed = true,
            includeRepliesInFeed = selectedTab == ProfileTimelineTab.PostsAndReplies,
            feedEventKinds = if (selectedTab == ProfileTimelineTab.PostsAndReplies) {
                setOf(1, COMMENT_EVENT_KIND)
            } else {
                setOf(1)
            },
        )
    }

    val state by viewModel.state.collectAsState()
    val feedState by feedViewModel.state.collectAsState()
    var showRelayList by remember(ownPubkey) { mutableStateOf(false) }
    // どの鉛筆も同じ編集シートを開き、押した項目の欄から始める。null は「プロフィールを編集」から開いたとき。
    var profileEditField by remember(ownPubkey) { mutableStateOf<EditProfileField?>(null) }
    var showProfileEdit by remember(ownPubkey) { mutableStateOf(false) }
    var showStatusEdit by remember(ownPubkey) { mutableStateOf(false) }
    var bannerHeightPx by remember(ownPubkey) { mutableIntStateOf(0) }
    val editProfileViewModel = accountSessionViewModel<EditProfileViewModel>(
        key = "edit-profile-$ownPubkey",
    ) { accountSession -> EditProfileViewModel(accountSession = accountSession) }
    fun openProfileEdit(field: EditProfileField?) {
        // 開く前に読み込み中へ切り替える。前回の読み込み結果のまま一瞬入力できる状態で開くと、
        // 最初のフォーカスがその間に当たって、読み込みで欄が無効になったときに外れてしまう。
        editProfileViewModel.reload()
        profileEditField = field
        showProfileEdit = true
    }
    val profileListState = rememberSaveable(ownPubkey, saver = LazyListState.Saver) {
        LazyListState()
    }

    LaunchedEffect(viewModel) {
        viewModel.refreshProfile()
    }

    LaunchedEffect(state.profile) {
        val profile = state.profile ?: return@LaunchedEffect
        feedViewModel.injectProfile(ownPubkey, profile)
    }

    LifecycleStartEffect(feedViewModel, longBackgroundResetRequest) {
        feedViewModel.resetToLatest(longBackgroundResetRequest)
        feedViewModel.startSubscriptions()
        onStopOrDispose {
            feedViewModel.stopSubscriptions()
        }
    }

    LaunchedEffect(state.generalStatusPublishState) {
        val succeeded = state.generalStatusPublishState as? StatusPublishState.Succeeded
        if (succeeded != null) {
            showStatusEdit = false
            viewModel.consumeGeneralStatusPublishResult(succeeded.eventId)
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0),
    ) { padding ->
        if (showProfileEdit) {
            EditProfileSheet(
                pubkey = ownPubkey,
                initialField = profileEditField,
                onDismiss = {
                    showProfileEdit = false
                    profileEditField = null
                },
                viewModel = editProfileViewModel,
                onSaved = { viewModel.applyProfile(it) },
            )
        }
        if (showRelayList) {
            ProfileRelayListDialog(
                relayUrls = state.relayUrls,
                onDismiss = { showRelayList = false },
            )
        }
        if (showStatusEdit) {
            StatusComposerSheet(
                title = "ステータス",
                actionLabel = if (state.generalStatus == null) "追加" else "保存",
                categorySelectionEnabled = false,
                initialStatusTag = PROFILE_GENERAL_STATUS_TAG,
                initialContent = state.generalStatus?.content.orEmpty(),
                initialExpiration = state.generalStatus?.expiration,
                initialReferenceUrl = state.generalStatus?.referenceUrl.orEmpty(),
                isPublishing = state.generalStatusPublishState is StatusPublishState.Publishing,
                errorMessage = (state.generalStatusPublishState as? StatusPublishState.Failed)?.message,
                onDismiss = {
                    showStatusEdit = false
                    viewModel.clearGeneralStatusError()
                },
                onSubmit = viewModel::publishStatus,
                onDelete = state.generalStatus?.let {
                    { _: String -> viewModel.deleteGeneralStatus() }
                },
                onOpenStatusList = {
                    showStatusEdit = false
                    viewModel.clearGeneralStatusError()
                    onOpenStatus()
                },
            )
        }

        val profileHeader: LazyListScope.() -> Unit = {
            item {
                ProfileHeader(
                    pubkey = ownPubkey,
                    profile = state.profile,
                    linkedProfiles = state.linkedProfiles,
                    isOwnProfile = true,
                    relayUrls = state.relayUrls,
                    generalStatus = state.generalStatus,
                    onEditGeneralStatus = { showStatusEdit = true },
                    onUserClick = onUserClick,
                    onBack = onBack,
                    onEditBanner = { openProfileEdit(EditProfileField.Images) },
                    onEditAvatar = { openProfileEdit(EditProfileField.Images) },
                    onOpenAccountSwitcher = onOpenAccountSwitcher,
                    onEditName = { openProfileEdit(EditProfileField.DisplayName) },
                    onEditAbout = { openProfileEdit(EditProfileField.About) },
                    onEditProfile = { openProfileEdit(null) },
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
                    onFetchFollowers = viewModel::fetchFollowers,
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
            pubkey = ownPubkey,
            profile = state.profile,
            onBack = onBack,
            onOpenSettings = onOpenSettings,
            bannerHeightPx = bannerHeightPx,
        ) {
            NoteTimeline(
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
                listState = profileListState,
                header = profileHeader,
            )
        }
    }
}
