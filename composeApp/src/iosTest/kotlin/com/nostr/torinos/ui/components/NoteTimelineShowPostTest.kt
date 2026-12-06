package com.nostr.torinos.ui.components

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.ui.feed.FeedViewModel
import com.nostr.torinos.ui.feed.ShowPostRequest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 当時のタイムライン（docs/timeline-at-post-design.md T4）: 投稿がスケルトンから替わる前に届いても、
 * 対象の投稿までスクロールする。スケルトンだけの一覧を動かすと、その端で止まって届かなかった。
 */
@OptIn(ExperimentalTestApi::class)
class NoteTimelineShowPostTest {
    private fun event(i: Int) = NostrEvent(
        id = i.toString().padStart(64, '0'), pubkey = "a".repeat(64), createdAt = 10_000L - i,
        kind = 1, tags = emptyList(), content = "note $i", sig = "",
    )

    @Test
    fun scrollsToTargetWhenEventsArriveBeforeTheyAreShown() = runComposeUiTest {
        // スケルトンの点滅が止まらないので、時計は手で進める。
        mainClock.autoAdvance = false
        var uiState by mutableStateOf(FeedViewModel.UiState())
        var request by mutableStateOf<ShowPostRequest?>(null)
        val target = 25
        setContent {
            NoteTimeline(
                state = uiState, ownPubkey = null, onUserClick = {}, onLoadMore = {},
                onLike = { _, _ -> }, onUnlike = {}, onEmojiReact = { _, _, _ -> }, onEmojiUnreact = { _, _ -> },
                onDelete = {}, onRepost = {}, onUnrepost = {}, onReport = { _, _, _ -> },
                modifier = Modifier.size(390.dp, 700.dp),
                showPostRequest = request,
                emptyStateDelayMillis = 500L, eventEnterFadeMillis = 150, stageInitialEvents = true,
            )
        }
        repeat(5) { mainClock.advanceTimeByFrame() }
        // 当時のタイムラインと同じく、一覧を作ったあとで要求を出す（作ったときにある要求は処理済みとして扱われる）。
        request = ShowPostRequest(sequence = 1, eventId = event(target).id)
        repeat(20) { mainClock.advanceTimeByFrame() }
        uiState = FeedViewModel.UiState(
            events = (0 until 40).map(::event), isInitialLoad = false,
            initialFeedState = FeedViewModel.InitialFeedState.ContentReady,
        )
        repeat(300) { mainClock.advanceTimeByFrame() }

        assertEquals(1, onAllNodes(hasText("note $target"), useUnmergedTree = true).fetchSemanticsNodes().size)
    }
}
