package com.nostr.torinos.ui.bookmark

import com.nostr.torinos.ui.components.HeaderAccountAvatarSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nostr.torinos.account.LocalAccountSession
import com.nostr.torinos.account.accountSessionViewModel
import com.nostr.torinos.bookmark.BookmarkFolderNode
import com.nostr.torinos.bookmark.BookmarkItemState
import com.nostr.torinos.bookmark.BookmarkListKey
import com.nostr.torinos.bookmark.BookmarkLocation
import com.nostr.torinos.bookmark.BookmarkRef
import com.nostr.torinos.bookmark.BookmarkStore
import com.nostr.torinos.bookmark.MAX_FOLDER_DEPTH
import com.nostr.torinos.bookmark.bookmarkFolderTree
import com.nostr.torinos.bookmark.totalItemCount
import com.nostr.torinos.model.ArticleItem
import com.nostr.torinos.model.NostrProfile
import com.nostr.torinos.model.toArticleMeta
import com.nostr.torinos.network.DisplayPreferencesStore
import com.nostr.torinos.ui.article.ArticleCard
import com.nostr.torinos.ui.components.ActionDropdownMenu
import com.nostr.torinos.ui.components.AppTab
import com.nostr.torinos.ui.components.NoteSkeletonRow
import com.nostr.torinos.ui.components.NoteSkeletonRowCount
import com.nostr.torinos.ui.components.rememberSkeletonPulse
import com.nostr.torinos.ui.components.ActionDropdownMenuItem
import com.nostr.torinos.ui.components.AppTopBar
import com.nostr.torinos.ui.components.GuestAccountButton
import com.nostr.torinos.ui.components.HeaderAccountButton
import com.nostr.torinos.ui.components.NoteAuthorPresentation
import com.nostr.torinos.ui.components.NoteCardActions
import com.nostr.torinos.ui.components.NoteCardHost
import com.nostr.torinos.ui.components.NoteCardModel
import com.nostr.torinos.ui.components.NoteCardPolicy
import com.nostr.torinos.ui.components.NoteEngagementPresentation
import com.nostr.torinos.ui.components.NoteReferencePresentation
import com.nostr.torinos.ui.components.ProfileNameText
import com.nostr.torinos.ui.components.replyPreviewText
import com.nostr.torinos.engagement.displayOwnEmojiReactionEventIds
import com.nostr.torinos.ui.components.formatTimestamp
import com.nostr.torinos.ui.profile.AvatarCircle
import com.nostr.torinos.ui.service.ServiceHeaderDivider
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch

/** 投稿・記事を開く・人を開くなど、ブックマークの画面から外へ出る操作。 */
internal class BookmarkNavigation(
    val onUserClick: (String) -> Unit,
    val onOpenThread: (String) -> Unit,
    val onOpenLikes: (String) -> Unit,
    val onOpenReposts: (String) -> Unit,
    val onArticleClick: (pubkey: String, identifier: String) -> Unit,
    /** 返信の入力欄を開く（フィードと同じ）。 */
    val onReply: (event: com.nostr.torinos.model.NostrEvent, preview: String) -> Unit,
)

/** 末尾からこの行数まで近づいたら続きを読む（フィードと同じ）。 */
private const val LoadMoreAheadCount = 10

private enum class BookmarkTabMode { Mine, Following }

