package com.nostr.torinos.ui.profile

import com.nostr.torinos.ui.components.perform
import com.nostr.torinos.ui.components.toggleCue
import androidx.compose.material.icons.filled.WavingHand
import com.nostr.torinos.yo.YoSendState
import com.nostr.torinos.ui.components.CenteredInitial
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.collectAsState
import coil3.compose.LocalPlatformContext
import coil3.compose.SubcomposeAsyncImage
import coil3.request.ImageRequest
import coil3.network.httpHeaders
import coil3.request.crossfade
import com.nostr.torinos.crypto.hexToNpub
import com.nostr.torinos.model.NostrProfile
import com.nostr.torinos.network.Nip05Repository
import com.nostr.torinos.network.Nip05Status
import com.nostr.torinos.network.RelayStore
import com.nostr.torinos.ui.components.LinkedText
import com.nostr.torinos.ui.components.NetworkImage
import com.nostr.torinos.ui.components.ProfileNameText
import com.nostr.torinos.ui.settings.setPlainText
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal fun calculateProfileCollapseProgress(
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffset: Int,
    bannerHeightPx: Int,
    compactHeaderHeightPx: Int,
): Float {
    if (firstVisibleItemIndex > 0) return 1f
    if (bannerHeightPx <= 0 || compactHeaderHeightPx <= 0) return 0f

    val collapseStartPx = (bannerHeightPx - compactHeaderHeightPx).coerceAtLeast(0)
    return ((firstVisibleItemScrollOffset - collapseStartPx).toFloat() /
        compactHeaderHeightPx).coerceIn(0f, 1f)
}

