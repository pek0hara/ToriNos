package com.nostr.torinos.ui.components

import kotlin.test.Test
import kotlin.test.assertEquals

class AnimationTimelineTest {

    @Test
    fun shortDurationsAreTreatedAs100Millis() {
        val timeline = AnimationTimeline(frameDurationsMillis = listOf(0, 10, 11, 50), repetitionCount = -1)
        assertEquals(listOf(100L, 100L, 11L, 50L), timeline.durationsMillis)
    }

    @Test
    fun picksTheFrameForTheElapsedTime() {
        val timeline = AnimationTimeline(frameDurationsMillis = listOf(100, 200), repetitionCount = -1)
        assertEquals(AnimationTimeline.Position(index = 0, millisUntilNext = 100), timeline.frameAt(0))
        assertEquals(AnimationTimeline.Position(index = 0, millisUntilNext = 1), timeline.frameAt(99))
        assertEquals(AnimationTimeline.Position(index = 1, millisUntilNext = 200), timeline.frameAt(100))
        assertEquals(AnimationTimeline.Position(index = 1, millisUntilNext = 50), timeline.frameAt(250))
    }

    @Test
    fun infiniteRepetitionLoopsForever() {
        val timeline = AnimationTimeline(frameDurationsMillis = listOf(100, 200), repetitionCount = -1)
        assertEquals(AnimationTimeline.Position(index = 0, millisUntilNext = 100), timeline.frameAt(300))
        assertEquals(AnimationTimeline.Position(index = 1, millisUntilNext = 150), timeline.frameAt(300L * 1_000_000 + 150))
    }

    @Test
    fun finiteRepetitionStopsOnTheLastFrame() {
        // repetitionCount = 1 は 2 回再生する。
        val timeline = AnimationTimeline(frameDurationsMillis = listOf(100, 200), repetitionCount = 1)
        assertEquals(AnimationTimeline.Position(index = 0, millisUntilNext = 100), timeline.frameAt(300))
        assertEquals(AnimationTimeline.Position(index = 1, millisUntilNext = 1), timeline.frameAt(599))
        assertEquals(AnimationTimeline.Position(index = 1, millisUntilNext = null), timeline.frameAt(600))
        assertEquals(AnimationTimeline.Position(index = 1, millisUntilNext = null), timeline.frameAt(10_000))
    }

    @Test
    fun noRepetitionPlaysOnce() {
        val timeline = AnimationTimeline(frameDurationsMillis = listOf(100, 200), repetitionCount = 0)
        assertEquals(AnimationTimeline.Position(index = 1, millisUntilNext = 1), timeline.frameAt(299))
        assertEquals(AnimationTimeline.Position(index = 1, millisUntilNext = null), timeline.frameAt(300))
    }

    @Test
    fun singleFrameNeverAdvances() {
        val timeline = AnimationTimeline(frameDurationsMillis = listOf(100), repetitionCount = -1)
        assertEquals(AnimationTimeline.Position(index = 0, millisUntilNext = null), timeline.frameAt(0))
    }

    @Test
    fun negativeElapsedIsTheFirstFrame() {
        val timeline = AnimationTimeline(frameDurationsMillis = listOf(100, 200), repetitionCount = -1)
        assertEquals(AnimationTimeline.Position(index = 0, millisUntilNext = 100), timeline.frameAt(-5))
    }
}
