package com.nostr.torinos.ui.feed

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.nostr.torinos.model.NostrProfile
import com.nostr.torinos.network.ProfileFetchPolicy
import com.nostr.torinos.network.ProfileRepository
import com.nostr.torinos.ui.components.ActionDropdownMenu
import com.nostr.torinos.ui.components.ActionDropdownMenuDivider
import com.nostr.torinos.ui.components.ActionDropdownMenuItem
import com.nostr.torinos.ui.components.ProfileNameText
import com.nostr.torinos.ui.components.perform
import com.nostr.torinos.ui.components.toggleCue
import com.nostr.torinos.ui.profile.AvatarCircle
import com.nostr.torinos.ui.profile.filterFollowedUsers
import com.nostr.torinos.ui.profile.rememberCachedProfiles
import com.nostr.torinos.ui.profile.rememberOwnInteractionRank
import com.nostr.torinos.ui.profile.sortFollowedUsers

/** 列の高さ。文字を置かないので、文字サイズの設定では変わらない。 */
internal val FeedUserBarHeight = 60.dp

/** 投稿カードのアイコンと同じ大きさ。すぐ下に並ぶので、左端もカードの余白（16dp）にそろえる。 */
private const val BAR_AVATAR_SIZE = 42

/** 押せる範囲。選択中の輪もこの大きさで描く。 */
private val BarItemSize = 52.dp
private val BarHorizontalPadding = 16.dp - (BarItemSize - BAR_AVATAR_SIZE.dp) / 2
private const val PROFILE_MAX_AGE_MS = 15 * 60 * 1_000L

/** 列に出す人のプロフィール。端末にないものは取りに行く。 */
@Composable
internal fun rememberFeedUserBarProfiles(people: Set<String>): Map<String, NostrProfile> {
    LaunchedEffect(people) {
        if (people.isNotEmpty()) {
            ProfileRepository.ensureProfiles(people, ProfileFetchPolicy.CacheFirst(PROFILE_MAX_AGE_MS))
        }
    }
    return rememberCachedProfiles(people)
}

