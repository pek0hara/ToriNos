package com.nostr.torinos.ui.profile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.ui.components.NoteAuthorPresentation
import com.nostr.torinos.ui.components.NoteCardActions
import com.nostr.torinos.ui.components.NoteCardHost
import com.nostr.torinos.ui.components.NoteCardModel
import com.nostr.torinos.ui.components.NoteCardPolicy
import com.nostr.torinos.ui.components.NoteEngagementPresentation
import com.nostr.torinos.ui.components.NoteReferencePresentation
import com.nostr.torinos.ui.components.replyPreviewText
import com.nostr.torinos.ui.search.SearchEngagement

/**
 * プロフィールの「投稿」タブの先頭に出す固定した投稿（docs/pinned-notes-design.md P7・P8）。
 * 取得中は何も出さず、取れた分から出す。
 */
internal fun LazyListScope.pinnedNotesItems(
    state: PinnedNotesUiState,
    ownPubkey: String?,
    onUserClick: (String) -> Unit,
    onOpenReplies: (eventId: String) -> Unit,
    onOpenLikes: (eventId: String) -> Unit,
    onOpenReposts: (eventId: String) -> Unit,
    onReply: ((event: NostrEvent, preview: String) -> Unit)?,
    onUnpinUnusable: () -> Unit,
) {
    items(state.events, key = { "pinned-${it.id}" }, contentType = { "pinned-note" }) { event ->
        val engagement = state.engagements[event.id] ?: EMPTY_PINNED_ENGAGEMENT
        NoteCardHost(
            model = NoteCardModel(
                event = event,
                profiles = state.profiles,
                author = NoteAuthorPresentation(profile = state.profiles[event.pubkey], ownPubkey = ownPubkey),
                engagement = NoteEngagementPresentation(
                    replyCount = engagement.replyCount,
                    reactionCount = engagement.reactionCount,
                    likeReactionCount = engagement.likeReactionCount,
                    customReactions = engagement.customReactions,
                    unicodeReactions = engagement.unicodeReactions,
                    reactionEvents = engagement.reactionEvents,
                    repostCount = engagement.repostCount,
                    repostPubkeys = engagement.repostPubkeys,
                ),
                references = NoteReferencePresentation(pinned = true),
                policy = NoteCardPolicy(),
            ),
            actions = NoteCardActions(
                onUserClick = onUserClick,
                onReply = onReply?.let { reply -> { reply(event, event.content.replyPreviewText()) } },
                onOpenReplies = { onOpenReplies(event.id) },
                onOpenLikes = { onOpenLikes(event.id) },
                onOpenReposts = { onOpenReposts(event.id) },
                onNoteClick = onOpenReplies,
            ),
        )
        HorizontalDivider(
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
        )
    }
    if (state.unusableIds.isNotEmpty()) {
        item(key = "pinned-unusable", contentType = "pinned-unusable") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "読み込めない固定投稿が${state.unusableIds.size}件あります",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onUnpinUnusable) { Text("固定を解除") }
            }
            HorizontalDivider()
        }
    }
}

private val EMPTY_PINNED_ENGAGEMENT = SearchEngagement()
