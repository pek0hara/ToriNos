package com.nostr.torinos.ui.profile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.style.TextOverflow
import com.nostr.torinos.ui.components.formatTimestamp
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.ui.components.replyPreviewText

/** ヘッダーに出す固定した投稿の中身（docs/profile-journal-design.md D5）。 */
internal data class PinnedNotesHeaderContent(
    val shown: List<NostrEvent>,
    /** 「ほか n 件」で開ける数。 */
    val hiddenCount: Int,
    val unusableCount: Int,
) {
    val isEmpty: Boolean get() = shown.isEmpty() && unusableCount == 0
}

/** 畳んでいるときは先頭（最後に固定したもの）だけを出し、残りは件数にする。 */
internal fun pinnedNotesHeaderContent(
    state: PinnedNotesUiState,
    expanded: Boolean,
    collapsedLimit: Int = 1,
): PinnedNotesHeaderContent {
    val shown = if (expanded) state.events else state.events.take(collapsedLimit)
    return PinnedNotesHeaderContent(
        shown = shown,
        hiddenCount = state.events.size - shown.size,
        unusableCount = state.unusableIds.size,
    )
}

internal fun pinnedNotePreviewText(event: NostrEvent): String =
    event.content.replyPreviewText().ifBlank { "本文のない投稿" }

/**
 * プロフィールのヘッダーに出す固定した投稿。1件を2行までのプレビューにし、押すとスレッドを開く。
 * ヘッダーを広げても一覧の場所が残るよう、カードにはしない。
 */
@Composable
internal fun PinnedNotesHeaderSection(
    state: PinnedNotesUiState,
    onOpenThread: (eventId: String) -> Unit,
    onUnpinUnusable: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val content = pinnedNotesHeaderContent(state, expanded)
    if (content.isEmpty) return
    Column(modifier = modifier.fillMaxWidth()) {
        content.shown.forEach { event ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenThread(event.id) }
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    imageVector = Icons.Outlined.PushPin,
                    contentDescription = "固定された投稿",
                    modifier = Modifier.padding(top = 2.dp).size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = pinnedNotePreviewText(event),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = formatTimestamp(event.createdAt),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        when {
            content.hiddenCount > 0 -> TextButton(
                onClick = { expanded = true },
                modifier = Modifier.padding(start = 32.dp),
            ) { Text("ほか${content.hiddenCount}件の固定した投稿") }
            expanded && content.shown.size > 1 -> TextButton(
                onClick = { expanded = false },
                modifier = Modifier.padding(start = 32.dp),
            ) { Text("閉じる") }
        }
        if (content.unusableCount > 0) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "読み込めない固定投稿が${content.unusableCount}件あります",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onUnpinUnusable) { Text("固定を解除") }
            }
        }
    }
}
