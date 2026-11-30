package com.nostr.torinos.pin

import com.nostr.torinos.model.NostrEvent
import kotlin.test.Test
import kotlin.test.assertEquals

/** docs/pinned-notes-design.md「プロフィール」。 */
class PinnedNotesResolutionTest {
    private val author = "f".repeat(64)
    private val other = "e".repeat(64)
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)
    private val c = "c".repeat(64)
    private val d = "d".repeat(64)

    private fun note(id: String, pubkey: String = author, kind: Int = 1) =
        NostrEvent(id, pubkey, 100, kind, emptyList(), "text", "sig")

    @Test
    fun keepsDisplayOrderAndOnlyTheAuthorsTextNotes() {
        val resolution = resolvePinnedNotes(
            displayIds = listOf(c, b, a, d),
            found = mapOf(a to note(a), b to note(b, pubkey = other), c to note(c), d to note(d, kind = 30023)),
            confirmedMissing = emptySet(),
            author = author,
        )

        assertEquals(listOf(c, a), resolution.events.map { it.id })
        assertEquals(listOf(b, d), resolution.unusableIds)
    }

    @Test
    fun onlyConfirmedMissingIdsAreUnusable() {
        val resolution = resolvePinnedNotes(
            displayIds = listOf(a, b, c),
            found = mapOf(a to note(a)),
            confirmedMissing = setOf(b),
            author = author,
        )

        // c は答えのないリレーがあっただけかもしれないので、読めないとは決めない。
        assertEquals(listOf(a), resolution.events.map { it.id })
        assertEquals(listOf(b), resolution.unusableIds)
    }
}
