package com.nostr.torinos.ui.settings

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.nostr.torinos.emoji.CustomEmoji
import com.nostr.torinos.emoji.PublishedEmojiSet
import com.nostr.torinos.network.ProfileFetchPolicy
import com.nostr.torinos.network.ProfileRepository
import com.nostr.torinos.ui.components.DismissKeyboardOnLeave
import com.nostr.torinos.ui.components.EmojiAspectRatios
import com.nostr.torinos.ui.components.NetworkImage
import com.nostr.torinos.ui.components.ProfileNameText
import com.nostr.torinos.ui.components.avoidStaleAccessibilityFocus
import com.nostr.torinos.ui.profile.AvatarCircle
import com.nostr.torinos.ui.profile.rememberCachedProfiles
import com.nostr.torinos.ui.profile.rememberOwnInteractionRank
import com.nostr.torinos.ui.profile.sortFollowedUsers
import kotlin.math.roundToInt

@Composable
internal fun EmojiSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
) {
    DismissKeyboardOnLeave()
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        placeholder = { Text(placeholder) },
        leadingIcon = {
            Icon(
                Icons.Default.Search,
                contentDescription = null,
            )
        },
        trailingIcon = if (value.isNotEmpty()) {
            {
                IconButton(onClick = { onValueChange("") }) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "検索語を消去",
                    )
                }
            }
        } else {
            null
        },
        singleLine = true,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .avoidStaleAccessibilityFocus(),
    )
}

@Composable
internal fun EmptyText(text: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun PublishedEmojiSetRow(
    set: PublishedEmojiSet,
    isRegistered: Boolean,
    canRegister: Boolean,
    onRegister: () -> Unit,
    onClick: () -> Unit,
    /** そのセットを登録しているフォロー先。 */
    adopters: List<String> = emptyList(),
    adoptersLoading: Boolean = false,
    /** 登録者がいるときだけ渡す。押すと登録者の一覧を開く。 */
    onShowAdopters: (() -> Unit)? = null,
) {
    val author = set.address.author
    val shownAdopters = rememberShownAdopters(adopters)
    // 行に出す人だけ取得する。取得は束ねて行われるので、行ごとに頼んでよい。
    LaunchedEffect(author, shownAdopters) {
        val pubkeys = (shownAdopters + author).filterTo(HashSet()) { it.isNotBlank() }
        if (pubkeys.isNotEmpty()) {
            ProfileRepository.ensureProfiles(pubkeys, ProfileFetchPolicy.CacheFirst(ROW_PROFILE_MAX_AGE_MS))
        }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = set.name.ifBlank { set.address.identifier },
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            EmojiSetRegisterControl(isRegistered = isRegistered, canRegister = canRegister, onRegister = onRegister)
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            EmojiSetAuthorLabel(
                author = author,
                count = set.emojis.size,
                modifier = Modifier.weight(1f, fill = false).padding(end = 12.dp),
            )
            if (adopters.isNotEmpty()) {
                EmojiSetAdopters(
                    adopters = adopters,
                    shown = shownAdopters,
                    loading = adoptersLoading,
                    onClick = onShowAdopters,
                )
            }
        }
        EmojiPreviewRow(set.emojis)
    }
}

