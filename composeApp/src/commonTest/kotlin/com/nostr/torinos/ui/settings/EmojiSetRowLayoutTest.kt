package com.nostr.torinos.ui.settings

import com.nostr.torinos.ui.components.customEmojiWidthRatio
import kotlin.test.Test
import kotlin.test.assertEquals

class EmojiSetRowLayoutTest {
    private val indicator: (Int) -> Int = { 30 }

    @Test
    fun allFitWithoutIndicator() {
        // 40 + 8 + 40 + 8 + 40 = 136
        assertEquals(3, countEmojiPreviewThatFits(listOf(40, 40, 40), total = 3, available = 136, gap = 8, indicatorWidth = indicator))
    }

    @Test
    fun leavesRoomForRestIndicator() {
        // 4個は 184 で入るが、残りが出るので「+N」(30 + 間隔 8) の分を空ける。
        assertEquals(3, countEmojiPreviewThatFits(listOf(40, 40, 40, 40), total = 10, available = 184, gap = 8, indicatorWidth = indicator))
    }

    @Test
    fun lastItemDoesNotNeedIndicatorRoom() {
        assertEquals(4, countEmojiPreviewThatFits(listOf(40, 40, 40, 40), total = 4, available = 184, gap = 8, indicatorWidth = indicator))
    }

    @Test
    fun wideEmojiTakesMoreRoom() {
        assertEquals(2, countEmojiPreviewThatFits(listOf(40, 120, 40), total = 3, available = 210, gap = 8, indicatorWidth = indicator))
    }

    @Test
    fun nothingFitsWhenTooNarrow() {
        assertEquals(0, countEmojiPreviewThatFits(listOf(40), total = 5, available = 20, gap = 8, indicatorWidth = indicator))
    }

    @Test
    fun widthRatioKeepsWideAndClampsTallOrBroken() {
        assertEquals(1f, customEmojiWidthRatio(100f, 100f))
        assertEquals(2.5f, customEmojiWidthRatio(250f, 100f))
        assertEquals(3f, customEmojiWidthRatio(900f, 100f))
        assertEquals(1f, customEmojiWidthRatio(50f, 100f))
        assertEquals(1f, customEmojiWidthRatio(0f, 0f))
        assertEquals(1f, customEmojiWidthRatio(Float.NaN, 10f))
    }

    @Test
    fun adoptersShortLabel() {
        assertEquals("38人が登録", emojiAdoptersShortLabel(38, loading = false))
        assertEquals("38人が登録…", emojiAdoptersShortLabel(38, loading = true))
    }

    @Test
    fun wideEmojiTakesTwoGridCellsWhenThereIsRoom() {
        assertEquals(1, emojiGridSpan(ratio = 1f, maxLineSpan = 4))
        assertEquals(1, emojiGridSpan(ratio = 1.6f, maxLineSpan = 4))
        assertEquals(2, emojiGridSpan(ratio = 1.8f, maxLineSpan = 4))
        assertEquals(2, emojiGridSpan(ratio = 3f, maxLineSpan = 4))
        // 1列しかない幅では広げない。
        assertEquals(1, emojiGridSpan(ratio = 3f, maxLineSpan = 1))
    }
}
