package com.nostr.torinos.ui.notification

import com.nostr.torinos.ui.components.*

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.remember
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.CircleShape
import com.nostr.torinos.ui.components.ReactorBadge
import com.nostr.torinos.ui.components.ReactorBadgeEmoji
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.nostr.torinos.model.COMMENT_EVENT_KIND
import com.nostr.torinos.model.POLL_EVENT_KIND
import com.nostr.torinos.ui.components.QuotedEvent
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.FormatQuote
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.WavingHand
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.FilledTonalButton
import com.nostr.torinos.yo.claimsProfileReaction
import com.nostr.torinos.yo.isYo
import com.nostr.torinos.yo.YoSendState
import com.nostr.torinos.yo.defaultYoSender
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nostr.torinos.account.LocalAccountSession
import com.nostr.torinos.badge.BadgeAwardNotice
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrProfile
import com.nostr.torinos.network.TargetLoadState
import com.nostr.torinos.ui.components.ProfileNameText
import com.nostr.torinos.ui.components.formatTimestamp
import com.nostr.torinos.ui.profile.AvatarCircle

@Composable
fun NotificationsDrawer(
    ownPubkey: String?,
    isOpen: Boolean,
    scrollToTopRequest: Int = 0,
    onUserClick: (String) -> Unit,
    onOpenTarget: (NotificationTargetDestination) -> Unit,
    modifier: Modifier = Modifier,
) {
    ModalDrawerSheet(
        modifier = modifier
            .fillMaxHeight()
            .sideDrawerWidth(),
    ) {
        if (ownPubkey == null) {
            EmptyNotifications(text = "通知を表示するには鍵を設定してください")
            return@ModalDrawerSheet
        }

        val session = LocalAccountSession.current
        val muteStore = session?.muteStore
        val signer = session?.signer?.takeIf { it.pubkey == ownPubkey }
        val viewModel: NotificationsViewModel = viewModel(
            key = "notifications-$ownPubkey",
            factory = viewModelFactory {
                initializer {
                    NotificationsViewModel(ownPubkey, muteStore, signer?.let(::defaultYoSender))
                }
            },
        )
        val state by viewModel.state.collectAsState()
        val listState = rememberLazyListState()

        LaunchedEffect(isOpen, viewModel) {
            if (isOpen) {
                viewModel.startLiveSubscriptions()
            } else {
                viewModel.stopLiveSubscriptions()
            }
        }
        DisposableEffect(viewModel) {
            onDispose { viewModel.stopLiveSubscriptions() }
        }

        LaunchedEffect(scrollToTopRequest) {
            if (scrollToTopRequest > 0) {
                listState.scrollToItem(0)
            }
        }

        Column(modifier = Modifier.fillMaxHeight()) {
            Text(
                text = "通知",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 18.dp),
            )
            HorizontalDivider()
            NotificationsList(
                state = state,
                ownPubkey = ownPubkey,
                listState = listState,
                onUserClick = onUserClick,
                onOpenTarget = onOpenTarget,
                onRetryTarget = viewModel::retryTarget,
                onYoBack = if (signer != null) viewModel::sendYoBack else null,
                onCancelYoBack = viewModel::cancelYoBack,
                modifier = Modifier.fillMaxHeight(),
            )
        }
    }
}

