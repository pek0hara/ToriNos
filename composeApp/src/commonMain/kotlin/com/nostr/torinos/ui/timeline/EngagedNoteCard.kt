package com.nostr.torinos.ui.timeline

import androidx.compose.runtime.Composable
import com.nostr.torinos.account.LocalAccountSession
import com.nostr.torinos.engagement.EngagementRequest
import com.nostr.torinos.engagement.EngagementSlot
import com.nostr.torinos.engagement.displayOwnEmojiReactionEventIds
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrProfile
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
 * 検索結果・ブックマークの一覧の投稿カード。付随情報は [SearchEngagement]（共有ストアからの投影）で受け取り、
 * いいね・絵文字・リポスト・返信はフィードと同じ動き（[CardEngagementActions]）にする。
 * [actions] が null、または未ログインなら表示だけ。
 */
@Composable
internal fun EngagedNoteCard(
    event: NostrEvent,
    engagement: SearchEngagement?,
    profiles: Map<String, NostrProfile>,
    actions: CardEngagementActions?,
    onUserClick: (String) -> Unit,
    onOpenThread: (String) -> Unit,
    onOpenLikes: (String) -> Unit,
    onOpenReposts: (String) -> Unit,
    onReply: ((event: NostrEvent, preview: String) -> Unit)?,
) {
    val ownPubkey = LocalAccountSession.current?.pubkey
    val summary = engagement?.state
    val canAct = actions != null && ownPubkey != null && event.kind == 1
    // 送信中の追加も選択中として出す（フィードの isLiked・isReposted と同じ判定）。
    val isLiked = summary != null && (
        summary.ownLikeEventId != null ||
            summary.pendingOperations[EngagementSlot.Reaction]?.request == EngagementRequest.AddLike
        )
    val isReposted = summary != null && (
        summary.ownRepostEventId != null ||
            summary.pendingOperations[EngagementSlot.Repost]?.request == EngagementRequest.AddRepost
        )
    NoteCardHost(
        model = NoteCardModel(
            event = event,
            profiles = profiles,
            author = NoteAuthorPresentation(profile = profiles[event.pubkey], ownPubkey = ownPubkey),
            engagement = NoteEngagementPresentation(
                replyCount = engagement?.replyCount ?: 0,
                replies = engagement?.replies.orEmpty(),
                reactionCount = engagement?.reactionCount ?: 0,
                likeReactionCount = engagement?.likeReactionCount ?: 0,
                customReactions = engagement?.customReactions.orEmpty(),
                unicodeReactions = engagement?.unicodeReactions.orEmpty(),
                reactionEvents = engagement?.reactionEvents.orEmpty(),
                repostCount = engagement?.repostCount ?: 0,
                repostPubkeys = engagement?.repostPubkeys.orEmpty(),
                quoteRepostEvents = engagement?.quoteRepostEvents.orEmpty(),
                isLiked = isLiked,
                isReposted = isReposted,
                ownEmojiReactionEventIds = summary?.displayOwnEmojiReactionEventIds.orEmpty(),
            ),
            references = NoteReferencePresentation(),
            policy = NoteCardPolicy(),
        ),
        actions = NoteCardActions(
            onUserClick = onUserClick,
            onLike = if (canAct) {
                { if (isLiked) actions!!.unreact(event.id) else actions!!.react(event) }
            } else null,
            onEmojiReact = if (canAct) {
                { option -> actions!!.reactWithEmoji(event, option) }
            } else null,
            onEmojiUnreact = if (canAct) {
                { option -> actions!!.unreactWithEmoji(event.id, option) }
            } else null,
            onReply = if (canAct && onReply != null) {
                { onReply(event, event.content.replyPreviewText()) }
            } else null,
            onRepost = if (canAct) {
                { if (isReposted) actions!!.unrepost(event.id) else actions!!.repost(event) }
            } else null,
            onNoteClick = onOpenThread,
            onOpenReplies = { onOpenThread(event.id) },
            onOpenLikes = { onOpenLikes(event.id) },
            onOpenReposts = { onOpenReposts(event.id) },
        ),
    )
}