/** フォロータブのタブ行の下に出す、★と人のアイコンの横並び（docs/feed-user-bar-design.md）。 */
@Composable
internal fun FeedUserBar(
    order: FeedUserBarOrder,
    onRecentReorder: (desired: List<String>, allowReorder: Boolean) -> Unit,
    /** 表示中の投稿順の並び（U4 で保留していると [order] と違う）。 */
    shownRecent: List<String>,
    profiles: Map<String, NostrProfile>,
    filter: FollowingFilter,
    favorites: Set<String>,
    /** お気に入りを見ている間に出す人（自分で決めた順）。null なら [order] を出す（U21）。 */
    favoritesOnly: List<String>?,
    /** まだ見ていない投稿がある人。 */
    unread: Set<String>,
    onSelectFavorites: () -> Unit,
    onSelectPerson: (String) -> Unit,
    onSetFavorite: (pubkey: String, favorite: Boolean) -> Unit,
    onSetPinned: (pubkey: String, pinned: Boolean) -> Unit,
    onOpenProfile: (String) -> Unit,
    onEditFavorites: () -> Unit,
    onReorderFavorites: () -> Unit,
    onReorderPinned: () -> Unit,
    onHide: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val rowState = rememberLazyListState()
    var isTouched by remember { mutableStateOf(false) }
    var openMenuKey by remember { mutableStateOf<String?>(null) }
    val isAtStart = !rowState.canScrollBackward
    val allowReorder = isAtStart && !isTouched && !rowState.isScrollInProgress && openMenuKey == null
    LaunchedEffect(order.recent, allowReorder) { onRecentReorder(order.recent, allowReorder) }

    // 保留中の並びには、固定したばかりの人が残っていることがある。同じ人を二重に出さない。
    val leading = favoritesOnly ?: order.pinned
    val recent = if (favoritesOnly != null) emptyList() else shownRecent.filter { it !in order.pinned }
    LaunchedEffect(favoritesOnly != null) { rowState.scrollToItem(0) }

    Column(modifier.fillMaxWidth().height(FeedUserBarHeight)) {
        LazyRow(
            state = rowState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        isTouched = true
                        try {
                            do {
                                val event = awaitPointerEvent(PointerEventPass.Final)
                            } while (event.changes.any { it.pressed })
                        } finally {
                            isTouched = false
                        }
                    }
                },
            contentPadding = PaddingValues(horizontal = BarHorizontalPadding),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            item(key = FAVORITES_KEY, contentType = "favorites") {
                FavoritesItem(
                    selected = filter is FollowingFilter.Favorites,
                    dimmed = filter is FollowingFilter.Person,
                    menuOpen = openMenuKey == FAVORITES_KEY,
                    onMenuOpenChange = { openMenuKey = if (it) FAVORITES_KEY else null },
                    canReorderFavorites = favorites.size > 1,
                    canReorderPinned = order.pinned.size > 1,
                    onClick = onSelectFavorites,
                    onEditFavorites = onEditFavorites,
                    onReorderFavorites = onReorderFavorites,
                    onReorderPinned = onReorderPinned,
                    onHide = onHide,
                )
            }
            val person: @Composable (String, Modifier) -> Unit = { pubkey, itemModifier ->
                PersonItem(
                    pubkey = pubkey,
                    profile = profiles[pubkey],
                    selected = filter is FollowingFilter.Person && filter.pubkey == pubkey,
                    dimmed = filter is FollowingFilter.Person && filter.pubkey != pubkey,
                    isFavorite = pubkey in favorites,
                    // お気に入りだけを出しているときは、全員に付いて意味がないので星を出さない。
                    showsFavoriteMark = favoritesOnly == null,
                    isPinned = pubkey in order.pinned,
                    isUnread = pubkey in unread,
                    menuOpen = openMenuKey == pubkey,
                    onMenuOpenChange = { openMenuKey = if (it) pubkey else null },
                    onClick = { onSelectPerson(pubkey) },
                    onSetFavorite = { onSetFavorite(pubkey, it) },
                    onSetPinned = { onSetPinned(pubkey, it) },
                    onOpenProfile = { onOpenProfile(pubkey) },
                    modifier = itemModifier,
                )
            }
            items(leading, key = { it }, contentType = { "person" }) { person(it, Modifier.animateItem()) }
            if (leading.isNotEmpty() && recent.isNotEmpty()) {
                item(key = SEPARATOR_KEY, contentType = "separator") {
                    Box(
                        Modifier
                            .padding(horizontal = 3.dp)
                            .width(1.dp)
                            .height(30.dp)
                            .background(MaterialTheme.colorScheme.outlineVariant),
                    )
                }
            }
            items(recent, key = { it }, contentType = { "person" }) { person(it, Modifier.animateItem()) }
            if (favoritesOnly != null) {
                item(key = ADD_KEY, contentType = "add") { AddFavoriteItem(onEditFavorites, Modifier.animateItem()) }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

private const val FAVORITES_KEY = "favorites"
private const val SEPARATOR_KEY = "separator"
private const val ADD_KEY = "add"

/** お気に入りの並びの最後に出す「+」。編集画面を開く。 */
@Composable
private fun AddFavoriteItem(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(BarItemSize)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(BAR_AVATAR_SIZE.dp).border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Default.Add,
                contentDescription = "お気に入りを追加",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BarItem(
    description: String,
    state: String?,
    selected: Boolean,
    dimmed: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            .size(BarItemSize)
            .clip(CircleShape)
            .combinedClickable(
                role = Role.Button,
                onLongClickLabel = "メニューを開く",
                onLongClick = onLongClick,
                onClick = onClick,
            )
            .semantics(mergeDescendants = true) {
                contentDescription = description
                this.selected = selected
                if (state != null) stateDescription = state
            }
            .then(if (selected) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, CircleShape) else Modifier)
            .alpha(if (dimmed) 0.4f else 1f),
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
private fun FavoritesItem(
    selected: Boolean,
    dimmed: Boolean,
    menuOpen: Boolean,
    onMenuOpenChange: (Boolean) -> Unit,
    canReorderFavorites: Boolean,
    canReorderPinned: Boolean,
    onClick: () -> Unit,
    onEditFavorites: () -> Unit,
    onReorderFavorites: () -> Unit,
    onReorderPinned: () -> Unit,
    onHide: () -> Unit,
) {
    Box {
        BarItem(
            description = "お気に入りユーザーの投稿",
            state = null,
            selected = selected,
            dimmed = dimmed,
            onClick = onClick,
            onLongClick = { onMenuOpenChange(true) },
        ) {
            Box(
                Modifier.size(BAR_AVATAR_SIZE.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Default.Star, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
            }
        }
        ActionDropdownMenu(expanded = menuOpen, onDismissRequest = { onMenuOpenChange(false) }) {
            ActionDropdownMenuItem("お気に入りを編集", Icons.Outlined.Edit, onClick = {
                onMenuOpenChange(false)
                onEditFavorites()
            })
            ActionDropdownMenuItem("お気に入りの並べ替え", Icons.Outlined.SwapVert, enabled = canReorderFavorites, onClick = {
                onMenuOpenChange(false)
                onReorderFavorites()
            })
            ActionDropdownMenuItem("固定の並べ替え", Icons.Outlined.SwapVert, enabled = canReorderPinned, onClick = {
                onMenuOpenChange(false)
                onReorderPinned()
            })
            ActionDropdownMenuDivider()
            ActionDropdownMenuItem("列を隠す", Icons.Outlined.VisibilityOff, onClick = {
                onMenuOpenChange(false)
                onHide()
            })
        }
    }
}

@Composable
private fun PersonItem(
    pubkey: String,
    profile: NostrProfile?,
    selected: Boolean,
    dimmed: Boolean,
    isFavorite: Boolean,
    showsFavoriteMark: Boolean,
    isPinned: Boolean,
    isUnread: Boolean,
    menuOpen: Boolean,
    onMenuOpenChange: (Boolean) -> Unit,
    onClick: () -> Unit,
    onSetFavorite: (Boolean) -> Unit,
    onSetPinned: (Boolean) -> Unit,
    onOpenProfile: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    Box(modifier) {
        BarItem(
            description = "${profile?.bestName ?: pubkey.take(8)}の投稿",
            state = listOfNotNull(
                "未読あり".takeIf { isUnread },
                "お気に入り".takeIf { isFavorite },
                "列に固定中".takeIf { isPinned },
            )
                .joinToString("、").takeIf { it.isNotEmpty() },
            selected = selected,
            dimmed = dimmed,
            onClick = onClick,
            onLongClick = { onMenuOpenChange(true) },
        ) {
            AvatarCircle(pubkey = pubkey, name = profile?.bestName, pictureUrl = profile?.picture, size = BAR_AVATAR_SIZE)
        }
        if (isUnread) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 4.dp, end = 4.dp)
                    .alpha(if (dimmed) 0.4f else 1f)
                    .size(12.dp)
                    .background(MaterialTheme.colorScheme.background, CircleShape)
                    .padding(2.dp)
                    .background(MaterialTheme.colorScheme.primary, CircleShape),
            )
        }
        if (isFavorite && showsFavoriteMark) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .alpha(if (dimmed) 0.4f else 1f)
                    .size(17.dp)
                    .background(MaterialTheme.colorScheme.background, CircleShape)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Default.Star,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(13.dp),
                )
            }
        }
        ActionDropdownMenu(expanded = menuOpen, onDismissRequest = { onMenuOpenChange(false) }) {
            ActionDropdownMenuItem(
                if (isFavorite) "お気に入りから外す" else "お気に入りに追加",
                if (isFavorite) Icons.Default.Star else Icons.Outlined.StarBorder,
                onClick = {
                    onMenuOpenChange(false)
                    haptic.perform(toggleCue(turningOn = !isFavorite))
                    onSetFavorite(!isFavorite)
                },
            )
            ActionDropdownMenuItem(if (isPinned) "固定を外す" else "列に固定", Icons.Outlined.PushPin, onClick = {
                onMenuOpenChange(false)
                haptic.perform(toggleCue(turningOn = !isPinned))
                onSetPinned(!isPinned)
            })
            ActionDropdownMenuItem("プロフィールを開く", Icons.Outlined.Person, onClick = {
                onMenuOpenChange(false)
                onOpenProfile()
            })
        }
    }
}

