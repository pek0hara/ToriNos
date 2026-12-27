package com.nostr.torinos

import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.DisposableEffect
import com.nostr.torinos.article.*
import com.nostr.torinos.ui.article.MatometrActions
import com.nostr.torinos.ui.article.LocalMatometrActions
import com.nostr.torinos.ui.article.ArticleDraftListScreen
import com.nostr.torinos.ui.post.restoreReplyTarget
import com.nostr.torinos.ui.post.PostSheetInitialState
import com.nostr.torinos.ui.post.PendingPostInput
import com.nostr.torinos.ui.post.PendingPostInputs
import com.nostr.torinos.ui.post.PendingPostInputDialog
import kotlinx.coroutines.flow.first
import com.nostr.torinos.model.extractNostrEventReferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import com.nostr.torinos.chat.pendingInvites
import kotlin.coroutines.cancellation.CancellationException
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.dropUnlessResumed
import com.nostr.torinos.account.AccountSession
import com.nostr.torinos.account.AccountSessions
import com.nostr.torinos.account.accountSessionViewModel
import com.nostr.torinos.crypto.isWebPlatform
import com.nostr.torinos.crypto.isWriteSupported
import com.nostr.torinos.model.COMMENT_EVENT_KIND
import com.nostr.torinos.model.NoteContext
import com.nostr.torinos.model.ReplyTarget
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrProfile
import com.nostr.torinos.model.noteContextForChannel
import com.nostr.torinos.network.deleteLegacyChannelCacheDatabase
import com.nostr.torinos.ui.channel.ChannelReplyContextBuilder
import com.nostr.torinos.ui.channel.channelComposerRelayContext
import com.nostr.torinos.emoji.EmojiSetAddress
import com.nostr.torinos.ui.components.CustomEmojiOpenRequest
import com.nostr.torinos.ui.components.sideDrawerWidth
import com.nostr.torinos.ui.components.DrawerBackHandler
import com.nostr.torinos.ui.components.LocalCustomEmojiNavigator
import com.nostr.torinos.network.RelayPublishResult
import com.nostr.torinos.network.DisplayPreferencesStore
import com.nostr.torinos.network.RelayStore
import com.nostr.torinos.network.resolveReplyTarget
import com.nostr.torinos.ui.article.ArticleDetailScreen
import com.nostr.torinos.ui.article.ArticleEditorScreen
import com.nostr.torinos.ui.article.ArticleHubScreen
import com.nostr.torinos.ui.article.UserArticleListScreen
import com.nostr.torinos.ui.channel.ChannelListScreen
import com.nostr.torinos.ui.channel.ChannelScreen
import com.nostr.torinos.ui.components.AppFloatingActionButton
import com.nostr.torinos.ui.components.LocalArticleNavigator
import com.nostr.torinos.ui.components.LocalQuotePostHandler
import com.nostr.torinos.ui.feed.FeedTab
import com.nostr.torinos.ui.feed.FeedChromeState
import com.nostr.torinos.ui.feed.FeedScreen
import com.nostr.torinos.ui.feed.shouldResetFeedAfterBackground
import com.nostr.torinos.ui.notification.NotificationsDrawer
import com.nostr.torinos.ui.notification.NotificationsViewModel
import com.nostr.torinos.ui.notification.NotificationTargetDestination
import com.nostr.torinos.ui.settings.MuteListScreen
import com.nostr.torinos.ui.settings.NgWordScreen
import com.nostr.torinos.ui.components.rememberDismissKeyboard
import com.nostr.torinos.ui.components.TopLevelBackHandler
import com.nostr.torinos.ui.post.FeedInlineComposerBackHandler
import com.nostr.torinos.ui.post.FeedInlinePostComposer
import com.nostr.torinos.ui.post.JournalScreen
import com.nostr.torinos.ui.post.PostViewModel
import com.nostr.torinos.ui.post.postFromFeedInline
import com.nostr.torinos.ui.profile.FollowListMode
import com.nostr.torinos.ui.profile.FollowListScreen
import com.nostr.torinos.ui.profile.MyProfileScreen
import com.nostr.torinos.ui.profile.UserProfileScreen
import com.nostr.torinos.ui.relay.RelaySettingsScreen
import com.nostr.torinos.ui.search.SearchScreen
import com.nostr.torinos.ui.settings.AccountSwitcherSheet
import com.nostr.torinos.ui.settings.CustomEmojiSettingsScreen
import com.nostr.torinos.ui.settings.SettingsPage
import com.nostr.torinos.ui.settings.SettingsScreen
import com.nostr.torinos.ui.service.EmojiServiceHeader
import com.nostr.torinos.ui.service.ServiceTab
import com.nostr.torinos.ui.status.StatusScreen
import com.nostr.torinos.ui.thread.ThreadScreen
import com.nostr.torinos.ui.thread.ThreadViewModel
import com.nostr.torinos.util.loggingExceptionHandler
import com.nostr.torinos.util.logException
import kotlinx.serialization.Serializable
import kotlin.time.Clock

// 型安全なルート定義（パラメータ付き画面）
@Serializable data class ChannelRoute(val channelId: String)
/** NIP-29 のグループのチャット画面。 */
@Serializable data class GroupChatRoute(val relayUrl: String, val groupId: String)
@Serializable data class DmConversationRoute(val conversationKey: String)
/** NIP-29 のスレッド（Buzz のスレッド、フォーラムの投稿、kind 11）。 */
@Serializable data class GroupThreadRoute(val relayUrl: String, val groupId: String, val rootId: String)
/** NIP-29 のフォーラム（Buzz の forum チャンネル、kind 11 のグループ）。 */
@Serializable data class GroupForumRoute(val relayUrl: String, val groupId: String)
/** Buzz コミュニティ内の検索（docs/buzz-search-design.md）。 */
@Serializable data class BuzzSearchRoute(val relayUrl: String)
@Serializable data class ProfileRoute(val pubkey: String)
@Serializable data class ArticleRoute(val pubkey: String, val identifier: String)
@Serializable data class ArticleDraftRoute(val draftId: String)
@Serializable data class ArticleEditorRoute(val pubkey: String, val identifier: String)
@Serializable data class UserArticlesRoute(val pubkey: String)
/** ある人のブックマーク（docs/bookmark-design.md B17）。 */
@Serializable data class UserBookmarksRoute(val pubkey: String)
@Serializable data class FollowingRoute(val pubkey: String)
@Serializable data class FollowersRoute(val pubkey: String)
@Serializable data class SearchRoute(val query: String = "")
/** 設定の分類ごとの画面。[page] は [SettingsPage.key]。 */
@Serializable data class SettingsPageRoute(val page: String)
@Serializable data class CustomEmojiRoute(
    val query: String = "",
    val imageUrl: String = "",
    val setAddress: String = "",
)
/** 当時のタイムライン（docs/timeline-at-post-design.md）。 */
@Serializable data class TimelineAtRoute(val eventId: String, val createdAt: Long)
/** つながりマップ（docs/connection-map-design.md C14）。[root]を中心にする。 */
@Serializable data class ConnectionMapRoute(val root: String)
@Serializable data class ThreadRoute(
    val eventId: String,
    val initialTab: String = "auto",
    val source: String = "",
    val channelId: String = "",
)

private const val ThreadSourceChannel = "channel"
internal enum class PendingKeyAction {
    NewPost,
    Article,
    Reply,
    Quote,
    Profile,
    Status,
    Journal,
}