@Composable
internal fun CompactProfileHeader(
    pubkey: String,
    profile: NostrProfile?,
    onBack: (() -> Unit)?,
    onOpenSettings: (() -> Unit)?,
    collapseProgress: State<Float>,
    modifier: Modifier = Modifier,
    /** 名前の部分を押したとき（畳んだヘッダーを広げる）。見えている間だけ受ける。 */
    onClick: (() -> Unit)? = null,
) {
    // スクロール中に毎コマ作り直さないよう、押せるかどうかが変わったときだけ読む。
    val canExpandByClick by remember(collapseProgress) { derivedStateOf { collapseProgress.value >= 0.5f } }
    Box(modifier = modifier.fillMaxWidth()) {
        Surface(
            modifier = Modifier
                .matchParentSize()
                .graphicsLayer { alpha = collapseProgress.value },
            color = MaterialTheme.colorScheme.surface,
            shadowElevation = 2.dp,
            content = {},
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .height(56.dp)
                .padding(start = 8.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.background(Color.Black.copy(alpha = 0.35f), CircleShape),
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "戻る",
                        tint = Color.White,
                    )
                }
            } else {
                androidx.compose.foundation.layout.Spacer(modifier = Modifier.size(16.dp))
            }
            Row(
                modifier = Modifier
                    .weight(1f)
                    .then(
                        if (onClick != null && canExpandByClick) {
                            Modifier.clickable(onClickLabel = "プロフィールを広げる", onClick = onClick)
                        } else {
                            Modifier
                        },
                    )
                    .graphicsLayer { alpha = collapseProgress.value },
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AvatarCircle(
                    pubkey = pubkey,
                    name = profile?.bestName,
                    pictureUrl = profile?.picture,
                    size = 32,
                )
                Column(modifier = Modifier.weight(1f)) {
                    ProfileNameText(
                        profile = profile,
                        fallback = pubkey.take(8) + "…" + pubkey.takeLast(8),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = listOfNotNull(
                            profileUsername(profile, pubkey),
                            profile?.nip05?.takeIf { it.isNotBlank() },
                        ).joinToString("  "),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            com.nostr.torinos.ui.article.MatometrStartButton()
            if (onOpenSettings != null) {
                IconButton(
                    onClick = onOpenSettings,
                    modifier = Modifier.background(Color.Black.copy(alpha = 0.35f), CircleShape),
                ) {
                    Icon(
                        Icons.Default.Settings,
                        contentDescription = "設定",
                        tint = Color.White,
                    )
                }
            }
        }
    }
}

@Composable
internal fun ProfileHeader(
    pubkey: String,
    profile: NostrProfile?,
    linkedProfiles: Map<String, NostrProfile> = emptyMap(),
    isOwnProfile: Boolean,
    isFollowing: Boolean? = null,
    isFollowLoading: Boolean = false,
    canFollow: Boolean = false,
    isMuted: Boolean = false,
    relayUrls: List<String> = emptyList(),
    onFollow: () -> Unit = {},
    onUnfollow: () -> Unit = {},
    onMuteToggle: () -> Unit = {},
    onUserClick: (String) -> Unit = {},
    onBack: (() -> Unit)? = null,
    onOpenSettings: (() -> Unit)? = null,
    onEditBanner: (() -> Unit)? = null,
    onEditAvatar: (() -> Unit)? = null,
    onOpenAccountSwitcher: (() -> Unit)? = null,
    onEditName: (() -> Unit)? = null,
    onEditAbout: (() -> Unit)? = null,
    /** 全項目をまとめて編集する画面を開く（Lightning アドレスなど、個別の鉛筆がない項目もここで変える）。 */
    onEditProfile: (() -> Unit)? = null,
    generalStatus: ProfileGeneralStatus? = null,
    onEditGeneralStatus: (() -> Unit)? = null,
    /** 他人のステータス行を押したときに、全員のステータスを並べた画面を開く。自分の行は編集になる。 */
    onOpenStatusList: (() -> Unit)? = null,
    /** この人のブックマークを開く（docs/bookmark-design.md B17）。 */
    onOpenBookmarks: (() -> Unit)? = null,
    /** この人に Yo を送る（nostr-yo）。null なら出さない。 */
    onYo: (() -> Unit)? = null,
    yoState: YoSendState? = null,
    showBackButton: Boolean = true,
    onBannerHeightChanged: (Int) -> Unit = {},
) {
    val clipboard = LocalClipboard.current
    val coroutineScope = rememberCoroutineScope()
    val npub = remember(pubkey) { hexToNpub(pubkey) }
    val badgeProfile = com.nostr.torinos.badge.rememberBadgeProfile(pubkey)
    var selectedBadge by remember(pubkey) { mutableStateOf<com.nostr.torinos.badge.BadgeDisplayItem?>(null) }
    selectedBadge?.let { com.nostr.torinos.badge.BadgeDetailDialog(it, { selectedBadge = null }, onUserClick) }
    var showBadges by remember(pubkey) { mutableStateOf(false) }
    if (showBadges) com.nostr.torinos.badge.BadgeListSheet(pubkey, { showBadges = false }, onUserClick)
    var pubkeyCopied by remember(pubkey) { mutableStateOf(false) }
    // タップしたアイコン・バナーを拡大表示する（投稿の画像と同じ表示）。
    var expandedImageUrl by remember(pubkey) { mutableStateOf<String?>(null) }
    expandedImageUrl?.let { url ->
        com.nostr.torinos.ui.components.ExpandedImageDialog(
            imageUrls = listOf(url),
            initialIndex = 0,
            onDismiss = { expandedImageUrl = null },
        )
    }
    val onImageClick: (String) -> Unit = { expandedImageUrl = it }
    val hasBannerArea = !profile?.banner.isNullOrBlank() ||
        (isOwnProfile && onEditBanner != null) ||
        onBack != null ||
        (isOwnProfile && onOpenSettings != null)

    LaunchedEffect(pubkeyCopied) {
        if (pubkeyCopied) {
            delay(2_000)
            pubkeyCopied = false
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (hasBannerArea) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(222.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(176.dp)
                        .onSizeChanged { onBannerHeightChanged(it.height) },
                ) {
                    ProfileBanner(
                        bannerUrl = profile?.banner,
                        isOwnProfile = isOwnProfile,
                        onEditBanner = onEditBanner,
                        onImageClick = onImageClick,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                ProfileAvatar(
                    pubkey = pubkey,
                    profile = profile,
                    size = 96,
                    onEditAvatar = if (isOwnProfile) onEditAvatar else null,
                    onImageClick = onImageClick,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 16.dp),
                )
                if (isOwnProfile && onOpenAccountSwitcher != null) {
                    AccountSwitcherButton(
                        onClick = onOpenAccountSwitcher,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 16.dp),
                    )
                } else {
                    FollowActionRow(
                        pubkey = pubkey,
                        isOwnProfile = isOwnProfile,
                        canFollow = canFollow,
                        isMuted = isMuted,
                        onMuteToggle = onMuteToggle,
                        onOpenBookmarks = onOpenBookmarks,
                        onYo = onYo,
                        yoState = yoState,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 16.dp),
                    )
                }
                if (showBackButton && onBack != null) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .statusBarsPadding()
                            .padding(start = 8.dp, top = 8.dp)
                            .background(Color.Black.copy(alpha = 0.35f), CircleShape),
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "戻る",
                            tint = Color.White,
                        )
                    }
                }
                if (isOwnProfile && onOpenSettings != null) {
                    IconButton(
                        onClick = onOpenSettings,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .statusBarsPadding()
                            .padding(end = 8.dp, top = 8.dp)
                            .background(Color.Black.copy(alpha = 0.35f), CircleShape),
                    ) {
                        Icon(
                            Icons.Default.Settings,
                            contentDescription = "設定",
                            tint = Color.White,
                        )
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!hasBannerArea) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ProfileAvatar(
                        pubkey = pubkey,
                        profile = profile,
                        size = 64,
                        onEditAvatar = if (isOwnProfile) onEditAvatar else null,
                    onImageClick = onImageClick,
                    )
                    if (isOwnProfile && onOpenAccountSwitcher != null) {
                        AccountSwitcherButton(onClick = onOpenAccountSwitcher)
                    } else {
                        FollowActionRow(
                            pubkey = pubkey,
                            isOwnProfile = isOwnProfile,
                            canFollow = canFollow,
                            isMuted = isMuted,
                            onMuteToggle = onMuteToggle,
                            onOpenBookmarks = onOpenBookmarks,
                            onYo = onYo,
                            yoState = yoState,
                        )
                    }
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ProfileNameText(
                            profile = profile,
                            fallback = pubkey.take(8) + "…" + pubkey.takeLast(8),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            // 誰かを確かめる画面なので、長い名前も折り返して全部出す。
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (isOwnProfile && onEditName != null) {
                            IconButton(onClick = onEditName, modifier = Modifier.size(28.dp)) {
                                Icon(
                                    Icons.Default.Edit,
                                    contentDescription = "名前・NIP-05を編集",
                                    modifier = Modifier.size(14.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = profileUsername(profile, pubkey),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        profile?.nip05?.takeIf { it.isNotBlank() }?.let { nip05 ->
                            Text(
                                text = nip05,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .padding(start = 8.dp)
                                    .weight(1f, fill = false),
                            )
                            Nip05VerificationIcon(pubkey, nip05)
                        }
                    }
                }
            }
            // フォロー・バッジの管理は公開鍵の欄の右に置く。名前の横に置くと、長い名前が見切れていた。
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .border(
                            width = 1.dp,
                            color = MaterialTheme.colorScheme.outlineVariant,
                            shape = RoundedCornerShape(6.dp),
                        )
                        .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = npub.shortKey(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = {
                            coroutineScope.launch {
                                clipboard.setPlainText(npub)
                                pubkeyCopied = true
                            }
                        },
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(
                            imageVector = if (pubkeyCopied) Icons.Default.Check else Icons.Default.ContentCopy,
                            contentDescription = "公開鍵をコピー",
                            modifier = Modifier.size(16.dp),
                            tint = if (pubkeyCopied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (isOwnProfile) {
                    OutlinedButton(onClick = { showBadges = true }) {
                        Text("バッジを管理", maxLines = 1, softWrap = false)
                    }
                } else if (canFollow) {
                    FollowButton(
                        isFollowLoading = isFollowLoading,
                        isFollowing = isFollowing,
                        onFollow = onFollow,
                        onUnfollow = onUnfollow,
                    )
                }
            }
            if (badgeProfile.badges.isNotEmpty()) {
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(1.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    items(badgeProfile.badges, key = { it.address }) { badge ->
                        Box(
                            modifier = Modifier.size(24.dp, 48.dp).clickable { selectedBadge = badge },
                            contentAlignment = Alignment.Center,
                        ) {
                            com.nostr.torinos.badge.BadgeImage(badge)
                        }
                    }
                }
            }
            // 自己紹介が空のときの入口は「プロフィールを編集」に任せる（同じ役割のリンクが並ばないように）。
            val about = profile?.about?.takeIf { it.isNotBlank() }
            if (about != null) {
                ProfileAboutText(
                    about = about,
                    customEmojis = profile.customEmojis,
                    linkedProfiles = linkedProfiles,
                    isOwnProfile = isOwnProfile,
                    onUserClick = onUserClick,
                    onEditAbout = onEditAbout,
                )
            }
            val visibleStatus = generalStatus?.takeIf { it.content.isNotBlank() }
            if (visibleStatus != null) {
                ProfileGeneralStatusText(
                    status = visibleStatus,
                    isOwnProfile = isOwnProfile,
                    onEditGeneralStatus = onEditGeneralStatus,
                    onOpenStatusList = onOpenStatusList.takeIf { !isOwnProfile },
                )
            } else if (isOwnProfile && onEditGeneralStatus != null) {
                // 未設定でも行を出し、プロフィールからそのまま書き始められるようにする。
                ProfileGeneralStatusPlaceholder(onEditGeneralStatus = onEditGeneralStatus)
            }
            if (isOwnProfile && onEditProfile != null) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onEditProfile) {
                        Text("プロフィールを編集", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

private fun profileUsername(profile: NostrProfile?, pubkey: String): String =
    profile?.name
        ?.takeIf { it.isNotBlank() }
        ?.let { if (it.startsWith("@")) it else "@$it" }
        ?: ("@" + pubkey.take(8) + "…" + pubkey.takeLast(8))

@Composable
private fun ProfileGeneralStatusText(
    status: ProfileGeneralStatus,
    isOwnProfile: Boolean,
    onEditGeneralStatus: (() -> Unit)?,
    onOpenStatusList: (() -> Unit)? = null,
) {
    var expanded by remember(status.content) { mutableStateOf(false) }
    var hasOverflow by remember(status.content) { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (onOpenStatusList != null) {
                    Modifier.clickable(onClickLabel = "みんなのステータスを見る", onClick = onOpenStatusList)
                } else {
                    Modifier
                },
            ),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = "💬",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            LinkedText(
                text = status.content,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                customEmojis = status.customEmojis,
                maxLines = if (expanded) Int.MAX_VALUE else 1,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { result ->
                    if (!expanded) hasOverflow = result.hasVisualOverflow
                },
            )
            if (hasOverflow || expanded) {
                TextButton(
                    onClick = { expanded = !expanded },
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                ) {
                    Text(
                        text = if (expanded) "閉じる" else "もっと見る",
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
        if (isOwnProfile && onEditGeneralStatus != null) {
            IconButton(onClick = onEditGeneralStatus, modifier = Modifier.size(28.dp)) {
                Icon(
                    Icons.Default.Edit,
                    contentDescription = "ステータスを編集",
                    modifier = Modifier.size(14.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** 自分のステータスが未設定のときに、設定済みの行と同じ位置に出す入口。 */
@Composable
private fun ProfileGeneralStatusPlaceholder(onEditGeneralStatus: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = "ステータスを設定", onClick = onEditGeneralStatus),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "💬",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = "ステータスを設定",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.outline,
            modifier = Modifier.weight(1f),
        )
        Box(modifier = Modifier.size(28.dp), contentAlignment = Alignment.Center) {
            Icon(
                Icons.Default.Edit,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ProfileAboutText(
    about: String,
    customEmojis: Map<String, String>,
    linkedProfiles: Map<String, NostrProfile>,
    isOwnProfile: Boolean,
    onUserClick: (String) -> Unit,
    onEditAbout: (() -> Unit)?,
) {
    var expanded by remember(about) { mutableStateOf(false) }
    var hasOverflow by remember(about) { mutableStateOf(false) }
    val showsToggle = hasOverflow || expanded

    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            LinkedText(
                text = about,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                customEmojis = customEmojis,
                onProfileClick = onUserClick,
                profiles = linkedProfiles,
                maxLines = if (expanded) Int.MAX_VALUE else 5,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { result ->
                    if (!expanded) hasOverflow = result.hasVisualOverflow
                },
            )
            if (isOwnProfile && onEditAbout != null) {
                IconButton(onClick = onEditAbout, modifier = Modifier.size(28.dp)) {
                    Icon(
                        Icons.Default.Edit,
                        contentDescription = "自己紹介を編集",
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (showsToggle) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    onClick = { expanded = !expanded },
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                ) {
                    Text(
                        text = if (expanded) "閉じる" else "もっと見る",
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
    }
}

@Composable
private fun ProfileBanner(
    bannerUrl: String?,
    isOwnProfile: Boolean,
    onEditBanner: (() -> Unit)?,
    onImageClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (bannerUrl.isNullOrBlank() && (!isOwnProfile || onEditBanner == null)) return

    Box(
        modifier = modifier
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .then(
                if (bannerUrl.isNullOrBlank()) Modifier
                else Modifier.clickable(onClickLabel = "バナーを拡大") { onImageClick(bannerUrl) },
            ),
    ) {
        if (!bannerUrl.isNullOrBlank()) {
            NetworkImage(
                url = bannerUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (isOwnProfile && onEditBanner != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(8.dp)
                    .size(30.dp)
                    .background(MaterialTheme.colorScheme.primary, CircleShape)
                    .clickable(onClick = onEditBanner),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Default.AddPhotoAlternate,
                    contentDescription = "バナーを変更",
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onPrimary,
                )
            }
        }
    }
}

@Composable
private fun ProfileAvatar(
    pubkey: String,
    profile: NostrProfile?,
    size: Int,
    onEditAvatar: (() -> Unit)?,
    onImageClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val pictureUrl = profile?.picture?.takeIf { it.isNotBlank() }
    Box(modifier = modifier.size(size.dp)) {
        val avatarFrameModifier = if (onEditAvatar != null && size >= 80) {
            Modifier.border(4.dp, MaterialTheme.colorScheme.surface, CircleShape)
        } else {
            Modifier
        }
        AvatarCircle(
            pubkey = pubkey,
            name = profile?.bestName,
            pictureUrl = profile?.picture,
            size = size,
            modifier = avatarFrameModifier.then(
                if (pictureUrl == null) Modifier
                else Modifier.clip(CircleShape).clickable(onClickLabel = "アイコンを拡大") { onImageClick(pictureUrl) },
            ),
        )
        if (onEditAvatar != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = if (size >= 80) 4.dp else 2.dp, bottom = if (size >= 80) 4.dp else 2.dp)
                    .size(if (size >= 80) 28.dp else 22.dp)
                    .background(MaterialTheme.colorScheme.primary, CircleShape)
                    .clickable(onClick = onEditAvatar),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Default.AddPhotoAlternate,
                    contentDescription = "アイコンを変更",
                    modifier = Modifier.size(if (size >= 80) 16.dp else 13.dp),
                    tint = MaterialTheme.colorScheme.onPrimary,
                )
            }
        }
    }
}

@Composable
private fun AccountSwitcherButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier,
        shape = CircleShape,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        contentPadding = PaddingValues(start = 14.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
    ) {
        Text("アカウント切替", style = MaterialTheme.typography.labelLarge)
        Icon(
            Icons.Default.ArrowDropDown,
            contentDescription = null,
            modifier = Modifier.padding(start = 4.dp).size(18.dp),
        )
    }
}

/**
 * フォローの切り替え。名前の行の右に置く（アイコンの横に並べると狭い画面ではみ出すため）。
 */
@Composable
private fun FollowButton(
    isFollowLoading: Boolean,
    isFollowing: Boolean?,
    onFollow: () -> Unit,
    onUnfollow: () -> Unit,
) {
    val padding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    when (isFollowing) {
        true -> OutlinedButton(onClick = { haptic.perform(toggleCue(turningOn = false)); onUnfollow() }, enabled = !isFollowLoading, contentPadding = padding) {
            Text("フォロー中", maxLines = 1, softWrap = false)
        }
        false -> Button(onClick = { haptic.perform(toggleCue(turningOn = true)); onFollow() }, enabled = !isFollowLoading, contentPadding = padding) {
            Text("フォロー", maxLines = 1, softWrap = false)
        }
        null -> Unit
    }
}

/** お気に入り・ブックマーク・Yo・ミュートのアイコン。 */
@Composable
private fun FollowActionRow(
    pubkey: String,
    isOwnProfile: Boolean,
    canFollow: Boolean,
    isMuted: Boolean,
    onMuteToggle: () -> Unit,
    onOpenBookmarks: (() -> Unit)? = null,
    onYo: (() -> Unit)? = null,
    yoState: YoSendState? = null,
    modifier: Modifier = Modifier,
) {
    if (isOwnProfile || !canFollow) return

    Row(
        modifier = modifier,
        // 4つ並べても、狭い画面でアイコンに重ならない間隔にする。
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        com.nostr.torinos.ui.feed.FavoriteUserButton(pubkey)
        if (onOpenBookmarks != null) {
            IconButton(onClick = onOpenBookmarks) {
                Icon(
                    imageVector = Icons.Default.Bookmarks,
                    contentDescription = "ブックマークを見る",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (onYo != null) {
            IconButton(onClick = onYo, enabled = yoState != YoSendState.Sending && yoState != YoSendState.Waiting) {
                if (yoState == YoSendState.Sending || yoState == YoSendState.Waiting) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Icon(
                        imageVector = Icons.Default.WavingHand,
                        contentDescription = "Yo! を送る",
                        tint = if (yoState == YoSendState.Sent) YoAccent else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
        IconButton(onClick = { haptic.perform(toggleCue(turningOn = !isMuted)); onMuteToggle() }) {
            Icon(
                imageVector = if (isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                contentDescription = if (isMuted) "ミュートを解除" else "ミュート",
                tint = if (isMuted) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private val YoAccent = androidx.compose.ui.graphics.Color(0xFF8E6BD8)

private fun String.shortKey(): String =
    if (length <= 20) this else take(12) + "…" + takeLast(8)

@Composable
internal fun ProfileStatsRow(
    followingCount: Int,
    followerDisplay: FollowerStatDisplay,
    onFetchFollowers: () -> Unit,
    modifier: Modifier = Modifier,
    relayCount: Int = 0,
    onOpenFollowing: (() -> Unit)? = null,
    onOpenFollowers: (() -> Unit)? = null,
    onOpenRelays: (() -> Unit)? = null,
    /** 渡したときだけ「つながり」の枠を出す（docs/connection-map-design.md C13）。 */
    onOpenConnectionMap: (() -> Unit)? = null,
    /** 「つながり」の枠に顔を重ねて出す人（やりとりの多い順）。空なら点と糸の絵。 */
    connectionPreview: List<String> = emptyList(),
) {
    Row(modifier = modifier.fillMaxWidth()) {
        UserStatCell(
            label = "フォロー",
            count = followingCount,
            modifier = Modifier
                .weight(1f)
                .then(if (onOpenFollowing != null) Modifier.clickable { onOpenFollowing() } else Modifier),
        )
        // 一度も数えていないときは枠のタップで数え、数えた後は一覧を開く。
        val onFollowersClick: (() -> Unit)? = when (followerDisplay) {
            FollowerStatDisplay.Unknown -> onFetchFollowers
            else -> onOpenFollowers
        }
        FollowerStatCell(
            display = followerDisplay,
            onRefresh = onFetchFollowers,
            modifier = Modifier
                .weight(1f)
                .then(if (onFollowersClick != null) Modifier.clickable { onFollowersClick() } else Modifier),
        )
        UserStatCell(
            label = "リレー",
            count = relayCount,
            modifier = Modifier
                .weight(1f)
                .then(if (onOpenRelays != null) Modifier.clickable { onOpenRelays() } else Modifier),
        )
        if (onOpenConnectionMap != null) {
            ConnectionMapStatCell(
                preview = connectionPreview,
                modifier = Modifier
                    .weight(1f)
                    .clickable(onClickLabel = "つながりマップを開く") { onOpenConnectionMap() },
            )
        }
    }
}

/**
 * 「つながり」の枠。数字の代わりに、やりとりの多い人の顔を重ねて出す（C13）。
 * 保存済みの集計がなければ、点を糸でつないだ小さな絵。
 */
@Composable
private fun ConnectionMapStatCell(preview: List<String>, modifier: Modifier = Modifier) {
    val color = MaterialTheme.colorScheme.onSurface
    val profiles = rememberCachedProfiles(preview)
    Column(
        modifier = modifier.padding(top = 12.dp, bottom = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (preview.isNotEmpty()) {
            // 左の人が上に来るよう、右から重ねる。
            Box(Modifier.size(width = (24 + 14 * (preview.size - 1)).dp, height = 24.dp)) {
                preview.asReversed().forEachIndexed { reversedIndex, pubkey ->
                    val index = preview.size - 1 - reversedIndex
                    val profile = profiles[pubkey]
                    AvatarCircle(
                        pubkey = pubkey,
                        name = profile?.bestName,
                        pictureUrl = profile?.picture,
                        size = 24,
                        modifier = Modifier
                            .offset(x = (14 * index).dp)
                            .border(1.5.dp, MaterialTheme.colorScheme.surface, CircleShape),
                    )
                }
            }
        } else androidx.compose.foundation.Canvas(Modifier.size(width = 28.dp, height = 24.dp)) {
            val center = androidx.compose.ui.geometry.Offset(size.width / 2f, size.height / 2f)
            val r = size.minDimension * 0.42f
            val outer = listOf(-90f, 30f, 150f).map { deg ->
                val rad = deg * kotlin.math.PI.toFloat() / 180f
                center + androidx.compose.ui.geometry.Offset(r * kotlin.math.cos(rad), r * kotlin.math.sin(rad))
            }
            val stroke = 1.5.dp.toPx()
            outer.forEach { drawLine(color, center, it, stroke) }
            drawCircle(color, radius = 3.5.dp.toPx(), center = center)
            outer.forEach { drawCircle(color, radius = 2.5.dp.toPx(), center = it) }
        }
        Text(
            text = "つながり",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun UserStatCell(
    label: String,
    count: Int,
    modifier: Modifier = Modifier,
) = UserStatCell(label = label, countText = count.toString(), modifier = modifier)

@Composable
internal fun UserStatCell(
    label: String,
    countText: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(top = 12.dp, bottom = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = countText,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun ProfileRelayListDialog(
    relayUrls: List<String>,
    onDismiss: () -> Unit,
) {
    val relayEntries by RelayStore.entries.collectAsState()
    val savedRelayUrls = remember(relayEntries) { relayEntries.map { it.url }.toSet() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("参加リレー") },
        text = {
            if (relayUrls.isEmpty()) {
                Text(
                    text = "参加リレーは公開されていません",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                LazyColumn {
                    items(relayUrls, key = { it }) { url ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = url,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (url !in savedRelayUrls) {
                                TextButton(onClick = { RelayStore.add(url) }) {
                                    Text("追加")
                                }
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("閉じる")
            }
        },
    )
}

@Composable
internal fun AvatarCircle(
    pubkey: String,
    name: String?,
    pictureUrl: String? = null,
    size: Int = 38,
    modifier: Modifier = Modifier,
    /** 認証が要るアイコン(Buzz のメディアなど)のヘッダー。 */
    headers: Map<String, String> = emptyMap(),
) {
    val letter = name?.firstOrNull()?.uppercaseChar()
        ?: pubkey.firstOrNull()?.uppercaseChar()
        ?: '?'
    val fallback: @Composable () -> Unit = {
        Box(
            modifier = modifier
                .size(size.dp)
                .clip(CircleShape)
                .background(avatarColor(pubkey), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            CenteredInitial(
                text = letter.toString(),
                color = Color.White,
                style = when {
                    size >= 48 -> MaterialTheme.typography.titleMedium
                    // 一覧のプレビューに付ける小さいアイコンでは、頭文字が丸からはみ出さないよう小さくする。
                    size < 24 -> MaterialTheme.typography.labelSmall.copy(fontSize = (size * 0.55f).sp, lineHeight = (size * 0.55f).sp)
                    else -> MaterialTheme.typography.labelLarge
                },
            )
        }
    }

    if (!pictureUrl.isNullOrBlank()) {
        SubcomposeAsyncImage(
            model = ImageRequest.Builder(LocalPlatformContext.current)
                .data(pictureUrl)
                .crossfade(true)
                .apply {
                    if (headers.isNotEmpty()) {
                        httpHeaders(coil3.network.NetworkHeaders.Builder().apply { headers.forEach { (k, v) -> set(k, v) } }.build())
                    }
                }
                .build(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier
                .size(size.dp)
                .clip(CircleShape),
            error = { fallback() },
            loading = { fallback() },
        )
    } else {
        fallback()
    }
}

private val avatarPalette = listOf(
    Color(0xFF6B4EFF), Color(0xFFFF6B6B), Color(0xFF4ECDC4),
    Color(0xFF45B7D1), Color(0xFF96CEB4), Color(0xFFFF9F43),
    Color(0xFFA29BFE), Color(0xFFE17055), Color(0xFF00B894),
)

internal fun avatarColor(pubkey: String): Color {
    val index = pubkey.hashCode().mod(avatarPalette.size)
    return avatarPalette[index]
}

@Composable
private fun Nip05VerificationIcon(pubkey: String, address: String) {
    val verification = remember(pubkey, address) { Nip05Repository.observe(address, pubkey) }
    val status by verification.collectAsState(initial = Nip05Status.Unchecked)
    LaunchedEffect(pubkey, address) {
        Nip05Repository.verify(address, pubkey)
    }
    when (status) {
        Nip05Status.Verified -> Icon(
            Icons.Default.Check,
            contentDescription = status.message,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 4.dp).size(16.dp),
        )
        Nip05Status.Checking -> CircularProgressIndicator(
            modifier = Modifier.padding(start = 4.dp).size(12.dp),
            strokeWidth = 1.dp,
        )
        else -> Text(
            text = when (status) {
                Nip05Status.Mismatch -> "不一致"
                Nip05Status.InvalidAddress -> "形式エラー"
                else -> "未確認"
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp),
        )
    }
}
