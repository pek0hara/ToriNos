package com.nostr.torinos.ui.profile

import androidx.compose.runtime.saveable.rememberSaveable
import com.nostr.torinos.interaction.InteractionStatsStore
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nostr.torinos.account.LocalAccountSession
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.ui.post.JournalListAtTop
import kotlinx.coroutines.delay
import androidx.compose.runtime.rememberCoroutineScope
import com.nostr.torinos.yo.YoSendState
import com.nostr.torinos.yo.defaultYoSender
import com.nostr.torinos.yo.PendingYoSends
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult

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
    onOpenStatusList: (() -> Unit)? = null,
    onOpenBookmarks: (() -> Unit)? = null,
    onOpenRelaySettings: () -> Unit = {},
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
    var showRelayList by remember(pubkey) { mutableStateOf(false) }
    val state by viewModel.state.collectAsState()
    val mutedPubkeys = accountSession?.muteStore?.mutedPubkeys?.collectAsState()?.value.orEmpty()
    val isMuted = mutedPubkeys.contains(pubkey)
    val snackbarHostState = remember { SnackbarHostState() }
    var deferredContentStarted by remember(pubkey) { mutableStateOf(false) }
    var bannerHeightPx by remember(pubkey) { mutableIntStateOf(0) }
    val headerCollapse = rememberProfileHeaderCollapseState(pubkey, ownerKey)
    val listAtTop = remember(pubkey) { JournalListAtTop() }

    LaunchedEffect(viewModel) {
        viewModel.refreshProfile()
    }

    LaunchedEffect(state.profile) {
        state.profile ?: return@LaunchedEffect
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

    // Yo（nostr-yo）。押してから少し待って送り、その間はスナックバーの「取り消す」でやめられる。
    // 待っている間に画面を離れたら送らない。
    val yoSigner = accountSession?.signer?.takeIf { !isOwnProfile && pubkey != ownPubkey && it.pubkey == ownPubkey }
    var yoState by remember(pubkey) { mutableStateOf<YoSendState?>(null) }
    val yoScope = rememberCoroutineScope()
    val pendingYo = remember(yoSigner, pubkey) {
        yoSigner?.let { signer ->
            PendingYoSends(
                scope = yoScope,
                send = defaultYoSender(signer)::send,
                onState = { _, next -> yoState = next },
            )
        }
    }
    LaunchedEffect(yoState) {
        when (val current = yoState) {
            YoSendState.Waiting -> {
                val result = snackbarHostState.showSnackbar(
                    message = "Yo! を送ります",
                    actionLabel = "取り消す",
                    duration = SnackbarDuration.Indefinite,
                )
                if (result == SnackbarResult.ActionPerformed) pendingYo?.cancel(pubkey)
            }
            YoSendState.Sent -> snackbarHostState.showSnackbar("Yo! を送りました")
            is YoSendState.Failed -> snackbarHostState.showSnackbar(current.message)
            else -> Unit
        }
    }
    val sendYo: (() -> Unit)? = pendingYo?.let { pending -> { pending.start(pubkey) } }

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

    // 自分とのやりとり（docs/interaction-ranking-design.md 3.2）。件数はフォロー一覧と同じ自分の集計から引くので、
    // 数字を出すための取得はしない（古ければ置き場が裏で取り直す）。
    val interactionStore = InteractionStatsStore.shared
    val interactionSummary by remember(ownPubkey) {
        ownPubkey?.let(interactionStore::observe) ?: kotlinx.coroutines.flow.flowOf(null)
    }.collectAsState(initial = null)
    LaunchedEffect(ownPubkey) { ownPubkey?.let(interactionStore::request) }
    val showsInteractions = ownPubkey != null && !isOwnProfile && pubkey != ownPubkey
    var interactionsOpen by rememberSaveable(pubkey) { mutableStateOf(false) }
    if (showsInteractions && interactionsOpen && ownPubkey != null) {
        InteractionTimelineScreen(
            subject = ownPubkey,
            other = pubkey,
            accountPubkey = ownPubkey,
            onBack = { interactionsOpen = false },
            onUserClick = onUserClick,
            onOpenThread = onOpenReplies,
        )
        return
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

        ProfileJournalLayout(
            pubkey = pubkey,
            profile = state.profile,
            onBack = onBack,
            bannerHeightPx = bannerHeightPx,
            collapse = headerCollapse,
            listAtTop = listAtTop,
            modifier = Modifier.padding(padding),
            header = {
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
                    onOpenBookmarks = onOpenBookmarks,
                    onYo = sendYo,
                    yoState = yoState,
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
                    interactionCount = interactionSummary?.takeIf { it.fetchedAtMillis > 0 }
                        ?.let { it.byPerson[pubkey]?.total ?: 0 },
                    onOpenInteractions = if (showsInteractions) {
                        { interactionsOpen = true }
                    } else {
                        null
                    },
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
                    pubkey = pubkey,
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
