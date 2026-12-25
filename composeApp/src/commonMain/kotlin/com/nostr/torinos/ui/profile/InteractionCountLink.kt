package com.nostr.torinos.ui.profile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.dp
import com.nostr.torinos.interaction.InteractionStats

/**
 * 「やりとり」「N件 ›」の2行。行の右端に置く独立したボタンで、押すとその人とのやりとりの画面を開く
 * （docs/interaction-ranking-design.md 3.2）。
 *
 * 名前や紹介文の間に挟むと、プロフィールを開こうとして押してしまいやすかったので、
 * 行の右端に切り離し、押せる範囲も 48dp 以上にしている。
 * アイコンだけでは何の件数か伝わらなかったので文字で書く。全行に並んでもくどくならないよう、
 * 背景はつけず、小さく控えめな色にして名前を目立たせる。
 */
@Composable
internal fun InteractionCountLink(
    stats: InteractionStats,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .clearAndSetSemantics {
                role = Role.Button
                contentDescription = "やりとり ${stats.total}件。やりとりを見る"
            }
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .padding(start = 8.dp),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    ) {
        Text(
            text = "やりとり",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
        Text(
            text = "${stats.total}件 ›",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}
