package com.nostr.torinos.ui.components

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.ui.feed.FeedViewModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 当時のタイムライン（docs/timeline-at-post-design.md T4 第2版）: 対象の投稿が一覧に入るまでスケルトンのまま待ち、
 * 入ったらその位置で一覧を出す。先頭を見せてからスクロールで飛ぶと、飛ぶまでの時差が目に見えた。
 */
@OptIn(ExperimentalTestApi::class)
class NoteTimelineInitialPostTest {
    private fun event(i: Int) = NostrEvent(
        id = i.toString().padStart(64, '0'), pubkey = "a".repeat(64), createdAt = 10_000L - i,
        kind = 1, tags = emptyList(), content = "note $i", sig = "",
    )

    private fun ready(count: Int) = FeedViewModel.UiState(
        events = (0 until count).map(::event), isInitialLoad = false,
        initialFeedState = FeedViewModel.InitialFeedState.ContentReady,
    )

    private fun ComposeUiTest.shown(i: Int) =
        onAllNodes(hasText("note $i"), useUnmergedTree = true).fetchSemanticsNodes().size

    private fun ComposeUiTest.frames(n: Int) = repeat(n) { mainClock.advanceTimeByFrame() }

    private class Harness {
        var uiState by mutableStateOf(FeedViewModel.UiState())
        var searchDone by mutableStateOf(false)
        val listState = LazyListState()
    }

    private fun ComposeUiTest.setTimeline(h: Harness, target: Int) {
        // スケルトンの点滅が止まらないので、時計は手で進める。
        mainClock.autoAdvance = false
        setContent {
            NoteTimeline(
                state = h.uiState, ownPubkey = null, onUserClick = {}, onLoadMore = {},
                onLike = { _, _ -> }, onUnlike = {}, onEmojiReact = { _, _, _ -> }, onEmojiUnreact = { _, _ -> },
                onDelete = {}, onRepost = {}, onUnrepost = {}, onReport = { _, _, _ -> },
                modifier = Modifier.size(390.dp, 700.dp),
                listState = h.listState,
                emptyStateDelayMillis = 500L, eventEnterFadeMillis = 150, stageInitialEvents = true,
                initialPostId = event(target).id,
                initialPostSearchDone = h.searchDone,
            )
        }
    }

    @Test
    fun keepsSkeletonUntilTargetArrivesThenOpensAtIt() = runComposeUiTest {
        val h = Harness()
        val target = 55
        setTimeline(h, target)
        frames(5)
        // 最初のページに対象が入っていない（フォローが多いとき）。
        h.uiState = ready(40)
        frames(120)
        assertEquals(0, shown(0), "対象が届くまで先頭を見せない")
        // 続きのページで対象が届く。
        h.uiState = ready(80)
        frames(60)
        assertEquals(1, shown(target))
        assertEquals(target, h.listState.firstVisibleItemIndex)
    }

    @Test
    fun opensAtTargetWithoutShowingTheTopFirst() = runComposeUiTest {
        val h = Harness()
        val target = 25
        setTimeline(h, target)
        frames(5)
        h.uiState = ready(40)
        // 表示の前に、透明なまま組み立てる段がある（InitialEventReveal）。その1〜2フレームだけは先頭が並ぶ。
        var topFrames = 0
        repeat(120) {
            mainClock.advanceTimeByFrame()
            if (shown(0) > 0) topFrames++
        }
        assertTrue(topFrames <= 3, "先頭を見せてから飛ばない（先頭が並んだフレーム: $topFrames）")
        assertEquals(target, h.listState.firstVisibleItemIndex)
    }

    @Test
    fun keepsTargetAtTopWhenOlderPostsArriveAfterIt() = runComposeUiTest {
        // 上の分が先に届き、対象が一覧の末尾のときは、先頭まで上げられず手前で止まる。
        // 下の投稿が届いたら寄せ直す（2026-12-12 iPhone 実機で3行ずれた）。
        val h = Harness()
        val target = 11
        setTimeline(h, target)
        frames(5)
        h.uiState = ready(target + 1)
        frames(60)
        h.uiState = ready(60)
        frames(60)
        assertEquals(target, h.listState.firstVisibleItemIndex)
    }

    @Test
    fun showsTheTopWhenSearchEndsWithoutTarget() = runComposeUiTest {
        val h = Harness()
        setTimeline(h, target = 99)
        frames(5)
        h.uiState = ready(40)
        frames(60)
        assertEquals(0, shown(0))
        // 対象の時刻より前まで読んでも入らなかった（フォロー外の投稿など）。
        h.searchDone = true
        frames(60)
        assertEquals(1, shown(0))
    }
}