@Composable
internal fun AppSessionCoordinator(
    accountSession: AccountSession?,
    ageVerificationStatus: String?,
    isAgeVerificationLoaded: Boolean,
    onAgeVerificationChanged: (String?) -> Unit,
    pendingComposerRequests: PendingComposerRequestHolder,
    guestWelcome: GuestWelcomeRequest,
) {
        val nav = rememberNavController()
        val backStackEntry by nav.currentBackStackEntryAsState()
        val currentRoute = backStackEntry?.destination?.route
        // 設定の分類ごとの画面にいるときも、フッターやレールの「設定」を選択中にする。
        val isSettingsRoute = currentRoute == "settings" ||
            backStackEntry?.destination?.hasRoute<SettingsPageRoute>() == true
        // 簡易コンポーザーと PostSheet が同じ入力状態・送信処理を共有する。
        val postViewModel = accountSessionViewModel<PostViewModel>(
            key = "post-composer",
        ) { session -> PostViewModel(session) }
        val postState by postViewModel.state.collectAsState()
        val useFooterComposer by DisplayPreferencesStore.useFooterComposer.collectAsState()
        val dismissInlineKeyboard = rememberDismissKeyboard()
        val scope = rememberCoroutineScope()
        var showQuoteInputChoice by remember { mutableStateOf(false) }
        val input = accountSessionViewModel<ComposerInputViewModel>("composer-input") { session ->
            ComposerInputViewModel(session, postViewModel, pendingComposerRequests)
        }
        val composer = input.composer
        fun offerPendingInputs(opening: Long) = input.offerPendingInputs(opening)
        fun quoteSelected(newPost: Boolean) = input.quoteSelected(newPost)
        LaunchedEffect(input.navigationDraftId) {
            input.navigationDraftId?.let { id ->
                nav.navigate(ArticleDraftRoute(id))
                input.navigationDraftId = null
            }
        }
        LaunchedEffect(composer.presentation, composer.openingGeneration) {
            when (composer.presentation) {
                ComposerPresentation.FeedInline -> offerPendingInputs(composer.openingGeneration)
                ComposerPresentation.Hidden -> { input.showPendingInputs = false; input.pendingInputs = emptyList() }
                ComposerPresentation.FullScreen -> Unit
            }
        }
        val matometrActions = MatometrActions(quote = {
            if (input.snapshot() != null) showQuoteInputChoice = true else quoteSelected(true)
        }, article = input::createMatometr, openNote = { nav.navigate(ThreadRoute(it)) }, cancelAdd = {
            // Adding to a draft started from its editor; cancelling returns there instead of leaving the user on the feed.
            val session = accountSession
            val target = session?.matometrSelection?.state?.value?.targetDraftId
            session?.matometrSelection?.cancel()
            if (target != null) nav.navigate(ArticleDraftRoute(target))
        })
        if (showQuoteInputChoice) AlertDialog(onDismissRequest = { showQuoteInputChoice = false },
            title = { Text("引用をどの入力に追加しますか？") },
            text = { Text("現在の入力を保ったまま追加するか、現在の入力を一時的に保持して別投稿を作成できます。保留入力は投稿を開いたときに適用・破棄を選べます。アプリ終了やアカウント切替で消えます。") },
            confirmButton = { TextButton(onClick = { showQuoteInputChoice = false; quoteSelected(false) }) {
                Text(if (composer.replyNoteContext is NoteContext.Channel) "チャンネル投稿に追加" else if (composer.replyTarget != null) "返信に追加" else "既存入力へ追加")
            } }, dismissButton = { TextButton(onClick = { showQuoteInputChoice = false; quoteSelected(true) }) { Text("別投稿を作成") } })
        input.matometrError?.let { message -> AlertDialog(onDismissRequest = { input.matometrError = null }, title = { Text("入力を引き継げませんでした") }, text = { Text(message) },
            confirmButton = { TextButton(onClick = { input.matometrError = null }) { Text("閉じる") } }) }
        val snackbarHostState = remember { SnackbarHostState() }
        var publishFailureDialogRelays by remember { mutableStateOf<List<String>?>(null) }
        val uiExceptionHandler = remember {
            loggingExceptionHandler("App", "Uncaught UI coroutine exception")
        }

        com.nostr.torinos.ui.zap.ZapEventHost(accountSession) { message ->
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message)
        }

        // リポストは1タップで送れて誤操作しやすいので、投稿と同じ完了表示を出す。
        // 失敗したリレーがあればタップで一覧を開ける（投稿と同じ）。
        LaunchedEffect(accountSession?.pubkey) {
            val pubkey = accountSession?.pubkey ?: return@LaunchedEffect
            com.nostr.torinos.engagement.RepostNotices.results.collect { notice ->
                if (notice.authorPubkey != pubkey) return@collect
                // 表示は閉じるまで戻らないので、次の知らせを受け取れるよう別に出す。
                launch {
                    snackbarHostState.currentSnackbarData?.dismiss()
                    snackbarHostState.showSnackbar(PublishResultSnackbarVisuals(notice.result, subject = notice.subject))
                }
            }
        }

        // 検索結果・ブックマークの一覧のカードの操作の失敗（ui/timeline/CardEngagementActions.kt）。
        LaunchedEffect(accountSession?.pubkey) {
            val pubkey = accountSession?.pubkey ?: return@LaunchedEffect
            com.nostr.torinos.ui.timeline.EngagementNotices.results.collect { notice ->
                if (notice.accountPubkey != pubkey) return@collect
                launch {
                    snackbarHostState.currentSnackbarData?.dismiss()
                    snackbarHostState.showSnackbar(notice.message)
                }
            }
        }

        // ブックマークの結果（docs/bookmark-design.md B5）。外したときは「元に戻す」を付ける。
        LaunchedEffect(accountSession?.pubkey) {
            val pubkey = accountSession?.pubkey ?: return@LaunchedEffect
            com.nostr.torinos.bookmark.BookmarkNotices.results.collect { notice ->
                if (notice.accountPubkey != pubkey) return@collect
                launch {
                    snackbarHostState.currentSnackbarData?.dismiss()
                    val result = snackbarHostState.showSnackbar(
                        message = notice.message,
                        actionLabel = if (notice.undo != null) "元に戻す" else null,
                        duration = androidx.compose.material3.SnackbarDuration.Short,
                    )
                    if (result == androidx.compose.material3.SnackbarResult.ActionPerformed) notice.undo?.invoke()
                }
            }
        }

        // 投稿の固定・解除の結果（docs/pinned-notes-design.md）。メニューを閉じた後でも出す。
        LaunchedEffect(accountSession?.pubkey) {
            val pubkey = accountSession?.pubkey ?: return@LaunchedEffect
            com.nostr.torinos.pin.PinNotices.results.collect { notice ->
                if (notice.authorPubkey != pubkey) return@collect
                val message = notice.message ?: return@collect
                launch {
                    snackbarHostState.currentSnackbarData?.dismiss()
                    snackbarHostState.showSnackbar(message)
                }
            }
        }

        val ownPubkey = accountSession?.pubkey
        var ownProfile by remember { mutableStateOf<NostrProfile?>(null) }
        val isAccountLoaded = true
        val notificationsViewModel = ownPubkey?.let { pubkey ->
            viewModel<NotificationsViewModel>(
                key = "notifications-$pubkey",
                // 通知のドロワーも同じキーでこれを使うので、Yo を返す送信器もここで渡す（先に作った方が使われる）。
                factory = viewModelFactory {
                    initializer {
                        NotificationsViewModel(
                            pubkey,
                            accountSession.muteStore,
                            accountSession.signer.takeIf { it.pubkey == pubkey }?.let { com.nostr.torinos.yo.defaultYoSender(it) },
                        )
                    }
                },
            )
        }
        val notificationsState = notificationsViewModel?.state?.collectAsState()?.value
        var feedScrollToTopRequest by remember { mutableStateOf(0) }
        var currentFeedTab by remember { mutableStateOf(FeedTab.Following) }
        var feedScrollToTopTargetTab by remember { mutableStateOf(FeedTab.Following) }
        var feedTabChangeRequest by remember { mutableStateOf(0) }
        // 投稿したばかりの自分の投稿を、フィードの開いているタブで見せる。
        var feedShowPostRequest by remember { mutableStateOf<com.nostr.torinos.ui.feed.ShowPostRequest?>(null) }
        val feedChromeState = remember { FeedChromeState() }
        // ジャーナルでカレンダーをスクロールで畳んでいる間は、フッターも一緒に隠す。
        var journalFooterHidden by remember { mutableStateOf(false) }
        var feedLongBackgroundResetRequest by remember { mutableStateOf(0) }
        var backgroundedAtMillis by remember { mutableStateOf<Long?>(null) }
        var showAccountSwitcher by remember(ownPubkey) { mutableStateOf(false) }
        var relaySettingsNavigationRequest by remember { mutableStateOf(0) }
        val drawerCoordinator = rememberDrawerCoordinator(scope)
        val sidePanelWidth = LocalSidePanelWidth.current
        val isSidePanelMode = sidePanelWidth != null
        val sidePanelNavigator = rememberSidePanelNavigator()
        val profileDrawerStateHolder = rememberSaveableStateHolder()
        var lastProfileDrawerPubkey by rememberSaveable { mutableStateOf<String?>(null) }
        val profileDrawerStateOwners = remember { mutableMapOf<String, String?>() }
        var handledProfileNavigationSessionId by remember { mutableStateOf(0) }
        val notificationsDrawerState = drawerCoordinator.notificationsState
        val profileDrawerState = drawerCoordinator.profileState
        val followingFeedListState = remember { LazyListState() }
        val globalFeedListState = remember { LazyListState() }
        var currentServiceTab by remember { mutableStateOf(ServiceTab.Articles) }
        /** 通常の投稿などから開いたグループへのリンク。チャットタブが受け取って消す。 */
        var pendingGroupLink by remember { mutableStateOf<String?>(null) }
        val footerConfig by DisplayPreferencesStore.footerConfig.collectAsState()
        val showFooterBar by DisplayPreferencesStore.showFooterBar.collectAsState()
        // 記事タブの著者の絞り込みは最後に開いたものを端末に保存し、再起動やアカウント切り替えでも保つ。
        val articleAuthorFilter by DisplayPreferencesStore.articleAuthorFilter.collectAsState()
        // タグの絞り込みはリレー切り替えでは維持し、アカウント切り替えとアプリ再起動で外す。
        var articleTopic by remember { mutableStateOf<String?>(null) }
        // 記事へのコメントは投稿後にスレッドへ遷移せず、記事詳細のコメント一覧を取り直す。
        var articleCommentParentId by remember { mutableStateOf<String?>(null) }
        var articleCommentPostedSignal by remember { mutableStateOf(0) }
        val appLifecycle = LocalLifecycleOwner.current.lifecycle

        LaunchedEffect(appLifecycle) {
            appLifecycle.currentStateFlow.collect { state ->
                val nowMillis = Clock.System.now().toEpochMilliseconds()
                if (state.isAtLeast(Lifecycle.State.STARTED)) {
                    backgroundedAtMillis?.let { backgroundedAt ->
                        if (shouldResetFeedAfterBackground(backgroundedAt, nowMillis)) {
                            feedLongBackgroundResetRequest++
                        }
                    }
                    backgroundedAtMillis = null
                } else if (backgroundedAtMillis == null) {
                    backgroundedAtMillis = nowMillis
                }
            }
        }

        fun openProfileDrawer(pubkey: String) {
            drawerCoordinator.openProfile(pubkey)
        }










        // 作者の記事一覧がすでにスタックにあれば、積み増さずにそこへ戻る。
        fun openUserArticles(pubkey: String) {
            if (!nav.popBackStack(UserArticlesRoute(pubkey), inclusive = false)) {
                nav.navigate(UserArticlesRoute(pubkey))
            }
        }

        fun openNotificationsDrawer() {
            drawerCoordinator.openNotifications()
        }

        fun closeProfileDrawerAndThen(action: () -> Unit) {
            drawerCoordinator.closeProfileAndThen(action)
        }

        fun currentProfileRoute(): String? {
            val route = nav.currentBackStackEntry?.destination?.route ?: currentRoute ?: return null
            val routeName = route.substringBefore("/")
            return route.takeIf { it == "myprofile" || routeName.endsWith("ProfileRoute") }
        }

        fun navigateTopLevelRoute(route: String) {
            if (currentRoute == route) return
            currentProfileRoute()?.let { profileRoute ->
                nav.popBackStack(route = profileRoute, inclusive = true)
            }
            val activeRoute = nav.currentBackStackEntry?.destination?.route
            if (activeRoute == route) return
            val poppedToFeed = nav.popBackStack(route = "feed", inclusive = true, saveState = true)
            if (!poppedToFeed) {
                activeRoute?.let { nav.popBackStack(route = it, inclusive = true, saveState = true) }
            }
            nav.navigate(route) {
                launchSingleTop = true
                restoreState = true
            }
        }

        fun openArticleTopic(topic: String) {
            articleTopic = topic
            currentServiceTab = ServiceTab.Articles
            // 記事タブがスタックにあればそこまで戻し、途中の一覧や詳細を積み残さない。
            if (!nav.popBackStack(route = "services", inclusive = false)) {
                navigateTopLevelRoute("services")
            }
        }

        fun hasBackStackEntry(route: String): Boolean =
            runCatching { nav.getBackStackEntry(route) }.isSuccess

        fun navigateFeedTab() {
            feedChromeState.collapseFraction = 0f
            if (isWebPlatform) {
                if (currentRoute == "feed") return
                // URL の #services などから直接起動すると、グラフの起点のフィードが下に残る（[feed, services]）。
                // このとき popUpTo(グラフ) + restoreState で移ると、フィードの保存先に [feed, services] ごと保存して
                // すぐ復元するため、元の画面に戻ってフィードを開けなかった。フィードのすぐ上の画面から上を保存して取り除く。
                // popBackStack("feed", inclusive = false) で保存すると保存先がフィードに結び付き、後でフィードへ移ったときに
                // 取り除いた画面が復元されてしまうので、取り除く画面自身を起点に保存する。
                val stack = nav.currentBackStack.value
                val feedIndex = stack.indexOfLast { it.destination.route == "feed" }
                val aboveFeed = stack.getOrNull(feedIndex + 1)?.destination?.route
                if (feedIndex >= 0 && aboveFeed != null) {
                    nav.popBackStack(route = aboveFeed, inclusive = true, saveState = true)
                    return
                }
                nav.navigate("feed") {
                    popUpTo(nav.graph.id) { saveState = true }
                    launchSingleTop = true
                    restoreState = true
                }
                return
            }
            navigateTopLevelRoute("feed")
        }

        // Pop the editor first so the tab switch does not save it into the services tab's restored stack.
        fun leaveEditorToPickPosts() {
            nav.popBackStack()
            navigateFeedTab()
        }

        fun navigateJournalTab() {
            navigateTopLevelRoute("journal")
        }

        // URL から直接開いたチャンネル画面など、どのタブにも属さない画面は保存せずに閉じてから移動する。
        fun closeOrphanPagesAndNavigate(route: String) {
            nav.navigate(route) {
                popUpTo(nav.graph.id) { inclusive = true }
                launchSingleTop = true
            }
        }

        // 今いるタブの最上位。タブ切り替えは移動前に元のタブを取り除くので、通常はこのうち1つだけがスタックにある。
        // Web 版は起点のフィードが下に残ることがあるので、フィードは最後に調べる。
        fun currentTabRoot(): String? = listOf("services", "journal", "feed").firstOrNull(::hasBackStackEntry)

        // フッターから選ぶ。今いるタブの上に積んだ画面（チャンネル詳細など）は閉じてから移る。
        // 積んだまま切り替えると保存したスタックごと復元され、同じ画面に戻ってしまうため。
        // 行き先が別のタブなら、そのタブがスタックの下に残っていても（Web 版のフィード）戻る操作では移らない。
        // 戻ると今のタブの画面が破棄され、サービスのタブごとのスクロール位置や絞り込みが失われる。
        fun selectFooterRoute(route: String) {
            val plan = footerNavigationPlan(currentTabRoot(), route)
            if (plan.resetFeedChrome) feedChromeState.collapseFraction = 0f
            val root = plan.rootToReveal
            if (plan.clearOrphanPages || root == null) {
                // URL から直接開いたチャンネル画面など、どのタブにも属さない画面だけのとき。
                closeOrphanPagesAndNavigate(route)
                return
            }
            nav.popBackStack(route = root, inclusive = false)
            if (!plan.navigate) return
            when (route) {
                "feed" -> navigateFeedTab()
                "journal" -> navigateJournalTab()
                else -> navigateTopLevelRoute(route)
            }
        }

        // 閉じる操作は、その画面がスタックの一番上にあるときだけ行う。
        // 退出は送信を待ってから閉じるので、待つ間に戻る操作をすると2回戻り、スタックが空になって真っ白になっていた。
        // RESUMED で見ると、開くフェード中に届いたフォーラムへの置き換えを取りこぼすので、一番上かどうかで見る。
        fun groupNavigation(entry: androidx.navigation.NavBackStackEntry): com.nostr.torinos.ui.chat.GroupNavigation {
            fun isShowing() = nav.currentBackStackEntry?.id == entry.id
            return com.nostr.torinos.ui.chat.GroupNavigation(
                onBack = { if (isShowing()) nav.popBackStack() },
                onUserClick = ::openProfileDrawer,
                onOpenGroup = { ref -> nav.navigate(GroupChatRoute(ref.relayUrl, ref.groupId)) },
                onOpenThread = { ref, rootId -> nav.navigate(GroupThreadRoute(ref.relayUrl, ref.groupId, rootId)) },
                onOpenParent = { ref ->
                    if (isShowing()) {
                        // チャンネルから開いたスレッドなら戻るだけ。タイムラインや通知から開いたときはチャンネルを積む
                        // （フォーラムなら開いた画面がフォーラムに置き換わる）。
                        val previous = nav.previousBackStackEntry
                        val previousRef = when (previous?.destination?.route?.substringBefore("/")?.substringAfterLast(".")) {
                            "GroupChatRoute" -> runCatching { previous.toRoute<GroupChatRoute>().let { it.relayUrl to it.groupId } }.getOrNull()
                            "GroupForumRoute" -> runCatching { previous.toRoute<GroupForumRoute>().let { it.relayUrl to it.groupId } }.getOrNull()
                            else -> null
                        }
                        if (previousRef == (ref.relayUrl to ref.groupId)) nav.popBackStack()
                        else nav.navigate(GroupChatRoute(ref.relayUrl, ref.groupId))
                    }
                },
                onReplaceWithForum = { ref ->
                    if (isShowing()) {
                        nav.popBackStack()
                        nav.navigate(GroupForumRoute(ref.relayUrl, ref.groupId))
                    }
                },
            )
        }


        fun selectServiceTab(tab: ServiceTab) {
            currentServiceTab = tab
            if (currentRoute == "services") return
            selectFooterRoute("services")
        }

        // 通常の投稿などにあるグループへのリンク。チャットタブで開く。
        // 渡す関数は作り直さない（変わるたびに、リンクを表示している画面が全部作り直されるため）。
        val latestGroupLinkAction = androidx.compose.runtime.rememberUpdatedState<(String) -> Unit> { link ->
            pendingGroupLink = link
            // フッターの切り替えと同じ導線で移る（今のタブに積んだ画面を閉じ、タブのスタックを壊さない）。
            selectServiceTab(ServiceTab.Chat)
        }
        val groupLinkHandler: (String) -> Unit = remember { { link -> latestGroupLinkAction.value(link) } }

        // フッターの項目を選んだのと同じ導線で移る。ジャーナルは鍵が無ければ移らない（起動直後に鍵設定を出さない）。
        val latestOpenFooterItem = androidx.compose.runtime.rememberUpdatedState<(FooterItem) -> Unit> { item ->
            when (item) {
                FooterItem.Feed -> selectFooterRoute("feed")
                FooterItem.Journal -> if (ownPubkey != null) selectFooterRoute("journal")
                FooterItem.Settings, FooterItem.Profile -> Unit
                else -> selectServiceTab(checkNotNull(item.serviceTab))
            }
        }

        // 起動時は前回最後に開いていたタブを開く。グラフの起点はフィードなので、保存した値を読んでから移る。
        // プロセスで1度だけ行い、読み込み前に利用者が別の画面へ移っていたら何もしない。
        // Web 版は URL の # で起動時の画面が決まり、その反映が window の load 後になるため対象にしない。
        // 決め終えるまでは本文を描かず、最初の移動はフェードなしにする（起点のフィードが一瞬見えないように）。
        // また決め終えるまでは今のタブを記録しない（起点のフィードで前回のタブを上書きしないため）。
        var isLaunchScreenSettled by remember { mutableStateOf(isWebPlatform) }
        LaunchedEffect(Unit) {
            if (isWebPlatform) return@LaunchedEffect
            try {
                DisplayPreferencesStore.footerConfigLoaded.first { it }
                if (!DisplayPreferencesStore.consumeStartScreenRequest()) return@LaunchedEffect
                val start = DisplayPreferencesStore.footerConfig.value.launchItem(DisplayPreferencesStore.lastOpenedTab.value)
                // 鍵が無いとジャーナルは開けない（移らない）ので、フィードのままにする。
                if (start == FooterItem.Feed || (start == FooterItem.Journal && ownPubkey == null)) return@LaunchedEffect
                val entry = nav.currentBackStackEntryFlow.first()
                if (entry.destination.route != "feed" || nav.previousBackStackEntry != null) return@LaunchedEffect
                latestOpenFooterItem.value(start)
                // 移った先を NavHost が描き終えるまで待ってから見せる。移れなかったときに隠したままにしないよう、待つ時間に上限を設ける。
                withTimeoutOrNull(LaunchScreenWaitMillis) {
                    nav.currentBackStackEntryFlow.first { it.destination.route == start.route }
                    withFrameNanos { }
                    withFrameNanos { }
                }
            } finally {
                isLaunchScreenSettled = true
            }
        }

        // 今いるタブを、次の起動で開くために記録する。タブに属さない画面（設定・詳細など）では記録を変えない。
        val openedFooterItem = footerItemOf(currentRoute, resolveServiceTab(currentServiceTab, footerConfig.serviceTabs) ?: currentServiceTab)
        LaunchedEffect(isLaunchScreenSettled, openedFooterItem) {
            if (isWebPlatform || !isLaunchScreenSettled) return@LaunchedEffect
            openedFooterItem?.let(DisplayPreferencesStore::setLastOpenedTab)
        }


        fun requestRelaySettings() {
            relaySettingsNavigationRequest++
        }

        LaunchedEffect(relaySettingsNavigationRequest) {
            if (relaySettingsNavigationRequest <= 0) return@LaunchedEffect
            nav.navigate("relay-settings") {
                launchSingleTop = true
            }
        }

        fun openSettings() {
            if (isSidePanelMode) {
                sidePanelNavigator.openRoot(SidePanelDestination.Settings)
            } else {
                nav.navigate("settings") { launchSingleTop = true }
            }
        }

        // ヘッダー左上（未ログイン時）の「ログイン」。設定の「アカウントを追加」と同じく、鍵設定だけを開く。
        fun openLogin() = composer.openLogin()

        fun openSearch(query: String) {
            if (isSidePanelMode) {
                sidePanelNavigator.openRoot(SidePanelDestination.Search(query))
            } else {
                nav.navigate(SearchRoute(query))
            }
        }

        LaunchedEffect(isSidePanelMode) {
            drawerCoordinator.updateProfileDocking(isSidePanelMode)
            if (isSidePanelMode) return@LaunchedEffect
            // 狭い幅に戻ったら、右パネルで開いていた画面を中央の画面遷移で表示し続ける。
            val destinations = sidePanelNavigator.entries.map { it.destination }
            sidePanelNavigator.disposeAll()
            destinations.forEach { destination ->
                when (destination) {
                    SidePanelDestination.Settings -> nav.navigate("settings")
                    is SidePanelDestination.SettingsSubPage -> nav.navigate(SettingsPageRoute(destination.page.key))
                    SidePanelDestination.MuteList -> nav.navigate("mute-list")
                    SidePanelDestination.NgWords -> nav.navigate("ng-words")
                    SidePanelDestination.RelaySettings -> nav.navigate("relay-settings")
                    is SidePanelDestination.CustomEmoji -> nav.navigate(destination.route)
                    is SidePanelDestination.Search -> nav.navigate(SearchRoute(destination.query))
                }
            }
        }

        // 起動時のアカウント復元は AccountSessionManager が担当する。旧チャンネルDBの削除は独立して行う。
        LaunchedEffect(Unit) {
            try {
                deleteLegacyChannelCacheDatabase()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logException("App", e, "Failed to delete legacy channel cache")
            }
        }

        AccountTransitionEffect(
            session = accountSession,
            onOwnProfileChanged = { ownProfile = it },
        )

        fun runWithPrivateKey(
            missingAction: PendingKeyAction,
            onAvailable: (pubkeyHex: String) -> Unit,
        ) {
            val pubkey = ownPubkey
            if (pubkey != null) {
                onAvailable(pubkey)
            } else {
                composer.pendingKeyAction = missingAction
                // 鍵設定の完了でセッションごと作り直されるので、再開要求はセッションの外側に残す。
                if (missingAction == PendingKeyAction.NewPost) {
                    composer.pendingRequests.requestNewPost()
                }
                composer.showKeySetup = true
            }
        }

        fun cancelPendingReplyResolution() = input.replyResolver.cancel()

        fun openReplyComposer(
            event: NostrEvent,
            preview: String?,
            noteContext: NoteContext,
            parentRelayHint: String? = null,
        ) {
            cancelPendingReplyResolution()
            val inputGeneration = composer.inputGeneration
            val editorRevision = postViewModel.editorRevision
            val isCurrentInput = {
                composer.inputGeneration == inputGeneration && postViewModel.editorRevision == editorRevision
            }
            if (noteContext is NoteContext.Channel) {
                input.replyResolver.resolve(load = {
                    val relayContext = channelComposerRelayContext(noteContext.channelId)
                    ChannelReplyContextBuilder.replyTarget(event, noteContext.channelId, parentRelayHint, relayContext) to relayContext
                }, isCurrentInput = isCurrentInput) { (target, relayContext) ->
                    if (target == null) snackbarHostState.showSnackbar("返信元のスレッド情報を取得できませんでした")
                    else {
                        composer.prepareReply(target, preview, noteContext, relayContext)
                        runWithPrivateKey(PendingKeyAction.Reply) { composer.openFullScreen() }
                    }
                }
                return
            }
            val requiresRootResolution = noteContext == NoteContext.Timeline &&
                (event.kind == COMMENT_EVENT_KIND || (event.kind == 1 && event.tags.any { it.firstOrNull() == "e" }))
            if (!requiresRootResolution && composer.prepareReply(event, preview, noteContext)) {
                runWithPrivateKey(PendingKeyAction.Reply) { composer.openFullScreen() }
                return
            }
            input.replyResolver.resolve(load = { resolveReplyTarget(event, noteContext) }, isCurrentInput = isCurrentInput) { target ->
                if (target == null) snackbarHostState.showSnackbar("返信元のスレッド情報を取得できませんでした")
                else {
                    composer.prepareReply(target, preview, noteContext)
                    runWithPrivateKey(PendingKeyAction.Reply) { composer.openFullScreen() }
                }
            }
        }

        fun openArticleCommentComposer(target: ReplyTarget, preview: String) {
            cancelPendingReplyResolution()
            composer.prepareReply(target, preview, NoteContext.Timeline)
            articleCommentParentId = target.parent.id
            runWithPrivateKey(PendingKeyAction.Reply) {
                composer.openFullScreen()
            }
        }

        fun requestOwnProfile() {
            runWithPrivateKey(PendingKeyAction.Profile, ::openProfileDrawer)
        }

        fun requestNotifications() {
            openNotificationsDrawer()
        }

        LaunchedEffect(profileDrawerState.currentValue, profileDrawerState.targetValue) {
            drawerCoordinator.onProfileStateChanged()
        }

        LaunchedEffect(
            drawerCoordinator.profileDestination?.stateKey,
            drawerCoordinator.profileNavigationSessionId,
        ) {
            val destination = drawerCoordinator.profileDestination ?: return@LaunchedEffect
            val sessionId = drawerCoordinator.profileNavigationSessionId
            val destinationPubkey = when (destination) {
                is ProfileDrawerDestination.Profile -> destination.pubkey
                is ProfileDrawerDestination.Following -> destination.pubkey
                is ProfileDrawerDestination.Followers -> destination.pubkey
                is ProfileDrawerDestination.Thread,
                is ProfileDrawerDestination.Article,
                is ProfileDrawerDestination.CustomEmoji -> lastProfileDrawerPubkey
            }
            if (handledProfileNavigationSessionId != sessionId) {
                val nextPubkey = (destination as? ProfileDrawerDestination.Profile)?.pubkey
                profileDrawerStateOwners
                    .filterValues { ownerPubkey -> ownerPubkey != nextPubkey }
                    .keys
                    .toList()
                    .forEach { stateKey ->
                        profileDrawerStateHolder.removeState("profile-drawer-$stateKey")
                        profileDrawerStateOwners.remove(stateKey)
                    }
                handledProfileNavigationSessionId = sessionId
            }
            profileDrawerStateOwners[destination.stateKey] = destinationPubkey
            if (destinationPubkey != null) {
                lastProfileDrawerPubkey = destinationPubkey
            }
        }

        LaunchedEffect(notificationsDrawerState.currentValue) {
            if (notificationsDrawerState.currentValue == DrawerValue.Open) {
                notificationsViewModel?.markAllRead()
                drawerCoordinator.onNotificationsOpened()
            }
        }

        val bottomBarRoutes = setOf("feed", "services", "channels", "status", "journal")
        val routeName = currentRoute?.substringBefore("/")
        val isChannelRoute = routeName?.endsWith("ChannelRoute") == true
        val isGroupChatRoute = routeName?.let {
            it.endsWith("GroupChatRoute") || it.endsWith("GroupThreadRoute") || it.endsWith("GroupForumRoute") ||
                it.endsWith("DmConversationRoute")
        } == true
        val threadRoute = if (routeName?.endsWith("ThreadRoute") == true) {
            runCatching { backStackEntry?.toRoute<ThreadRoute>() }.getOrNull()
        } else {
            null
        }
        val isChannelThreadRoute = threadRoute?.source == ThreadSourceChannel
        val isProfileRoute = currentRoute == "myprofile" ||
            routeName?.endsWith("ProfileRoute") == true
        val hasBottomBar = currentRoute in bottomBarRoutes || isChannelThreadRoute || isProfileRoute
        val isWideLayout = LocalIsWideLayout.current
        val density = LocalDensity.current
        // 縦長の画面でフッターを隠しているとき。下端の余白（ホームインジケーターなど）だけを空け、画面の切り替えはヘッダーの≡で行う。
        val isFooterBarHidden = !showFooterBar && !isWideLayout
        val bottomBarHeight = if (isFooterBarHidden) appBottomInsetHeight() else appNavigationBarHeight()
        val bottomBarHeightPx = with(density) { bottomBarHeight.toPx() }.toInt()
        val isFeedRoute = currentRoute == "feed"
        val isNewPostRoute = currentRoute == "feed" || currentRoute == "journal"
        // フィードでは下部バーをリストに重ね、高さは変えずに下へずらして隠す。
        // 折りたたみ量はスクロール中に毎フレーム変わるので、graphicsLayerの中でだけ読む。
        fun activeFeedChromeCollapseFraction(): Float =
            if (isFeedRoute) feedChromeState.collapseFraction.coerceIn(0f, 1f) else 0f

        LaunchedEffect(currentRoute) {
            cancelPendingReplyResolution()
            if (currentRoute != "feed") {
                feedChromeState.collapseFraction = 0f
            }
            if (currentRoute != "journal") journalFooterHidden = false
        }

        // 画面が変わったら簡易コンポーザーを閉じ、新規投稿状態を破棄する。
        // フィードとジャーナル間でも入力を持ち越さない。
        // フィードタブ（フォロー／グローバル）の切り替えはルートが変わらないので閉じない。
        // 起動直後の最初のルート確定は画面の切り替えではないので、鍵設定後に再開した投稿欄を閉じない。
        var lastComposerRoute by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(currentRoute) {
            val previousRoute = lastComposerRoute
            if (currentRoute != null) lastComposerRoute = currentRoute
            if (previousRoute != null && currentRoute != null && currentRoute != previousRoute) {
                composer.closeInline(
                    isPosting = postViewModel.state.value.isPosting,
                    resetPost = postViewModel::reset,
                )
            }
        }

        // 設定でフッター投稿をオフにしたら、開いている簡易投稿欄と「…」で保持中の入力を破棄する。
        LaunchedEffect(useFooterComposer) {
            if (!useFooterComposer) {
                composer.closeInline(
                    isPosting = postViewModel.state.value.isPosting,
                    resetPost = postViewModel::reset,
                )
            }
        }

        // 鍵設定の完了でセッションが作り直された後、＋からの新規投稿を一度だけ再開する。
        LaunchedEffect(ownPubkey, composer.pendingRequests.registeringPubkey) {
            if (ownPubkey != null) {
                composer.resumeAfterKeySetup(ownPubkey, useFooterComposer, postViewModel::reset)
            }
        }

        // 招待リンク（docs/buzz-invite-link-design.md）。ログインしていなければ先に鍵設定を開く。
        // 鍵設定・新規登録のプロフィール・全画面の投稿が閉じてから、チャットタブの参加シートへ渡す。
        // 参加シートは確認を押すまで AUTH も署名もしない。
        val pendingInvite by pendingInvites.invite.collectAsState()
        LaunchedEffect(
            pendingInvite,
            ownPubkey,
            composer.showKeySetup,
            composer.showRegistrationProfile,
            composer.pendingRequests.registeringPubkey,
            composer.presentation,
        ) {
            if (pendingInvite == null) return@LaunchedEffect
            if (ownPubkey == null) {
                if (!composer.showKeySetup) openLogin()
                return@LaunchedEffect
            }
            if (composer.showKeySetup || composer.showRegistrationProfile) return@LaunchedEffect
            if (composer.pendingRequests.registeringPubkey != null) return@LaunchedEffect
            if (composer.presentation == ComposerPresentation.FullScreen) return@LaunchedEffect
            val link = pendingInvites.take(kotlin.time.Clock.System.now().toEpochMilliseconds()) ?: return@LaunchedEffect
            groupLinkHandler(link)
        }

        // プッシュ通知のタップ（docs/push-notification-app-design.md 5.3）。ゲストのあいだは預かったままにする。
        // 別のアカウント宛てなら預け直してから切り替え、切り替え後のこの画面（セッションごとに作り直される）で開く。
        val hasPendingPushOpen by com.nostr.torinos.push.pendingPushOpens.hasPending.collectAsState()
        LaunchedEffect(hasPendingPushOpen, ownPubkey) {
            if (!hasPendingPushOpen || ownPubkey == null) return@LaunchedEffect
            val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
            val request = com.nostr.torinos.push.pendingPushOpens.take(now, activePubkey = ownPubkey) ?: return@LaunchedEffect
            val saved = AccountSessions.manager.listAccounts().filterNot { it.isLoggedOut }.mapTo(hashSetOf()) { it.pubkeyHex }
            when (val destination = com.nostr.torinos.push.pushOpenDestination(request, ownPubkey, saved)) {
                is com.nostr.torinos.push.PushDestination.Thread -> nav.navigate(ThreadRoute(destination.eventId))
                com.nostr.torinos.push.PushDestination.Notifications -> drawerCoordinator.openNotifications()
                is com.nostr.torinos.push.PushDestination.SwitchAccount -> {
                    com.nostr.torinos.push.pendingPushOpens.putBackForSwitch(request, now)
                    AccountSessions.manager.switchAccount(destination.pubkey)
                }
                com.nostr.torinos.push.PushDestination.Ignore -> Unit
            }
        }

        // 送信中に「…」でフッターメニューへ切り替えた後の失敗は、簡易欄が見えないのでSnackbarで知らせる。
        // 本文とエラーは保持しているので、＋で開き直せばそのまま再送できる。
        LaunchedEffect(postViewModel) {
            var wasPosting = false
            postViewModel.state.collect { state ->
                val error = state.error
                if (wasPosting && !state.isPosting && error != null && composer.hasHeldInlineDraft) {
                    scope.launch {
                        snackbarHostState.currentSnackbarData?.dismiss()
                        snackbarHostState.showSnackbar(message = error, duration = SnackbarDuration.Long)
                    }
                }
                wasPosting = state.isPosting
            }
        }

        // タブの最上位でのBackはすぐにアプリを閉じない。ほかのタブはフィード（画面遷移の起点）へ戻し、
        // フィードでは案内を出して、続けてもう一度Backしたときだけシステムに任せて閉じる。
        // 戻り先はフッターの並び順に左右されない（並び順は見た目の設定で、押しやすい位置に置くためのもの）。
        // 簡易投稿欄やドロワーのBackを優先させるため、それらより先に登録する。
        var isExitArmed by remember { mutableStateOf(false) }
        var exitArmJob by remember { mutableStateOf<Job?>(null) }
        val isTopLevelRoute = (currentRoute == "feed" || currentRoute == "journal" || currentRoute == "services") &&
            nav.previousBackStackEntry == null
        val isOnBackHome = currentRoute == "feed"
        TopLevelBackHandler(
            enabled = isTopLevelRoute && !(isOnBackHome && isExitArmed),
        ) {
            if (!isOnBackHome) {
                latestOpenFooterItem.value(FooterItem.Feed)
                return@TopLevelBackHandler
            }
            isExitArmed = true
            exitArmJob?.cancel()
            exitArmJob = scope.launch {
                launch {
                    snackbarHostState.currentSnackbarData?.dismiss()
                    snackbarHostState.showSnackbar("もう一度戻るとアプリを終了します")
                }
                delay(TopLevelExitWindowMillis)
                isExitArmed = false
                snackbarHostState.currentSnackbarData?.dismiss()
            }
        }

        // キーボードが閉じている状態のBackは、FABの「…」と同じく入力を保持してフッターメニューへ戻す。
        // キーボード表示中の最初のBackはシステムがキーボードを閉じる。
        FeedInlineComposerBackHandler(
            enabled = composer.presentation == ComposerPresentation.FeedInline,
            onBack = composer::switchInlineToMenu,
        )

        // ドロワーを開いている間のBackは、裏の画面を戻さずにドロワーを戻す・閉じる。
        // 開いたときに合成して最後に登録し、上の2つや画面のBackより優先させる。
        if (drawerCoordinator.systemBackTarget != null) {
            DrawerBackHandler(onBack = drawerCoordinator::handleSystemBack)
        }

        // 渡す関数はアカウントが変わるまで作り直さない（変わるたびに、ヘッダーを表示している画面が全部作り直されるため）。
        // showAccountSwitcher はアカウントごとに作り直すので、同じ鍵で覚え直す（古い状態へ書き込まないように）。
        val openAccountSwitcher: () -> Unit = remember(ownPubkey) { { showAccountSwitcher = true } }

        if (showAccountSwitcher) {
            AccountSwitcherSheet(
                ownPubkey = ownPubkey,
                onDismiss = { showAccountSwitcher = false },
                onAccountChanged = { showAccountSwitcher = false },
                onAddAccountClick = {
                    showAccountSwitcher = false
                    closeProfileDrawerAndThen {
                        composer.pendingKeyAction = null
                        composer.showKeySetup = true
                    }
                },
            )
        }

        // カスタム絵文字タップ → 絵文字設定画面（対象絵文字付き）へ遷移。
        // 読み手（本文・リアクション）が多いので、再コンポーズのたびに値を変えない。
        val openCustomEmoji = remember(nav) {
            { request: CustomEmojiOpenRequest ->
                nav.navigate(
                    CustomEmojiRoute(
                        query = request.shortcode,
                        imageUrl = request.imageUrl,
                        setAddress = request.setAddress?.value.orEmpty(),
                    ),
                )
            }
        }
        val quotePostHandler = { event: NostrEvent ->
            cancelPendingReplyResolution()
            composer.prepareQuote(event)
            runWithPrivateKey(PendingKeyAction.Quote) {
                composer.openFullScreen()
            }
        }
        // 投稿の中の記事引用から記事を開く。連打で同じ記事を重ねると、戻っても同じ記事が出て戻れないように見える。
        val articleNavigator = remember(nav) {
            { pubkey: String, identifier: String ->
                val route = ArticleRoute(pubkey, identifier)
                val top = nav.currentBackStackEntry
                val isAlreadyOpen = top?.destination?.hasRoute<ArticleRoute>() == true && top.toRoute<ArticleRoute>() == route
                if (!isAlreadyOpen) nav.navigate(route)
            }
        }
        // ブックマークの画面から投稿・記事・人を開く（docs/bookmark-design.md）。
        val bookmarkNavigation = remember(nav) {
            com.nostr.torinos.ui.bookmark.BookmarkNavigation(
                onUserClick = { pubkey -> openProfileDrawer(pubkey) },
                onOpenThread = { eventId -> nav.navigate(ThreadRoute(eventId)) },
                onOpenLikes = { eventId -> nav.navigate(ThreadRoute(eventId, "likes")) },
                onOpenReposts = { eventId -> nav.navigate(ThreadRoute(eventId, "reposts")) },
                onArticleClick = { pubkey, identifier -> nav.navigate(ArticleRoute(pubkey, identifier)) },
                onReply = { event, preview -> openReplyComposer(event, preview, NoteContext.Timeline) },
            )
        }
        // どの画面のカードからも、その投稿のころのフォローのタイムラインを開く（docs/timeline-at-post-design.md T8）。
        // プロフィール・通知のドロワーの中のカードからも開くので、ドロワーを閉じてから中央の画面に出す。
        val openTimelineAt: (com.nostr.torinos.model.NostrEvent) -> Unit = { event ->
            drawerCoordinator.closeDrawersAndThen { nav.navigate(TimelineAtRoute(event.id, event.createdAt)) }
        }
        // 記事一覧の「投稿フィードに共有」。投稿の引用と同じく、記事を引用した投稿シートを開く。
        val articleShareHandler = { quote: com.nostr.torinos.ui.post.PostQuote ->
            cancelPendingReplyResolution()
            composer.prepareArticleQuote(quote)
            runWithPrivateKey(PendingKeyAction.Quote) {
                composer.openFullScreen()
            }
        }
        // プロフィールドロワーの中身。PCブラウザの横長画面では左パネルに表示する。
        val profilePanelContent: @Composable (ProfileDrawerDestination?, Boolean) -> Unit = { drawerDestination, isReady ->
            when {
                drawerDestination == null -> Unit
                !isReady -> Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
                else -> CompositionLocalProvider(
                    LocalCustomEmojiNavigator provides { request ->
                        drawerCoordinator.openCustomEmoji(drawerDestination, request)
                    },
                    // 記事もドロワーの中に積む。中央で開くとドロワーの裏に隠れ、戻ると元の投稿ではなくフィードに出る。
                    LocalArticleNavigator provides { pubkey, identifier ->
                        drawerCoordinator.openArticle(drawerDestination, pubkey, identifier)
                    },
                    // プロフィールのまとめ選択バーから開く下書き・元投稿は中央の画面に出るので、ドロワーを閉じてから開く。
                    LocalMatometrActions provides matometrActions.copy(
                        article = { closeProfileDrawerAndThen(matometrActions.article) },
                        openNote = { eventId -> closeProfileDrawerAndThen { matometrActions.openNote(eventId) } },
                        cancelAdd = { closeProfileDrawerAndThen(matometrActions.cancelAdd) },
                    ),
                ) {
                    profileDrawerStateHolder.SaveableStateProvider(
                        key = "profile-drawer-${drawerDestination.stateKey}",
                    ) {
                        when (drawerDestination) {
                            is ProfileDrawerDestination.Following -> FollowListScreen(
                                mode = FollowListMode.FOLLOWING,
                                ownPubkey = drawerDestination.pubkey,
                                onBack = drawerCoordinator::navigateBackOrCloseProfile,
                                onUserClick = ::openProfileDrawer,
                                onOpenThread = { eventId -> drawerCoordinator.openThread(drawerDestination, eventId) },
                            )
                            is ProfileDrawerDestination.Followers -> FollowListScreen(
                                mode = FollowListMode.FOLLOWERS,
                                ownPubkey = drawerDestination.pubkey,
                                onBack = drawerCoordinator::navigateBackOrCloseProfile,
                                onUserClick = ::openProfileDrawer,
                                onOpenThread = { eventId -> drawerCoordinator.openThread(drawerDestination, eventId) },
                            )
                            is ProfileDrawerDestination.Profile -> if (
                                drawerDestination.pubkey == ownPubkey
                            ) {
                                MyProfileScreen(
                                    ownPubkey = drawerDestination.pubkey,
                                    onBack = drawerCoordinator::navigateBackOrCloseProfile,
                                    onOpenFollowing = {
                                        drawerCoordinator.openFollowing(drawerDestination.pubkey)
                                    },
                                    onOpenFollowers = {
                                        drawerCoordinator.openFollowers(drawerDestination.pubkey)
                                    },
                                    onOpenAccountSwitcher = { showAccountSwitcher = true },
                                    onOpenStatus = {
                                        closeProfileDrawerAndThen { nav.navigate(StatusPageRoute) { launchSingleTop = true } }
                                    },
                                    onOpenSettings = {
                                        closeProfileDrawerAndThen { openSettings() }
                                    },
                                    onUserClick = ::openProfileDrawer,
                                    onOpenConnectionMap = {
                                        closeProfileDrawerAndThen {
                                            nav.navigate(ConnectionMapRoute(drawerDestination.pubkey)) { launchSingleTop = true }
                                        }
                                    },
                                    onReply = { event, preview ->
                                        closeProfileDrawerAndThen {
                                            openReplyComposer(event, preview, NoteContext.Timeline)
                                        }
                                    },
                                    onOpenReplies = { eventId ->
                                        drawerCoordinator.openThread(drawerDestination, eventId)
                                    },
                                    onOpenRelaySettings = {
                                        closeProfileDrawerAndThen { requestRelaySettings() }
                                    },
                                    longBackgroundResetRequest = feedLongBackgroundResetRequest,
                                )
                            } else {
                                UserProfileScreen(
                                    pubkey = drawerDestination.pubkey,
                                    onBack = drawerCoordinator::navigateBackOrCloseProfile,
                                    onOpenConnectionMap = { root ->
                                        closeProfileDrawerAndThen {
                                            nav.navigate(ConnectionMapRoute(root)) { launchSingleTop = true }
                                        }
                                    },
                                    isOwnProfile = false,
                                    ownPubkey = ownPubkey,
                                    onOpenFollowing = {
                                        drawerCoordinator.openFollowing(drawerDestination.pubkey)
                                    },
                                    onOpenFollowers = {
                                        drawerCoordinator.openFollowers(drawerDestination.pubkey)
                                    },
                                    onUserClick = ::openProfileDrawer,
                                    onReply = { event, preview ->
                                        closeProfileDrawerAndThen {
                                            openReplyComposer(event, preview, NoteContext.Timeline)
                                        }
                                    },
                                    onOpenReplies = { eventId ->
                                        drawerCoordinator.openThread(drawerDestination, eventId)
                                    },
                                    onOpenStatusList = {
                                        closeProfileDrawerAndThen { nav.navigate(StatusPageRoute) { launchSingleTop = true } }
                                    },
                                    onOpenBookmarks = {
                                        closeProfileDrawerAndThen { nav.navigate(UserBookmarksRoute(drawerDestination.pubkey)) }
                                    },
                                    onOpenRelaySettings = {
                                        closeProfileDrawerAndThen { requestRelaySettings() }
                                    },
                                    longBackgroundResetRequest = feedLongBackgroundResetRequest,
                                )
                            }
                            is ProfileDrawerDestination.CustomEmoji -> CustomEmojiSettingsScreen(
                                onBack = drawerCoordinator::navigateBackOrCloseProfile,
                                onOpenRelaySettings = {
                                    closeProfileDrawerAndThen { requestRelaySettings() }
                                },
                                onOpenProfile = ::openProfileDrawer,
                                initialQuery = drawerDestination.request.shortcode,
                                initialImageUrl = drawerDestination.request.imageUrl,
                                initialSetAddress = drawerDestination.request.setAddress,
                                returnToSourceOnDetailBack = true,
                            )
                            is ProfileDrawerDestination.Article -> ArticleDetailScreen(
                                pubkey = drawerDestination.pubkey,
                                identifier = drawerDestination.identifier,
                                ownPubkey = ownPubkey,
                                onBack = drawerCoordinator::navigateBackOrCloseProfile,
                                onEditArticle = { pubkey, identifier ->
                                    closeProfileDrawerAndThen { nav.navigate(ArticleEditorRoute(pubkey, identifier)) }
                                },
                                onUserClick = ::openProfileDrawer,
                                onAuthorArticlesClick = { pubkey ->
                                    closeProfileDrawerAndThen { openUserArticles(pubkey) }
                                },
                                onNoteClick = { eventId ->
                                    drawerCoordinator.openThread(drawerDestination, eventId)
                                },
                                onTopicClick = { topic -> closeProfileDrawerAndThen { openArticleTopic(topic) } },
                                onComment = { target, preview ->
                                    closeProfileDrawerAndThen { openArticleCommentComposer(target, preview) }
                                },
                                commentPostedSignal = articleCommentPostedSignal,
                            )
                            is ProfileDrawerDestination.Thread -> {
                                val channelId = drawerDestination.channelId
                                val threadViewModel = accountSessionViewModel<ThreadViewModel>(
                                    key = "profile-drawer-thread-${drawerDestination.eventId}-${channelId ?: "note"}",
                                ) { session ->
                                    ThreadViewModel(
                                        eventId = drawerDestination.eventId,
                                        noteContext = noteContextForChannel(channelId),
                                        accountSession = session,
                                    )
                                }
                                ThreadScreen(
                                    eventId = drawerDestination.eventId,
                                    initialTab = drawerDestination.initialTab,
                                    channelId = channelId,
                                    onBack = drawerCoordinator::navigateBackOrCloseProfile,
                                    enableSwipeBack = true,
                                    onUserClick = ::openProfileDrawer,
                                    onReply = { event, preview, chId ->
                                        closeProfileDrawerAndThen {
                                            openReplyComposer(event, preview, noteContextForChannel(chId))
                                        }
                                    },
                                    onOpenThread = { eventId ->
                                        drawerCoordinator.openThread(
                                            source = drawerDestination,
                                            eventId = eventId,
                                            channelId = channelId,
                                        )
                                    },
                                    onOpenLikes = { eventId ->
                                        drawerCoordinator.openThread(
                                            source = drawerDestination,
                                            eventId = eventId,
                                            initialTab = "likes",
                                            channelId = channelId,
                                        )
                                    },
                                    onOpenReposts = { eventId ->
                                        drawerCoordinator.openThread(
                                            source = drawerDestination,
                                            eventId = eventId,
                                            initialTab = "reposts",
                                            channelId = channelId,
                                        )
                                    },
                                    ownPubkey = ownPubkey,
                                    viewModel = threadViewModel,
                                )
                            }
                        }
                    }
                }
            }
        }
        // 右パネルの画面。設定の子画面はパネル内に積み、投稿は中央、ユーザーは左パネルで開く。
        val sidePanelScreen: @Composable (SidePanelDestination) -> Unit = { destination ->
            when (destination) {
                SidePanelDestination.Settings, is SidePanelDestination.SettingsSubPage -> SettingsScreen(
                    ownPubkey = ownPubkey,
                    page = (destination as? SidePanelDestination.SettingsSubPage)?.page,
                    onOpenPage = { sidePanelNavigator.push(SidePanelDestination.SettingsSubPage(it)) },
                    onBack = sidePanelNavigator::back,
                    onAccountChanged = {},
                    onAddAccountClick = {
                        composer.pendingKeyAction = null
                        composer.showKeySetup = true
                    },
                    onMuteListClick = { sidePanelNavigator.push(SidePanelDestination.MuteList) },
                    onNgWordClick = { sidePanelNavigator.push(SidePanelDestination.NgWords) },
                    onCustomEmojiClick = { sidePanelNavigator.push(SidePanelDestination.CustomEmoji()) },
                    onRelaySettingsClick = { sidePanelNavigator.push(SidePanelDestination.RelaySettings) },
                )
                SidePanelDestination.MuteList -> MuteListScreen(
                    onBack = sidePanelNavigator::back,
                    onUserClick = ::openProfileDrawer,
                )
                SidePanelDestination.NgWords -> NgWordScreen(onBack = sidePanelNavigator::back)
                SidePanelDestination.RelaySettings -> RelaySettingsScreen(
                    onBack = sidePanelNavigator::back,
                    onOpenProfile = ::openProfileDrawer,
                )
                is SidePanelDestination.CustomEmoji -> CustomEmojiSettingsScreen(
                    onBack = sidePanelNavigator::back,
                    onOpenRelaySettings = { sidePanelNavigator.push(SidePanelDestination.RelaySettings) },
                    onOpenProfile = ::openProfileDrawer,
                    initialQuery = destination.route.query,
                    initialImageUrl = destination.route.imageUrl,
                    initialSetAddress = EmojiSetAddress.parse(destination.route.setAddress),
                )
                is SidePanelDestination.Search -> SearchScreen(
                    initialQuery = destination.query,
                    onBack = sidePanelNavigator::back,
                    onUserClick = ::openProfileDrawer,
                    onOpenThread = { eventId -> nav.navigate(ThreadRoute(eventId)) },
                    onOpenReplies = { eventId -> nav.navigate(ThreadRoute(eventId)) },
                    onOpenLikes = { eventId -> nav.navigate(ThreadRoute(eventId, "likes")) },
                    onOpenReposts = { eventId -> nav.navigate(ThreadRoute(eventId, "reposts")) },
                    onReply = { event, preview -> openReplyComposer(event, preview, NoteContext.Timeline) },
                )
            }
        }
        SidePanelLayout(
            panelWidth = sidePanelWidth,
            left = {
                CompositionLocalProvider(
                    LocalCustomEmojiNavigator provides openCustomEmoji,
                    LocalQuotePostHandler provides quotePostHandler,
                    LocalArticleNavigator provides articleNavigator,
                    LocalMatometrActions provides matometrActions,
                    com.nostr.torinos.ui.components.LocalOpenTimelineAt provides openTimelineAt,
                ) {
                    // 閉じるアニメーション中は、最後に表示していたプロフィールを出し続ける。
                    SlidingSidePanel(value = drawerCoordinator.profileDestination) { displayed ->
                        profilePanelContent(displayed, true)
                    }
                }
            },
            right = {
                CompositionLocalProvider(
                    LocalCustomEmojiNavigator provides openCustomEmoji,
                    LocalQuotePostHandler provides quotePostHandler,
                    LocalArticleNavigator provides articleNavigator,
                    LocalMatometrActions provides matometrActions,
                    com.nostr.torinos.ui.components.LocalOpenTimelineAt provides openTimelineAt,
                ) {
                    SidePanelHost(sidePanelNavigator) { destination ->
                        sidePanelScreen(destination)
                    }
                }
            },
        ) {
        CompositionLocalProvider(
            LocalCustomEmojiNavigator provides openCustomEmoji,
            LocalQuotePostHandler provides quotePostHandler,
            LocalArticleNavigator provides articleNavigator,
                    LocalMatometrActions provides matometrActions,
            com.nostr.torinos.ui.components.LocalOpenTimelineAt provides openTimelineAt,
        ) {
        AppModalNavigationDrawer(
            drawerState = profileDrawerState,
            endDrawer = false,
            // 左パネル表示中はプロフィールドロワーを使わない。
            gesturesEnabled = !isSidePanelMode && (
                profileDrawerState.currentValue != DrawerValue.Closed ||
                    profileDrawerState.targetValue != DrawerValue.Closed
                ),
            drawerContent = {
                ModalDrawerSheet(
                    modifier = Modifier
                        .fillMaxHeight()
                        .sideDrawerWidth(),
                    drawerContainerColor = MaterialTheme.colorScheme.background,
                    windowInsets = WindowInsets(0),
                ) {
                        if (!isSidePanelMode) {
                            profilePanelContent(
                                drawerCoordinator.profileDestination,
                                drawerCoordinator.isProfileContentReady,
                            )
                        }
                    }
            },
        ) {
            AppModalNavigationDrawer(
                drawerState = notificationsDrawerState,
                endDrawer = true,
                gesturesEnabled = true,
                drawerContent = {
                    // 通知の中の記事引用・カスタム絵文字は中央の画面で開くので、通知ドロワーを閉じてから開く。
                    CompositionLocalProvider(
                        LocalArticleNavigator provides { pubkey, identifier ->
                            drawerCoordinator.closeDrawersAndThen { articleNavigator(pubkey, identifier) }
                        },
                        LocalCustomEmojiNavigator provides { request ->
                            drawerCoordinator.closeDrawersAndThen { openCustomEmoji(request) }
                        },
                    ) {
                    NotificationsDrawer(
                        ownPubkey = ownPubkey,
                        isOpen = notificationsDrawerState.currentValue == DrawerValue.Open,
                        scrollToTopRequest = drawerCoordinator.notificationsScrollToTopRequest,
                        onUserClick = ::openProfileDrawer,
                        onOpenTarget = { destination ->
                            scope.launch { notificationsDrawerState.close() }
                            when (destination) {
                                is NotificationTargetDestination.Thread -> nav.navigate(ThreadRoute(destination.eventId))
                                is NotificationTargetDestination.ChannelThread -> nav.navigate(
                                    ThreadRoute(destination.eventId, source = ThreadSourceChannel, channelId = destination.channelId),
                                )
                                is NotificationTargetDestination.Article -> nav.navigate(ArticleRoute(destination.pubkey, destination.identifier))
                            }
                        },
                    )
                    }
                },
            ) {
            val isServiceRoute = currentRoute == "services" ||
                currentRoute == "channels" ||
                isChannelRoute ||
                isGroupChatRoute ||
                isChannelThreadRoute ||
                currentRoute == "status"
            // チャンネル詳細は通知などサービス外から開くこともあるので、ルートからチャンネルを選択中とする。
            val activeServiceTab = when {
                isChannelRoute || isChannelThreadRoute -> ServiceTab.Channels
                isGroupChatRoute -> ServiceTab.Chat
                else -> currentServiceTab
            }
            // ボトムバーとNavigationRailで同じ導線を、設定の並び順で共有する。
            fun footerDestination(item: FooterItem) = run {
                MainDestination(
                    icon = item.icon,
                    label = item.label,
                    selected = when (item) {
                        FooterItem.Feed -> currentRoute == "feed"
                        FooterItem.Journal -> currentRoute == "journal"
                        FooterItem.Settings -> isSettingsRoute
                        FooterItem.Profile -> currentRoute == "myprofile"
                        else -> isServiceRoute && activeServiceTab == item.serviceTab
                    },
                    onClick = when (item) {
                        FooterItem.Feed -> {
                            {
                                if (currentRoute == "feed") {
                                    feedChromeState.collapseFraction = 0f
                                    feedScrollToTopTargetTab = currentFeedTab
                                    feedScrollToTopRequest++
                                } else {
                                    selectFooterRoute("feed")
                                }
                            }
                        }
                        FooterItem.Journal -> {
                            {
                                runWithPrivateKey(PendingKeyAction.Journal) {
                                    if (currentRoute == "journal") {
                                        composer.journalToggleCalendarRequest++
                                    } else {
                                        selectFooterRoute("journal")
                                    }
                                }
                            }
                        }
                        FooterItem.Settings -> {
                            { openSettings() }
                        }
                        FooterItem.Profile -> {
                            { requestOwnProfile() }
                        }
                        else -> {
                            { selectServiceTab(checkNotNull(item.serviceTab)) }
                        }
                    },
                )
            }
            // 設定でメニューへ移した項目は、右端の「メニュー」にまとめる。メニューが空ならメニュー自体を出さない。
            val footerDestinations = footerConfig.barItems.map(::footerDestination)
            // 設定とプロフィールはタブを切り替えないので、メニューでは区切り線の下に分ける。
            val footerMenuEntries = footerConfig.menuItems.filter { it.isTab }.map(::footerDestination)
            val footerMenuTrailingEntries = footerConfig.menuItems.filterNot { it.isTab }.map(::footerDestination)
            // 広い画面のレールは下端に設定を固定で置くので、フッターの設定に従う並びからは除く。
            val railDestinations = footerConfig.barItems.filter { it != FooterItem.Settings }.map(::footerDestination)
            val railMenuEntries = footerMenuEntries
            val railMenuTrailingEntries =
                footerConfig.menuItems.filter { !it.isTab && it != FooterItem.Settings }.map(::footerDestination)
            // フッターを隠しているときのヘッダーの≡。フッターとメニューの項目をまとめて並べ、非表示の項目は出さない。
            val headerTabMenu = if (isFooterBarHidden) {
                footerConfig.headerMenu().takeUnless { it.isEmpty }?.let { menu ->
                    HeaderTabMenu(menu.entries.map(::footerDestination), menu.trailingEntries.map(::footerDestination))
                }
            } else {
                null
            }
            AppScaffold(
                // Web はページ遷移でレールが出入りすると本文の位置がずれるため、詳細画面でも常に出す。
                navigationRail = if (isWideLayout && (hasBottomBar || isWebPlatform)) {
                    {
                        NavigationRail(containerColor = MaterialTheme.colorScheme.background) {
                            // 横向きのスマートフォンなど縦が足りないときはスクロールする。
                            BoxWithConstraints(modifier = Modifier.weight(1f)) {
                                Column(
                                    modifier = Modifier
                                        .verticalScroll(rememberScrollState())
                                        .heightIn(min = maxHeight),
                                    verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    railDestinations.forEach { destination ->
                                        NavigationRailItem(
                                            icon = {
                                                Icon(
                                                    destination.icon,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(if (destination.selected) 26.dp else 24.dp),
                                                )
                                            },
                                            label = { Text(destination.label) },
                                            selected = destination.selected,
                                            colors = appNavigationRailItemColors(),
                                            onClick = destination.onClick,
                                        )
                                    }
                                    if (railMenuEntries.isNotEmpty() || railMenuTrailingEntries.isNotEmpty()) FooterMenuButton(
                                        railMenuEntries,
                                        trailingEntries = railMenuTrailingEntries,
                                    ) { selected, _, onClick ->
                                        NavigationRailItem(
                                            icon = {
                                                Icon(
                                                    Icons.Default.Menu,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(if (selected) 26.dp else 24.dp),
                                                )
                                            },
                                            label = { Text(FooterMenuLabel) },
                                            selected = selected,
                                            colors = appNavigationRailItemColors(),
                                            onClick = onClick,
                                        )
                                    }
                                }
                            }
                            // ヘッダーには設定を出さない（入口はアバター → プロフィール）。広い画面ではレールの下端からも開ける。
                            NavigationRailItem(
                                icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                                label = { Text("設定") },
                                selected = isSettingsRoute,
                                colors = appNavigationRailItemColors(),
                                onClick = { openSettings() },
                                modifier = Modifier.padding(bottom = 12.dp),
                            )
                        }
                    }
                } else {
                    null
                },
                contentWindowInsets = WindowInsets(0),
                containerColor = MaterialTheme.colorScheme.background,
                snackbarHost = {
                    SnackbarHost(
                        hostState = snackbarHostState,
                    ) { data ->
                        val failedRelays = (data.visuals as? PublishResultSnackbarVisuals)?.failedRelays.orEmpty()
                        Snackbar(
                            modifier = Modifier
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                                .clickable(enabled = failedRelays.isNotEmpty()) {
                                    publishFailureDialogRelays = failedRelays
                                    data.dismiss()
                                },
                            // 「元に戻す」など（docs/bookmark-design.md B5）。
                            action = data.visuals.actionLabel?.let { label ->
                                {
                                    androidx.compose.material3.TextButton(onClick = { data.performAction() }) {
                                        Text(label)
                                    }
                                }
                            },
                            dismissAction = if (data.visuals.withDismissAction) {
                                {
                                    IconButton(onClick = { data.dismiss() }) {
                                        Icon(Icons.Default.Close, contentDescription = "閉じる")
                                    }
                                }
                            } else null,
                        ) {
                            Text(data.visuals.message)
                        }
                    }
                },
                floatingActionButton = {
                    if (isWriteSupported) {
                        when (currentRoute) {
                            // フィードは投稿の起動・展開を同じFABで扱う。
                            // ジャーナルの閉じた状態のFABは、画面側のカレンダー切り替えに譲る。
                            "feed", "journal" -> when (composer.presentation) {
                                ComposerPresentation.Hidden -> if (currentRoute == "feed") Box(
                                    modifier = Modifier.graphicsLayer {
                                        // 下へスクロールして下部バーが隠れるのに合わせ、FAB も画面の外まで下げる。
                                        // バーの高さだけだと FAB が残り、最後の投稿の操作ボタンに被る。
                                        val hideDistance = bottomBarHeightPx + size.height + FabHideMargin.toPx()
                                        translationY = hideDistance * activeFeedChromeCollapseFraction()
                                    },
                                ) {
                                    PostFloatingActionButton(
                                        onPostClick = {
                                            cancelPendingReplyResolution()
                                            runWithPrivateKey(PendingKeyAction.NewPost) {
                                                // 下部バーが一部隠れたまま簡易欄が開かないよう、先に表示状態へ戻す。
                                                feedChromeState.collapseFraction = 0f
                                                composer.openNewPost(useFooterComposer, postViewModel::reset)
                                            }
                                        },
                                    )
                                }
                                // △で投稿シートへ展開する（閉じるのは簡易欄左端の▼）。
                                ComposerPresentation.FeedInline -> {
                                    AppFloatingActionButton(
                                        onClick = {
                                            // キーボードを閉じてから全画面の投稿シートへ切り替える。
                                            dismissInlineKeyboard()
                                            composer.expandInline()
                                        },
                                        icon = Icons.Default.KeyboardArrowUp,
                                        contentDescription = "詳細な投稿画面を開く",
                                    )
                                }
                                ComposerPresentation.FullScreen -> Unit
                            }
                            "services" -> when (currentServiceTab) {
                                ServiceTab.Articles -> AppFloatingActionButton(
                                    onClick = {
                                        runWithPrivateKey(PendingKeyAction.Article) {
                                            nav.navigate("article-editor")
                                        }
                                    },
                                    icon = Icons.Default.Add,
                                    contentDescription = "記事を書く",
                                )
                                ServiceTab.Status -> AppFloatingActionButton(
                                    onClick = {
                                        runWithPrivateKey(PendingKeyAction.Status) {
                                            composer.showStatusComposer = true
                                        }
                                    },
                                    icon = Icons.Default.Sms,
                                    contentDescription = "ステータス追加",
                                )
                                else -> Unit
                            }
                            "status", StatusPageRoute -> AppFloatingActionButton(
                                onClick = {
                                    runWithPrivateKey(PendingKeyAction.Status) {
                                        composer.showStatusComposer = true
                                    }
                                },
                                icon = Icons.Default.Sms,
                                contentDescription = "ステータス追加",
                            )
                            else -> Unit
                        }
                    }
                },
                bottomBar = {
                    // フィードと自分のジャーナルで、同じ簡易投稿欄をフッターメニューと入れ替えて表示する。
                    if (isNewPostRoute && composer.presentation == ComposerPresentation.FeedInline) {
                        FeedInlinePostComposer(
                            state = postState,
                            onTextChange = postViewModel::onTextChange,
                            onSend = postViewModel::postFromFeedInline,
                            // 左端の▼で入力を保持したままフッターメニューへ戻す。
                            onClose = composer::switchInlineToMenu,
                            // iOS Safari はタップ中の focus でしかキーボードを出さないため、Web では自動フォーカスしない。
                            autoFocus = !isWebPlatform,
                        )
                    } else if (hasBottomBar && !isWideLayout) {
                        // ジャーナルは一覧の下に余白を取っているため、ずらすのではなく高さごと縮めて一覧を広げる。
                        androidx.compose.animation.AnimatedVisibility(
                            // フッターを隠しているときの下端の余白は縮めない（本文が操作領域に潜るため）。
                            visible = !(currentRoute == "journal" && journalFooterHidden && !isFooterBarHidden),
                            enter = androidx.compose.animation.expandVertically(expandFrom = Alignment.Top),
                            exit = androidx.compose.animation.shrinkVertically(shrinkTowards = Alignment.Top),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(bottomBarHeight)
                                    .graphicsLayer {
                                        translationY = bottomBarHeightPx * activeFeedChromeCollapseFraction()
                                    }
                                    // フッターを隠しているフィードは、リストを下端の余白の裏まで描く（エッジトゥエッジ）。
                                    // 塗ると、ホームインジケーターの帯だけ本文が切れて見える。
                                    .then(
                                        if (isFooterBarHidden && isFeedRoute) Modifier
                                        else Modifier.background(MaterialTheme.colorScheme.background),
                                    ),
                            ) {
                                // フッターを隠しているときは、下端の余白の分だけ空けて、本文が操作領域に潜らないようにする。
                                if (!isFooterBarHidden) AppBottomBarRow(
                                    destinations = footerDestinations,
                                    menuEntries = footerMenuEntries,
                                    menuTrailingEntries = footerMenuTrailingEntries,
                                    modifier = Modifier.graphicsLayer { alpha = 1f - activeFeedChromeCollapseFraction() },
                                )
                            }
                        }
                    }
                },
            ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background)
                    // フィードは下部バーの裏までリストを描き、余白はリストのcontentPaddingで取る。
                    .padding(bottom = if (currentRoute == "feed") 0.dp else padding.calculateBottomPadding()),
            ) {
                // 各画面の戻るは dropUnlessResumed で包む。閉じるアニメーション中の画面にも
                // タップが届くため、戻るの直後に同じ位置を押すと2回戻ってスタックが空になり、真っ白になる。
                androidx.compose.runtime.CompositionLocalProvider(
                    com.nostr.torinos.ui.components.LocalGroupLinkHandler provides groupLinkHandler,
                    // 各タブのヘッダーのアバターを長押ししたら、プロフィールを経ずにアカウント切り替えシートを開く。
                    com.nostr.torinos.ui.components.LocalOpenAccountSwitcher provides openAccountSwitcher,
                ) {
                AppNavigationGraph(
                    navController = nav,
                    modifier = Modifier
                        .weight(1f)
                        .graphicsLayer { alpha = if (isLaunchScreenSettled) 1f else 0f },
                    animateTransitions = { isLaunchScreenSettled },
                ) {
                    composable("feed") {
                        // フッターを隠しているときは、タブの最上位の画面のヘッダーに≡を出す。詳細画面には渡さない。
                        androidx.compose.runtime.CompositionLocalProvider(LocalHeaderTabMenu provides headerTabMenu) {
                        FeedScreen(
                            onOpenSettings = { openSettings() },
                            onLogin = ::openLogin,
                            onOpenRelaySettings = {
                                requestRelaySettings()
                            },
                            onOpenNotifications = {
                                requestNotifications()
                            },
                            onUserClick = ::openProfileDrawer,
                            onOpenProfile = {
                                requestOwnProfile()
                            },
                            onReply = { event, preview ->
                                openReplyComposer(event, preview, NoteContext.Timeline)
                            },
                            onOpenReplies = { eventId -> nav.navigate(ThreadRoute(eventId)) },
                            onOpenLikes = { eventId -> nav.navigate(ThreadRoute(eventId, "likes")) },
                            onOpenReposts = { eventId -> nav.navigate(ThreadRoute(eventId, "reposts")) },
                            onOpenSearch = ::openSearch,
                            ownPubkey = ownPubkey,
                            ownProfile = ownProfile,
                            isAccountLoaded = isAccountLoaded,
                            scrollToTopRequest = feedScrollToTopRequest,
                            scrollToTopTargetTab = feedScrollToTopTargetTab,
                            showPostRequest = feedShowPostRequest,
                            onCurrentFeedTabChanged = { currentFeedTab = it },
                            requestedFeedTab = FeedTab.Global,
                            feedTabChangeRequest = feedTabChangeRequest,
                            followingListState = followingFeedListState,
                            globalListState = globalFeedListState,
                            hasNotifications = notificationsState?.hasUnread == true,
                            longBackgroundResetRequest = feedLongBackgroundResetRequest,
                            chromeState = feedChromeState,
                            bottomContentPadding = padding.calculateBottomPadding(),
                            // 簡易投稿欄が開いている間は、下部クロームを表示状態に固定する。
                            chromeCollapseEnabled = composer.presentation != ComposerPresentation.FeedInline,
                        )
                        }
                    }
                    composable("services") {
                        // フッターを隠しているときは、タブの最上位の画面のヘッダーに≡を出す。詳細画面には渡さない。
                        androidx.compose.runtime.CompositionLocalProvider(LocalHeaderTabMenu provides headerTabMenu) {
                        // コンテンツの切り替えは、フィードやジャーナルへのタブ切り替えと同じフェードにする。
                        // 左右スワイプでは切り替えない（本文の横スクロールやフィードのスワイプと揃えて混同を避ける）。
                        // リンクから開くときは、フッターの設定がまだ反映されていなくてもチャットタブを開けるようにする。
                        val servicePages = footerConfig.serviceTabs.let { pages ->
                            if (pendingGroupLink != null && ServiceTab.Chat !in pages) pages + ServiceTab.Chat else pages
                        }
                        // 非表示にしたコンテンツや URL から開いたコンテンツは、表示中の最初のコンテンツに寄せる。
                        // 1つも表示していなければフィードへ移る。
                        val resolvedServiceTab = resolveServiceTab(currentServiceTab, servicePages)
                        LaunchedEffect(resolvedServiceTab, currentServiceTab) {
                            when (resolvedServiceTab) {
                                null -> selectFooterRoute("feed")
                                currentServiceTab -> Unit
                                else -> currentServiceTab = resolvedServiceTab
                            }
                        }
                        // タブを離れても一覧のスクロール位置などを残す。
                        val serviceStateHolder = rememberSaveableStateHolder()
                        if (resolvedServiceTab != null) AnimatedContent(
                            targetState = resolvedServiceTab,
                            transitionSpec = { appScreenEnterTransition() togetherWith appScreenExitTransition() },
                            modifier = Modifier.fillMaxSize(),
                            label = "serviceTab",
                        ) { tab ->
                            // 読み込みや購読は、切り替え先のタブだけが行う。フェードで消えていくタブは止める。
                            val isActive = tab == resolvedServiceTab
                            serviceStateHolder.SaveableStateProvider(tab.name) {
                                when (tab) {
                                    ServiceTab.Emojis -> {
                                        CustomEmojiSettingsScreen(
                                            isActive = isActive,
                                            onOpenRelaySettings = ::requestRelaySettings,
                                            onOpenProfile = ::openProfileDrawer,
                                            serviceHeader = {
                                                EmojiServiceHeader(
                                                    ownPubkey = ownPubkey,
                                                    ownProfile = ownProfile,
                                                    onOpenProfile = ::requestOwnProfile,
                                                    onOpenSettings = { openSettings() },
                                                    onLogin = ::openLogin,
                                                    onOpenRelaySettings = ::requestRelaySettings,
                                                )
                                            },
                                        )
                                    }
                                    ServiceTab.Chat -> {
                                        com.nostr.torinos.ui.chat.ChatTabScreen(
                                            ownPubkey = ownPubkey,
                                            ownProfile = ownProfile,
                                            onOpenProfile = { requestOwnProfile() },
                                            onOpenSettings = { openSettings() },
                                            onLogin = ::openLogin,
                                            onOpenGroup = { ref, layout ->
                                                if (layout == com.nostr.torinos.chat.GroupLayout.Forum) {
                                                    nav.navigate(GroupForumRoute(ref.relayUrl, ref.groupId))
                                                } else {
                                                    nav.navigate(GroupChatRoute(ref.relayUrl, ref.groupId))
                                                }
                                            },
                                            pendingLink = pendingGroupLink,
                                            onPendingLinkConsumed = { pendingGroupLink = null },
                                            onOpenThread = { ref, rootId -> nav.navigate(GroupThreadRoute(ref.relayUrl, ref.groupId, rootId)) },
                                            onOpenDm = { key -> nav.navigate(DmConversationRoute(key)) },
                                            onUserClick = ::openProfileDrawer,
                                            onOpenSearch = { relayUrl -> nav.navigate(BuzzSearchRoute(relayUrl)) },
                                        )
                                    }
                                    ServiceTab.Channels -> {
                                        ChannelListScreen(
                                            onChannelClick = { id -> nav.navigate(ChannelRoute(id)) },
                                            ownPubkey = ownPubkey,
                                            ownProfile = ownProfile,
                                            onOpenProfile = {
                                                requestOwnProfile()
                                            },
                                            onOpenRelaySettings = {
                                                requestRelaySettings()
                                            },
                                            onOpenSettings = { openSettings() },
                                            onLogin = ::openLogin,
                                            isActive = isActive,
                                        )
                                    }
                                    ServiceTab.Articles -> {
                                        ArticleHubScreen(
                                    onOpenDrafts = { nav.navigate("article-drafts") },
                                            ownPubkey = ownPubkey,
                                            ownProfile = ownProfile,
                                            onOpenProfile = {
                                                requestOwnProfile()
                                            },
                                            onOpenSettings = { openSettings() },
                                            onLogin = ::openLogin,
                                            onOpenRelaySettings = {
                                                requestRelaySettings()
                                            },
                                            onArticleClick = { pubkey, identifier ->
                                                nav.navigate(ArticleRoute(pubkey, identifier))
                                            },
                                            onAuthorClick = { pubkey ->
                                                nav.navigate(UserArticlesRoute(pubkey))
                                            },
                                            authorFilter = articleAuthorFilter,
                                            onAuthorFilterChange = DisplayPreferencesStore::setArticleAuthorFilter,
                                            topic = articleTopic,
                                            onTopicChange = { articleTopic = it },
                                            isActive = isActive,
                                            onShareToFeed = articleShareHandler,
                                        )
                                    }
                                    ServiceTab.Bookmarks -> {
                                        com.nostr.torinos.ui.bookmark.BookmarksTabScreen(
                                            ownPubkey = ownPubkey,
                                            ownProfile = ownProfile,
                                            onOpenProfile = { requestOwnProfile() },
                                            onOpenSettings = { openSettings() },
                                            onLogin = ::openLogin,
                                            navigation = bookmarkNavigation,
                                            isActive = isActive,
                                        )
                                    }
                                    ServiceTab.Status -> {
                                        StatusScreen(
                                            ownPubkey = ownPubkey,
                                            ownProfile = ownProfile,
                                            showComposer = composer.showStatusComposer,
                                            onComposerShown = { composer.showStatusComposer = false },
                                            onRequestComposer = {
                                                runWithPrivateKey(PendingKeyAction.Status) {
                                                    composer.showStatusComposer = true
                                                }
                                            },
                                            onUserClick = ::openProfileDrawer,
                                            onOpenProfile = {
                                                requestOwnProfile()
                                            },
                                            onOpenRelaySettings = {
                                                requestRelaySettings()
                                            },
                                            onOpenSettings = { openSettings() },
                                            onLogin = ::openLogin,
                                            isActive = isActive,
                                        )
                                    }
                                }
                            }
                        }
                        }
                    }
                    // フッターでステータスを隠していても、マイプロフィールから開ける単独の画面。
                    composable(StatusPageRoute) {
                        StatusScreen(
                            ownPubkey = ownPubkey,
                            ownProfile = ownProfile,
                            showComposer = composer.showStatusComposer,
                            onComposerShown = { composer.showStatusComposer = false },
                            onRequestComposer = {
                                runWithPrivateKey(PendingKeyAction.Status) {
                                    composer.showStatusComposer = true
                                }
                            },
                            onUserClick = ::openProfileDrawer,
                            onOpenRelaySettings = ::requestRelaySettings,
                            onOpenSettings = { openSettings() },
                            onLogin = ::openLogin,
                            // URL（#status-page）から直接開いたときは戻り先がないので、フィードへ移る。
                            onBack = dropUnlessResumed {
                                if (nav.previousBackStackEntry != null) nav.popBackStack() else selectFooterRoute("feed")
                            },
                        )
                    }
                    composable("channels") {
                        LaunchedEffect(Unit) {
                            currentServiceTab = ServiceTab.Channels
                            nav.navigate("services") {
                                popUpTo("channels") { inclusive = true }
                                launchSingleTop = true
                            }
                        }
                    }
                    composable("status") {
                        LaunchedEffect(Unit) {
                            // フッターでステータスを隠しているときは、サービス画面に開くと別のタブに寄せられるので単独の画面で開く。
                            val destination = if (ServiceTab.Status in footerConfig.serviceTabs) {
                                currentServiceTab = ServiceTab.Status
                                "services"
                            } else {
                                StatusPageRoute
                            }
                            nav.navigate(destination) {
                                popUpTo("status") { inclusive = true }
                                launchSingleTop = true
                            }
                        }
                    }
                    composable<ArticleRoute> { backStack ->
                        val route = backStack.toRoute<ArticleRoute>()
                        ArticleDetailScreen(
                            pubkey = route.pubkey,
                            identifier = route.identifier,
                            ownPubkey = ownPubkey,
                            onBack = dropUnlessResumed { nav.popBackStack() },
                            onEditArticle = { pubkey, identifier ->
                                nav.navigate(ArticleEditorRoute(pubkey, identifier))
                            },
                            onUserClick = ::openProfileDrawer,
                            onAuthorArticlesClick = ::openUserArticles,
                            onNoteClick = { eventId -> nav.navigate(ThreadRoute(eventId)) },
                            onTopicClick = ::openArticleTopic,
                            onComment = ::openArticleCommentComposer,
                            commentPostedSignal = articleCommentPostedSignal,
                        )
                    }
                    composable("article-drafts") {
                        ArticleDraftListScreen(onBack = dropUnlessResumed { nav.popBackStack() }, onOpen = { nav.navigate(ArticleDraftRoute(it)) })
                    }
                    composable<ArticleDraftRoute> { entry ->
                        val route = entry.toRoute<ArticleDraftRoute>()
                        ArticleEditorScreen(draftId = route.draftId, onBack = dropUnlessResumed { nav.popBackStack() },
                            onAddPosts = ::leaveEditorToPickPosts,
                            onNoteClick = { nav.navigate(ThreadRoute(it)) }, onUserClick = ::openProfileDrawer,
                            onPublished = { pubkey, identifier -> nav.navigate(ArticleRoute(pubkey, identifier)) {
                                popUpTo(ArticleDraftRoute(route.draftId)) { inclusive = true }
                            } })
                    }
                    composable("article-editor") {
                        ArticleEditorScreen(
                            onAddPosts = ::leaveEditorToPickPosts,
                            onNoteClick = { nav.navigate(ThreadRoute(it)) }, onUserClick = ::openProfileDrawer,
                            onBack = dropUnlessResumed { nav.popBackStack() },
                            onPublished = { pubkey, identifier ->
                                nav.navigate(ArticleRoute(pubkey, identifier)) {
                                    popUpTo("article-editor") { inclusive = true }
                                }
                            },
                        )
                    }
                    composable<ArticleEditorRoute> { backStack ->
                        val route = backStack.toRoute<ArticleEditorRoute>()
                        ArticleEditorScreen(
                            onAddPosts = ::leaveEditorToPickPosts,
                            onNoteClick = { nav.navigate(ThreadRoute(it)) }, onUserClick = ::openProfileDrawer,
                            editPubkey = route.pubkey,
                            editIdentifier = route.identifier,
                            onBack = dropUnlessResumed { nav.popBackStack() },
                            onPublished = { pubkey, identifier ->
                                nav.navigate(ArticleRoute(pubkey, identifier)) {
                                    popUpTo(ArticleEditorRoute(route.pubkey, route.identifier)) { inclusive = true }
                                }
                            },
                        )
                    }
                    composable<UserBookmarksRoute> { backStack ->
                        val route = backStack.toRoute<UserBookmarksRoute>()
                        com.nostr.torinos.ui.bookmark.UserBookmarksScreen(
                            pubkey = route.pubkey,
                            onBack = dropUnlessResumed { nav.popBackStack() },
                            navigation = bookmarkNavigation,
                        )
                    }
                    composable<UserArticlesRoute> { backStack ->
                        val route = backStack.toRoute<UserArticlesRoute>()
                        UserArticleListScreen(
                            pubkey = route.pubkey,
                            onBack = dropUnlessResumed { nav.popBackStack() },
                            onArticleClick = { pubkey, identifier ->
                                nav.navigate(ArticleRoute(pubkey, identifier))
                            },
                            onUserClick = ::openProfileDrawer,
                            onShareToFeed = articleShareHandler,
                        )
                    }
                    composable("journal") {
                        // フッターを隠しているときは、タブの最上位の画面のヘッダーに≡を出す。詳細画面には渡さない。
                        androidx.compose.runtime.CompositionLocalProvider(LocalHeaderTabMenu provides headerTabMenu) {
                        JournalScreen(
                            onBack = dropUnlessResumed { nav.popBackStack() },
                            toggleCalendarRequest = composer.journalToggleCalendarRequest,
                            onFooterHiddenChange = { journalFooterHidden = it },
                            accountKey = accountSession?.sessionId.orEmpty(),
                            onOpenThread = { eventId -> nav.navigate(ThreadRoute(eventId)) },
                            onReply = { event, preview ->
                                openReplyComposer(event, preview, NoteContext.Timeline)
                            },
                            onUserClick = ::openProfileDrawer,
                            ownPubkey = ownPubkey,
                            ownProfile = ownProfile,
                            onOpenRelaySettings = {
                                requestRelaySettings()
                            },
                        )
                        }
                    }
                    composable<GroupChatRoute> { backStack ->
                        val route = backStack.toRoute<GroupChatRoute>()
                        com.nostr.torinos.ui.chat.GroupChatScreen(
                            ref = com.nostr.torinos.chat.GroupRef(route.relayUrl, route.groupId),
                            navigation = groupNavigation(backStack),
                        )
                    }
                    composable<DmConversationRoute> { backStack ->
                        val route = backStack.toRoute<DmConversationRoute>()
                        com.nostr.torinos.ui.chat.DmConversationScreen(
                            conversationKey = route.conversationKey,
                            onBack = { nav.popBackStack() },
                        )
                    }
                    composable<GroupThreadRoute> { backStack ->
                        val route = backStack.toRoute<GroupThreadRoute>()
                        com.nostr.torinos.ui.chat.GroupThreadScreen(
                            ref = com.nostr.torinos.chat.GroupRef(route.relayUrl, route.groupId),
                            rootId = route.rootId,
                            navigation = groupNavigation(backStack),
                        )
                    }
                    composable<BuzzSearchRoute> { backStack ->
                        val route = backStack.toRoute<BuzzSearchRoute>()
                        com.nostr.torinos.ui.chat.BuzzSearchScreen(
                            relayUrl = route.relayUrl,
                            onBack = { if (nav.currentBackStackEntry?.id == backStack.id) nav.popBackStack() },
                            onOpenGroup = { ref, layout ->
                                if (layout == com.nostr.torinos.chat.GroupLayout.Forum) {
                                    nav.navigate(GroupForumRoute(ref.relayUrl, ref.groupId))
                                } else {
                                    nav.navigate(GroupChatRoute(ref.relayUrl, ref.groupId))
                                }
                            },
                            onOpenThread = { ref, rootId -> nav.navigate(GroupThreadRoute(ref.relayUrl, ref.groupId, rootId)) },
                            onUserClick = ::openProfileDrawer,
                        )
                    }
                    composable<GroupForumRoute> { backStack ->
                        val route = backStack.toRoute<GroupForumRoute>()
                        com.nostr.torinos.ui.chat.GroupForumScreen(
                            ref = com.nostr.torinos.chat.GroupRef(route.relayUrl, route.groupId),
                            navigation = groupNavigation(backStack),
                        )
                    }
                    composable<ChannelRoute> { backStack ->
                        val route = backStack.toRoute<ChannelRoute>()
                        ChannelScreen(
                            channelId = route.channelId,
                            onBack = dropUnlessResumed { nav.popBackStack() },
                            onUserClick = ::openProfileDrawer,
                            onReply = { event, preview, chId, parentRelayHint ->
                                openReplyComposer(event, preview, noteContextForChannel(chId), parentRelayHint)
                            },
                            onOpenThread = { eventId ->
                                nav.navigate(ThreadRoute(eventId, source = ThreadSourceChannel, channelId = route.channelId))
                            },
                            onOpenLikes = { eventId ->
                                nav.navigate(ThreadRoute(eventId, "likes", ThreadSourceChannel, route.channelId))
                            },
                            onOpenReposts = { eventId ->
                                nav.navigate(ThreadRoute(eventId, "reposts", ThreadSourceChannel, route.channelId))
                            },
                            ownPubkey = ownPubkey,
                        )
                    }
                    composable<ConnectionMapRoute> { backStack ->
                        val route = backStack.toRoute<ConnectionMapRoute>()
                        com.nostr.torinos.ui.connection.ConnectionMapScreen(
                            root = route.root,
                            onBack = dropUnlessResumed { nav.popBackStack() },
                            onUserClick = ::openProfileDrawer,
                            onOpenThread = { eventId -> nav.navigate(ThreadRoute(eventId)) },
                        )
                    }
                    composable<TimelineAtRoute> { backStack ->
                        val route = backStack.toRoute<TimelineAtRoute>()
                        com.nostr.torinos.ui.feed.TimelineAtScreen(
                            eventId = route.eventId,
                            createdAt = route.createdAt,
                            ownPubkey = ownPubkey,
                            onBack = dropUnlessResumed { nav.popBackStack() },
                            onUserClick = ::openProfileDrawer,
                            onReply = { event, preview -> openReplyComposer(event, preview, NoteContext.Timeline) },
                            onOpenReplies = { eventId -> nav.navigate(ThreadRoute(eventId)) },
                            onOpenLikes = { eventId -> nav.navigate(ThreadRoute(eventId, "likes")) },
                            onOpenReposts = { eventId -> nav.navigate(ThreadRoute(eventId, "reposts")) },
                            onHashtagClick = { tag -> openSearch("#$tag") },
                        )
                    }
                    composable<ThreadRoute> { backStack ->
                        val route = backStack.toRoute<ThreadRoute>()
                        ThreadScreen(
                            eventId = route.eventId,
                            initialTab = route.initialTab,
                            channelId = route.channelId.takeIf { it.isNotBlank() },
                            onBack = dropUnlessResumed { nav.popBackStack() },
                            onUserClick = ::openProfileDrawer,
                            onReply = { event, preview, chId ->
                                openReplyComposer(event, preview, noteContextForChannel(chId))
                            },
                            onOpenThread = { eventId ->
                                nav.navigate(
                                    ThreadRoute(
                                        eventId = eventId,
                                        source = route.source,
                                        channelId = route.channelId,
                                    ),
                                )
                            },
                            onOpenLikes = { eventId -> nav.navigate(ThreadRoute(eventId, "likes", route.source, route.channelId)) },
                            onOpenReposts = { eventId -> nav.navigate(ThreadRoute(eventId, "reposts", route.source, route.channelId)) },
                            ownPubkey = ownPubkey,
                        )
                    }
                    composable("myprofile") {
                        val pubkey = ownPubkey ?: return@composable
                        MyProfileScreen(
                            ownPubkey = pubkey,
                            onBack = dropUnlessResumed { nav.popBackStack() },
                            onOpenFollowing = {
                                nav.navigate(FollowingRoute(pubkey))
                            },
                            onOpenFollowers = {
                                nav.navigate(FollowersRoute(pubkey))
                            },
                            onOpenAccountSwitcher = { showAccountSwitcher = true },
                            onOpenStatus = { nav.navigate(StatusPageRoute) { launchSingleTop = true } },
                            onOpenSettings = { openSettings() },
                            onOpenConnectionMap = { nav.navigate(ConnectionMapRoute(pubkey)) { launchSingleTop = true } },
                            onUserClick = { pk ->
                                openProfileDrawer(pk)
                            },
                            onReply = { event, preview ->
                                openReplyComposer(event, preview, NoteContext.Timeline)
                            },
                            onOpenReplies = { eventId ->
                                nav.navigate(ThreadRoute(eventId))
                            },
                            onOpenRelaySettings = { requestRelaySettings() },
                            longBackgroundResetRequest = feedLongBackgroundResetRequest,
                        )
                    }
                    // 設定のトップ（目次）と分類ごとの画面は同じ画面に page を渡して出し分ける。
                    val settingsScreen: @Composable (SettingsPage?) -> Unit = { page ->
                        SettingsScreen(
                            ownPubkey = ownPubkey,
                            page = page,
                            onOpenPage = { nav.navigate(SettingsPageRoute(it.key)) },
                            onBack = dropUnlessResumed { nav.popBackStack() },
                            onAccountChanged = {},
                            onAddAccountClick = {
                                composer.pendingKeyAction = null
                                composer.showKeySetup = true
                            },
                            onMuteListClick = { nav.navigate("mute-list") },
                            onNgWordClick = { nav.navigate("ng-words") },
                            onCustomEmojiClick = { nav.navigate(CustomEmojiRoute()) },
                            onRelaySettingsClick = ::requestRelaySettings,
                        )
                    }
                    composable("settings") { settingsScreen(null) }
                    composable<SettingsPageRoute> { backStack ->
                        settingsScreen(SettingsPage.fromKey(backStack.toRoute<SettingsPageRoute>().page))
                    }
                    composable("mute-list") {
                        MuteListScreen(
                            onBack = dropUnlessResumed { nav.popBackStack() },
                            onUserClick = ::openProfileDrawer,
                        )
                    }
                    composable("ng-words") {
                        NgWordScreen(onBack = dropUnlessResumed { nav.popBackStack() })
                    }
                    composable("relay-settings") {
                        RelaySettingsScreen(
                            onBack = dropUnlessResumed { nav.popBackStack() },
                            onOpenProfile = ::openProfileDrawer,
                        )
                    }
                    composable<CustomEmojiRoute> { backStack ->
                        val route = backStack.toRoute<CustomEmojiRoute>()
                        CustomEmojiSettingsScreen(
                            onBack = dropUnlessResumed { nav.popBackStack() },
                            onOpenRelaySettings = ::requestRelaySettings,
                            onOpenProfile = ::openProfileDrawer,
                            initialQuery = route.query,
                            initialImageUrl = route.imageUrl,
                            initialSetAddress = EmojiSetAddress.parse(route.setAddress),
                        )
                    }
                    composable<SearchRoute> { backStack ->
                        val route = backStack.toRoute<SearchRoute>()
                        SearchScreen(
                            initialQuery = route.query,
                            onBack = dropUnlessResumed { nav.popBackStack() },
                            onUserClick = ::openProfileDrawer,
                            onOpenThread = { eventId -> nav.navigate(ThreadRoute(eventId)) },
                            onOpenReplies = { eventId -> nav.navigate(ThreadRoute(eventId)) },
                            onOpenLikes = { eventId -> nav.navigate(ThreadRoute(eventId, "likes")) },
                            onOpenReposts = { eventId -> nav.navigate(ThreadRoute(eventId, "reposts")) },
                            onReply = { event, preview -> openReplyComposer(event, preview, NoteContext.Timeline) },
                        )
                    }
                    composable<FollowingRoute> { backStack ->
                        val route = backStack.toRoute<FollowingRoute>()
                        FollowListScreen(
                            mode = FollowListMode.FOLLOWING,
                            ownPubkey = route.pubkey,
                            onBack = dropUnlessResumed { nav.popBackStack() },
                            onUserClick = ::openProfileDrawer,
                            onOpenThread = { eventId -> nav.navigate(ThreadRoute(eventId)) },
                        )
                    }
                    composable<FollowersRoute> { backStack ->
                        val route = backStack.toRoute<FollowersRoute>()
                        FollowListScreen(
                            mode = FollowListMode.FOLLOWERS,
                            ownPubkey = route.pubkey,
                            onBack = dropUnlessResumed { nav.popBackStack() },
                            onUserClick = ::openProfileDrawer,
                            onOpenThread = { eventId -> nav.navigate(ThreadRoute(eventId)) },
                        )
                    }
                    composable<ProfileRoute> { backStack ->
                        val route = backStack.toRoute<ProfileRoute>()
                        val isOwnRouteProfile = route.pubkey == ownPubkey
                        UserProfileScreen(
                            pubkey = route.pubkey,
                            onBack = dropUnlessResumed { nav.popBackStack() },
                            onOpenConnectionMap = { root -> nav.navigate(ConnectionMapRoute(root)) { launchSingleTop = true } },
                            isOwnProfile = isOwnRouteProfile,
                            ownPubkey = ownPubkey,
                            onOpenFollowing = {
                                nav.navigate(FollowingRoute(route.pubkey))
                            },
                            onOpenFollowers = {
                                nav.navigate(FollowersRoute(route.pubkey))
                            },
                            onUserClick = { pk ->
                                openProfileDrawer(pk)
                            },
                            onReply = { event, preview ->
                                openReplyComposer(event, preview, NoteContext.Timeline)
                            },
                            onOpenReplies = { eventId ->
                                nav.navigate(ThreadRoute(eventId))
                            },
                            onOpenStatusList = { nav.navigate(StatusPageRoute) { launchSingleTop = true } },
                            onOpenRelaySettings = { requestRelaySettings() },
                            longBackgroundResetRequest = feedLongBackgroundResetRequest,
                        )
                    }
                }
                }
            }
            }
        }
        }
        }

        // 年齢確認はアプリストアの審査要件のため、ストアを通さない Web 版では出さない。
        if (!isWebPlatform && isAgeVerificationLoaded && ageVerificationStatus != AgeVerificationAccepted) {
            AgeVerificationDialog(
                blocked = ageVerificationStatus == AgeVerificationBlocked,
                onAccept = { onAgeVerificationChanged(AgeVerificationAccepted) },
                onReject = { onAgeVerificationChanged(AgeVerificationBlocked) },
                onRetry = { onAgeVerificationChanged(null) },
            )
        }

        // 年齢確認で「13歳以上です」を押した直後、ログインしていなければ「はじめよう」案内を出す。
        // ログイン済み・招待リンクから起動したときは出さず、以後も出さない（docs/guest-onboarding-design.md）。
        val guestWelcomeKind = if (ownPubkey == null && pendingInvite == null) {
            val savedAccounts by produceState<Boolean?>(null) {
                value = runCatching { AccountSessions.manager.listAccounts().isNotEmpty() }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrDefault(false)
            }
            savedAccounts?.let { guestWelcome.kindToShow(ownPubkey, hasPendingInvite = false, hasSavedAccounts = it) }
        } else {
            null
        }
        LaunchedEffect(ownPubkey, pendingInvite) {
            if (ownPubkey != null || pendingInvite != null) guestWelcome.consume()
        }
        if (guestWelcomeKind != null && ageVerificationStatus == AgeVerificationAccepted && !composer.showKeySetup) {
            GuestWelcomeSheet(
                kind = guestWelcomeKind,
                onCreateAccount = { guestWelcome.consume(); openLogin() },
                onUseExistingKey = { guestWelcome.consume(); openLogin() },
                onDismiss = guestWelcome::consume,
            )
        }

        ComposerHost(
            onPostSheetOpened = ::offerPendingInputs,
            coordinator = composer,
            postViewModel = postViewModel,
            onDraftSaved = {
                scope.launch {
                    snackbarHostState.showSnackbar("下書きを保存しました")
                }
            },
            // ドロワーの中から引用した投稿シートでも、設定画面がドロワーの裏に開かないようにする。
            onOpenCustomEmojiSettings = { drawerCoordinator.closeDrawersAndThen { nav.navigate(CustomEmojiRoute()) } },
            onBackgroundPostFailed = { message ->
                scope.launch {
                    snackbarHostState.currentSnackbarData?.dismiss()
                    snackbarHostState.showSnackbar(message = message, duration = SnackbarDuration.Long)
                }
            },
            onPosted = { completion ->
                input.completePostedInput(completion.fromCurrentDraft)
                val eventId = completion.eventId
                val postedReplyToId = completion.replyToId
                val postedNoteContext = completion.noteContext
                scope.launch { showPostCompletionSnackbars(snackbarHostState, completion) }
                if (postedReplyToId == null && postedNoteContext == NoteContext.Timeline) {
                    feedShowPostRequest = com.nostr.torinos.ui.feed.ShowPostRequest((feedShowPostRequest?.sequence ?: 0) + 1, eventId)
                }
                if (postedReplyToId != null && postedReplyToId == articleCommentParentId) {
                    articleCommentPostedSignal++
                } else if (postedReplyToId != null) {
                    when (postedNoteContext) {
                        is NoteContext.Channel -> nav.navigate(
                            ThreadRoute(
                                eventId = eventId,
                                source = ThreadSourceChannel,
                                channelId = postedNoteContext.channelId,
                            ),
                        )
                        NoteContext.Timeline -> nav.navigate(ThreadRoute(eventId))
                    }
                }
            },
        )

        if (input.showPendingInputs && input.pendingInputs.isNotEmpty()) PendingPostInputDialog(
            inputs = input.pendingInputs,
            busy = input.pendingInputBusy || accountSession?.inputFrozen?.value == true,
            error = input.pendingInputError,
            onApply = { input.resolvePendingInput(it, apply = true) },
            onDiscard = { input.resolvePendingInput(it, apply = false) },
            onDismiss = { input.showPendingInputs = false },
        )

        publishFailureDialogRelays?.let { failedRelays ->
            PublishFailureDialog(
                failedRelays = failedRelays,
                onDismiss = { publishFailureDialogRelays = null },
            )
        }
        }

}

