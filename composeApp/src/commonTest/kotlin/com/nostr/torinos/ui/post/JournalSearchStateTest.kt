package com.nostr.torinos.ui.post

import com.nostr.torinos.journal.JournalTimeline
import com.nostr.torinos.journal.OTHER
import com.nostr.torinos.journal.OWNER
import com.nostr.torinos.journal.activity
import com.nostr.torinos.journal.epochOf
import com.nostr.torinos.journal.event
import com.nostr.torinos.journal.hexId
import com.nostr.torinos.journal.reaction
import com.nostr.torinos.journal.JournalActivityKind
import com.nostr.torinos.model.NostrProfile
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class JournalSearchStateTest {
    private val sep15 = LocalDate(2026, 9, 15)
    private val timeline = JournalTimeline.Empty.upsert(
        listOf(
            activity(event("aug", 1, createdAt = epochOf(LocalDate(2026, 8, 3)), content = "カレー")),
            activity(event("sep1", 1, createdAt = epochOf(sep15, hour = 8), content = "カレー")),
            activity(event("sep2", 1, createdAt = epochOf(sep15, hour = 9), content = "うどん")),
        ),
    )
    private val base = JournalState(
        isSelf = true,
        members = listOf(OWNER),
        today = sep15,
        selectedMonth = LocalDate(2026, 9, 1),
        selectedDate = sep15,
        timeline = timeline,
    ).withDerived()

    @Test
    fun searchListsEveryLoadedMatchNewestFirstRegardlessOfTheSelectedDay() {
        val state = base.copy(searchQuery = "カレー").withDerived()
        assertTrue(state.isSearching)
        assertEquals(listOf("sep1", "aug"), state.visibleEntries.map { it.event.id })
    }

    @Test
    fun clearingTheQueryRestoresTheDayList() {
        val searched = base.copy(searchQuery = "カレー").withDerived()
        val cleared = searched.copy(searchQuery = "  ").withDerived()
        assertFalse(cleared.isSearching)
        assertEquals(listOf("sep2", "sep1"), cleared.visibleEntries.map { it.event.id })
    }

    @Test
    fun kindChipsCountTheMatches() {
        val state = base.copy(searchQuery = "カレー").withDerived()
        assertEquals(2, state.kindCounts[JournalActivityKind.Post])
    }

    @Test
    fun queryChangeRebuildsAndLateReferencesRebuildOnlyWhileSearching() {
        assertTrue(needsDerivedUpdate(base, base.copy(searchQuery = "x")))
        val profiles = mapOf(OTHER to NostrProfile(name = "o"))
        assertFalse(needsDerivedUpdate(base, base.copy(profiles = profiles)))
        val searching = base.copy(searchQuery = "x")
        assertTrue(needsDerivedUpdate(searching, searching.copy(profiles = profiles)))
        assertTrue(needsDerivedUpdate(searching, searching.copy(referencedEvents = mapOf("r" to event("r", 1)))))
    }

    @Test
    fun likedNoteArrivingLaterIsFound() {
        val target = event(hexId(1), 1, pubkey = OTHER, content = "ねこ")
        val withLike = base.copy(
            timeline = timeline.upsert(listOf(activity(reaction("like", targetId = hexId(1), pubkey = OWNER, targetAuthor = OTHER)))),
            kinds = setOf(JournalActivityKind.Like),
            searchQuery = "ねこ",
        ).withDerived()
        assertEquals(emptyList(), withLike.visibleEntries)
        val arrived = withLike.copy(referencedEvents = mapOf(target.id to target)).withDerived()
        assertEquals(listOf("like"), arrived.visibleEntries.map { it.event.id })
    }

    private fun days(from: LocalDate, to: LocalDate): Set<LocalDate> =
        generateSequence(from) { it.plus(1, DateTimeUnit.DAY) }.takeWhile { it <= to }.toSet()

    @Test
    fun rangeLabelNamesTheFirstDayOfTheRunEndingToday() {
        val today = LocalDate(2026, 12, 2)
        assertEquals("9/23以降", journalSearchRangeLabel(today, days(LocalDate(2026, 9, 23), today)))
    }

    @Test
    fun rangeLabelAddsTheYearOutsideThisYear() {
        val today = LocalDate(2026, 1, 5)
        assertEquals("2025/12/10以降", journalSearchRangeLabel(today, days(LocalDate(2025, 12, 10), today)))
    }

    @Test
    fun rangeLabelFallsBackToTheDayCountWhenLoadedDaysAreNotContiguous() {
        val today = LocalDate(2026, 12, 2)
        val covered = days(LocalDate(2026, 11, 1), today) + days(LocalDate(2026, 3, 1), LocalDate(2026, 3, 3))
        assertEquals("読み込んだ${covered.size}日分", journalSearchRangeLabel(today, covered))
    }

    @Test
    fun rangeLabelFallsBackWhenTodayIsNotLoaded() {
        val today = LocalDate(2026, 12, 2)
        assertEquals("読み込んだ2日分", journalSearchRangeLabel(today, days(LocalDate(2026, 11, 29), LocalDate(2026, 11, 30))))
        assertEquals("読み込んだ0日分", journalSearchRangeLabel(today, emptySet()))
    }
}
