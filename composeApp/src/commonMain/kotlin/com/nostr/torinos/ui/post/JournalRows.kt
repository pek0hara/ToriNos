package com.nostr.torinos.ui.post

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nostr.torinos.emoji.customEmojiMap
import com.nostr.torinos.journal.activityTargetId
import com.nostr.torinos.yo.claimsProfileReaction
import com.nostr.torinos.yo.isYo
import com.nostr.torinos.model.*
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrProfile
import com.nostr.torinos.model.stripImageUrls
import com.nostr.torinos.model.stripNostrEventUris
import com.nostr.torinos.model.toReactionOption
import com.nostr.torinos.model.ReactionOption
import com.nostr.torinos.model.isLikeReaction
import com.nostr.torinos.network.DisplayPreferencesStore
import com.nostr.torinos.network.isFullEventId
import com.nostr.torinos.ui.article.MatometrSelectionCheckbox
import com.nostr.torinos.ui.components.LinkedText
import com.nostr.torinos.ui.components.ProfileNameText
import com.nostr.torinos.ui.components.ReactorBadge
import com.nostr.torinos.ui.components.NetworkImage
import com.nostr.torinos.ui.components.formatTimeOfDay
import com.nostr.torinos.ui.profile.AvatarCircle
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/** [JournalActivityRow] で、誰のアバターを出し、見出しで何を言うか。 */
internal enum class JournalActivityStyle {
    /** 対象の作者と、その名前だけ。1人の記録を並べる画面では、反応した人は毎行同じなので言わない。 */
    Author,

    /**
     * アバターも見出しも反応した人の「〇〇 がリアクション」（通知と同じ）。本文の頭に対象の作者の小さなアバターを付ける。
     * やりとり・もらった反応・複数人のジャーナルで使う。アバターと見出しを別の人にすると、逆に読める。
     */
    Actor,
}

/**
 * リポスト（kind 6・16）とリアクション（kind 7）の行。
 * 左にアバター（右下にリアクションの絵文字かリポストの印を重ねる）、右に見出しと時刻、対象のポストの冒頭。
 * 誰を主役にするかは [style] で決める。時刻は見出しのすぐ後ろに置く。右端に揃えると、画像のある行だけずれる。
 * 日付は [JournalDayHeader] で示すので、行には時刻だけを出す。対象に画像があれば右端に小さく出す。
 * プロフィール（kind 0）へのリアクション（nostr-yo の Yo など）は、中身（JSON）を出さず、押したら人を開く。
 */