@Composable
private fun NotificationsList(
    state: NotificationsState,
    ownPubkey: String,
    listState: LazyListState,
    onUserClick: (String) -> Unit,
    onOpenTarget: (NotificationTargetDestination) -> Unit,
    onRetryTarget: (String) -> Unit,
    onYoBack: ((String, List<String>) -> Unit)?,
    onCancelYoBack: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val entries = remember(state.items) { groupNotifications(state.items) }
    LazyColumn(
        state = listState,
        modifier = modifier,
    ) {
        when {
            state.isInitialLoad && state.items.isEmpty() -> item {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(48.dp),
                    contentAlignment = Alignment.Center,
                ) { CircularProgressIndicator() }
            }
            state.items.isEmpty() -> item {
                EmptyNotifications(text = "通知はまだありません")
            }
            else -> {
                items(
                    entries,
                    key = { it.key },
                    contentType = { notificationContentType(it) },
                ) { entry ->
                    when (entry) {
                        is NotificationListEntry.DateHeader -> NotificationDateHeader(entry)
                        is NotificationListEntry.Group -> {
                            NotificationGroupRow(
                                group = entry,
                                state = state,
                                ownPubkey = ownPubkey,
                                onUserClick = onUserClick,
                                onOpenTarget = onOpenTarget,
                                onRetryTarget = onRetryTarget,
                                onYoBack = onYoBack,
                                onCancelYoBack = onCancelYoBack,
                            )
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NotificationDateHeader(header: NotificationListEntry.DateHeader) {
    Text(
        text = notificationDateLabel(header.date),
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(horizontal = 16.dp, vertical = 6.dp),
    )
}

@Composable
private fun NotificationGroupRow(
    group: NotificationListEntry.Group,
    state: NotificationsState,
    ownPubkey: String,
    onUserClick: (String) -> Unit,
    onOpenTarget: (NotificationTargetDestination) -> Unit,
    onRetryTarget: (String) -> Unit,
    onYoBack: ((String, List<String>) -> Unit)?,
    onCancelYoBack: (String) -> Unit,
) {
    when (group.type) {
        NotificationType.Reply,
        NotificationType.Quote -> ReplyNotification(group.latest, state, onUserClick, onOpenTarget, onRetryTarget)
        NotificationType.Like,
        NotificationType.Repost -> EngagementNotification(group, state, onUserClick, onOpenTarget, onRetryTarget)
        NotificationType.Follow -> Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
            NotificationGroupHeader(group.type, group.items, group.latest.createdAt, state.profiles, onUserClick)
        }
        NotificationType.Yo -> YoNotification(group, state, onUserClick, onYoBack, onCancelYoBack)
        NotificationType.BadgeAward -> Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
            NotificationGroupHeader(group.type, group.items, group.latest.createdAt, state.profiles, onUserClick)
            group.latest.event?.let { award ->
                Spacer(modifier = Modifier.height(6.dp))
                BadgeAwardNotice(award = award, recipient = ownPubkey, onUserClick = onUserClick)
            }
        }
    }
}

/**
 * 返信・引用は本文が主役なので、まとめずにその投稿を NoteCard で出す。
 * 返信先は返信元として、引用先は引用として NoteCard の中に示す。
 */
@Composable
private fun ReplyNotification(
    item: NotificationItem,
    state: NotificationsState,
    onUserClick: (String) -> Unit,
    onOpenTarget: (NotificationTargetDestination) -> Unit,
    onRetryTarget: (String) -> Unit,
) {
    val reply = item.event ?: return
    val targetState = item.targetEventId?.let { state.targetStates[it] }
    val parent = (targetState as? TargetLoadState.Resolved)?.event
    val isQuote = item.type == NotificationType.Quote
    val target = parent?.let { QuotedEvent(it, state.profiles[it.pubkey]) }
    val openThread: (String) -> Unit = { onOpenTarget(NotificationTargetDestination.Thread(it)) }
    Column(modifier = Modifier.fillMaxWidth().padding(top = 10.dp)) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NotificationIcon(icon = notificationIcon(item.type), tint = notificationAccent(item.type))
            Text(
                text = if (isQuote) "引用" else "返信",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        if (parent == null && item.targetReference != TargetReference.None) {
            Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                NotificationTargetPreview(
                    reference = item.targetReference,
                    state = targetState,
                    profile = null,
                    onRetry = onRetryTarget,
                    onOpenTarget = onOpenTarget,
                )
            }
        }
        NoteCardHost(
            model = NoteCardModel(
                event = reply,
                profiles = state.profiles,
                author = NoteAuthorPresentation(
                    profile = state.profiles[reply.pubkey],
                ),
                engagement = NoteEngagementPresentation(
                    replyCount = 0,
                    reactionCount = 0,
                ),
                references = NoteReferencePresentation(
                    quotedEvents = listOfNotNull(target.takeIf { isQuote }),
                    replyParent = target.takeUnless { isQuote },
                ),
                policy = NoteCardPolicy(
                    showEngagement = false,
                ),
            ),
            actions = NoteCardActions(
                onUserClick = onUserClick,
                onNoteClick = { notificationTargetDestination(reply)?.let(onOpenTarget) },
                onQuotedNoteClick = openThread,
                onReplyParentClick = openThread,
            ),
        )
    }
}

/**
 * 同じ投稿・同じ日のいいね・リアクションとリポストをまとめ、種類ごとの行の下に対象の投稿を NoteCard で1回だけ出す。
 * 誰が何を送ったかはいいねの行のアバターに重ねて示すので、カードにはリアクションの集計を出さない。
 */
@Composable
private fun EngagementNotification(
    group: NotificationListEntry.Group,
    state: NotificationsState,
    onUserClick: (String) -> Unit,
    onOpenTarget: (NotificationTargetDestination) -> Unit,
    onRetryTarget: (String) -> Unit,
) {
    val targetState = group.targetEventId?.let { state.targetStates[it] }
    val target = (targetState as? TargetLoadState.Resolved)?.event
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        val rows = remember(group.items) {
            ENGAGEMENT_ROW_ORDER.map { it to group.itemsOf(it) }.filter { it.second.isNotEmpty() }
        }
        rows.forEachIndexed { index, (type, items) ->
            if (index > 0) Spacer(modifier = Modifier.height(8.dp))
            // 時刻はまとまり全体の最新を一番上の行にだけ出す。
            NotificationGroupHeader(
                type = type,
                items = items,
                time = group.latest.createdAt.takeIf { index == 0 },
                profiles = state.profiles,
                onUserClick = onUserClick,
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        val nestedReference = remember(target) { target?.let(::nestedTargetReference) }
        when {
            target != null && nestedReference != null -> {
                // 対象がリアクションやリポストなら、それが何かと、その元の投稿を出す。
                NestedTargetLabel(target, state.profiles[target.pubkey], onUserClick)
                Spacer(modifier = Modifier.height(6.dp))
                EngagementTarget(nestedReference, state, onUserClick, onOpenTarget, onRetryTarget)
            }
            target != null && target.claimsProfileReaction() ->
                NestedTargetLabel(target, state.profiles[target.pubkey], onUserClick)
            else -> EngagementTarget(group.latest.targetReference, state, onUserClick, onOpenTarget, onRetryTarget)
        }
    }
}

/** 「〇〇のリアクション」とその絵文字、または「〇〇のリポスト」。 */
@Composable
private fun NestedTargetLabel(target: NostrEvent, profile: NostrProfile?, onUserClick: (String) -> Unit) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ProfileNameText(
            profile = profile,
            fallback = shortPubkey(target.pubkey),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f, fill = false).clickable { onUserClick(target.pubkey) },
        )
        Text(
            text = "の" + notificationTargetBody(target),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
        if (target.kind == 7) {
            ActorReactionBadge(remember(target) { target.toActorReaction(toProfile = target.claimsProfileReaction()) })
        }
    }
}

/** 反応された投稿。NoteCard で出せない kind や、まだ取れていないものは要約や状態を出す。 */
@Composable
private fun EngagementTarget(
    reference: TargetReference,
    state: NotificationsState,
    onUserClick: (String) -> Unit,
    onOpenTarget: (NotificationTargetDestination) -> Unit,
    onRetryTarget: (String) -> Unit,
) {
    val targetState = (reference as? TargetReference.EventId)?.let { state.targetStates[it.id] }
    val target = (targetState as? TargetLoadState.Resolved)?.event
    if (target == null || target.kind !in NOTE_CARD_KINDS) {
        NotificationTargetPreview(
            reference = reference,
            state = targetState,
            profile = target?.let { state.profiles[it.pubkey] },
            onRetry = onRetryTarget,
            onOpenTarget = onOpenTarget,
        )
        return
    }
    val openThread: (String) -> Unit = { onOpenTarget(NotificationTargetDestination.Thread(it)) }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(TargetCardShape)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, TargetCardShape),
    ) {
        NoteCardHost(
            model = NoteCardModel(
                event = target,
                profiles = state.profiles,
                author = NoteAuthorPresentation(
                    profile = state.profiles[target.pubkey],
                ),
                engagement = NoteEngagementPresentation(
                    replyCount = 0,
                    reactionCount = 0,
                ),
                references = NoteReferencePresentation(
                ),
                policy = NoteCardPolicy(
                    showEngagement = false,
                ),
            ),
            actions = NoteCardActions(
                onUserClick = onUserClick,
                onNoteClick = { notificationTargetDestination(target)?.let(onOpenTarget) },
                onQuotedNoteClick = openThread,
                onReplyParentClick = openThread,
            ),
        )
    }
}