/** フォロー中の人から、お気に入り（星）と列に固定する人（ピン）を選ぶシート。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FavoriteUsersSheet(
    followed: Set<String>,
    favorites: List<String>,
    pinned: List<String>,
    syncFailed: Boolean,
    onSetFavorite: (pubkey: String, favorite: Boolean) -> Unit,
    onSetPinned: (pubkey: String, pinned: Boolean) -> Unit,
    /** 並べ替えは、2人以上いるときだけ渡す。 */
    onReorderFavorites: (() -> Unit)?,
    onReorderPinned: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val users = remember(followed) { followed.toList() }
    val profiles = rememberCachedProfiles(users)
    LaunchedEffect(followed) {
        if (followed.isNotEmpty()) {
            ProfileRepository.ensureProfiles(followed, ProfileFetchPolicy.CacheFirst(PROFILE_MAX_AGE_MS))
        }
    }
    val rank = rememberOwnInteractionRank()
    // 開いたときのお気に入りと固定を先頭に出す。押すたびに並べ替えると、行が指の下から動いてしまう。
    val initialSelection = remember { (favorites + pinned).distinct() }
    var query by remember { mutableStateOf("") }
    val shown = remember(users, profiles, query, rank) {
        val matching = filterFollowedUsers(sortFollowedUsers(users, profiles, rank), profiles, query)
        val matchingSet = matching.toSet()
        val selectedFirst = initialSelection.filter { it in matchingSet }
        selectedFirst + (matching - selectedFirst.toSet())
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        // 途中の高さで止めず、最初から全部見せる。
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.fillMaxWidth().fillMaxHeight(0.9f).imePadding().navigationBarsPadding(),
        ) {
            SheetTitle("お気に入りと固定", onDismiss) {
                ReorderButton(onReorderFavorites, onReorderPinned)
            }
            if (syncFailed) {
                Text(
                    "同期できませんでした。この端末には保存してあり、次にアプリを開いたときにやり直します。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp),
                )
            }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                singleLine = true,
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                placeholder = { Text("名前で絞り込み") },
            )
            FavoriteUserList(
                shown = shown,
                profiles = profiles,
                favorites = favorites.toSet(),
                pinned = pinned.toSet(),
                emptyText = if (followed.isEmpty()) "フォローしている人がいません" else "一致する人はいません",
                onSetFavorite = onSetFavorite,
                onSetPinned = onSetPinned,
            )
        }
    }
}