@Composable
internal fun JournalActivityRow(
    event: NostrEvent,
    targetEvent: NostrEvent?,
    profiles: Map<String, NostrProfile>,
    style: JournalActivityStyle,
    /** 同じ人が同じポストをリポストもしていて、1行にまとめるとき、そのリポスト（[event] はリアクション）。 */
    mergedRepost: NostrEvent? = null,
    onUserClick: (String) -> Unit,
    onOpenThread: (String) -> Unit,
) {
    val isRepost = event.kind in listOf(6, 16)
    val isProfileReaction = !isRepost && (event.claimsProfileReaction() || targetEvent?.kind == 0)
    val targetId = event.activityTargetId()
    val author = activityTargetAuthor(event, targetEvent)
    val showAction = style == JournalActivityStyle.Actor
    val lead = if (showAction) event.pubkey else author
    val leadProfile = lead?.let { profiles[it] }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = isProfileReaction || targetId != null) {
                if (isProfileReaction) onUserClick(lead ?: event.pubkey)
                else targetId?.let(onOpenThread)
            }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(modifier = Modifier.clickable(enabled = lead != null) { lead?.let(onUserClick) }) {
            AvatarCircle(
                pubkey = lead ?: event.pubkey,
                // 作者がまだ分からないときに、反応した人のアバターと取り違えないようにする。
                name = if (lead == null) "?" else leadProfile?.bestName,
                pictureUrl = leadProfile?.picture,
                size = 36,
            )
            ActivityBadge(event, isRepost, Modifier.align(Alignment.BottomEnd).offset(x = 6.dp, y = 5.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    ProfileNameText(
                        profile = leadProfile,
                        fallback = lead?.let { it.take(8) + "…" + it.takeLast(8) } ?: "作者を確認中",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .clickable(enabled = lead != null) { lead?.let(onUserClick) },
                    )
                    if (showAction) Text(
                        text = activityActionLabel(event, isRepost, isProfileReaction),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        // 縮めるのは名前のほう。こちらは折り返さず、いつも全部出す。
                        maxLines = 1,
                        softWrap = false,
                    )
                    if (mergedRepost != null) Icon(
                        imageVector = Icons.Default.Repeat,
                        contentDescription = "リポストもした",
                        modifier = Modifier.padding(start = 4.dp).size(14.dp),
                        tint = RepostColor,
                    )
                    Text(
                        text = "・" + formatTimeOfDay(maxOf(event.createdAt, mergedRepost?.createdAt ?: 0L)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                MatometrSelectionCheckbox(targetEvent.takeUnless { isProfileReaction })
            }
            // 何をしたかを見出しで言うときは、プロフィールへの反応に続ける本文はない。
            if (!(showAction && isProfileReaction)) Row(
                modifier = Modifier.padding(top = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (showAction && author != null) {
                    // 誰のポストか。
                    AvatarCircle(
                        pubkey = author,
                        name = profiles[author]?.bestName,
                        pictureUrl = profiles[author]?.picture,
                        size = 16,
                        modifier = Modifier.padding(top = 1.dp).clickable { onUserClick(author) },
                    )
                }
                LinkedText(
                    text = when {
                        isProfileReaction && event.isYo() -> "Yo!"
                        isProfileReaction -> "プロフィールへのリアクション"
                        else -> activityPreviewText(targetEvent)
                    },
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    customEmojis = targetEvent?.takeUnless { isProfileReaction }?.tags?.customEmojiMap().orEmpty(),
                    onProfileClick = onUserClick,
                    profiles = profiles,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        // 時刻の下に置くと行が高くなるので、右端に並べる。
        if (!isProfileReaction) ActivityThumbnail(targetEvent)
    }
}

/** 対象ポストの最初の画像。画像を出さない設定のときと、読めなかったときは何も出さない。 */
@Composable
private fun ActivityThumbnail(target: NostrEvent?) {
    val showImages by DisplayPreferencesStore.showImagePreviews.collectAsState()
    val decodeSizePx = with(LocalDensity.current) { ThumbnailSize.roundToPx() }
    val url = remember(target, decodeSizePx) { target?.let { activityThumbnailUrl(it, decodeSizePx) } }
    var failed by remember(url) { mutableStateOf(false) }
    if (!showImages || url == null || failed) return
    NetworkImage(
        url = url,
        contentDescription = "画像",
        contentScale = ContentScale.Crop,
        maxDecodeSizePx = decodeSizePx,
        animate = false,
        onError = { failed = true },
        modifier = Modifier
            .size(ThumbnailSize)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
    )
}

/** 一覧の日付の見出し。その日の最初の行の上に置く。 */
@Composable
internal fun JournalDayHeader(date: LocalDate) {
    val thisYear = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).year
    Text(
        text = (if (date.year == thisYear) "" else "${date.year}年") + journalDayTitle(date),
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(horizontal = 16.dp, vertical = 6.dp),
    )
}

internal fun NostrEvent.localDate(timeZone: TimeZone = TimeZone.currentSystemDefault()): LocalDate =
    Instant.fromEpochSeconds(createdAt).toLocalDateTime(timeZone).date

/** 行に出す画像の URL。閲覧注意（`content-warning`）のポストは、一覧でいきなり見えないよう出さない。 */
internal fun activityThumbnailUrl(target: NostrEvent, widthPx: Int): String? {
    if (target.kind == 0 || hasContentWarning(target.tags)) return null
    // 拡張子のない URL は imeta で画像と分かる。
    val fromTags = parseImetaTags(target.tags).firstOrNull { it.isImage && it.url in target.content }
    val media = fromTags ?: extractImageUrls(target.content).firstOrNull()?.let { MediaMetadata(url = it) }
    return media?.timelinePreviewUrl(widthPx)
}

/** 反応した人の名前に続ける「 がリアクション」など。通知の見出しと揃える。 */
internal fun activityActionLabel(event: NostrEvent, isRepost: Boolean, isProfileReaction: Boolean): String = when {
    isRepost -> " がリポスト"
    isProfileReaction && event.isYo() -> " からYo!"
    isProfileReaction -> " がプロフィールにリアクション"
    else -> " がリアクション"
}

@Composable
private fun ActivityBadge(event: NostrEvent, isRepost: Boolean, modifier: Modifier) {
    if (isRepost) {
        ReactorBadge(modifier, ActivityBadgeSize) {
            Icon(
                imageVector = Icons.Default.Repeat,
                contentDescription = "リポスト",
                modifier = Modifier.size(16.dp),
                tint = RepostColor,
            )
        }
        return
    }
    // いいね（`+`）は toReactionOption では取れないので、通知と同じくハートにする。
    (if (event.isLikeReaction()) ReactionOption.Unicode("+") else event.toReactionOption())?.let { reaction ->
        ReactorBadge(reaction = reaction, modifier = modifier, size = ActivityBadgeSize)
    }
}

/** 対象のポストの作者。まだ取れていなければ、`p` タグの最後（NIP-25 では対象の作者）で補う。 */
internal fun activityTargetAuthor(event: NostrEvent, target: NostrEvent?): String? =
    target?.pubkey ?: event.tags.lastOrNull { it.firstOrNull() == "p" }?.getOrNull(1)?.takeIf(::isFullEventId)

internal fun activityPreviewText(target: NostrEvent?): String {
    if (target == null) return "対象ポストを読み込み中"
    return target.content.previewText().ifBlank {
        if (extractImageUrls(target.content).isNotEmpty()) "画像" else "本文のないポスト"
    }
}

private fun String.previewText(): String =
    stripImageUrls(stripNostrEventUris(this))
        .lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .joinToString(" ")
        // 見える長さは行数で決める。短く切ると、メンションの途中で切れて名前にできない。
        .take(400)

private val RepostColor = Color(0xFF2BAE66)
private val ActivityBadgeSize = 22.dp
private val ThumbnailSize = 48.dp
