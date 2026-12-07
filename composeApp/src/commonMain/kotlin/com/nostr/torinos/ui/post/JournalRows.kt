package com.nostr.torinos.ui.post

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import com.nostr.torinos.ui.article.MatometrSelectionCheckbox
import com.nostr.torinos.ui.components.LinkedText
import com.nostr.torinos.ui.components.ProfileNameText
import com.nostr.torinos.ui.components.ReactorBadge
import com.nostr.torinos.ui.components.formatTimestamp
import com.nostr.torinos.ui.profile.AvatarCircle

/**
 * リポスト（kind 6・16）とリアクション（kind 7）の行。通知の見出しと同じ形にする。
 * 左に種類のアイコン、上の段にアバター（リアクションはその絵文字を右下に重ねる）と時刻、
 * 次の段に「〇〇 がリポスト」「〇〇 がリアクション」、その下に対象ポストの冒頭。
 * いいね（`+`）も「がリアクション」と出す（絵文字と分けない）。
 * プロフィール（kind 0）へのリアクション（nostr-yo の Yo など）は、通知と同じく「からYo!」「がプロフィールにリアクション」とし、
 * 対象の kind 0 の中身（JSON）は出さない。押したらリアクションした人を開く。
 */
@Composable
internal fun JournalActivityRow(
    event: NostrEvent,
    profile: NostrProfile?,
    targetEvent: NostrEvent?,
    targetProfile: NostrProfile?,
    onUserClick: (String) -> Unit,
    onOpenThread: (String) -> Unit,
) {
    val isRepost = event.kind in listOf(6, 16)
    val isProfileReaction = !isRepost && (event.claimsProfileReaction() || targetEvent?.kind == 0)
    val targetId = event.activityTargetId()
    val accent = if (isRepost) Color(0xFF2BAE66) else Color(0xFFE17055)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = isProfileReaction || targetId != null) {
                if (isProfileReaction) onUserClick(event.pubkey) else targetId?.let(onOpenThread)
            }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(modifier = Modifier.padding(top = 5.dp)) {
            Icon(
                imageVector = if (isRepost) Icons.Default.Repeat else Icons.Default.Favorite,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = accent,
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.clickable { onUserClick(event.pubkey) }) {
                    AvatarCircle(
                        pubkey = event.pubkey,
                        name = profile?.bestName,
                        pictureUrl = profile?.picture,
                        size = 28,
                    )
                    if (!isRepost) {
                        // いいね（`+`）は toReactionOption では取れないので、通知と同じくハートにする。
                        (if (event.isLikeReaction()) ReactionOption.Unicode("+") else event.toReactionOption())?.let { reaction ->
                            ReactorBadge(
                                reaction = reaction,
                                modifier = Modifier.align(Alignment.BottomEnd).offset(x = 4.dp, y = 4.dp),
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = formatTimestamp(event.createdAt),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    softWrap = false,
                )
                MatometrSelectionCheckbox(targetEvent.takeUnless { isProfileReaction })
            }
            Spacer(modifier = Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                ProfileNameText(
                    profile = profile,
                    fallback = event.shortPubkey,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .clickable { onUserClick(event.pubkey) },
                )
                Text(
                    text = when {
                        isRepost -> " がリポスト"
                        isProfileReaction && event.isYo() -> " からYo!"
                        isProfileReaction -> " がプロフィールにリアクション"
                        else -> " がリアクション"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    // 縮めるのは名前のほう。こちらは折り返さず、いつも全部出す。
                    maxLines = 1,
                    softWrap = false,
                )
            }
            if (!isProfileReaction) LinkedText(
                text = targetPreviewText(targetEvent, targetProfile),
                modifier = Modifier.padding(top = 6.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                customEmojis = targetEvent?.tags?.customEmojiMap().orEmpty(),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun targetPreviewText(event: NostrEvent?, profile: NostrProfile?): String {
    if (event == null) return "対象ポストを読み込み中"
    val author = profile?.bestName ?: event.shortPubkey
    val body = event.content.previewText()
    return if (body.isBlank()) {
        "$author のポスト"
    } else {
        "$author: $body"
    }
}

private fun String.previewText(): String =
    stripImageUrls(stripNostrEventUris(this))
        .lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .joinToString(" ")
        .take(140)
