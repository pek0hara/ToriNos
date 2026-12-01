package com.nostr.torinos.ui.profile

import com.nostr.torinos.model.NostrEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PinnedNotesHeaderContentTest {
    private fun note(id: String, content: String = "本文 $id") = NostrEvent(
        id = id,
        pubkey = "a".repeat(64),
        createdAt = 1_700_000_000L,
        kind = 1,
        tags = emptyList(),
        content = content,
        sig = "",
    )

    @Test
    fun nothingPinnedIsEmpty() {
        val content = pinnedNotesHeaderContent(PinnedNotesUiState(), expanded = false)
        assertTrue(content.isEmpty)
    }

    @Test
    fun collapsedShowsFirstAndCountsTheRest() {
        val state = PinnedNotesUiState(events = listOf(note("1"), note("2"), note("3")))
        val content = pinnedNotesHeaderContent(state, expanded = false)
        assertEquals(listOf("1"), content.shown.map { it.id })
        assertEquals(2, content.hiddenCount)
    }

    @Test
    fun expandedShowsAll() {
        val state = PinnedNotesUiState(events = listOf(note("1"), note("2"), note("3"), note("4"), note("5")))
        val content = pinnedNotesHeaderContent(state, expanded = true)
        assertEquals(5, content.shown.size)
        assertEquals(0, content.hiddenCount)
    }

    @Test
    fun singlePinHasNothingHidden() {
        val content = pinnedNotesHeaderContent(PinnedNotesUiState(events = listOf(note("1"))), expanded = false)
        assertEquals(1, content.shown.size)
        assertEquals(0, content.hiddenCount)
    }

    @Test
    fun unusableOnlyIsNotEmpty() {
        val content = pinnedNotesHeaderContent(PinnedNotesUiState(unusableIds = listOf("x", "y")), expanded = false)
        assertEquals(false, content.isEmpty)
        assertEquals(2, content.unusableCount)
        assertTrue(content.shown.isEmpty())
    }

    @Test
    fun previewJoinsLinesAndFallsBackWhenBodyIsOnlyMedia() {
        assertEquals("一行目 二行目", pinnedNotePreviewText(note("1", "一行目\n\n二行目")))
        assertEquals("本文のない投稿", pinnedNotePreviewText(note("1", "https://example.com/a.png")))
    }
}