@Composable
private fun AgeVerificationDialog(
    blocked: Boolean,
    onAccept: () -> Unit,
    onReject: () -> Unit,
    onRetry: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = {},
        title = {
            Text(if (blocked) "利用できません" else "年齢確認")
        },
        text = {
            Text(
                if (blocked) {
                    "ToriNos はユーザー投稿を含むソーシャルアプリです。13歳未満の方は利用できません。"
                } else {
                    "ToriNos はユーザー投稿を含むソーシャルアプリです。利用を続けるには、13歳以上であることを確認してください。"
                },
            )
        },
        confirmButton = {
            if (!blocked) {
                Button(onClick = onAccept) {
                    Text("13歳以上です")
                }
            }
        },
        dismissButton = {
            if (blocked) {
                TextButton(onClick = onRetry) {
                    Text("選択をやり直す")
                }
            } else {
                TextButton(onClick = onReject) {
                    Text("13歳未満です")
                }
            }
        },
    )
}

@Composable
private fun PublishFailureDialog(
    failedRelays: List<String>,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("送信に失敗したリレー") },
        text = {
            Text(failedRelays.joinToString(separator = "\n"))
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("閉じる")
            }
        },
    )
}

/** FAB を隠すときに、画面下端の余白（Scaffold が FAB の下に空ける 16dp）も越えて下げる量。 */
private val FabHideMargin = 16.dp