/**
 * ブックマークのタブ（docs/bookmark-design.md「ブックマークのタブ」「フォロー中」）。
 * 「自分」と「フォロー中」を切り替え、フォロー中の人を押すとその人のブックマークを同じ画面で開く（B16）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BookmarksTabScreen(
    ownPubkey: String?,
    ownProfile: NostrProfile?,
    onOpenProfile: () -> Unit,
    onOpenSettings: () -> Unit,
    onLogin: () -> Unit,
    navigation: BookmarkNavigation,
    isActive: Boolean,
) {
    // 「自分」「フォロー中」は横スワイプでも切り替える。ページは [BookmarkTabMode] の順。
    val pagerState = rememberPagerState(initialPage = BookmarkTabMode.Mine.ordinal) { BookmarkTabMode.entries.size }
    val pagerScope = rememberCoroutineScope()
    var viewingUser by rememberSaveable { mutableStateOf<String?>(null) }

    val accountButton: @Composable () -> Unit = {
        if (ownPubkey != null) {
            HeaderAccountButton(onClick = onOpenProfile) {
                AvatarCircle(pubkey = ownPubkey, name = ownProfile?.bestName, pictureUrl = ownProfile?.picture, size = HeaderAccountAvatarSize)
            }
        } else {
            GuestAccountButton(onLogin = onLogin, onOpenSettings = onOpenSettings)
        }
    }
    // 「自分」「フォロー中」はヘッダーの下のタブで切り替える（フィードのタブと同じ見た目）。
    val modeTabs: @Composable () -> Unit = {
        PrimaryTabRow(
            selectedTabIndex = pagerState.currentPage,
            containerColor = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
        ) {
            BookmarkTabMode.entries.forEach { entry ->
                AppTab(
                    selected = pagerState.currentPage == entry.ordinal,
                    onClick = { pagerScope.launch { pagerState.animateScrollToPage(entry.ordinal) } },
                    label = if (entry == BookmarkTabMode.Mine) "自分" else "フォロー中",
                    selectedContentColor = MaterialTheme.colorScheme.onBackground,
                )
            }
        }
    }

    val user = viewingUser
    when {
        ownPubkey == null -> GuestBookmarks(accountButton)
        user != null -> BookmarkOwnerContent(
            ownerPubkey = user,
            navigation = navigation,
            isActive = isActive,
            navigationIcon = null,
            tabs = null,
            onExit = { viewingUser = null },
        )
        else -> BookmarkModesContent(
            ownPubkey = ownPubkey,
            pagerState = pagerState,
            navigation = navigation,
            isActive = isActive,
            accountButton = accountButton,
            modeTabs = modeTabs,
            onOpenUser = { viewingUser = it },
        )
    }
}

/**
 * 「自分」と「フォロー中」を、共通のヘッダーとタブの下の横ページで出す。
 * 自分のフォルダの中にいる間は、タブの代わりにパンくずを出し、横スワイプでは切り替えない。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BookmarkModesContent(
    ownPubkey: String,
    pagerState: PagerState,
    navigation: BookmarkNavigation,
    isActive: Boolean,
    accountButton: @Composable () -> Unit,
    modeTabs: @Composable () -> Unit,
    onOpenUser: (String) -> Unit,
) {
    val own = rememberBookmarkOwner(ownPubkey)
    val ownState by own.viewModel.state.collectAsState()
    val followedViewModel = accountSessionViewModel(key = "followed-bookmarks") { session -> FollowedBookmarksViewModel(session) }
    val onMine = pagerState.currentPage == BookmarkTabMode.Mine.ordinal
    val inFolder = ownState.location != BookmarkLocation.Root
    // フォルダの中では、端末の戻るで1つ上へ（フォルダにいる間は「自分」のページから動かない）。
    if (onMine && inFolder) com.nostr.torinos.ui.components.DrawerBackHandler { own.viewModel.back() }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            Column(Modifier.background(MaterialTheme.colorScheme.background)) {
                AppTopBar(
                    title = { Text("ブックマーク", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    navigationIcon = {
                        if (onMine && inFolder) {
                            IconButton(onClick = { own.viewModel.back() }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る")
                            }
                        } else {
                            accountButton()
                        }
                    },
                    actions = {
                        if (onMine && own.store != null) FolderMenu(own.store, ownState, onOpen = own.viewModel::open)
                    },
                )
                if (onMine && inFolder) Breadcrumbs(ownState.location, own.viewModel::open) else modeTabs()
                ServiceHeaderDivider()
            }
        },
    ) { padding ->
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize().padding(padding),
            userScrollEnabled = !inFolder,
        ) { page ->
            when (BookmarkTabMode.entries[page]) {
                BookmarkTabMode.Mine -> BookmarkOwnerBody(own, ownState, navigation, isActive)
                BookmarkTabMode.Following -> FollowedBookmarksBody(followedViewModel, isActive, onOpenUser)
            }
        }
    }
}

/** プロフィールの「⋯」から開く、ある人のブックマーク（B17）。 */
@Composable
internal fun UserBookmarksScreen(pubkey: String, onBack: () -> Unit, navigation: BookmarkNavigation) {
    BookmarkOwnerContent(
        ownerPubkey = pubkey,
        navigation = navigation,
        isActive = true,
        navigationIcon = null,
        tabs = null,
        onExit = onBack,
    )
}

