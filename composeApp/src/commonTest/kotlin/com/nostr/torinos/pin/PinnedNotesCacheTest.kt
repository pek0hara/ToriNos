package com.nostr.torinos.pin

import com.nostr.torinos.model.NostrEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest

/** 固定した投稿のキャッシュ（docs/pinned-notes-design.md「キャッシュ」）。 */
class PinnedNotesCacheTest {
    private fun pk(n: Int) = n.toString(16).padStart(64, '0')
    private fun note(id: String, author: String) = NostrEvent(id, author, 100, 1, emptyList(), "text", "sig")
    private fun entry(author: String) = CachedPinnedNotes(ids = listOf("a".repeat(64)), events = listOf(note("a".repeat(64), author)))

    @Test
    fun roundTrips() = runTest {
        val store = FakeStore()
        val cache = PinnedNotesCache(store)

        cache.save(pk(1), entry(pk(1)))

        assertEquals(entry(pk(1)), PinnedNotesCache(store).load(pk(1)))
    }

    @Test
    fun keepsOnlyTheMostRecentlySavedPeople() = runTest {
        val cache = PinnedNotesCache(FakeStore(), maxPeople = 3)

        (1..4).forEach { cache.save(pk(it), entry(pk(it))) }

        assertNull(cache.load(pk(1)))
        assertNotNull(cache.load(pk(2)))
        assertNotNull(cache.load(pk(4)))
    }

    @Test
    fun savingAgainMovesThePersonToTheFront() = runTest {
        val cache = PinnedNotesCache(FakeStore(), maxPeople = 3)
        (1..3).forEach { cache.save(pk(it), entry(pk(it))) }

        cache.save(pk(1), entry(pk(1)))
        cache.save(pk(4), entry(pk(4)))

        assertNotNull(cache.load(pk(1)))
        assertNull(cache.load(pk(2)))
    }

    @Test
    fun ownAccountIsNeverEvicted() = runTest {
        val cache = PinnedNotesCache(FakeStore(), maxPeople = 2)

        cache.save(pk(1), entry(pk(1)), keep = true)
        (2..5).forEach { cache.save(pk(it), entry(pk(it))) }

        assertNotNull(cache.load(pk(1)))
        assertNull(cache.load(pk(3)))
        assertNotNull(cache.load(pk(5)))
    }

    @Test
    fun brokenDataLoadsAsNothing() = runTest {
        val store = FakeStore()
        store.values["pinned_notes_cache_v1_${pk(1)}"] = "{broken"

        assertNull(PinnedNotesCache(store).load(pk(1)))
    }

    @Test
    fun keepsOnlyTheAuthorsEventsForTheListedIds() {
        val author = pk(1)
        val a = "a".repeat(64)
        val b = "b".repeat(64)
        val c = "c".repeat(64)

        val entry = cachedPinnedNotesOf(
            ids = listOf(a, b),
            found = mapOf(a to note(a, author), b to note(b, pk(2)), c to note(c, author)),
            author = author,
        )

        assertEquals(listOf(a, b), entry.ids)
        assertEquals(listOf(a), entry.events.map { it.id })
    }

    private class FakeStore : PinKeyValueStore {
        val values = mutableMapOf<String, String>()
        override suspend fun get(key: String): String? = values[key]
        override suspend fun put(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }
}
