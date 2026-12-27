package com.nostr.torinos.ui.components

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import com.nostr.torinos.account.LocalAccountSession
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.PollDetails
import com.nostr.torinos.model.pollDetails
import com.nostr.torinos.poll.PollResult
import com.nostr.torinos.poll.PollResultStore
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * 投票の選択肢と結果（見るだけ。docs/poll-design.md）。投票でなければ何も出さない。
 * 結果は [autoLoad]（ポスト詳細）なら自動で、そうでなければ「結果を見る」を押したときに集める。
 */
@Composable
internal fun PollCard(event: NostrEvent, autoLoad: Boolean, modifier: Modifier = Modifier) {
    val poll = remember(event) { event.pollDetails() } ?: return
    val store = PollResultStore.shared
    val result by remember(event.id) { store.results.map { it[event.id] }.distinctUntilChanged() }
        .collectAsState(initial = store.results.value[event.id])
    if (autoLoad) LaunchedEffect(event.id) { store.load(event) }
    val ownChoices = LocalAccountSession.current?.pubkey?.let { result?.tally?.choices?.get(it) }.orEmpty()

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        poll.options.forEach { option ->
            PollOptionRow(
                label = option.label,
                votes = result?.tally?.votesFor(option.id),
                share = result?.tally?.shareOf(option.id) ?: 0f,
                isOwnChoice = option.id in ownChoices,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = pollFooterText(poll, result, Clock.System.now().epochSeconds),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            when {
                result?.isLoading == true -> Text(
                    "集計中…",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                result?.tally == null -> InlineTextAction(
                    label = if (result?.failed == true) "もう一度" else "結果を見る",
                    onClick = { store.load(event, force = true) },
                )
            }
        }
    }
}

@Composable
private fun PollOptionRow(label: String, votes: Int?, share: Float, isOwnChoice: Boolean) {
    val barColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.small)
            .drawBehind { if (share > 0f) drawRect(barColor, size = Size(size.width * share.coerceAtMost(1f), size.height)) },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            if (isOwnChoice) {
                Icon(
                    Icons.Default.Check,
                    contentDescription = "自分が選んだもの",
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
            if (votes != null) {
                Text(
                    "${(share * 100).roundToInt()}%（$votes）",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** 例: 「12人が投票・複数選択可・12/28 14:50 まで」。 */
internal fun pollFooterText(
    poll: PollDetails,
    result: PollResult?,
    now: Long,
    formatTime: (Long) -> String = { formatTimestamp(it) },
): String = listOfNotNull(
    when {
        result?.failed == true && result.tally == null -> "結果を取得できませんでした"
        result?.tally != null -> "${result.tally.voterCount}${if (result.truncated) "+" else ""}人が投票"
        else -> "投票"
    },
    "複数選択可".takeIf { poll.allowsMultiple },
    poll.endsAt?.let { if (it <= now) "終了" else "${formatTime(it)} まで" },
).joinToString("・")
