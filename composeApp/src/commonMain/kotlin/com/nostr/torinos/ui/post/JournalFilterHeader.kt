package com.nostr.torinos.ui.post

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.PostAdd
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.SouthWest
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.nostr.torinos.journal.JournalActivityKind
import com.nostr.torinos.journal.isReceived

internal val JournalActivityKind.label: String
    get() = when (this) {
        JournalActivityKind.Post -> "ポスト"
        JournalActivityKind.Reply -> "返信"
        JournalActivityKind.Repost -> "リポスト"
        JournalActivityKind.Like -> "したいいね"
        JournalActivityKind.ReceivedReply -> "もらった返信"
        JournalActivityKind.ReceivedRepost -> "もらったリポスト"
        JournalActivityKind.ReceivedLike -> "もらったいいね"
    }

private val JournalActivityKind.icon: ImageVector
    get() = when (this) {
        JournalActivityKind.Post -> Icons.Default.PostAdd
        JournalActivityKind.Repost, JournalActivityKind.ReceivedRepost -> Icons.Default.Repeat
        JournalActivityKind.Reply, JournalActivityKind.ReceivedReply -> Icons.Outlined.ChatBubbleOutline
        JournalActivityKind.Like, JournalActivityKind.ReceivedLike -> Icons.Default.Favorite
    }

/** 保存しておいた種類名を復元する。今はない種類（旧「記事」など）は捨てる。 */
internal fun journalKindsFromNames(names: List<String>, available: Set<JournalActivityKind>): Set<JournalActivityKind> =
    names.mapNotNullTo(mutableSetOf()) { name -> JournalActivityKind.entries.firstOrNull { it.name == name } }
        .filterTo(mutableSetOf()) { it in available }

/**
 * 種類の絞り込み（docs/interaction-ranking-design.md 5.1）。
 * 自分の種類（ポスト・返信・リポスト・いいね）と、もらった種類（返信・リポスト・いいね）を1行に並べ、間に区切りを置く。
 * もらった種類はアイコンに ↙ を重ねて見分ける。画面に収まらなければ横にスクロールする。
 * [counts]にある種類だけ件数を添える。取得していない種類はアイコンだけにして、0件と区別する。
 */
@Composable
internal fun JournalFilterHeader(
    kinds: List<JournalActivityKind>,
    selectedKinds: Set<JournalActivityKind>,
    defaultKinds: Set<JournalActivityKind>,
    counts: Map<JournalActivityKind, Int>,
    onToggle: (JournalActivityKind) -> Unit,
) {
    val ownKinds = kinds.filterNot { it.isReceived }
    val receivedKinds = kinds.filter { it.isReceived }
    val chip: @Composable (JournalActivityKind) -> Unit = { kind ->
        JournalKindChip(
            kind = kind,
            selected = kind in selectedKinds,
            implicitlyShown = selectedKinds.isEmpty() && kind in defaultKinds,
            count = counts[kind],
            onClick = { onToggle(kind) },
        )
    }
    Row(
        modifier = Modifier
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(ChipSpacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ownKinds.forEach { chip(it) }
        if (ownKinds.isNotEmpty() && receivedKinds.isNotEmpty()) {
            VerticalDivider(modifier = Modifier.height(24.dp).padding(horizontal = 2.dp))
        }
        receivedKinds.forEach { chip(it) }
    }
}

@Composable
private fun JournalKindChip(
    kind: JournalActivityKind,
    selected: Boolean,
    implicitlyShown: Boolean,
    count: Int?,
    onClick: () -> Unit,
) {
    val primary = MaterialTheme.colorScheme.primary
    FilterChip(
        selected = selected,
        onClick = onClick,
        modifier = Modifier
            .widthIn(min = ChipMinWidth)
            .semantics { contentDescription = if (count == null) kind.label else "${kind.label} ${count}件" },
        colors = FilterChipDefaults.filterChipColors(
            containerColor = if (implicitlyShown) primary.copy(alpha = 0.12f) else Color.Transparent,
            labelColor = if (implicitlyShown) primary.copy(alpha = 0.72f) else MaterialTheme.colorScheme.onSurfaceVariant,
            selectedContainerColor = primary,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
        ),
        label = {
            Row(
                modifier = Modifier.heightIn(min = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                KindIcon(kind)
                if (count != null) Text(text = count.toString(), style = MaterialTheme.typography.labelLarge, maxLines = 1)
            }
        },
    )
}

/** 種類のアイコン。もらった種類は右下に小さな ↙ を重ね、自分の行の同じアイコンと見分ける。 */
@Composable
private fun KindIcon(kind: JournalActivityKind) {
    if (!kind.isReceived) {
        Icon(imageVector = kind.icon, contentDescription = null, modifier = Modifier.size(20.dp))
        return
    }
    Box(modifier = Modifier.size(24.dp)) {
        Icon(
            imageVector = kind.icon,
            contentDescription = null,
            modifier = Modifier.size(19.dp).align(Alignment.TopStart),
        )
        Icon(
            imageVector = Icons.Default.SouthWest,
            contentDescription = null,
            modifier = Modifier.size(11.dp).align(Alignment.BottomEnd),
        )
    }
}

/** 件数のないボタン（アイコンだけ）でも押しやすい最小幅。件数があれば中身に合わせて広がる。 */
private val ChipMinWidth = 44.dp
private val ChipSpacing = 4.dp