/**
 * 同じ人から同じ日に届いた Yo（プロフィールへのリアクション）。対象は自分のプロフィールなので投稿は出さず、
 * Yo を返すボタンを置く。
 */
@Composable
private fun YoNotification(
    group: NotificationListEntry.Group,
    state: NotificationsState,
    onUserClick: (String) -> Unit,
    onYoBack: ((String, List<String>) -> Unit)?,
    onCancelYoBack: (String) -> Unit,
) {
    val actor = group.latest.actorPubkey
    val title = if (group.items.all { it.event?.isYo() == true }) "からYo!" else "がプロフィールにリアクション"
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        NotificationGroupHeader(group.type, group.items, group.latest.createdAt, state.profiles, onUserClick, titleSuffix = title)
        if (onYoBack == null) return@Column
        val backState = state.yoBack[actor]
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 34.dp, top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 押してから少し待って送る。その間はボタンが「取り消す」になる。
            FilledTonalButton(
                onClick = {
                    if (backState == YoSendState.Waiting) onCancelYoBack(actor) else onYoBack(actor, group.items.map { it.id })
                },
                enabled = backState == null || backState == YoSendState.Waiting || backState is YoSendState.Failed,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                modifier = Modifier.height(32.dp),
            ) {
                Icon(Icons.Default.WavingHand, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.size(6.dp))
                Text(
                    text = when (backState) {
                        YoSendState.Waiting -> "取り消す"
                        YoSendState.Sending -> "送信中…"
                        YoSendState.Sent -> "Yo! を返しました"
                        is YoSendState.Failed -> "もう一度 Yo! を返す"
                        null -> "Yo! を返す"
                    },
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            when (backState) {
                YoSendState.Waiting -> Text(
                    text = "まもなく Yo! を送ります",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                YoSendState.Sending -> CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                else -> Unit
            }
        }
        (backState as? YoSendState.Failed)?.let {
            Text(
                text = it.message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(start = 34.dp, top = 4.dp),
            )
        }
    }
}

/**
 * 種類アイコン、まとめた人のアバター列(リアクションはその人の絵文字付き)、「Aさん他N人が〜」、[time]。
 * [items] はすべて [type] の通知で新しい順。
 */
@Composable
private fun NotificationGroupHeader(
    type: NotificationType,
    items: List<NotificationItem>,
    time: Long?,
    profiles: Map<String, NostrProfile>,
    onUserClick: (String) -> Unit,
    titleSuffix: String = notificationTitleSuffix(type),
) {
    val actors = remember(items) { items.map { it.actorPubkey }.distinct() }
    val reactions = remember(type, items) {
        if (type == NotificationType.Like || type == NotificationType.Yo) actorReactions(items) else emptyMap()
    }
    val first = actors.first()
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(modifier = Modifier.padding(top = 5.dp)) {
            NotificationIcon(icon = notificationIcon(type), tint = notificationAccent(type))
        }
        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                actors.take(MAX_HEADER_AVATARS).forEach { pubkey ->
                    val profile = profiles[pubkey]
                    Box(modifier = Modifier.clickable { onUserClick(pubkey) }) {
                        AvatarCircle(
                            pubkey = pubkey,
                            name = profile?.bestName,
                            pictureUrl = profile?.picture,
                            size = 28,
                        )
                        reactions[pubkey]?.let { reaction ->
                            ActorReactionBadge(
                                reaction = reaction,
                                modifier = Modifier.align(Alignment.BottomEnd).offset(x = 4.dp, y = 4.dp),
                            )
                        }
                    }
                }
                if (actors.size > MAX_HEADER_AVATARS) {
                    Text(
                        text = "+${actors.size - MAX_HEADER_AVATARS}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                time?.let {
                    Text(
                        text = formatTimestamp(it, todayTimeOnly = true),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        softWrap = false,
                    )
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                ProfileNameText(
                    profile = profiles[first],
                    fallback = shortPubkey(first),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .clickable { onUserClick(first) },
                )
                Text(
                    // いいね（`+`）も絵文字も「がリアクション」で統一する（[notificationTitleSuffix]）。
                    text = (if (actors.size > 1) " 他${actors.size - 1}人" else "") + titleSuffix,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                )
            }
        }
    }
}