@Composable
private fun GuestBookmarks(navigationIcon: @Composable () -> Unit) {
    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            Column(Modifier.background(MaterialTheme.colorScheme.background)) {
                AppTopBar(title = "ブックマーク", navigationIcon = navigationIcon)
                ServiceHeaderDivider()
            }
        },
    ) { padding ->
        CenterMessage("ログインすると、投稿や記事をブックマークできます", Modifier.padding(padding))
    }
}

private class BookmarkOwner(val viewModel: BookmarksViewModel, val store: BookmarkStore?)

/** ある人のブックマークの ViewModel と、自分のときだけ書き換えに使う [BookmarkStore]。 */
@Composable
private fun rememberBookmarkOwner(ownerPubkey: String): BookmarkOwner {
    val viewModel = accountSessionViewModel(key = "bookmarks-$ownerPubkey") { session ->
        BookmarksViewModel(session = session, ownerPubkey = ownerPubkey)
    }
    val isOwn = viewModel.state.collectAsState().value.isOwn
    val store = LocalAccountSession.current?.bookmarks?.takeIf { isOwn }
    return remember(viewModel, store) { BookmarkOwner(viewModel, store) }
}

/** ブックマークの一覧の本体。見えている間だけ購読する。 */
@Composable
private fun BookmarkOwnerBody(owner: BookmarkOwner, state: BookmarksUiState, navigation: BookmarkNavigation, isActive: Boolean) {
    val viewModel = owner.viewModel
    DisposableEffect(viewModel, isActive) {
        if (isActive) viewModel.start()
        onDispose { viewModel.stop() }
    }
    PullToRefreshBox(
        isRefreshing = state.isRefreshing,
        onRefresh = viewModel::refresh,
        modifier = Modifier.fillMaxSize(),
    ) {
        BookmarkList(state, owner.store, navigation, viewModel)
    }
}

