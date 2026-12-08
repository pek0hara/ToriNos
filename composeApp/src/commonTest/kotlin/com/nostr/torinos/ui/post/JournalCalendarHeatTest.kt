package com.nostr.torinos.ui.post

import kotlin.test.Test
import kotlin.test.assertEquals

class JournalCalendarHeatTest {

    @Test
    fun baselineIsMedianOfDaysWithEntries() {
        assertEquals(60f, calendarHeatBaseline(listOf(10, 60, 70)))
        // 偶数個なら真ん中2つの平均
        assertEquals(65f, calendarHeatBaseline(listOf(10, 60, 70, 90)))
    }

    @Test
    fun baselineIgnoresEmptyDays() {
        assertEquals(60f, calendarHeatBaseline(listOf(0, 0, 0, 60, 0)))
    }

    @Test
    fun baselineHasFloorSoThatSparsePostersStillGetSteps() {
        assertEquals(2f, calendarHeatBaseline(listOf(1, 1, 1, 3)))
        assertEquals(2f, calendarHeatBaseline(emptyList()))
    }

    @Test
    fun noEntriesIsLevelZero() {
        assertEquals(0, calendarHeatLevel(0, baseline = 2f))
    }

    @Test
    fun levelsForSparsePoster() {
        val baseline = 2f
        assertEquals(listOf(1, 2, 3, 3, 3, 4), (1..6).map { calendarHeatLevel(it, baseline) })
    }

    @Test
    fun levelsForHeavyPoster() {
        val baseline = 60f
        assertEquals(1, calendarHeatLevel(1, baseline))
        assertEquals(1, calendarHeatLevel(30, baseline))
        assertEquals(2, calendarHeatLevel(31, baseline))
        assertEquals(2, calendarHeatLevel(75, baseline))
        assertEquals(3, calendarHeatLevel(76, baseline))
        assertEquals(3, calendarHeatLevel(150, baseline))
        assertEquals(4, calendarHeatLevel(151, baseline))
    }

    @Test
    fun typicalDaysShareOneLevel() {
        // ふつうの日どうしの小さな差は塗り分けない
        val counts = listOf(55, 58, 60, 62, 59)
        val baseline = calendarHeatBaseline(counts)
        assertEquals(setOf(2), counts.map { calendarHeatLevel(it, baseline) }.toSet())
    }
}