/** 登録済みは印だけ、未登録は小さな追加ボタンにして、名前と見本に幅を譲る。 */
@Composable
internal fun EmojiSetRegisterControl(isRegistered: Boolean, canRegister: Boolean, onRegister: () -> Unit) {
    if (isRegistered) {
        Box(Modifier.size(RegisterControlSize).semantics { contentDescription = "登録済み" }, contentAlignment = Alignment.Center) {
            Icon(
                imageVector = Icons.Default.CheckCircle,
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    } else {
        OutlinedIconButton(
            onClick = onRegister,
            enabled = canRegister,
            modifier = Modifier.size(RegisterControlSize),
            colors = IconButtonDefaults.outlinedIconButtonColors(contentColor = MaterialTheme.colorScheme.primary),
        ) {
            Icon(Icons.Default.Add, contentDescription = "登録", modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
internal fun EmojiSetAuthorLabel(
    author: String,
    count: Int,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val profile by ProfileRepository.observe(author).collectAsState(initial = ProfileRepository.getCached(author))
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .then(if (onClick != null) Modifier.clickable(onClickLabel = "作成者のプロフィール", onClick = onClick) else Modifier),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        AvatarCircle(pubkey = author, name = profile?.bestName, pictureUrl = profile?.picture, size = 18)
        ProfileNameText(
            profile = profile,
            fallback = shortPubkey(author),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f, fill = false),
        )
        Text(
            text = "· ${count}個",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** 行に顔を出す数人。やり取りの多い人を先に、次に名前の取れている人を出す。 */
@Composable
internal fun rememberShownAdopters(adopters: List<String>): List<String> {
    val cached = rememberCachedProfiles(adopters)
    val rank = rememberOwnInteractionRank()
    // プロフィールが届くたびに顔ぶれが入れ替わらないよう、並べ直しは人の増減とやり取り順が変わったときだけにする。
    return remember(adopters, rank) { sortFollowedUsers(adopters, cached, rank).take(ROW_ADOPTER_AVATARS) }
}

@Composable
internal fun EmojiSetAdopters(adopters: List<String>, shown: List<String>, loading: Boolean, onClick: (() -> Unit)?) {
    val profiles = rememberCachedProfiles(shown)
    val outline = MaterialTheme.colorScheme.surface
    val fullLabel = emojiAdoptionLabel(adopters.size, hasData = true, loading = loading)
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .then(
                if (onClick != null) Modifier.clickable(onClickLabel = "登録しているフォロー先を表示", onClick = onClick)
                else Modifier,
            )
            .padding(horizontal = 4.dp, vertical = 2.dp)
            .semantics(mergeDescendants = true) { contentDescription = fullLabel },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width((20 + 12 * (shown.size - 1).coerceAtLeast(0)).dp).height(20.dp)) {
            shown.forEachIndexed { index, pubkey ->
                val profile = profiles[pubkey]
                AvatarCircle(
                    pubkey = pubkey,
                    name = profile?.bestName,
                    pictureUrl = profile?.picture,
                    size = 20,
                    modifier = Modifier
                        .offset(x = (12 * index).dp)
                        .border(1.5.dp, outline, CircleShape),
                )
            }
        }
        Text(
            text = emojiAdoptersShortLabel(adopters.size, loading),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(start = 6.dp),
        )
        if (onClick != null) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

private fun shortPubkey(pubkey: String): String =
    if (pubkey.length > 12) "${pubkey.take(8)}…" else pubkey

/**
 * セットの見本を、高さをそろえて行の幅に入るだけ並べる。横長の絵文字は縦横比を保つ。
 * 入りきらない分は「+N」で示す。
 */
@Composable
internal fun EmojiPreviewRow(emojis: List<CustomEmoji>, modifier: Modifier = Modifier) {
    val candidates = remember(emojis) { emojis.take(PREVIEW_CANDIDATES) }
    val decodePx = with(LocalDensity.current) { (PreviewHeight * 3).roundToPx() }
    val restStyle = MaterialTheme.typography.labelMedium
    val restColor = MaterialTheme.colorScheme.onSurfaceVariant
    SubcomposeLayout(modifier.fillMaxWidth()) { constraints ->
        val height = PreviewHeight.roundToPx()
        val gap = PreviewGap.roundToPx()
        val widths = candidates.map { (height * (EmojiAspectRatios.of(it.imageUrl))).roundToInt() }
        // 「+N」は一番桁の多い場合の幅で場所を取っておく。
        val widestRest = subcompose("rest-width") {
            Text("+${emojis.size}", style = restStyle, maxLines = 1, softWrap = false)
        }.first().measure(Constraints())
        val fitted = countEmojiPreviewThatFits(
            widths = widths,
            total = emojis.size,
            available = constraints.maxWidth,
            gap = gap,
            indicatorWidth = { widestRest.width },
        )
        val images = subcompose("images") {
            candidates.take(fitted).forEachIndexed { index, emoji ->
                val ratio = EmojiAspectRatios.of(emoji.imageUrl)
                NetworkImage(
                    url = emoji.imageUrl,
                    contentDescription = emoji.shortcode,
                    contentScale = ContentScale.Fit,
                    maxDecodeSizePx = decodePx,
                    onSuccessSize = { size -> EmojiAspectRatios.record(emoji.imageUrl, size.width, size.height) },
                    modifier = Modifier.size(width = PreviewHeight * ratio, height = PreviewHeight),
                )
            }
        }.map { it.measure(Constraints()) }
        val rest = emojis.size - fitted
        val restPlaceable = if (rest > 0) {
            subcompose("rest") {
                Text("+$rest", style = restStyle, color = restColor, maxLines = 1, softWrap = false)
            }.first().measure(Constraints())
        } else {
            null
        }
        layout(constraints.maxWidth, height) {
            var x = 0
            images.forEach { placeable ->
                placeable.placeRelative(x, (height - placeable.height) / 2)
                x += placeable.width + gap
            }
            restPlaceable?.placeRelative(x, (height - restPlaceable.height) / 2)
        }
    }
}

private val RegisterControlSize = 32.dp
private val PreviewHeight = 36.dp
private val PreviewGap = 6.dp
/** 1行に並べうる数より多めに候補を取る。 */
private const val PREVIEW_CANDIDATES = 16
private const val ROW_ADOPTER_AVATARS = 3
private const val ROW_PROFILE_MAX_AGE_MS = 15 * 60 * 1_000L
