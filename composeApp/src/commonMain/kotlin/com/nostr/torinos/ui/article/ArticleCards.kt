package com.nostr.torinos.ui.article

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DataObject
import androidx.compose.material.icons.outlined.FormatQuote
import com.nostr.torinos.ui.components.ActionDropdownMenu
import com.nostr.torinos.ui.components.ActionDropdownMenuItem
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.IconButton
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.nostr.torinos.ui.components.EventDataDialog
import androidx.compose.material3.Icon
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.sp
import com.nostr.torinos.article.ArticleEngagementSummary
import com.nostr.torinos.article.OwnArticleReaction
import com.nostr.torinos.model.ReactionOption
import kotlinx.coroutines.flow.StateFlow
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nostr.torinos.model.ArticleItem
import com.nostr.torinos.ui.components.NetworkImage
import com.nostr.torinos.ui.components.ProfileNameText
import com.nostr.torinos.ui.components.formatTimestamp
import com.nostr.torinos.ui.profile.AvatarCircle

@Composable
internal fun ArticleCard(
    article: ArticleItem,
    onClick: () -> Unit,
    onAuthorClick: (() -> Unit)?,
    onTopicClick: ((String) -> Unit)?,
    engagement: StateFlow<ArticleEngagementSummary?>? = null,
    hiddenTopic: String? = null,
    onShareToFeed: (() -> Unit)? = null,
) {
    // The filtered topic would repeat on every card.
    val topics = article.meta.topics.filterNot {
        it.equals(hiddenTopic, ignoreCase = true)
    }
    val imageUrl = article.meta.imageUrl?.takeIf { it.isNotBlank() }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        imageUrl?.let {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(160.dp)
                    .clip(RoundedCornerShape(8.dp)),
            ) {
                NetworkImage(
                    url = it,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    maxDecodeSizePx = 900,
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    Color.Black.copy(alpha = 0.72f),
                                ),
                            ),
                        ),
                )
                Text(
                    text = article.displayTitle,
                    color = Color.White,
                    // 通常の投稿の本文と同じ大きさにし、太字で見出しと分かるようにする。
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                )
            }
        }
        if (imageUrl == null) {
            Text(
                text = article.displayTitle,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (article.displaySummary.isNotBlank()) {
            Text(
                text = article.displaySummary,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // 件数を右端に必要な幅だけ置き、残りの幅を著者行に渡す。著者行のタップ範囲は中身の幅に留める。
            Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Box(modifier = Modifier.weight(1f, fill = false)) {
                    ArticleAuthorLine(article = article, onUserClick = onAuthorClick, avatarOnlyClickable = true)
                }
            }
            if (engagement != null) {
                ArticleCardEngagement(engagement)
            }
            com.nostr.torinos.ui.bookmark.BookmarkAction(
                ref = remember(article.address) { com.nostr.torinos.bookmark.BookmarkRef.article(article.event.pubkey, article.meta.identifier) },
            )
            ArticleCardMenu(article, onShareToFeed)
        }
        if (topics.isNotEmpty()) {
            ArticleTopics(
                topics = topics.take(5),
                onTopicClick = onTopicClick,
                maxLines = 1,
            )
        }
    }
}

/** カード右端のメニュー。記事イベントのデータ表示と、記事を引用した投稿の作成。 */
@Composable
private fun ArticleCardMenu(article: ArticleItem, onShareToFeed: (() -> Unit)?) {
    var showMenu by remember { mutableStateOf(false) }
    var showData by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { showMenu = true }, modifier = Modifier.size(24.dp)) {
            Icon(
                Icons.Default.MoreVert,
                contentDescription = "メニュー",
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        ActionDropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
            if (onShareToFeed != null) {
                ActionDropdownMenuItem("投稿フィードに共有", Icons.Outlined.FormatQuote, onClick = {
                    showMenu = false
                    onShareToFeed()
                })
            }
            ActionDropdownMenuItem("データを表示", Icons.Outlined.DataObject, onClick = {
                showMenu = false
                showData = true
            })
        }
    }
    if (showData) {
        EventDataDialog(event = article.event, title = "記事のデータ", onDismiss = { showData = false })
    }
}

@Composable
internal fun ArticleAuthorLine(
    article: ArticleItem,
    onUserClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    avatarOnlyClickable: Boolean = false,
) {
    // 一覧のカードでは名前と日時のタップをカード（記事を開く）に任せ、作者の記事一覧はアバターからだけ開く。
    // 行全体を押せる範囲にすると、記事を開くつもりのタップが作者一覧へ流れやすい。
    val rowClick = onUserClick?.takeUnless { avatarOnlyClickable }
    val avatarClick = onUserClick?.takeIf { avatarOnlyClickable }
    Row(
        modifier = if (rowClick != null) modifier.clickable(onClick = rowClick) else modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AvatarCircle(
            pubkey = article.event.pubkey,
            name = article.authorProfile?.bestName,
            pictureUrl = article.authorProfile?.picture,
            size = 24,
            modifier = if (avatarClick != null) Modifier.clip(CircleShape).clickable(onClickLabel = "作者の記事一覧", onClick = avatarClick) else Modifier,
        )
        // 名前が長い場合は名前を省略し、日時は折り返さない。
        ProfileNameText(
            profile = article.authorProfile,
            fallback = article.event.shortPubkey,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Text(
            text = formatTimestamp(article.sortTime),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/**
 * カード右端のリアクション数とコメント数。自分の記事の件数だけを購読し、
 * 件数が届いても行の高さを変えない。タップはカード本体（記事詳細）に任せる。
 */
@Composable
private fun ArticleCardEngagement(engagement: StateFlow<ArticleEngagementSummary?>) {
    val summary by engagement.collectAsState()
    val current = summary ?: return
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (current.reactionCount > 0 || current.ownReaction != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                when (val own = current.ownReaction) {
                    is OwnArticleReaction.Emoji -> when (val option = own.option) {
                        is ReactionOption.Custom -> NetworkImage(
                            url = option.imageUrl,
                            contentDescription = null,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.size(14.dp),
                        )
                        is ReactionOption.Unicode -> Text(text = option.value, fontSize = 12.sp, maxLines = 1)
                    }
                    else -> Icon(
                        if (own == OwnArticleReaction.Like) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                        contentDescription = null,
                        tint = if (own == OwnArticleReaction.Like) OwnReactionTint else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp),
                    )
                }
                EngagementCountText(current.reactionCount, current.isReactionLowerBound)
            }
        }
        if (current.commentCount > 0) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Icon(
                    Icons.Outlined.ChatBubbleOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(14.dp),
                )
                EngagementCountText(current.commentCount, current.isCommentLowerBound)
            }
        }
    }
}

@Composable
private fun EngagementCountText(count: Int, isLowerBound: Boolean) {
    Text(
        text = if (isLowerBound) "$count+" else count.toString(),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** 投稿カードで自分のリアクションを示す色と同じ。 */
private val OwnReactionTint = Color(0xFFE17055)
