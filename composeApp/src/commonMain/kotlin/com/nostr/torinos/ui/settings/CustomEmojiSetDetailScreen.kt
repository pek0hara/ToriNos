package com.nostr.torinos.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nostr.torinos.emoji.CustomEmoji
import com.nostr.torinos.network.ProfileFetchPolicy
import com.nostr.torinos.network.ProfileRepository
import com.nostr.torinos.ui.components.AppTopBar
import com.nostr.torinos.ui.components.EmojiAspectRatios
import com.nostr.torinos.ui.components.rememberEmojiDecodeSizePx
import com.nostr.torinos.ui.components.ExpandedImageDialog
import com.nostr.torinos.ui.components.NetworkImage
import com.nostr.torinos.ui.components.swipeBack
import com.nostr.torinos.ui.profile.FollowedUsersSheet

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EmojiSetDetailScreen(
    title: String,
    emojis: List<CustomEmoji>,
    authorPubkey: String,
    initialShortcode: String = "",
    initialImageUrl: String = "",
    isRegistered: Boolean,
    canEdit: Boolean,
    isFavorite: (CustomEmoji) -> Boolean,
    onToggleFavorite: (CustomEmoji) -> Unit,
    onRegister: () -> Unit,
    onUnregister: () -> Unit,
    onBack: () -> Unit,
    onOpenProfile: (String) -> Unit = {},
    /** このセットを kind 10030 に載せているフォロー先。 */
    adopters: List<String> = emptyList(),
    /** 登録者を取得中なら、人数が途中経過だと分かる見出しにする。 */
    adoptersLoading: Boolean = false,
    serviceHeader: (@Composable () -> Unit)? = null,
) {
    var showsAdopters by remember { mutableStateOf(false) }
    var expandedImageUrl by remember { mutableStateOf<String?>(null) }
    var selectedEmoji by remember(emojis, initialShortcode, initialImageUrl) {
        mutableStateOf(selectInitialEmoji(emojis, initialShortcode, initialImageUrl))
    }
    val shownAdopters = rememberShownAdopters(adopters)
    LaunchedEffect(authorPubkey, shownAdopters) {
        val pubkeys = (shownAdopters + authorPubkey).filterTo(HashSet()) { it.isNotBlank() }
        if (pubkeys.isNotEmpty()) {
            ProfileRepository.ensureProfiles(
                pubkeys = pubkeys,
                policy = ProfileFetchPolicy.CacheFirst(AuthorProfileMaxAgeMillis),
            )
        }
    }
    // セット全体の操作（登録・解除）は見出しの行に置き、1つの絵文字の操作（お気に入り）と分ける。
    val registerAction: @Composable () -> Unit = {
        EmojiSetDetailRegisterAction(
            isRegistered = isRegistered,
            enabled = canEdit,
            onRegister = onRegister,
            onUnregister = onUnregister,
        )
    }
    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            if (serviceHeader != null) {
                Column {
                    serviceHeader()
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "一覧に戻る")
                        }
                        Text(
                            title,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        registerAction()
                    }
                }
            } else {
                AppTopBar(
                    title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "一覧に戻る")
                        }
                    },
                    actions = { registerAction() },
                )
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .swipeBack(onBack),
        ) {
            // セットの情報は一覧の行と同じ形で1行にまとめる。
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                if (authorPubkey.isNotBlank()) {
                    EmojiSetAuthorLabel(
                        author = authorPubkey,
                        count = emojis.size,
                        onClick = { onOpenProfile(authorPubkey) },
                        modifier = Modifier.weight(1f, fill = false).padding(end = 12.dp),
                    )
                } else {
                    Text(
                        text = "作成者不明 · ${emojis.size}個",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (adopters.isNotEmpty()) {
                    EmojiSetAdopters(
                        adopters = adopters,
                        shown = shownAdopters,
                        loading = adoptersLoading,
                        onClick = { showsAdopters = true },
                    )
                }
            }
            // 選んだ絵文字は、一覧をスクロールしても見えるよう固定し、「この絵文字」の欄として箱に入れる。
            selectedEmoji?.let { emoji ->
                SelectedEmojiPanel(
                    emoji = emoji,
                    isFavorite = isFavorite(emoji),
                    canEdit = canEdit,
                    onToggleFavorite = { onToggleFavorite(emoji) },
                    onExpand = { expandedImageUrl = emoji.imageUrl },
                )
            }
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 68.dp),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                gridItems(
                    items = emojis,
                    key = { emoji -> "${emoji.shortcode}-${emoji.imageUrl}" },
                    // 横長の絵文字は2マス使って、文字が読める大きさにする。
                    span = { emoji ->
                        GridItemSpan(emojiGridSpan(EmojiAspectRatios.of(emoji.imageUrl), maxLineSpan))
                    },
                ) { emoji ->
                    EmojiGridCell(
                        emoji = emoji,
                        selected = selectedEmoji == emoji,
                        favorite = isFavorite(emoji),
                        // 選択中の絵文字をもう一度押したら、上の見本と同じく拡大表示する。
                        onClick = {
                            if (selectedEmoji == emoji) expandedImageUrl = emoji.imageUrl else selectedEmoji = emoji
                        },
                    )
                }
            }
        }
    }

    expandedImageUrl?.let { url ->
        ExpandedImageDialog(
            imageUrls = listOf(url),
            initialIndex = 0,
            onDismiss = { expandedImageUrl = null },
        )
    }

    if (showsAdopters) {
        FollowedUsersSheet(
            title = "「$title」を登録している人 ${adopters.size}人",
            users = adopters,
            onDismiss = { showsAdopters = false },
            onOpenProfile = onOpenProfile,
        )
    }
}