@Composable
internal fun FavoriteUserList(
    shown: List<String>,
    profiles: Map<String, NostrProfile>,
    favorites: Set<String>,
    pinned: Set<String>,
    emptyText: String,
    onSetFavorite: (pubkey: String, favorite: Boolean) -> Unit,
    onSetPinned: (pubkey: String, pinned: Boolean) -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    LazyColumn(Modifier.fillMaxWidth()) {
        items(shown, key = { it }) { pubkey ->
            val isFavorite = pubkey in favorites
            val isPinned = pubkey in pinned
            val name = profiles[pubkey]?.bestName ?: pubkey.take(8)
            UserRow(pubkey = pubkey, profile = profiles[pubkey]) {
                IconButton(onClick = {
                    haptic.perform(toggleCue(turningOn = !isPinned))
                    onSetPinned(pubkey, !isPinned)
                }) {
                    Icon(
                        if (isPinned) Icons.Default.PushPin else Icons.Outlined.PushPin,
                        contentDescription = if (isPinned) "${name}の固定を外す" else "${name}を列に固定",
                        tint = if (isPinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                    )
                }
                IconButton(onClick = {
                    haptic.perform(toggleCue(turningOn = !isFavorite))
                    onSetFavorite(pubkey, !isFavorite)
                }) {
                    Icon(
                        if (isFavorite) Icons.Default.Star else Icons.Outlined.StarBorder,
                        contentDescription = if (isFavorite) "${name}をお気に入りから外す" else "${name}をお気に入りに追加",
                        tint = if (isFavorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                    )
                }
            }
        }
        if (shown.isEmpty()) {
            item {
                Text(
                    emptyText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(24.dp),
                )
            }
        }
    }
}

/** 並べ替えを開く。お気に入りと固定の両方を並べ替えられるときは、どちらかを選ぶ。 */
@Composable
internal fun ReorderButton(onReorderFavorites: (() -> Unit)?, onReorderPinned: (() -> Unit)?) {
    val only = if (onReorderFavorites != null && onReorderPinned != null) null else onReorderFavorites ?: onReorderPinned ?: return
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = only ?: { menuOpen = true }) {
            Icon(Icons.Outlined.SwapVert, contentDescription = "並べ替え", tint = MaterialTheme.colorScheme.primary)
        }
        ActionDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            ActionDropdownMenuItem("お気に入りの並べ替え", Icons.Outlined.StarBorder, onClick = {
                menuOpen = false
                onReorderFavorites?.invoke()
            })
            ActionDropdownMenuItem("固定の並べ替え", Icons.Outlined.PushPin, onClick = {
                menuOpen = false
                onReorderPinned?.invoke()
            })
        }
    }
}

