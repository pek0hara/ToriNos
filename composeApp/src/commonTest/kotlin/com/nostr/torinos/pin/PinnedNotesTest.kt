package com.nostr.torinos.pin

import kotlin.test.Test
import kotlin.test.assertEquals

/** docs/pinned-notes-design.md「kind 10001 の読み書き」。 */
class PinnedNotesTest {
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)
    private val c = "c".repeat(64)

    private fun id(n: Int) = n.toString(16).padStart(64, '0')

    @Test
    fun parsesEventIdsInOrderSkippingDuplicatesAndBrokenIds() {
        val ids = parsePinnedNoteIds(
            listOf(
                listOf("e", a, "wss://relay.example"),
                listOf("t", "nostr"),
                listOf("e", "not-an-id"),
                listOf("e", b),
                listOf("e", a),
                listOf("e", "A".repeat(64)),
                listOf("e"),
                listOf("a", "30023:$c:article"),
            ),
        )

        assertEquals(listOf(a, b), ids)
    }

    @Test
    fun buildReplacesOnlyEventTagsAndKeepsOthersAndHints() {
        val tags = buildPinnedNoteTags(
            previousTags = listOf(
                listOf("e", a, "wss://relay.example"),
                listOf("client", "other"),
                listOf("e", b),
                listOf("a", "30023:$c:article"),
            ),
            ids = listOf(a, c),
        )

        assertEquals(
            listOf(
                listOf("client", "other"),
                listOf("a", "30023:$c:article"),
                listOf("e", a, "wss://relay.example"),
                listOf("e", c),
            ),
            tags,
        )
    }

    @Test
    fun pinAppendsToTheEnd() {
        assertEquals(PinChangeResult.Updated(listOf(a, b, c)), listOf(a, b).applyPinChange(PinChange.Pin(c)))
    }

    @Test
    fun pinningTwiceIsUnchanged() {
        assertEquals(PinChangeResult.Unchanged, listOf(a, b).applyPinChange(PinChange.Pin(a)))
    }

    @Test
    fun unpinRemovesOneOrMany() {
        assertEquals(PinChangeResult.Updated(listOf(b)), listOf(a, b, c).applyPinChange(PinChange.Unpin(setOf(a, c))))
        assertEquals(PinChangeResult.Unchanged, listOf(a).applyPinChange(PinChange.Unpin(setOf(b))))
    }

    @Test
    fun pinStopsAtTheLimitButUnpinStillWorks() {
        val full = (1..MAX_PINNED_NOTES).map(::id)

        assertEquals(PinChangeResult.LimitReached, full.applyPinChange(PinChange.Pin(a)))
        assertEquals(PinChangeResult.Updated(full.drop(1)), full.applyPinChange(PinChange.Unpin(setOf(id(1)))))
    }

    @Test
    fun alreadyPinnedIsUnchangedEvenWhenFull() {
        val full = (1..MAX_PINNED_NOTES).map(::id)

        assertEquals(PinChangeResult.Unchanged, full.applyPinChange(PinChange.Pin(id(3))))
    }

    @Test
    fun listOverTheLimitFromOtherClientsCanStillBeUnpinned() {
        val many = (1..8).map(::id)

        assertEquals(PinChangeResult.LimitReached, many.applyPinChange(PinChange.Pin(a)))
        assertEquals(PinChangeResult.Updated(many - id(2)), many.applyPinChange(PinChange.Unpin(setOf(id(2)))))
    }

    @Test
    fun displayOrderIsNewestPinFirstUpToTheLimit() {
        val many = (1..8).map(::id)

        assertEquals(listOf(id(8), id(7), id(6), id(5), id(4)), pinnedNotesForDisplay(many))
        assertEquals(listOf(b, a), pinnedNotesForDisplay(listOf(a, b)))
    }
}
