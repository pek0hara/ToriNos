package com.nostr.torinos.ui.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Handshake
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nostr.torinos.interaction.InteractionStats

/**
 * 「🤝 N ›」。行の右端に置く独立したボタンで、押すとその人とのやりとりの画面を開く
 * （docs/interaction-ranking-design.md 3.2）。
 *
 * 名前や紹介文の間に挟むと、プロフィールを開こうとして押してしまいやすかったので、
 * 行の右端に背景つきで切り離し、押せる範囲も 48dp 以上にしている。
 * 「やりとり」の文字の代わりに握手のアイコンで何の件数かを示し、名前と NIP-05 に幅を回す
 * （読み上げでは「やりとり N件」と言う）。吹き出しはチャット、矢印はリポストに使っているので避けた。
 */
@Composable
internal fun InteractionCountLink(
    stats: InteractionStats,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** 件数の幅をこの桁数分取る。一覧でいちばん多い件数の桁数を渡すと、箱の幅と「›」の位置がそろう。 */
    digits: Int = 1,
) {
    Row(
        modifier = modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(role = Role.Button, onClick = onClick)
            .clearAndSetSemantics {
                role = Role.Button
                contentDescription = "やりとり ${stats.total}件。やりとりを見る"
            }
            .padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Filled.Handshake,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // 見えない「8」を桁数分置いて幅を取り、件数はその中央に置く（文字の大きさを変えても幅がそろう）。
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = "8".repeat(digits.coerceAtLeast(1)),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.alpha(0f),
            )
            Text(
                text = "${stats.total}",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        Text(
            text = "›",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** 件数の並びで、いちばん多い件数の桁数（[InteractionCountLink] の `digits`）。空なら1。 */
internal fun interactionCountDigits(totals: Iterable<Int>): Int =
    (totals.maxOrNull() ?: 0).coerceAtLeast(0).toString().length