/** 登録済みなら「✓登録済み ▾」から解除を選ぶ。解除は目立たせず、押し間違えにくくする。 */
@Composable
private fun EmojiSetDetailRegisterAction(
    isRegistered: Boolean,
    enabled: Boolean,
    onRegister: () -> Unit,
    onUnregister: () -> Unit,
) {
    if (!isRegistered) {
        FilledTonalButton(onClick = onRegister, enabled = enabled, contentPadding = PaddingValues(horizontal = 14.dp)) {
            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Text("登録", modifier = Modifier.padding(start = 4.dp))
        }
        return
    }
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { menuOpen = true }, enabled = enabled) {
            Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(18.dp))
            Text("登録済み", modifier = Modifier.padding(start = 4.dp))
            Icon(Icons.Default.ArrowDropDown, contentDescription = null, modifier = Modifier.size(20.dp))
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            DropdownMenuItem(
                text = { Text("セットの登録を解除") },
                leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null) },
                onClick = {
                    menuOpen = false
                    onUnregister()
                },
            )
        }
    }
}

/** 選んだ1つの絵文字の欄。お気に入りはこの絵文字だけの操作なので、ここに星だけで置く。 */
@Composable
private fun SelectedEmojiPanel(
    emoji: CustomEmoji,
    isFavorite: Boolean,
    canEdit: Boolean,
    onToggleFavorite: () -> Unit,
    onExpand: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NetworkImage(
                url = emoji.imageUrl,
                contentDescription = ":${emoji.shortcode}:",
                contentScale = ContentScale.Fit,
                // 見本は小さいので、押すと全画面で拡大して細部を確かめられるようにする。
                modifier = Modifier
                    .size(64.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClickLabel = "拡大", onClick = onExpand),
            )
            Text(
                text = ":${emoji.shortcode}:",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onToggleFavorite, enabled = canEdit) {
                Icon(
                    imageVector = if (isFavorite) Icons.Default.Star else Icons.Default.StarBorder,
                    contentDescription = if (isFavorite) "この絵文字をお気に入りから外す" else "この絵文字をお気に入りに追加",
                    tint = if (isFavorite) FavoriteStarColor else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(28.dp),
                )
            }
        }
    }
}

@Composable
private fun EmojiGridCell(emoji: CustomEmoji, selected: Boolean, favorite: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(68.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        NetworkImage(
            url = emoji.imageUrl,
            contentDescription = emoji.shortcode,
            contentScale = ContentScale.Fit,
            maxDecodeSizePx = rememberEmojiDecodeSizePx(
                emoji.imageUrl,
                with(androidx.compose.ui.platform.LocalDensity.current) { 56.dp.roundToPx() },
            ),
            onSuccessSize = { size -> EmojiAspectRatios.record(emoji.imageUrl, size.width, size.height) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp).height(56.dp),
        )
        if (favorite) {
            Icon(
                imageVector = Icons.Default.Star,
                contentDescription = "お気に入り",
                tint = FavoriteStarColor,
                modifier = Modifier.align(Alignment.TopEnd).padding(3.dp).size(14.dp),
            )
        }
    }
}

private val FavoriteStarColor = Color(0xFFF5B400)

private const val AuthorProfileMaxAgeMillis = 60L * 60L * 1_000L
