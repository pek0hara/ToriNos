package com.nostr.torinos.ui.post

import androidx.compose.runtime.mutableStateOf
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class JournalChromeStateTest {
    private fun newState() = JournalChromeState(
        calendarCollapsedState = mutableStateOf(true),
        collapsedByScrollState = mutableStateOf(false),
        showKindFilterState = mutableStateOf(true),
        showMemberBarState = mutableStateOf(false),
    )

    @Test
    fun openedStateKeepsFilterAndFooterVisibleWithCollapsedCalendar() {
        val chrome = newState()
        assertTrue(chrome.calendarCollapsed)
        assertTrue(chrome.isCalendarVisible)
        assertFalse(chrome.footerHidden)
        assertTrue(chrome.isKindFilterVisible)
        assertFalse(chrome.isMemberBarVisible)
    }

    @Test
    fun collapsingByScrollHidesFooterFilterAndMemberBar() {
        val chrome = newState()
        chrome.toggleMemberBar()
        chrome.collapseByScroll(true)
        assertTrue(chrome.footerHidden)
        assertFalse(chrome.isCalendarVisible)
        assertFalse(chrome.isKindFilterVisible)
        assertFalse(chrome.isMemberBarVisible)

        chrome.collapseByScroll(false)
        assertFalse(chrome.calendarCollapsed)
        assertTrue(chrome.isCalendarVisible)
        assertTrue(chrome.isKindFilterVisible)
        assertTrue(chrome.isMemberBarVisible)
    }

    @Test
    fun togglingWhileHiddenByScrollShowsItAndKeepsCalendarCollapsed() {
        val chrome = newState()
        chrome.collapseByScroll(true)
        chrome.toggleKindFilter()
        assertTrue(chrome.isKindFilterVisible)
        assertFalse(chrome.footerHidden)
        assertTrue(chrome.calendarCollapsed)
    }

    @Test
    fun togglingVisibleFilterClosesIt() {
        val chrome = newState()
        chrome.toggleKindFilter()
        assertFalse(chrome.isKindFilterVisible)
        chrome.toggleMemberBar()
        assertTrue(chrome.isMemberBarVisible)
        chrome.toggleMemberBar()
        assertFalse(chrome.isMemberBarVisible)
    }

    @Test
    fun showingHiddenChromeKeepsTheCalendarCollapsed() {
        // プロフィールでヘッダーを広げたとき: チップと週の行を出すが、月全体には広げない。
        val chrome = newState()
        chrome.collapseByScroll(true)
        chrome.showHiddenByScroll()
        assertTrue(chrome.calendarCollapsed)
        assertTrue(chrome.isCalendarVisible)
        assertFalse(chrome.footerHidden)
        assertTrue(chrome.isKindFilterVisible)
    }
}