/** アバターの右下に重ねる、その人のリアクション。 */
@Composable
private fun ActorReactionBadge(reaction: ActorReaction, modifier: Modifier = Modifier) {
    ReactorBadge(modifier) {
        when (reaction) {
            ActorReaction.Like -> ReactorBadgeEmoji("❤️")
            ActorReaction.Yo -> ReactorBadgeEmoji("👋")
            is ActorReaction.Custom -> CustomEmojiImage(
                url = reaction.imageUrl,
                shortcode = reaction.shortcode,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
            )
            is ActorReaction.Text -> ReactorBadgeEmoji(reaction.content)
        }
    }
}

@Composable
private fun notificationAccent(type: NotificationType): Color = when (type) {
    NotificationType.Reply -> MaterialTheme.colorScheme.primary
    NotificationType.Repost -> Color(0xFF2BAE66)
    NotificationType.Like -> Color(0xFFE17055)
    NotificationType.Follow -> MaterialTheme.colorScheme.tertiary
    NotificationType.BadgeAward -> Color(0xFFD4A017)
    NotificationType.Quote -> Color(0xFF2BAE66)
    NotificationType.Yo -> Color(0xFF8E6BD8)
}

private fun notificationIcon(type: NotificationType): ImageVector = when (type) {
    NotificationType.Reply -> Icons.Outlined.ChatBubbleOutline
    NotificationType.Repost -> Icons.Default.Repeat
    NotificationType.Like -> Icons.Default.Favorite
    NotificationType.Follow -> Icons.Default.PersonAdd
    NotificationType.BadgeAward -> Icons.Default.EmojiEvents
    NotificationType.Quote -> Icons.Outlined.FormatQuote
    NotificationType.Yo -> Icons.Default.WavingHand
}

