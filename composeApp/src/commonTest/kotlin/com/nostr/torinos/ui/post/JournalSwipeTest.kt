package com.nostr.torinos.ui.post

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class JournalSwipeTest {
    @Test
    fun rightSwipeAlwaysMovesToPrevious() {
        assertTrue(journalSwipeAccepts(overSlop = 1f, canGoNext = false))
        assertTrue(journalSwipeAccepts(overSlop = 1f, canGoNext = true))
    }

    @Test
    fun leftSwipeIsTakenOnlyWhenNextExists() {
        assertTrue(journalSwipeAccepts(overSlop = -1f, canGoNext = true))
        // 今日・今月では外側（ドロワー）へ渡す。
        assertFalse(journalSwipeAccepts(overSlop = -1f, canGoNext = false))
    }
}
