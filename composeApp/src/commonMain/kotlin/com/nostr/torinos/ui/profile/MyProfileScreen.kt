package com.nostr.torinos.ui.profile

import com.nostr.torinos.ui.connection.ConnectionMapScreen

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.runtime.collectAsState
import com.nostr.torinos.account.accountSessionViewModel
import com.nostr.torinos.ui.status.StatusComposerSheet
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.status.StatusPublishState
import com.nostr.torinos.ui.post.JournalListAtTop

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
    onOpenRelaySettings: () -> Unit = {},
    longBackgroundResetRequest: Int = 0,
    viewModel: MyProfileViewModel = accountSessionViewModel(
        key = "my-profile-$ownPubkey",
    ) { accountSession -> MyProfileViewModel(ownPubkey, accountSession) },
) {
    val pinnedViewModel: PinnedNotesViewModel = accountSessionViewModel(
        key = "my-pinned-$ownPubkey",
    ) { accountSession -> PinnedNotesViewModel(ownPubkey, accountSession) }
    val pinnedState by pinnedViewModel.state.collectAsState()
    val state by viewModel.state.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val ownerKey = ownPubkey
    val headerCollapse = rememberProfileHeaderCollapseState(ownPubkey, ownerKey)
    val listAtTop = remember(ownPubkey) { JournalListAtTop() }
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

    LaunchedEffect(viewModel) {
        viewModel.refreshProfile()
    }


    LaunchedEffect(state.generalStatusPublishState) {
        val succeeded = state.generalStatusPublishState as? StatusPublishState.Succeeded
        if (succeeded != null) {
            showStatusEdit = false
            viewModel.consumeGeneralStatusPublishResult(succeeded.eventId)
        }
    }

    // つながりマップ（docs/connection-map-design.md）。プロフィールの上に重ねずに置き換えて出す。
    var connectionMapOpen by rememberSaveable { mutableStateOf(false) }
    if (connectionMapOpen) {
        ConnectionMapScreen(
            root = ownPubkey,
            onBack = { connectionMapOpen = false },
            onUserClick = onUserClick,
        )
        return
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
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

        ProfileJournalLayout(
            pubkey = ownPubkey,
            profile = state.profile,
            onBack = onBack,
            onOpenSettings = onOpenSettings,
            bannerHeightPx = bannerHeightPx,
            collapse = headerCollapse,
            listAtTop = listAtTop,
            modifier = Modifier.padding(padding),
            header = {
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
                    onOpenConnectionMap = { connectionMapOpen = true },
                )
                HorizontalDivider()
                PinnedNotesHeaderSection(
                    state = pinnedState,
                    onOpenThread = onOpenReplies,
                    onUnpinUnusable = pinnedViewModel::unpinUnusable,
                )
            },
            journal = { journalModifier, headerCollapsed ->
                ProfileJournal(
                    pubkey = ownPubkey,
                    ownPubkey = ownPubkey,
                    snackbarHostState = snackbarHostState,
                    listAtTop = listAtTop,
                    modifier = journalModifier,
                    onOpenThread = onOpenReplies,
                    onReply = onReply,
                    onUserClick = onUserClick,
                    onOpenRelaySettings = onOpenRelaySettings,
                    longBackgroundResetRequest = longBackgroundResetRequest,
                    headerCollapsed = headerCollapsed,
                )
            },
        )
    }
}