@Composable
private fun NotificationIcon(icon: ImageVector, tint: Color) {
    Icon(
        imageVector = icon,
        contentDescription = null,
        modifier = Modifier.size(18.dp),
        tint = tint,
    )
}

@Composable
private fun EmptyNotifications(text: String) {
    Box(
        modifier = Modifier.fillMaxWidth().padding(48.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun notificationTitleSuffix(type: NotificationType): String =
    when (type) {
        NotificationType.Reply -> "から返信"
        NotificationType.Repost -> "がリポスト"
        NotificationType.Like -> "がリアクション"
        NotificationType.Follow -> "がフォロー"
        NotificationType.BadgeAward -> "がバッジを授与"
        NotificationType.Quote -> "が引用"
        NotificationType.Yo -> "からYo!"
    }

private fun notificationContentType(entry: NotificationListEntry): Any = when (entry) {
    is NotificationListEntry.DateHeader -> "date"
    // いいね・リポストは最新の種類によらず同じ並びなので、同じ型として使い回す。
    is NotificationListEntry.Group -> when (entry.type) {
        NotificationType.Like, NotificationType.Repost -> "engagement"
        else -> entry.type
    }
}

private fun shortPubkey(pubkey: String): String = pubkey.take(8) + "..." + pubkey.takeLast(8)

private fun notificationDateLabel(
    date: LocalDate,
    today: LocalDate = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date,
): String = when (date) {
    today -> "今日"
    today.minus(1, DateTimeUnit.DAY) -> "昨日"
    else -> buildString {
        if (date.year != today.year) append("${date.year}年")
        append("${date.month.ordinal + 1}月${date.day}日")
    }
}

// 対象の投稿を NoteCard で出せる kind。記事などは従来の要約表示にする。
private val NOTE_CARD_KINDS = setOf(1, 42, COMMENT_EVENT_KIND, POLL_EVENT_KIND)
private const val MAX_HEADER_AVATARS = 5
// いいね・リポストのまとまりで行を並べる順。
private val ENGAGEMENT_ROW_ORDER = listOf(NotificationType.Like, NotificationType.Repost)
private val TargetCardShape = RoundedCornerShape(12.dp)
