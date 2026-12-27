package com.nostr.torinos.ui.profile

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nostr.torinos.journal.activityTargetId
import com.nostr.torinos.journal.embeddedRepostTarget
import com.nostr.torinos.model.COMMENT_EVENT_KIND
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrProfile
import com.nostr.torinos.model.quotedEventIds
import com.nostr.torinos.model.replyTargetId
import com.nostr.torinos.ui.components.AppTopBar
import com.nostr.torinos.ui.components.DrawerBackHandler
import com.nostr.torinos.ui.components.NoteAuthorPresentation
import com.nostr.torinos.ui.components.NoteCardActions
import com.nostr.torinos.ui.components.NoteCardHost
import com.nostr.torinos.ui.components.NoteCardModel
import com.nostr.torinos.ui.components.NoteCardPolicy
import com.nostr.torinos.ui.components.NoteEngagementPresentation
import com.nostr.torinos.ui.components.NoteReferencePresentation
import com.nostr.torinos.ui.components.QuotedEvent
import com.nostr.torinos.ui.post.JournalActivityRow
import com.nostr.torinos.ui.post.JournalActivityStyle
import com.nostr.torinos.ui.post.JournalDayHeader
import com.nostr.torinos.ui.post.localDate

/**
 * [subject]と[other]のやりとりを、向きも種類も混ぜて新しい順に並べる画面（docs/interaction-ranking-design.md 3.2）。
 * 返信・引用はその投稿、いいね・リポストは対象の投稿をジャーナルと同じ行で出す。
 */
@Composable
internal fun InteractionTimelineScreen(
    subject: String,
    other: String,
    accountPubkey: String?,
    onBack: () -> Unit,
    onUserClick: (String) -> Unit,
    onOpenThread: ((String) -> Unit)?,
    viewModel: InteractionTimelineViewModel = viewModel(key = "interactions-$subject-$other") {
        InteractionTimelineViewModel(subject, other)
    },
) {
    DrawerBackHandler(onBack = onBack)
    val state by viewModel.state.collectAsState()
    val rows = remember(state.items) { interactionRows(state.items.map { it.event }) }
    val otherName = state.profiles[other]?.bestName ?: other.take(8)
    val title = if (subject == accountPubkey) {
        "$otherName とのやりとり"
    } else {
        "${state.profiles[subject]?.bestName ?: subject.take(8)} と $otherName のやりとり"
    }
    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            AppTopBar(
                title = {
                    Column {
                        // 名前が2つ入ることがあり、標準の大きさでは「のやりとり」が切れやすい。
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (!state.isLoading) {
                            Text(
                                text = "最近30日・お互いに合計${state.items.size}件",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る")
                    }
                },
            )
        },
    ) { padding ->
        when {
            state.isLoading -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            state.items.isEmpty() -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text(
                    text = if (state.failed) "やりとりを取得できませんでした" else "最近30日のやりとりはありません",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            else -> LazyColumn(modifier = Modifier.fillMaxSize().padding(padding)) {
                itemsIndexed(
                    rows,
                    key = { _, row -> row.event.id },
                    contentType = { _, row -> row.event.kind },
                ) { index, row ->
                    val date = row.event.localDate()
                    if (rows.getOrNull(index - 1)?.event?.localDate() != date) JournalDayHeader(date)
                    InteractionRow(
                        event = row.event,
                        mergedRepost = row.mergedRepost,
                        referenced = state.referencedEvents,
                        profiles = state.profiles,
                        accountPubkey = accountPubkey,
                        onUserClick = onUserClick,
                        onOpenThread = onOpenThread ?: {},
                    )
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun InteractionRow(
    event: NostrEvent,
    mergedRepost: NostrEvent?,
    referenced: Map<String, NostrEvent>,
    profiles: Map<String, NostrProfile>,
    accountPubkey: String?,
    onUserClick: (String) -> Unit,
    onOpenThread: (String) -> Unit,
) {
    when (event.kind) {
        1, COMMENT_EVENT_KIND -> {
            val replyParentId = event.replyTargetId()
            NoteCardHost(
                model = NoteCardModel(
                    event = event,
                    profiles = profiles,
                    author = NoteAuthorPresentation(profile = profiles[event.pubkey], ownPubkey = accountPubkey),
                    // 件数を出すには反応を別に取る必要がある。この画面はやりとりを見るためのものなので出さない。
                    engagement = NoteEngagementPresentation(replyCount = 0, reactionCount = 0),
                    references = NoteReferencePresentation(
                        replyParent = replyParentId?.let(referenced::get)?.let { QuotedEvent(it, profiles[it.pubkey]) },
                        quotedEvents = quotedEventIds(event)
                            .filter { it != replyParentId }
                            .mapNotNull { id -> referenced[id]?.let { QuotedEvent(it, profiles[it.pubkey]) } },
                    ),
                    policy = NoteCardPolicy(showEngagement = false),
                ),
                actions = NoteCardActions(
                    onUserClick = onUserClick,
                    onNoteClick = { onOpenThread(it) },
                ),
            )
        }
        6, 16, 7 -> {
            val target = event.activityTargetId()?.let(referenced::get)
            JournalActivityRow(
                event = event,
                targetEvent = target ?: event.embeddedRepostTarget(),
                profiles = profiles,
                style = JournalActivityStyle.Actor,
                mergedRepost = mergedRepost,
                onUserClick = onUserClick,
                onOpenThread = onOpenThread,
            )
        }
        else -> Unit
    }
}