@Composable
private fun PostFloatingActionButton(
    onPostClick: () -> Unit,
) {
    AppFloatingActionButton(
        onClick = onPostClick,
        icon = Icons.Default.Add,
        contentDescription = "ポスト",
    )
}

@Composable
private fun AppModalNavigationDrawer(
    drawerState: DrawerState,
    endDrawer: Boolean,
    gesturesEnabled: Boolean,
    drawerContent: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    val contentLayoutDirection = LocalLayoutDirection.current
    val drawerLayoutDirection = if (endDrawer) LayoutDirection.Rtl else LayoutDirection.Ltr
    CompositionLocalProvider(LocalLayoutDirection provides drawerLayoutDirection) {
        ModalNavigationDrawer(
            drawerState = drawerState,
            gesturesEnabled = gesturesEnabled,
            drawerContent = {
                CompositionLocalProvider(LocalLayoutDirection provides contentLayoutDirection) {
                    drawerContent()
                }
            },
            content = {
                CompositionLocalProvider(LocalLayoutDirection provides contentLayoutDirection) {
                    content()
                }
            },
        )
    }
}

@Composable
private fun appNavigationRailItemColors() = NavigationRailItemDefaults.colors(
    selectedIconColor = MaterialTheme.colorScheme.primary,
    selectedTextColor = MaterialTheme.colorScheme.primary,
    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
    indicatorColor = Color.Transparent,
)

private const val TopLevelExitWindowMillis = 2_000L

/** 起動時に前回のタブへ移るのを待つ上限。超えたら移り終えていなくても本文を見せる。 */
private const val LaunchScreenWaitMillis = 1_000L
private const val StatusPageRoute = "status-page"
