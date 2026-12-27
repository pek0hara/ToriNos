package com.nostr.torinos.ui.components

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.nostr.torinos.account.LocalAccountSession
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.POLL_RESPONSE_KIND
import com.nostr.torinos.model.PollDetails
import com.nostr.torinos.model.pollDetails
import com.nostr.torinos.poll.PollResult
import com.nostr.torinos.poll.PollResultStore
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * 投票の選択肢と結果（docs/poll-design.md）。投票でなければ何も出さない。
 * 結果は [autoLoad]（ポスト詳細）なら自動で、そうでなければ「結果を見る」を押したときに集める。
 */
@Composable
internal fun PollCard(
    event: NostrEvent,
    autoLoad: Boolean,
    modifier: Modifier = Modifier,
    onUserClick: ((String) -> Unit)? = null,
) {
    val poll = remember(event) { event.pollDetails() } ?: return
    val store = PollResultStore.shared
    val result by remember(event.id) { store.results.map { it[event.id] }.distinctUntilChanged() }
        .collectAsState(initial = store.results.value[event.id])
    if (autoLoad) LaunchedEffect(event.id) { store.load(event) }
    val session = LocalAccountSession.current
    val signer = session?.signer
    val ownChoices = remember(result, session?.pubkey) {
        session?.pubkey?.let { result?.choicesOf(event.id, poll, it) }.orEmpty()
    }
    val now = Clock.System.now().epochSeconds
    val isVoting = result?.isVoting == true
    val canVote = signer != null && (poll.endsAt == null || now < poll.endsAt)
    // 選んだだけでは送らない。票は公開されるので、「投票する」を押して確定する。
    var selection by remember(event.id) { mutableStateOf<Set<String>?>(null) }
    LaunchedEffect(ownChoices) { if (selection == ownChoices.toSet()) selection = null }
    val chosen = selection ?: ownChoices.toSet()
    val haptic = LocalHapticFeedback.current
    var showVoters by remember(event.id) { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        poll.options.forEach { option ->
            PollOptionRow(
                label = option.label,
                votes = result?.tally?.votesFor(option.id),
                share = result?.tally?.shareOf(option.id) ?: 0f,
                isSelected = option.id in chosen,
                allowsMultiple = poll.allowsMultiple,
                onClick = if (canVote && !isVoting) {
                    { selection = nextPollSelection(chosen, option.id, poll.allowsMultiple) }
                } else null,
            )
        }
        if (canVote && signer != null && (isVoting || (chosen.isNotEmpty() && chosen != ownChoices.toSet()))) {
            Button(
                enabled = !isVoting,
                onClick = {
                    haptic.perform(HapticCue.Confirm) // docs/haptic-feedback-design.md
                    store.vote(event, chosen.toList(), signer.pubkey) { createdAt, tags ->
                        signer.sign(content = "", kind = POLL_RESPONSE_KIND, tags = tags, createdAt = createdAt)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (isVoting) "送信中…" else if (ownChoices.isEmpty()) "投票する" else "投票し直す")
            }
            Text(
                "誰が何に投票したかは公開されます",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        result?.voteError?.let {
            Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = pollFooterText(poll, result, now),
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
                result?.tally?.voterCount != 0 -> InlineTextAction(label = "投票した人", onClick = { showVoters = true })
            }
        }
    }
    val tally = result?.tally
    if (showVoters && tally != null) {
        PollVotersSheet(poll, tally, onUserClick, onDismiss = { showVoters = false })
    }
}

@Composable
private fun PollOptionRow(
    label: String,
    votes: Int?,
    share: Float,
    isSelected: Boolean,
    allowsMultiple: Boolean,
    onClick: (() -> Unit)?,
) {
    val barColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .border(
                1.dp,
                if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                MaterialTheme.shapes.small,
            )
            .then(
                if (onClick != null) {
                    Modifier.selectable(
                        selected = isSelected,
                        role = if (allowsMultiple) Role.Checkbox else Role.RadioButton,
                        onClick = onClick,
                    )
                } else Modifier,
            )
            .drawBehind { if (share > 0f) drawRect(barColor, size = Size(size.width * share.coerceAtMost(1f), size.height)) },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            if (isSelected) {
                Icon(
                    Icons.Default.Check,
                    contentDescription = "選んだもの",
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

/** 選択肢を押したあとの選択。単一選択は置き換え、複数選択は付け外しする。 */
internal fun nextPollSelection(current: Set<String>, pressed: String, allowsMultiple: Boolean): Set<String> = when {
    !allowsMultiple -> setOf(pressed)
    pressed in current -> current - pressed
    else -> current + pressed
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