/** ある人（自分を含む）のブックマーク。[onExit] があれば、最上位での戻るでそれを呼ぶ。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BookmarkOwnerContent(
    ownerPubkey: String,
    navigation: BookmarkNavigation,
    isActive: Boolean,
    navigationIcon: (@Composable () -> Unit)?,
    tabs: (@Composable () -> Unit)?,
    onExit: (() -> Unit)?,
) {
    val owner = rememberBookmarkOwner(ownerPubkey)
    val viewModel = owner.viewModel
    val state by viewModel.state.collectAsState()
    val store = owner.store
    // 下の階層では、端末の戻るで1つ上へ。
    if (state.location != BookmarkLocation.Root) {
        com.nostr.torinos.ui.components.DrawerBackHandler { viewModel.back() }
    } else if (onExit != null) {
        com.nostr.torinos.ui.components.DrawerBackHandler(onExit)
    }

    val ownerProfile = state.profiles[ownerPubkey]
    val title = if (state.isOwn) "ブックマーク" else "${ownerProfile?.bestName ?: ownerPubkey.take(8)} のブックマーク"
    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            Column(Modifier.background(MaterialTheme.colorScheme.background)) {
                AppTopBar(
                    title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    navigationIcon = {
                        when {
                            state.location != BookmarkLocation.Root -> IconButton(onClick = { viewModel.back() }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る")
                            }
                            onExit != null -> IconButton(onClick = onExit) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る")
                            }
                            else -> navigationIcon?.invoke()
                        }
                    },
                    actions = {
                        if (store != null) FolderMenu(store, state, onOpen = viewModel::open)
                    },
                )
                // タブは、トップにいるときだけ出す（フォルダの中ではパンくずに替える）。
                if (state.location == BookmarkLocation.Root) tabs?.invoke() else Breadcrumbs(state.location, viewModel::open)
                ServiceHeaderDivider()
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            BookmarkOwnerBody(owner, state, navigation, isActive)
        }
    }
}

@Composable
private fun BookmarkList(state: BookmarksUiState, store: BookmarkStore?, navigation: BookmarkNavigation, viewModel: BookmarksViewModel) {
    val pulse = rememberSkeletonPulse()
    val lists = state.lists
    if (lists == null) {
        // 読み込み中は投稿の形の影を並べる（くるくるは出さない）。
        Column(Modifier.fillMaxSize()) {
            repeat(NoteSkeletonRowCount) { NoteSkeletonRow(pulse = pulse, describe = it == 0) }
        }
        return
    }
    val atRoot = state.location == BookmarkLocation.Root
    // フォルダの行は見出しで折りたためる。開閉は端末に保存し、どの階層・どの人のブックマークでも共通にする。
    val foldersCollapsed by DisplayPreferencesStore.bookmarkFoldersCollapsed.collectAsState()
    // 自分のフォルダは行の長押しで削除できる（開かずに消せるように）。
    var deleting by remember { mutableStateOf<BookmarkFolderNode?>(null) }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    // フィードと同じく、末尾に近づいたら続きを読む。前の分を読み終えるまでは次を読まない。
    LaunchedEffect(listState, state.location, state.canLoadMore, state.entries.size) {
        if (!state.canLoadMore) return@LaunchedEffect
        snapshotFlow {
            val layoutInfo = listState.layoutInfo
            val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            lastVisible >= 0 && lastVisible >= layoutInfo.totalItemsCount - LoadMoreAheadCount
        }
            .distinctUntilChanged()
            .filter { it }
            .collect { viewModel.loadMore() }
    }
    LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 88.dp)) {
        if (state.listsIncomplete) {
            item(key = "incomplete") {
                Text(
                    "一部のリレーから答えがありませんでした。引っ張って更新すると取り直します",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
        // フォルダが無ければ、トップにそのまま並べる（フォルダの段を見せない）。
        if (atRoot && state.folders.isNotEmpty()) {
            item(key = "all") {
                LocationRow(Icons.Default.FolderOpen, "すべて", state.allCount, isPrivate = false) { viewModel.open(BookmarkLocation.All) }
            }
        }
        if (state.folders.isNotEmpty()) {
            item(key = "folders-header") {
                FoldersHeader(state.folders.size, collapsed = foldersCollapsed) {
                    DisplayPreferencesStore.setBookmarkFoldersCollapsed(!foldersCollapsed)
                }
            }
        }
        items(if (foldersCollapsed) emptyList() else state.folders, key = { "folder:" + it.path.joinToString("/") }) { folder ->
            val isPrivate = store != null && folder.primaryList?.let(store::isPrivate) == true
            LocationRow(
                Icons.Default.Folder,
                folder.name,
                remember(folder) { folder.totalItemCount() },
                isPrivate,
                onLongClick = if (store != null) ({ deleting = folder }) else null,
            ) {
                viewModel.open(BookmarkLocation.Folder(folder.path))
            }
        }
        if (state.folders.isNotEmpty()) {
            item(key = "divider") { HorizontalDivider() }
        }
        if (state.entries.isEmpty() && (state.folders.isEmpty() || !atRoot)) {
            item(key = "empty") {
                CenterMessage(
                    when {
                        !atRoot -> "ブックマークはありません"
                        state.isOwn -> "投稿や記事のブックマークのボタンを押すと、ここに入ります。\n長押しでフォルダを選べます"
                        else -> "公開のブックマークはありません"
                    },
                    Modifier.padding(32.dp),
                )
            }
        }
        items(state.entries, key = { "item:" + it.ref.key }) { entry ->
            BookmarkEntryRow(entry, state, store, navigation, pulse, viewModel, onRetry = viewModel::retryFailed, onDismiss = viewModel::dismiss)
            if (entry.state is BookmarkItemState.Loaded || entry.state is BookmarkItemState.Missing || entry.state is BookmarkItemState.Failed) {
                HorizontalDivider()
            }
        }
    }
    val target = deleting
    if (store != null && target != null) {
        DeleteFolderDialog(
            lists = lists,
            folder = target,
            onDismiss = { deleting = null },
            onConfirm = { moveTo ->
                deleting = null
                scope.launch { reportBulk(store, store.deleteFolder(target.path, moveTo), "削除") }
            },
        )
    }
}

@Composable
private fun BookmarkEntryRow(
    entry: BookmarkEntry,
    state: BookmarksUiState,
    store: BookmarkStore?,
    navigation: BookmarkNavigation,
    pulse: androidx.compose.runtime.State<Float>,
    viewModel: BookmarksViewModel,
    onRetry: () -> Unit,
    onDismiss: (BookmarkRef) -> Unit,
) {
    val subject = if (entry.ref is BookmarkRef.Address) "記事" else "投稿"
    when (val item = entry.state) {
        // 読み込み中は、投稿の形の影（スケルトン）にする。
        null, BookmarkItemState.Loading -> NoteSkeletonRow(pulse = pulse, describe = false)
        BookmarkItemState.Missing -> UnavailableRow(
            text = "${subject}が見つかりません（削除されたか、どのリレーにもありません）",
            actionLabel = if (store != null) "外す" else null,
            onAction = {
                store?.removeEverywhere(entry.ref)
                onDismiss(entry.ref)
            },
        )
        // 自分のリレー・リレーヒント・持ち主のリレーに聞いても見つからず、答えのないリレーがあった。
        BookmarkItemState.Failed -> UnavailableRow(
            text = "${subject}が見つかりませんでした（応答のないリレーがありました）",
            actionLabel = "再読み込み",
            onAction = onRetry,
        )
        is BookmarkItemState.Loaded -> {
            val event = item.event
            if (entry.ref is BookmarkRef.Address) {
                val meta = remember(event.id) { event.toArticleMeta() }
                if (meta == null) {
                    UnavailableRow("読み込めない記事", null) {}
                } else {
                    ArticleCard(
                        article = ArticleItem(event = event, meta = meta, authorProfile = state.profiles[event.pubkey]),
                        onClick = { navigation.onArticleClick(event.pubkey, meta.identifier) },
                        onAuthorClick = { navigation.onUserClick(event.pubkey) },
                        onTopicClick = null,
                    )
                }
            } else {
                com.nostr.torinos.ui.timeline.EngagedNoteCard(
                    event = event,
                    engagement = state.engagements[event.id],
                    profiles = state.profiles,
                    actions = viewModel.cardActions,
                    onUserClick = navigation.onUserClick,
                    onOpenThread = navigation.onOpenThread,
                    onOpenLikes = navigation.onOpenLikes,
                    onOpenReposts = navigation.onOpenReposts,
                    onReply = navigation.onReply,
                )
            }
        }
    }
}

@Composable
private fun UnavailableRow(text: String, actionLabel: String?, onAction: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        if (actionLabel != null) TextButton(onClick = onAction) { Text(actionLabel) }
    }
}

@Composable
private fun LocationRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    count: Int,
    isPrivate: Boolean,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLongClick).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        // 名前が残りの幅を全部使い、件数と > を右端にそろえる。
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(label, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            if (isPrivate) Icon(Icons.Default.Lock, contentDescription = "非公開", modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(count.toString(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Icon(Icons.Default.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** フォルダの行の見出し。押すとフォルダの行を折りたたむ・広げる。 */
@Composable
private fun FoldersHeader(count: Int, collapsed: Boolean, onToggle: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("フォルダ", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(count.toString(), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Icon(
            if (collapsed) Icons.Default.ExpandMore else Icons.Default.ExpandLess,
            contentDescription = if (collapsed) "フォルダを広げる" else "フォルダを折りたたむ",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun Breadcrumbs(location: BookmarkLocation, onOpen: (BookmarkLocation) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        location.trail.forEachIndexed { index, step ->
            if (index > 0) Text("/", color = MaterialTheme.colorScheme.onSurfaceVariant)
            val current = step == location
            TextButton(onClick = { onOpen(step) }, enabled = !current) {
                Text(step.label, maxLines = 1)
            }
        }
    }
}

/** 自分のブックマークの「⋯」（フォルダの作成・名前の変更・移動・削除、公開と非公開）。 */
@Composable
private fun FolderMenu(store: BookmarkStore, state: BookmarksUiState, onOpen: (BookmarkLocation) -> Unit) {
    val location = state.location
    val lists = state.lists ?: return
    val folder = (location as? BookmarkLocation.Folder)?.let { bookmarkFolderTree(lists).find(it.path) }
    // トップではフォルダに入れないブックマーク（kind 10003）の公開・非公開を切り替える。
    val targetList = when (location) {
        BookmarkLocation.Root -> lists.firstOrNull { it.isDefault } ?: com.nostr.torinos.bookmark.emptyBookmarkList(state.ownerPubkey, BookmarkListKey.Default)
        is BookmarkLocation.Folder -> folder?.primaryList
        BookmarkLocation.All -> null
    }
    val canCreate = location == BookmarkLocation.Root || (location is BookmarkLocation.Folder && location.path.size < MAX_FOLDER_DEPTH)
    if (!canCreate && targetList == null && folder == null) return

    var expanded by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<FolderDialog?>(null) }
    val scope = rememberCoroutineScope()

    Box {
        IconButton(onClick = { expanded = true }) { Icon(Icons.Default.MoreVert, contentDescription = "フォルダのメニュー") }
        ActionDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            if (canCreate) {
                ActionDropdownMenuItem("新しいフォルダ", Icons.Default.CreateNewFolder, onClick = {
                    expanded = false
                    dialog = FolderDialog.Create
                })
            }
            if (folder != null && location is BookmarkLocation.Folder) {
                ActionDropdownMenuItem("名前を変更", Icons.Default.DriveFileRenameOutline, onClick = {
                    expanded = false
                    dialog = FolderDialog.Rename
                })
                ActionDropdownMenuItem("移動", Icons.AutoMirrored.Filled.DriveFileMove, onClick = {
                    expanded = false
                    dialog = FolderDialog.Move
                })
            }
            if (targetList != null) {
                val isPrivate = store.isPrivate(targetList)
                val subject = if (location == BookmarkLocation.Root) "トップのブックマークを" else ""
                ActionDropdownMenuItem(
                    if (isPrivate) "${subject}公開にする" else "${subject}非公開にする",
                    if (isPrivate) Icons.Default.LockOpen else Icons.Default.Lock,
                    onClick = {
                        expanded = false
                        scope.launch { store.setPrivate(targetList.key, !isPrivate) }
                    },
                )
            }
            if (folder != null) {
                ActionDropdownMenuItem("削除", Icons.Default.Delete, destructive = true, onClick = {
                    expanded = false
                    dialog = FolderDialog.Delete
                })
            }
        }
    }

    when (dialog) {
        FolderDialog.Create -> FolderNameDialog(
            title = if (location is BookmarkLocation.Folder) "「${location.label}」の中に作る" else "新しいフォルダ",
            initial = "",
            onDismiss = { dialog = null },
            onConfirm = { name ->
                dialog = null
                val parent = (location as? BookmarkLocation.Folder)?.path.orEmpty()
                scope.launch { store.createFolder(parent + name.trim()) }
            },
        )
        FolderDialog.Rename -> if (location is BookmarkLocation.Folder) FolderNameDialog(
            title = "名前を変更",
            initial = location.path.last(),
            onDismiss = { dialog = null },
            onConfirm = { name ->
                dialog = null
                val newPath = location.path.dropLast(1) + name.trim()
                scope.launch {
                    val outcome = store.renameFolder(location.path, newPath)
                    reportBulk(store, outcome, "名前を変更")
                    if (outcome?.succeeded == outcome?.total && outcome != null) onOpen(BookmarkLocation.Folder(newPath))
                }
            },
        )
        FolderDialog.Move -> if (location is BookmarkLocation.Folder && folder != null) MoveFolderDialog(
            lists = lists,
            moving = folder,
            onDismiss = { dialog = null },
            onConfirm = { parent ->
                dialog = null
                val newPath = parent + location.path.last()
                scope.launch {
                    val outcome = store.renameFolder(location.path, newPath)
                    reportBulk(store, outcome, "移動")
                    if (outcome != null && outcome.allSucceeded) onOpen(BookmarkLocation.Folder(newPath))
                }
            },
        )
        FolderDialog.Delete -> if (location is BookmarkLocation.Folder && folder != null) DeleteFolderDialog(
            lists = lists,
            folder = folder,
            onDismiss = { dialog = null },
            onConfirm = { moveTo ->
                dialog = null
                scope.launch {
                    val outcome = store.deleteFolder(location.path, moveTo)
                    reportBulk(store, outcome, "削除")
                    if (outcome != null && outcome.succeeded > 0) onOpen(location.parent ?: BookmarkLocation.Root)
                }
            },
        )
        null -> Unit
    }
}

private enum class FolderDialog { Create, Rename, Move, Delete }

private fun reportBulk(store: BookmarkStore, outcome: com.nostr.torinos.bookmark.BookmarkBulkOutcome?, verb: String) {
    val message = when {
        outcome == null -> "${verb}できませんでした（名前が使えないか、深さが${MAX_FOLDER_DEPTH}段を超えます）"
        outcome.allSucceeded -> return
        else -> "${outcome.total}件中${outcome.succeeded}件を${verb}しました。もう一度行うと残りを直せます"
    }
    store.notify(message)
}

/** 移動先の親を選ぶ。自分と子孫、深さの上限を超える場所は選べない。 */
@Composable
private fun MoveFolderDialog(
    lists: List<com.nostr.torinos.bookmark.BookmarkList>,
    moving: BookmarkFolderNode,
    onDismiss: () -> Unit,
    onConfirm: (List<String>) -> Unit,
) {
    val subtreeDepth = remember(moving) { (moving.allLists.maxOfOrNull { it.path.size } ?: moving.path.size) - moving.path.size + 1 }
    val candidates = remember(lists, moving) {
        fun walk(node: BookmarkFolderNode): List<List<String>> =
            node.children.flatMap { child -> listOf(child.path) + walk(child) }
        (listOf(emptyList<String>()) + walk(bookmarkFolderTree(lists)))
            .filter { parent -> !(parent.size >= moving.path.size && parent.take(moving.path.size) == moving.path) }
            .filter { parent -> parent.size + subtreeDepth <= MAX_FOLDER_DEPTH }
            .filter { parent -> parent != moving.path.dropLast(1) }
    }
    var selected by remember { mutableStateOf<List<String>?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("「${moving.name}」の移動先") },
        text = {
            LazyColumn {
                items(candidates, key = { it.joinToString("/") }) { parent ->
                    Row(
                        modifier = Modifier.fillMaxWidth().selectable(selected = selected == parent, onClick = { selected = parent }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = selected == parent, onClick = { selected = parent })
                        Spacer(Modifier.width(((parent.size.coerceAtLeast(1) - 1) * 16).dp))
                        Text(if (parent.isEmpty()) "トップ" else parent.last())
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { selected?.let(onConfirm) }, enabled = selected != null) { Text("移動") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("キャンセル") } },
    )
}

/** 中身の移し先を選んで削除する（親のフォルダ / トップ / 中身ごと）。 */
@Composable
private fun DeleteFolderDialog(
    lists: List<com.nostr.torinos.bookmark.BookmarkList>,
    folder: BookmarkFolderNode,
    onDismiss: () -> Unit,
    onConfirm: (BookmarkListKey?) -> Unit,
) {
    val parentKey = remember(lists, folder) {
        folder.path.dropLast(1).takeIf { it.isNotEmpty() }?.let { bookmarkFolderTree(lists).find(it)?.primaryList?.key }
    }
    val options = buildList {
        if (parentKey != null) add("中身を親のフォルダへ移して削除" to parentKey)
        add("中身をトップへ移して削除" to BookmarkListKey.Default)
        add("中身ごと削除" to null)
    }
    var selected by remember { mutableStateOf(0) }
    val hasChildren = folder.children.isNotEmpty()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("「${folder.name}」を削除") },
        text = {
            Column {
                if (hasChildren) {
                    Text("中のフォルダも一緒に削除します。", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.size(8.dp))
                }
                options.forEachIndexed { index, (label, _) ->
                    Row(
                        modifier = Modifier.fillMaxWidth().selectable(selected = selected == index, onClick = { selected = index }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = selected == index, onClick = { selected = index })
                        Text(label)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(options[selected].second) }) { Text("削除", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("キャンセル") } },
    )
}

/** フォロー中の人のブックマークの一覧の本体（B15）。 */
@Composable
private fun FollowedBookmarksBody(
    viewModel: FollowedBookmarksViewModel,
    isActive: Boolean,
    onOpenUser: (String) -> Unit,
) {
    val state by viewModel.state.collectAsState()
    LaunchedEffect(viewModel, isActive) { if (isActive) viewModel.start() }
    PullToRefreshBox(
        isRefreshing = state.isPullRefreshing,
        onRefresh = { viewModel.refresh(pulled = true) },
        modifier = Modifier.fillMaxSize(),
    ) {
        when {
            state.summaries.isEmpty() && !state.loadedOnce -> UserSkeletonList()
            state.summaries.isEmpty() -> CenterMessage(
                if (state.incomplete) "公開のブックマークは見つかりませんでした（答えのないリレーがありました）" else "フォロー中の人の公開のブックマークはありません",
                Modifier.fillMaxSize(),
            )
            else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 88.dp)) {
                items(state.summaries, key = { it.pubkey }) { summary ->
                    val profile = state.profiles[summary.pubkey]
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { onOpenUser(summary.pubkey) }.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        AvatarCircle(pubkey = summary.pubkey, name = profile?.bestName, pictureUrl = profile?.picture, size = 40)
                        Column(Modifier.weight(1f)) {
                            ProfileNameText(profile = profile, fallback = summary.pubkey.take(12), style = MaterialTheme.typography.bodyLarge)
                            Text(
                                listOfNotNull(
                                    // フォルダを使っていない人には、フォルダの数を出さない。
                                    summary.folderCount.takeIf { it > 0 }?.let { "フォルダ $it" },
                                    "${summary.itemCount}件",
                                    formatTimestamp(summary.updatedAt),
                                ).joinToString(" ・ "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                        Icon(Icons.Default.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    HorizontalDivider()
                }
                // 届いた人から足していく間は、続きの行の影を出す（引っ張って更新のくるくると重ねない）。
                if (state.isLoading && !state.isPullRefreshing) {
                    item(key = "loading") { UserSkeletonRow(rememberSkeletonPulse()) }
                }
            }
        }
    }
}

@Composable
private fun CenterMessage(text: String, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}

/** 「フォロー中」の1行の形をした影。 */
@Composable
private fun UserSkeletonRow(pulse: androidx.compose.runtime.State<Float>) {
    val color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer { alpha = pulse.value }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(40.dp).background(color, androidx.compose.foundation.shape.CircleShape))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.fillMaxWidth(0.4f).height(14.dp).background(color, androidx.compose.foundation.shape.RoundedCornerShape(4.dp)))
            Box(Modifier.fillMaxWidth(0.7f).height(12.dp).background(color, androidx.compose.foundation.shape.RoundedCornerShape(4.dp)))
        }
    }
}

@Composable
private fun UserSkeletonList() {
    val pulse = rememberSkeletonPulse()
    Column(Modifier.fillMaxSize()) { repeat(8) { UserSkeletonRow(pulse) } }
}
