package com.nostr.torinos.ui.components

import com.nostr.torinos.model.POLL_EVENT_KIND
import com.nostr.torinos.model.*


import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.semantics
import androidx.compose.material.icons.filled.Add
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.combinedClickable
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DataObject
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.FormatQuote
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nostr.torinos.account.LocalAccountSession
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.ReactionOption
import com.nostr.torinos.ui.article.QuotedArticleCard
import com.nostr.torinos.emoji.customEmojiMap
import com.nostr.torinos.ui.profile.AvatarCircle
import com.nostr.torinos.article.canSelectForMatometr
import com.nostr.torinos.ui.settings.setPlainText
import kotlinx.coroutines.launch

@Composable
internal fun NoteCardContent(
    model: NoteCardModel,
    actions: NoteCardActions,
    matometrSession: com.nostr.torinos.account.AccountSession?,
    onQuote: ((NostrEvent) -> Unit)?,
) {
    val event = model.event
    val profile = model.author.profile
    val repostedByPubkey = model.author.repostedByPubkey
    val repostedByProfile = model.author.repostedByProfile
    val newestReactor = model.author.reactedBy.firstOrNull().takeIf { repostedByPubkey == null }
    val profiles = model.profiles
    val replyCount = model.engagement.replyCount
    val replies = model.engagement.replies
    val reactionCount = model.engagement.reactionCount
    val likeReactionCount = model.engagement.likeReactionCount
    val customReactions = model.engagement.customReactions
    val unicodeReactions = model.engagement.unicodeReactions
    val reactionEvents = model.engagement.reactionEvents
    val repostCount = model.engagement.repostCount
    val repostPubkeys = model.engagement.repostPubkeys
    val quoteRepostEvents = model.engagement.quoteRepostEvents
    val isLiked = model.engagement.isLiked
    val isReposted = model.engagement.isReposted
    val ownEmojiReactionEventIds = model.engagement.ownEmojiReactionEventIds
    val onUserClick = actions.onUserClick
    val onLike = actions.onLike
    val onEmojiReact = actions.onEmojiReact
    val onEmojiUnreact = actions.onEmojiUnreact
    val onReply = actions.onReply
    val onOpenReplies = actions.onOpenReplies
    val onOpenLikes = actions.onOpenLikes
    val onOpenReposts = actions.onOpenReposts
    val onRefreshReactions = actions.onRefreshReactions
    val onRepost = actions.onRepost
    val onHashtagClick = actions.onHashtagClick
    val quotedEvents = model.references.quotedEvents
    val replyParent = model.references.replyParent
    val pinned = model.references.pinned
    val ownPubkey = model.author.ownPubkey
    val onDelete = actions.onDelete
    val onHide = actions.onHide
    val isMuted = model.isMuted
    val onReport = actions.onReport
    val onMute = actions.onMute
    val onUnmute = actions.onUnmute
    val onNoteClick = actions.onNoteClick
    val onQuotedNoteClick = actions.onQuotedNoteClick
    val onReplyParentClick = actions.onReplyParentClick
    val precomputedContent = model.precomputedContent
    val deferWebViewLoad = model.policy.deferWebViewLoad
    val showEngagement = model.policy.showEngagement
    val showReactions = model.policy.showReactions
    val showImagePreviews = model.policy.showImagePreviews
    val showXPreviews = model.policy.showXPreviews

    // Read inside AvatarBadges only, so badge updates do not recompose the whole card.
    val badgesState = com.nostr.torinos.badge.rememberBadges(event.pubkey)
    var selectedBadge by remember(event.id, event.pubkey) { mutableStateOf<com.nostr.torinos.badge.BadgeDisplayItem?>(null) }
    var showBadges by remember(event.id, event.pubkey) { mutableStateOf(false) }
    selectedBadge?.let { badge ->
        com.nostr.torinos.badge.BadgeDetailDialog(badge, { selectedBadge = null }, onUserClick)
    }
    if (showBadges) com.nostr.torinos.badge.BadgeListSheet(event.pubkey, { showBadges = false }, onUserClick)
    var showMenu by remember(event.id) { mutableStateOf(false) }
    var showDetails by remember(event.id) { mutableStateOf(false) }
    var showReportDialog by remember(event.id) { mutableStateOf(false) }
    var showRepostMenu by remember(event.id) { mutableStateOf(false) }
    // 押して付けたときだけアイコンを動かす。リレーから自分の反応が届いて変わったときは動かさない。
    var reactionBurst by remember(event.id) { androidx.compose.runtime.mutableIntStateOf(0) }
    var repostBurst by remember(event.id) { androidx.compose.runtime.mutableIntStateOf(0) }
    var showStandardEmojiPicker by remember(event.id) { mutableStateOf(false) }
    var expandedImageState by remember(event.id) { mutableStateOf<ExpandedImageState?>(null) }
    var expandedEngagement by remember(event.id) { mutableStateOf<ExpandedEngagement?>(null) }
    var sensitiveContentRevealed by remember(event.id) { mutableStateOf(false) }
    var imagePreviewRevealed by remember(event.id) { mutableStateOf(false) }
    val clipboard = LocalClipboard.current
    val coroutineScope = rememberCoroutineScope()
    val isOwnPost = ownPubkey != null && event.pubkey == ownPubkey
    val hasOwnReaction = isLiked || ownEmojiReactionEventIds.isNotEmpty()

    if (showDetails) {
        EventDataDialog(
            event = event,
            title = "投稿のデータ",
            onDismiss = { showDetails = false },
        )
    }

    val ownEmojiReaction = remember(
        customReactions,
        unicodeReactions,
        ownEmojiReactionEventIds,
    ) {
        customReactions
            .asSequence()
            .map { ReactionOption.Custom(it.shortcode, it.imageUrl) }
            .plus(unicodeReactions.asSequence().map { ReactionOption.Unicode(it.content) })
            .firstOrNull { ownEmojiReactionEventIds.containsKey(it.key) }
    }
    val defaultReactionState = rememberDefaultReaction()
    val haptic = LocalHapticFeedback.current
    val heartEnabled = when {
        isLiked -> onLike != null
        ownEmojiReaction != null -> onEmojiUnreact != null
        hasOwnReaction -> false
        else -> onLike != null
    }
    // デフォルトは押したときに読む。カードの描画は読み上げ用の説明だけが追う。
    val onHeartClick: (() -> Unit)? = if (heartEnabled) {
        {
            val action = heartTapAction(
                isLiked = isLiked,
                hasOwnEmojiReaction = ownEmojiReactionEventIds.isNotEmpty(),
                ownEmojiReaction = ownEmojiReaction,
                defaultReaction = defaultReactionState.value.takeIf { onEmojiReact != null },
            )
            haptic.perform(action.hapticCue()) // docs/haptic-feedback-design.md
            if (action == HeartTapAction.Like || action is HeartTapAction.React) reactionBurst++
            when (action) {
                HeartTapAction.Like, HeartTapAction.Unlike -> onLike?.invoke()
                is HeartTapAction.React -> onEmojiReact?.invoke(action.option)
                is HeartTapAction.Unreact -> onEmojiUnreact?.invoke(action.option)
                HeartTapAction.None -> Unit
            }
        }
    } else {
        null
    }
    val hasMenu = true
    val parsedContent = precomputedContent ?: remember(event.content, event.tags, event.kind) {
        parseNoteContent(event)
    }
    val contentWarningPresent = remember(event.tags) {
        hasContentWarning(event.tags)
    }

    expandedImageState?.let { state ->
        ExpandedImageDialog(
            imageUrls = state.urls,
            initialIndex = state.initialIndex,
            onDismiss = { expandedImageState = null },
        )
    }

    if (showReportDialog && onReport != null) {
        ReportDialog(
            onDismiss = { showReportDialog = false },
            onReport = { reason, detail ->
                showReportDialog = false
                onReport(reason, detail)
            },
        )
    }

    // 「⋯」と長押しのメニューで同じ項目を使う（docs/note-long-press-menu-design.md L3）。
    // ミュートと通報は「⋯」だけに出す（長押しは手早い操作に絞る）。
    val canToggleMute = !isOwnPost && (if (isMuted) onUnmute != null else onMute != null)
    val openTimelineAt = LocalOpenTimelineAt.current
    val noteActionMenuItems: @Composable (closeMenu: () -> Unit, fromLongPress: Boolean) -> Unit = { closeMenu, fromLongPress ->
        val showModerationGroup = (isOwnPost && onDelete != null) || onHide != null ||
            (!fromLongPress && (canToggleMute || (!isOwnPost && onReport != null)))
        // よく使う操作
        if (onQuote != null) {
            ActionDropdownMenuItem("投稿を引用", Icons.Outlined.FormatQuote, compact = true, onClick = {
                closeMenu()
                onQuote(event)
            })
        }
        ActionDropdownMenuItem("本文をコピー", Icons.Outlined.ContentCopy, compact = true, onClick = {
            closeMenu()
            coroutineScope.launch { clipboard.setPlainText(event.content) }
        })
        if (event.canSelectForMatometr() && matometrSession != null) {
            ActionDropdownMenuItem("まとめに追加", Icons.AutoMirrored.Outlined.PlaylistAdd, compact = true, onClick = {
                closeMenu()
                matometrSession.matometrSelection.toggle(event)
            })
        }
        val pinnedNotes = matometrSession?.pinnedNotes
        if (isOwnPost && event.kind == 1 && pinnedNotes != null) {
            PinMenuItem(event.id, pinnedNotes, closeMenu)
        }
        // 当時のタイムラインは「⋯」と長押しの両方に出す（docs/timeline-at-post-design.md T1）。
        if (openTimelineAt != null) {
            ActionDropdownMenuItem("当時のタイムライン", Icons.Outlined.History, compact = true, onClick = {
                closeMenu()
                openTimelineAt(event)
            })
        }
        ActionDropdownMenuItem("データを表示", Icons.Outlined.DataObject, compact = true, onClick = {
            closeMenu()
            showDetails = true
        })
        // 表示の制御・通報・削除は誤操作しにくいよう末尾にまとめる
        if (showModerationGroup) ActionDropdownMenuDivider()
        if (onHide != null) {
            ActionDropdownMenuItem("このメッセージを非表示", Icons.Outlined.VisibilityOff, compact = true, onClick = {
                closeMenu()
                onHide()
            })
        }
        // ユーザーのブロックはプロフィールから行う（投稿のメニューには出さない）。
        if (!fromLongPress && canToggleMute) {
            if (isMuted) {
                ActionDropdownMenuItem("ミュートを解除", Icons.AutoMirrored.Outlined.VolumeUp, compact = true, onClick = {
                    closeMenu()
                    haptic.perform(toggleCue(turningOn = false))
                    onUnmute?.invoke()
                })
            } else {
                ActionDropdownMenuItem("ユーザーをミュート", Icons.AutoMirrored.Outlined.VolumeOff, compact = true, onClick = {
                    closeMenu()
                    haptic.perform(toggleCue(turningOn = true))
                    onMute?.invoke()
                })
            }
        }
        if (!isOwnPost && !fromLongPress) {
            if (onReport != null) {
                ActionDropdownMenuItem("通報", Icons.Outlined.Flag, destructive = true, compact = true, onClick = {
                    closeMenu()
                    showReportDialog = true
                })
            }
        }
        if (isOwnPost && onDelete != null) {
            ActionDropdownMenuItem("削除", Icons.Outlined.Delete, destructive = true, compact = true, onClick = {
                closeMenu()
                onDelete()
            })
        }
    }
    var showLongPressMenu by remember(event.id) { mutableStateOf(false) }

    // 長押しのメニューはカードを基準に出す。Row の中に置くと、開いている間だけ間隔（spacedBy）がずれるので外に置く。
    Box {
        NoteLongPressMenu(
            expanded = showLongPressMenu,
            onDismiss = { showLongPressMenu = false },
            canReact = onEmojiReact != null && !hasOwnReaction,
            selectedReactionKeys = ownEmojiReactionEventIds.keys,
            onSelectReaction = { option ->
                val selected = ownEmojiReactionEventIds.containsKey(option.key)
                haptic.perform(pickedReactionCue(selected))
                if (selected) onEmojiUnreact?.invoke(option) else onEmojiReact?.invoke(option)
            },
            onOpenStandardEmojiPicker = { showStandardEmojiPicker = true },
            actionItems = { closeMenu -> noteActionMenuItems(closeMenu, true) },
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = { onNoteClick?.invoke(event.id) },
                    onLongClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        showLongPressMenu = true
                    },
                )
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(
                modifier = Modifier.widthIn(min = 42.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                AvatarCircle(
                    pubkey = event.pubkey,
                    name = profile?.bestName,
                    pictureUrl = profile?.picture,
                    size = 42,
                    modifier = Modifier.clickable { onUserClick(event.pubkey) },
                )
                AvatarBadges(badgesState, { selectedBadge = it }, { showBadges = true })
                com.nostr.torinos.ui.article.MatometrSelectionCheckbox(event)
            }

            Column(modifier = Modifier.weight(1f)) {
                // Keep attribution and author controls within the avatar's height at normal font sizes.
                Column(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp),
                    verticalArrangement = Arrangement.Center,
                ) {
                    val nameRowHeight = if (repostedByPubkey != null || newestReactor != null || pinned) 24.dp else 42.dp
                    if (pinned) PinnedNoteLabel()
                    if (repostedByPubkey != null) {
                        Row(
                            modifier = Modifier
                                .clickable { onUserClick(repostedByPubkey) },
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Default.Repeat,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            LinkedText(
                                text = "${repostedByProfile?.bestName ?: shortNotePubkey(repostedByPubkey)} がリポスト",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                customEmojis = repostedByProfile?.customEmojis.orEmpty(),
                                enableWebLinks = false,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    // 反応タブ：リポストと同じ置き場所・同じ形で、いちばん新しく動いた人を出す（第3版 G5）。
                    if (newestReactor != null) {
                        val reactorProfile = profiles[newestReactor.pubkey]
                        Row(
                            modifier = Modifier
                                .clickable { onUserClick(newestReactor.pubkey) },
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            when (newestReactor.action) {
                                com.nostr.torinos.ui.feed.FeedReactorAction.Reaction ->
                                    newestReactor.reaction?.let { ReactionAttributionIcon(it) }
                                com.nostr.torinos.ui.feed.FeedReactorAction.Repost -> Icon(
                                    imageVector = Icons.Default.Repeat,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            LinkedText(
                                // いちばん新しい反応が自分なら「あなた」（F11）。
                                text = (if (newestReactor.pubkey == model.author.ownPubkey) "あなた"
                                    else reactorProfile?.bestName ?: shortNotePubkey(newestReactor.pubkey)) +
                                    com.nostr.torinos.ui.feed.reactionHeaderSuffix(model.author.reactedBy),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                customEmojis = reactorProfile?.customEmojis.orEmpty(),
                                enableWebLinks = false,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = nameRowHeight),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                                ProfileNameText(
                                    profile = profile,
                                    fallback = event.shortPubkey,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    // 青はリンクと操作できる部分に絞る。名前は本文と同じ色の太字で見分ける。
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false).clickable { onUserClick(event.pubkey) },
                                )
                                if (profile?.bot == true) BotBadge(Modifier.padding(start = 4.dp))
                            }
                            Text(
                                text = formatPostTimestamp(event.createdAt),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                softWrap = false,
                                modifier = Modifier.padding(start = 8.dp, end = 2.dp),
                            )
                            if (hasMenu) Box {
                                IconButton(
                                    onClick = { showMenu = true },
                                    modifier = Modifier.size(24.dp),
                                ) {
                                    Icon(
                                        Icons.Default.MoreVert,
                                        contentDescription = "メニュー",
                                        modifier = Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                ActionDropdownMenu(
                                    expanded = showMenu,
                                    onDismissRequest = { showMenu = false },
                                ) {
                                    noteActionMenuItems({ showMenu = false }, false)
                                }
                            }
                    }
                }
                Spacer(modifier = Modifier.height(2.dp))
                if (replyParent != null) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Reply,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "返信先: ${replyParent.profile?.bestName ?: replyParent.event.shortPubkey}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .then(
                                    if (onReplyParentClick != null) {
                                        Modifier.clickable { onReplyParentClick(replyParent.event.id) }
                                    } else {
                                        Modifier
                                    }
                                ),
                        )
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    QuotePreview(
                        event = replyParent.event,
                        profile = replyParent.profile,
                        profiles = profiles,
                        onImageClick = { urls, index -> expandedImageState = ExpandedImageState(urls, index) },
                        onNoteClick = onReplyParentClick,
                        showImagePreview = showImagePreviews,
                        hostEventId = event.id,
                        onUserClick = onUserClick,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                }
                if (contentWarningPresent && !sensitiveContentRevealed) {
                    SensitiveContentWarning(
                        onReveal = { sensitiveContentRevealed = true },
                    )
                } else {
                    NoteTextAndImages(
                        blocks = parsedContent.bodyBlocks,
                        textStyle = MaterialTheme.typography.bodyMedium,
                        customEmojis = event.tags.customEmojiMap(),
                        onProfileClick = onUserClick,
                        profiles = profiles,
                        onHashtagClick = onHashtagClick,
                        showImages = showImagePreviews || imagePreviewRevealed,
                        onRevealImages = { imagePreviewRevealed = true },
                        onImageClick = { urls, index -> expandedImageState = ExpandedImageState(urls, index) },
                        imageSpacing = 8.dp,
                    )
                    if (event.kind == POLL_EVENT_KIND) {
                        PollCard(event, autoLoad = model.policy.loadPollResults, modifier = Modifier.padding(top = 8.dp), onUserClick = onUserClick)
                    }
                    parsedContent.playableMedia.forEach { media ->
                        Spacer(modifier = Modifier.height(8.dp))
                        InlineMediaPlayer(
                            media = media,
                            sourceId = event.id,
                            showPoster = showImagePreviews || imagePreviewRevealed,
                        )
                    }
                    parsedContent.linkPreviewUrl?.let { url ->
                        LinkPreviewCard(
                            url = url,
                            deferWebViewLoad = deferWebViewLoad,
                            showXPreview = showXPreviews,
                            showImagePreview = showImagePreviews,
                        )
                    }
                    parsedContent.articleQuotes.forEach { reference ->
                        Spacer(modifier = Modifier.height(8.dp))
                        QuotedArticleCard(reference)
                    }
                    // 引用を並べる投稿（ランキングなど）で1件が画面を占めないよう、最初の数件だけ出して残りは畳む。
                    var showAllQuotes by remember(event.id) { mutableStateOf(false) }
                    val visibleQuotes = if (showAllQuotes) quotedEvents else quotedEvents.take(CollapsedQuoteCount)
                    visibleQuotes.forEach { quote ->
                        Spacer(modifier = Modifier.height(8.dp))
                        QuotePreview(
                            event = quote.event,
                            profile = quote.profile,
                            profiles = profiles,
                            onImageClick = { urls, index -> expandedImageState = ExpandedImageState(urls, index) },
                            onNoteClick = onQuotedNoteClick,
                            showImagePreview = showImagePreviews,
                            hostEventId = event.id,
                            onUserClick = onUserClick,
                        )
                    }
                    val hiddenQuoteCount = quotedEvents.size - visibleQuotes.size
                    if (hiddenQuoteCount > 0) {
                        InlineTextAction(
                            label = "他${hiddenQuoteCount}件の引用を表示",
                            onClick = { showAllQuotes = true },
                        )
                    }
                }
                val client = event.clientName?.takeIf { it.isNotBlank() }
                // ＋ボタンを出さないので、リアクションが無ければ行ごと省く。
                val hasReactionChips = showReactions &&
                    (reactionCount > 0 || isLiked || customReactions.isNotEmpty() || unicodeReactions.isNotEmpty())
                if (hasReactionChips || client != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    // リアクションの有無にかかわらず行を出し、右端に投稿したクライアントを添える。
                    val via: (@Composable () -> Unit)? = client?.let { name ->
                        @Composable {
                            Text(
                                text = "via $name",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 160.dp),
                            )
                        }
                    }
                    if (hasReactionChips) {
                        ReactionSummaryRow(
                            totalReactionCount = reactionCount,
                            explicitLikeCount = likeReactionCount,
                            isLiked = isLiked,
                            customReactions = customReactions,
                            unicodeReactions = unicodeReactions,
                            ownEmojiReactionEventIds = ownEmojiReactionEventIds,
                            onLike = onLike,
                            onEmojiReact = onEmojiReact,
                            onEmojiUnreact = onEmojiUnreact,
                            onOpenStandardEmojiPicker = { showStandardEmojiPicker = true },
                            trailing = via,
                            showAddButton = false,
                            reactors = ReactorsSource(
                                events = reactionEvents,
                                onUserClick = onUserClick,
                                onLoad = onRefreshReactions,
                                onOpenAll = onOpenLikes,
                            ),
                        )
                    } else if (via != null) {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) { via() }
                    }
                }
                if (showEngagement) {
                    Spacer(modifier = Modifier.height(3.dp))
                    // 幅いっぱいに均等に並べる。間隔を固定すると、末尾のブックマークが幅に入らず押しつぶされる（docs/bookmark-design.md）。
                    Row(
                        modifier = Modifier.fillMaxWidth().offset(x = (-1).dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        EngagementCount(
                            icon = Icons.Outlined.ChatBubbleOutline,
                            contentDescription = "返信",
                            count = replyCount,
                            countText = if (replyCount > 0) {
                                "$replyCount${if (expandedEngagement == ExpandedEngagement.Replies) "⌃" else "⌄"}"
                            } else {
                                replyCount.toString()
                            },
                            tint = if (expandedEngagement == ExpandedEngagement.Replies) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            onClick = onReply,
                            onCountClick = if (replyCount > 0) {
                                {
                                    expandedEngagement = expandedEngagement.toggled(ExpandedEngagement.Replies)
                                }
                            } else {
                                onOpenReplies
                            },
                        )
                        Box {
                            EngagementCount(
                                icon = Icons.Default.Repeat,
                                contentDescription = "リポスト",
                                count = repostCount,
                                countText = if (repostCount > 0) {
                                    "$repostCount${if (expandedEngagement == ExpandedEngagement.Reposts) "⌃" else "⌄"}"
                                } else {
                                    repostCount.toString()
                                },
                                tint = when {
                                    expandedEngagement == ExpandedEngagement.Reposts -> MaterialTheme.colorScheme.primary
                                    isReposted -> Color(0xFF2BAE66)
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                // 押したらリポストと引用リポストを選ぶメニューを出す。引用できない画面ではそのままリポストする。
                                onClick = if (onRepost != null && onQuote != null) {
                                    { showRepostMenu = true }
                                } else if (onRepost != null) {
                                    {
                                        haptic.perform(toggleCue(turningOn = !isReposted))
                                        if (!isReposted) repostBurst++
                                        onRepost()
                                    }
                                } else {
                                    null
                                },
                                onCountClick = if (repostCount > 0) {
                                    {
                                        expandedEngagement = expandedEngagement.toggled(ExpandedEngagement.Reposts)
                                    }
                                } else {
                                    onOpenReposts
                                },
                                burst = repostBurst,
                                burstStyle = EngagementBurstStyle.Spin,
                            )
                            ActionDropdownMenu(
                                expanded = showRepostMenu,
                                onDismissRequest = { showRepostMenu = false },
                            ) {
                                if (onRepost != null) {
                                    ActionDropdownMenuItem(
                                        if (isReposted) "リポストを取り消す" else "リポスト",
                                        Icons.Default.Repeat,
                                        onClick = {
                                            showRepostMenu = false
                                            haptic.perform(toggleCue(turningOn = !isReposted))
                                            if (!isReposted) repostBurst++
                                            onRepost()
                                        },
                                    )
                                }
                                if (onQuote != null) {
                                    ActionDropdownMenuItem("引用リポスト", Icons.Outlined.FormatQuote, onClick = {
                                        showRepostMenu = false
                                        onQuote(event)
                                    })
                                }
                            }
                        }
                        Box {
                            EngagementCount(
                                // 自分がまだ反応していない間は輪郭だけにして、押した状態と見分けられるようにする。
                                icon = if (hasOwnReaction) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                reaction = ownEmojiReaction.takeUnless { isLiked },
                                contentDescription = when {
                                    isLiked -> "いいねを解除"
                                    ownEmojiReaction != null -> "${ownEmojiReaction.eventContent}のリアクションを解除"
                                    hasOwnReaction -> "リアクションを解除"
                                    else -> defaultReactionState.value.takeIf { onEmojiReact != null }.heartContentDescription()
                                },
                                count = reactionCount,
                                countText = if (reactionCount > 0) {
                                    "$reactionCount${if (expandedEngagement == ExpandedEngagement.Reactions) "⌃" else "⌄"}"
                                } else {
                                    reactionCount.toString()
                                },
                                tint = when {
                                    expandedEngagement == ExpandedEngagement.Reactions -> MaterialTheme.colorScheme.primary
                                    hasOwnReaction -> Color(0xFFE17055)
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                onClick = onHeartClick,
                                onLongClick = if (onEmojiReact != null && !hasOwnReaction) {
                                    { showStandardEmojiPicker = true } // 絵文字のシートを直接開く（docs/emoji-picker-sheet-update-design.md E1）
                                } else {
                                    null
                                },
                                onCountClick = if (reactionCount > 0) {
                                    {
                                        if (expandedEngagement != ExpandedEngagement.Reactions) {
                                            onRefreshReactions?.invoke()
                                        }
                                        expandedEngagement = expandedEngagement.toggled(ExpandedEngagement.Reactions)
                                    }
                                } else {
                                    onOpenLikes
                                },
                                burst = reactionBurst,
                                burstStyle = EngagementBurstStyle.Pop,
                            )
                        }
                        // リポストのカードでも、event は元の投稿なので元の作者へ送る。
                        com.nostr.torinos.ui.zap.ZapAction(event = event, authorProfile = profile, hidden = isMuted)
                        // Zap の右。Zap が出ない投稿ではリアクションの右に来る（docs/bookmark-design.md）。
                        com.nostr.torinos.ui.bookmark.BookmarkAction(
                            ref = remember(event.id) { com.nostr.torinos.ui.bookmark.bookmarkRefOf(event) },
                            hidden = isMuted,
                        )
                    }
                    AnimatedVisibility(
                        visible = expandedEngagement != null,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut(),
                    ) {
                        EngagementDetailsPanel(
                            expanded = expandedEngagement,
                            replyCount = replyCount,
                            replies = replies,
                            reactionCount = reactionCount,
                            likeReactionCount = likeReactionCount,
                            customReactions = customReactions,
                            unicodeReactions = unicodeReactions,
                            reactionEvents = reactionEvents,
                            repostCount = repostCount,
                            repostPubkeys = repostPubkeys,
                            quoteRepostEvents = quoteRepostEvents,
                            profiles = profiles,
                            onUserClick = onUserClick,
                            onOpenReplies = onOpenReplies,
                            onOpenLikes = onOpenLikes,
                            onOpenReposts = onOpenReposts,
                            onOpenNote = onNoteClick,
                            onImageClick = { urls, index ->
                                expandedImageState = ExpandedImageState(urls, index)
                            },
                            showImagePreview = showImagePreviews,
                        )
                    }
                }
            }
        }
    }

    if (showStandardEmojiPicker && !hasOwnReaction) {
        val accountSession = LocalAccountSession.current
        StandardEmojiPickerSheet(
            onDismiss = { showStandardEmojiPicker = false },
            defaultReactionMode = DefaultReactionPickerMode.Offer,
            onSelect = { option ->
                showStandardEmojiPicker = false
                accountSession.recordReactionUse(option)
                haptic.perform(HapticCue.Confirm)
                reactionBurst++
                onEmojiReact?.invoke(option)
            },
        )
    }

}

@Composable
private fun AvatarBadges(
    badgesState: androidx.compose.runtime.State<List<com.nostr.torinos.badge.BadgeDisplayItem>>,
    onBadge: (com.nostr.torinos.badge.BadgeDisplayItem) -> Unit,
    onList: () -> Unit,
) {
    com.nostr.torinos.badge.AvatarBadgeGrid(badgesState.value, onBadge, onList)
}

/** 投稿カードで最初から表示する引用の件数。 */
private const val CollapsedQuoteCount = 2

/** 「プロフィールに固定」／「固定を解除」。メニューを開いている間だけ固定の状態を読む。 */
@Composable
private fun PinMenuItem(
    eventId: String,
    store: com.nostr.torinos.pin.PinnedNotesStore,
    closeMenu: () -> Unit,
) {
    val pinnedIds by store.pinnedIds.collectAsState()
    val pendingIds by store.pendingIds.collectAsState()
    val isPinned = eventId in pinnedIds
    ActionDropdownMenuItem(
        label = if (isPinned) "固定を解除" else "プロフィールに固定",
        icon = Icons.Outlined.PushPin,
        enabled = eventId !in pendingIds,
        compact = true,
        onClick = {
            closeMenu()
            store.toggle(eventId)
        },
    )
}

/** プロフィールの先頭に固定された投稿の目印。リポストの「〜がリポスト」と同じ形。 */
@Composable
private fun PinnedNoteLabel() {
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Outlined.PushPin,
            contentDescription = null,
            modifier = Modifier.size(14.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = "固定された投稿",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * 投稿の長押しメニュー（docs/note-long-press-menu-design.md）。上に「最近使った」の絵文字、下に「⋯」と同じ操作。
 * 絵文字の並びは、ハートの長押しと同じ条件（[canReact]）のときだけ出す。
 */
@Composable
private fun NoteLongPressMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    canReact: Boolean,
    selectedReactionKeys: Set<String>,
    onSelectReaction: (ReactionOption) -> Unit,
    onOpenStandardEmojiPicker: () -> Unit,
    actionItems: @Composable (closeMenu: () -> Unit) -> Unit,
) {
    val accountSession = LocalAccountSession.current
    ActionDropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        modifier = Modifier.widthIn(min = 200.dp, max = 240.dp),
    ) {
        if (canReact) {
            CompactReactionGrid(
                options = rememberRecentReactionOptions(limit = COMPACT_REACTION_COUNT),
                selectedReactionKeys = selectedReactionKeys,
                onSelect = { option ->
                    onDismiss()
                    accountSession.recordReactionUse(option)
                    onSelectReaction(option)
                },
                onOpenStandardEmojiPicker = {
                    onDismiss()
                    onOpenStandardEmojiPicker()
                },
            )
            ActionDropdownMenuDivider()
        }
        actionItems(onDismiss)
    }
}

/** 長押しメニューに並べる「最近使った」の数。最後のマスは全部の絵文字を開く［＋］にして、4個×2列に収める。 */
private const val COMPACT_REACTION_COUNT = 7

/** 長押しメニュー用の小さな絵文字の並び（4個×2列）。最後のマスで絵文字のシートを開く。 */
@Composable
private fun CompactReactionGrid(
    options: List<ReactionOption>,
    selectedReactionKeys: Set<String>,
    onSelect: (ReactionOption) -> Unit,
    onOpenStandardEmojiPicker: () -> Unit,
) {
    val cells: List<ReactionOption?> = options.take(COMPACT_REACTION_COUNT) + null
    Column(
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        cells.chunked(4).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { option ->
                    if (option == null) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .clickable(onClick = onOpenStandardEmojiPicker)
                                .semantics { contentDescription = "絵文字を選ぶ" },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    } else {
                        ReactionPickerTile(
                            option = option,
                            selected = option.key in selectedReactionKeys,
                            onClick = { onSelect(option) },
                        )
                    }
                }
            }
        }
    }
}
