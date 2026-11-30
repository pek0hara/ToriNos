package com.nostr.torinos.emoji

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

/** docs/emoji-picker-sheet-update-design.md E5・E6。 */
class UnicodeFavoritesTest {
    private val cat = CustomEmoji("cat", "https://example.com/cat.png")

    @Test
    fun toggleAddsInOrderAndRemoves() {
        val added = EmojiPreferences()
            .toggleUnicodeFavorite("👍")
            .toggleUnicodeFavorite(" 🎉 ")

        assertEquals(listOf("👍", "🎉"), added.unicodeFavorites)
        assertTrue(added.isUnicodeFavorite("🎉"))

        val removed = added.toggleUnicodeFavorite("👍")
        assertEquals(listOf("🎉"), removed.unicodeFavorites)
        assertFalse(removed.isUnicodeFavorite("👍"))
    }

    @Test
    fun blankIsIgnored() {
        val preferences = EmojiPreferences()

        assertSame(preferences, preferences.toggleUnicodeFavorite("  "))
    }

    @Test
    fun unicodeFavoritesAreNotSynced() {
        val synced = EmojiPreferences().toggleFavorite(cat).let { it.markSynced(it.revision) }

        val changed = synced.toggleUnicodeFavorite("👍")

        assertEquals(synced.revision, changed.revision)
        assertFalse(changed.hasUnsyncedChanges)
    }

    @Test
    fun remoteSyncKeepsUnicodeFavorites() {
        val local = EmojiPreferences().toggleUnicodeFavorite("👍")

        val applied = local.applyRemote(listOf(cat), emptyList(), emptySet())

        assertEquals(listOf("👍"), applied.unicodeFavorites)
        assertEquals(listOf(cat), applied.favorites)
    }

    @Test
    fun savedAndLoaded() = runTest {
        val store = FakeStore()
        val storage = EmojiPreferencesStorage(store)
        val preferences = EmojiPreferences().toggleFavorite(cat).toggleUnicodeFavorite("👍").toggleUnicodeFavorite("🎉")

        storage.save("f".repeat(64), preferences)

        assertEquals(listOf("👍", "🎉"), storage.load("f".repeat(64)).unicodeFavorites)
    }

    @Test
    fun oldDataWithoutUnicodeFavoritesLoads() = runTest {
        val store = FakeStore()
        store.values["emoji_preferences_v2_${"f".repeat(64)}"] = """{"version":2}"""

        assertEquals(emptyList(), EmojiPreferencesStorage(store).load("f".repeat(64)).unicodeFavorites)
    }

    private class FakeStore : EmojiKeyValueStore {
        val values = mutableMapOf<String, String>()
        override suspend fun get(key: String): String? = values[key]
        override suspend fun put(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }
}