/** お気に入りや、列に固定した人の順番を変えるシート。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReorderUsersSheet(
    title: String,
    users: List<String>,
    onReorder: (List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val profiles = rememberCachedProfiles(users)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        // 途中の高さで止めず、最初から全部見せる。
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.fillMaxWidth().heightIn(max = 640.dp).navigationBarsPadding()) {
            SheetTitle(title, onDismiss)
            Box(Modifier.verticalScroll(rememberScrollState())) {
                ReorderUserList(users, profiles, onReorder)
            }
        }
    }
}

private val ReorderRowHeight = 56.dp
private val ReorderHandleWidth = 64.dp

/**
 * 右端の取っ手をドラッグして並べ替える一覧。並びは、指を離したときに1回だけ [onReorder] で伝える。
 * ドラッグは動かない一覧全体で受ける。行ごとに受けると、行が動いたところでドラッグが切れるため（設定の画面と同じ）。
 */
@Composable
internal fun ReorderUserList(
    users: List<String>,
    profiles: Map<String, NostrProfile>,
    onReorder: (List<String>) -> Unit,
) {
    val rowHeight = with(LocalDensity.current) { ReorderRowHeight.toPx() }
    val handleWidth = with(LocalDensity.current) { ReorderHandleWidth.toPx() }
    val haptic = LocalHapticFeedback.current
    val currentOnReorder by rememberUpdatedState(onReorder)
    var order by remember { mutableStateOf(users) }
    LaunchedEffect(users) { order = users }
    var dragging by remember { mutableStateOf<String?>(null) }
    var dragTop by remember { mutableFloatStateOf(0f) }

    fun moved(pubkey: String, to: Int): List<String> =
        (order - pubkey).toMutableList().apply { add(to.coerceIn(0, size), pubkey) }

    Box(
        Modifier
            .fillMaxWidth()
            .height(ReorderRowHeight * order.size)
            .pointerInput(rowHeight, handleWidth) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    // 取っ手の外は、一覧のスクロールに任せる。
                    if (down.position.x < size.width - handleWidth) return@awaitEachGesture
                    val pubkey = order.getOrNull((down.position.y / rowHeight).toInt()) ?: return@awaitEachGesture
                    val start = awaitTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
                        ?: return@awaitEachGesture
                    val before = order
                    dragTop = order.indexOf(pubkey) * rowHeight
                    dragging = pubkey
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    try {
                        drag(start.id) { change ->
                            // 処理済みにすると positionChange() が 0 になるので、先に読む。
                            val amount = change.positionChange().y
                            change.consume()
                            dragTop = (dragTop + amount).coerceIn(0f, rowHeight * (order.size - 1))
                            val target = (dragTop / rowHeight).roundToInt()
                            if (pubkey in order && order.indexOf(pubkey) != target) order = moved(pubkey, target)
                        }
                    } finally {
                        dragging = null
                        if (order != before) currentOnReorder(order)
                    }
                }
            },
    ) {
        order.forEachIndexed { index, pubkey ->
            key(pubkey) {
                val isDragging = dragging == pubkey
                val top by animateFloatAsState(index * rowHeight)
                Row(
                    modifier = Modifier
                        .zIndex(if (isDragging) 1f else 0f)
                        .graphicsLayer { translationY = if (isDragging) dragTop else top }
                        .fillMaxWidth()
                        .height(ReorderRowHeight)
                        .background(
                            if (isDragging) MaterialTheme.colorScheme.surfaceContainerHighest else Color.Transparent,
                        )
                        .semantics(mergeDescendants = true) {
                            // ドラッグできない人のために、上下の移動を読み上げの操作にも出す。
                            customActions = listOfNotNull(
                                CustomAccessibilityAction("前へ移動") {
                                    currentOnReorder(moved(pubkey, index - 1))
                                    true
                                }.takeIf { index > 0 },
                                CustomAccessibilityAction("後ろへ移動") {
                                    currentOnReorder(moved(pubkey, index + 1))
                                    true
                                }.takeIf { index < order.lastIndex },
                            )
                        },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f)) { UserRow(pubkey, profiles[pubkey]) {} }
                    Box(Modifier.width(ReorderHandleWidth), contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Default.DragHandle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetTitle(title: String, onDone: () -> Unit, action: @Composable () -> Unit = {}) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        action()
        TextButton(onClick = onDone) { Text("完了") }
    }
}

@Composable
private fun UserRow(
    pubkey: String,
    profile: NostrProfile?,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit,
) {
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AvatarCircle(pubkey = pubkey, name = profile?.bestName, pictureUrl = profile?.picture, size = 40)
        Box(Modifier.weight(1f)) {
            ProfileNameText(
                profile = profile,
                fallback = pubkey.take(8) + "…" + pubkey.takeLast(8),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        trailing()
    }
}

/** プロフィールの「お気に入り」ボタン。フォロー中の人だけに出す（U10）。 */
@Composable
internal fun FavoriteUserButton(pubkey: String) {
    val session = com.nostr.torinos.account.LocalAccountSession.current ?: return
    val followed by session.followRepository.followedPubkeys.collectAsState()
    if (pubkey !in followed) return
    val lists by session.feedUserLists.lists.collectAsState()
    val isFavorite = pubkey in lists.favorites
    val haptic = LocalHapticFeedback.current
    IconButton(onClick = {
        haptic.perform(toggleCue(turningOn = !isFavorite))
        session.feedUserLists.setFavorite(pubkey, !isFavorite)
    }) {
        Icon(
            if (isFavorite) Icons.Default.Star else Icons.Outlined.StarBorder,
            contentDescription = if (isFavorite) "お気に入りユーザーから外す" else "お気に入りユーザーに追加",
            tint = if (isFavorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** 投稿の「⋯」の項目。フォロー中の人の投稿だけに出す。 */
@Composable
internal fun FavoriteUserMenuItem(
    pubkey: String,
    session: com.nostr.torinos.account.AccountSession,
    closeMenu: () -> Unit,
) {
    val followed by session.followRepository.followedPubkeys.collectAsState()
    if (pubkey !in followed) return
    val lists by session.feedUserLists.lists.collectAsState()
    val isFavorite = pubkey in lists.favorites
    val haptic = LocalHapticFeedback.current
    ActionDropdownMenuItem(
        // 「ユーザーをミュート」「ミュートを解除」と言い方をそろえる。1行に収まらないと2行目が切れる。
        label = if (isFavorite) "お気に入りを解除" else "ユーザーをお気に入り",
        icon = if (isFavorite) Icons.Default.Star else Icons.Outlined.StarBorder,
        compact = true,
        onClick = {
            closeMenu()
            haptic.perform(toggleCue(turningOn = !isFavorite))
            session.feedUserLists.setFavorite(pubkey, !isFavorite)
        },
    )
}
