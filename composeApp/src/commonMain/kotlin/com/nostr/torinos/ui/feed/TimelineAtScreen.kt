package com.nostr.torinos.ui.feed

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.nostr.torinos.account.LocalAccountSession
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.ui.components.AppTopBar
import com.nostr.torinos.ui.components.NoteSkeletonList
import com.nostr.torinos.ui.components.formatPostTimestamp

/** 投稿の時刻からこれだけあとまでを読む（docs/timeline-at-post-design.md T3）。直後のやりとりが上に少し見える。 */
internal const val TIMELINE_AT_AFTER_SECONDS = 10L * 60L

/**
 * 当時のタイムライン（docs/timeline-at-post-design.md）。[createdAt] のころのフォローのタイムラインを、
 * その少しあとから過去へ読み、[eventId] の投稿までスクロールする。新着は取らない。
 */
@Composable
internal fun TimelineAtScreen(
    eventId: String,
    createdAt: Long,
    ownPubkey: String?,
    onBack: () -> Unit,
    onUserClick: (pubkey: String) -> Unit,
    onReply: ((event: NostrEvent, preview: String) -> Unit)?,
    onOpenReplies: (eventId: String) -> Unit,
    onOpenLikes: (eventId: String) -> Unit,
    onOpenReposts: (eventId: String) -> Unit,
    onHashtagClick: ((tag: String) -> Unit)?,
) {
    val accountSession = LocalAccountSession.current
    val followedPubkeys = accountSession?.followRepository?.followedPubkeys?.collectAsState()?.value.orEmpty()
    val isFollowListLoaded = accountSession?.followRepository?.loaded?.collectAsState()?.value ?: true
    val bottomPadding = WindowInsets.navigationBars.asPaddingValues()

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            AppTopBar(
                title = {
                    Column {
                        Text("当時のタイムライン")
                        Text(
                            text = formatPostTimestamp(createdAt) + " ごろ",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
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
        val modifier = Modifier.fillMaxSize().padding(padding)
        if (accountSession != null && !isFollowListLoaded) {
            NoteSkeletonList(contentPadding = bottomPadding, modifier = modifier)
            return@Scaffold
        }
        // ホームの「フォロー」タブと同じ著者（T2）。ログインしていなければ全体。
        val authors = if (accountSession == null) {
            null
        } else {
            (followedPubkeys + listOfNotNull(ownPubkey)).distinct().sorted()
        }
        var showPostRequest by remember { mutableStateOf<ShowPostRequest?>(null) }
        FeedTimelinePane(
            viewModelKey = "timeline-at-$eventId-$createdAt-${ownPubkey ?: "anonymous"}",
            authorPubkey = null,
            authorPubkeys = authors,
            relayUrl = null,
            includeRepostsInFeed = true,
            hashtag = null,
            ownPubkey = ownPubkey,
            onUserClick = onUserClick,
            modifier = modifier,
            contentPadding = bottomPadding,
            topOverlayVisibility = { 0f },
            onReply = onReply,
            onOpenReplies = onOpenReplies,
            onOpenLikes = onOpenLikes,
            onOpenReposts = onOpenReposts,
            onHashtagClick = onHashtagClick,
            showPostRequest = showPostRequest,
            historyUntil = createdAt + TIMELINE_AT_AFTER_SECONDS,
            // フォローが多いと最初のページに対象の投稿が入らない。その時刻より前まで読み進める。
            loadOlderThan = createdAt,
        )
        // 一覧を作る前の要求は無視されるので、作ったあとに出す（T4）。戻ってきたときは処理済みとして扱われる。
        LaunchedEffect(Unit) { showPostRequest = ShowPostRequest(sequence = 1, eventId = eventId) }
    }
}
