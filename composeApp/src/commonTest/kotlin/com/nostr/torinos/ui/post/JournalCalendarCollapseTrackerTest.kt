package com.nostr.torinos.ui.post

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class JournalCalendarCollapseTrackerTest {
    @Test
    fun collapsesAfterScrollingDownPastTheThreshold() {
        val tracker = JournalCalendarCollapseTracker(thresholdPx = 30f)
        assertNull(tracker.onScroll(-20f, canCollapse = true, canExpand = false))
        assertEquals(true, tracker.onScroll(-20f, canCollapse = true, canExpand = false))
    }

    @Test
    fun expandsAfterScrollingUpAnywhereInTheList() {
        val tracker = JournalCalendarCollapseTracker(thresholdPx = 30f)
        assertNull(tracker.onScroll(10f, canCollapse = false, canExpand = true))
        assertEquals(false, tracker.onScroll(25f, canCollapse = false, canExpand = true))
    }

    @Test
    fun scrollingDownRightAfterOpeningHidesTheRestEvenThoughTheCalendarIsAlreadyFolded() {
        // 開いた直後はカレンダーだけ畳まれていて、フィルターとフッターは出ている。広げることも、隠すこともできる。
        val tracker = JournalCalendarCollapseTracker(thresholdPx = 30f)
        assertEquals(true, tracker.onScroll(-40f, canCollapse = true, canExpand = true))
    }

    @Test
    fun aSmallWobbleInTheOtherDirectionStartsOver() {
        val tracker = JournalCalendarCollapseTracker(thresholdPx = 30f)
        assertNull(tracker.onScroll(-25f, canCollapse = true, canExpand = false))
        assertNull(tracker.onScroll(5f, canCollapse = true, canExpand = false))
        assertNull(tracker.onScroll(-25f, canCollapse = true, canExpand = false))
        assertEquals(true, tracker.onScroll(-10f, canCollapse = true, canExpand = false))
    }

    @Test
    fun scrollingFurtherInTheSameStateChangesNothing() {
        val tracker = JournalCalendarCollapseTracker(thresholdPx = 30f)
        assertNull(tracker.onScroll(-100f, canCollapse = false, canExpand = true))
        assertNull(tracker.onScroll(100f, canCollapse = true, canExpand = false))
    }
}
