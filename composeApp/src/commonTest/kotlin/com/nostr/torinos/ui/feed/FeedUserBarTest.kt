package com.nostr.torinos.ui.feed

import com.nostr.torinos.model.NostrEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

/** フォローフィードのユーザーの列（docs/feed-user-bar-design.md「テスト」）。 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class FeedUserBarTest {
    private fun note(id: String, author: String, at: Long) = NostrEvent(id, author, at, 1, emptyList(), "text", "sig")

    @Test
    fun ordersPinnedByChoiceThenOthersByLatestPost() {
        val order = feedUserBarOrder(
            pinned = listOf("c", "a"),
            latestPostAt = mapOf("a" to 40L, "b" to 10L, "d" to 30L, "own" to 50L),
            eligible = setOf("a", "b", "c", "d"),
        )

        assertEquals(FeedUserBarOrder(pinned = listOf("c", "a"), recent = listOf("d", "b")), order)
    }

    @Test
    fun hidesPinnedPersonWhoIsNoLongerEligible() {
        val order = feedUserBarOrder(listOf("a", "b"), mapOf("a" to 1L), eligible = setOf("b"))

        assertEquals(FeedUserBarOrder(listOf("b"), emptyList()), order)
    }

    @Test
    fun limitsRecentButKeepsTheSelectedPerson() {
        val latest = (1..5).associate { "p$it" to it.toLong() }

        assertEquals(listOf("p5", "p4"), feedUserBarOrder(emptyList(), latest, latest.keys, limit = 2).recent)
        assertEquals(listOf("p5", "p4", "p1"), feedUserBarOrder(emptyList(), latest, latest.keys, selected = "p1", limit = 2).recent)
        assertEquals(listOf("p5", "p4"), feedUserBarOrder(emptyList(), latest, latest.keys, selected = "p5", limit = 2).recent)
    }

    @Test
    fun keepsTheNewestPostTimePerPerson() {
        val first = mergeLatestPostAt(emptyMap(), listOf(note("1", "a", 10), note("2", "b", 20), note("3", "a", 5)))

        assertEquals(mapOf("a" to 10L, "b" to 20L), first)
        assertSame(first, mergeLatestPostAt(first, listOf(note("1", "a", 10))))
        assertEquals(30L, mergeLatestPostAt(first, listOf(note("4", "a", 30)))["a"])
    }

    @Test
    fun holdsTheShownOrderUntilReorderIsAllowed() {
        val bar = FeedUserBarViewModel()
        bar.updateRecent(listOf("a", "b"), allowReorder = true)

        bar.updateRecent(listOf("c", "b", "a"), allowReorder = false)
        assertEquals(listOf("a", "b", "c"), bar.shownRecent)

        bar.updateRecent(listOf("c", "b", "a"), allowReorder = true)
        assertEquals(listOf("c", "b", "a"), bar.shownRecent)
    }

    @Test
    fun selectingTheSameTargetAgainReturnsToEveryone() {
        val bar = FeedUserBarViewModel()
        bar.toggle(FollowingFilter.Person("a"))
        bar.toggle(FollowingFilter.Person("b"))
        assertEquals(FollowingFilter.Person("b"), bar.filter)
        bar.toggle(FollowingFilter.Person("b"))
        assertEquals(FollowingFilter.All, bar.filter)

        // メニューから選んだお気に入りも、列の★で解除できる。
        bar.select(FollowingFilter.Favorites(fromMenu = true))
        bar.toggle(FollowingFilter.Favorites(fromMenu = false))
        assertEquals(FollowingFilter.All, bar.filter)
    }

    @Test
    fun keepsThePersonListPositionOnlyForTheSamePerson() {
        val bar = FeedUserBarViewModel()
        bar.select(FollowingFilter.Person("a"))
        val state = bar.personListState
        bar.select(FollowingFilter.All)
        bar.select(FollowingFilter.Person("a"))
        assertSame(state, bar.personListState)
        bar.select(FollowingFilter.Person("b"))
        assertNotSame(state, bar.personListState)
    }

    @Test
    fun hidingTheBarKeepsOnlyFavoritesChosenFromTheMenu() {
        assertEquals(FollowingFilter.All, FollowingFilter.Person("a").afterBarHidden())
        assertEquals(FollowingFilter.All, FollowingFilter.Favorites(fromMenu = false).afterBarHidden())
        assertEquals(FollowingFilter.Favorites(true), FollowingFilter.Favorites(fromMenu = true).afterBarHidden())
    }

    @Test
    fun returnsToEveryoneWhenTheFilterHasNobodyLeft() {
        val favorites = FollowingFilter.Favorites(fromMenu = false)
        assertEquals(favorites, favorites.normalized(listOf("a"), setOf("a")))
        assertEquals(FollowingFilter.All, favorites.normalized(listOf("a"), setOf("b")))
        assertEquals(FollowingFilter.All, FollowingFilter.Person("a").normalized(emptyList(), setOf("b")))
    }

    @Test
    fun movesPinnedPersonPastHiddenOnes() {
        val lists = FeedUserLists(pinned = listOf("a", "hidden", "b", "c"))

        assertEquals(listOf("b", "hidden", "a", "c"), lists.withPinnedMoved("b", -1, listOf("a", "b", "c")).pinned)
        assertEquals(lists, lists.withPinnedMoved("a", -1, listOf("a", "b", "c")))
    }

    @Test
    fun savesPerAccountAndReloads() = runTest {
        val storage = FakeStorage()
        val store = FeedUserListStore("me", this, storage).also { it.start() }
        advanceUntilIdle()
        store.setFavorite("a", true)
        store.setPinned("b", true)
        advanceUntilIdle()

        val reloaded = FeedUserListStore("me", this, storage).also { it.start() }
        val other = FeedUserListStore("other", this, storage).also { it.start() }
        advanceUntilIdle()

        assertEquals(listOf("a"), reloaded.lists.value.favorites)
        assertEquals(listOf("b"), reloaded.lists.value.pinned)
        assertEquals(FeedUserLists(), other.lists.value)
    }

    @Test
    fun appliesEditsMadeBeforeLoadingToTheStoredValue() = runTest {
        val storage = FakeStorage(gate = CompletableDeferred())
        storage.saved["me"] = FeedUserListRecord(FeedUserLists().withFavorite("a", true))
        val store = FeedUserListStore("me", this, storage).also { it.start() }

        store.setFavorite("b", true)
        advanceUntilIdle()
        assertEquals(listOf("a"), storage.saved["me"]?.current?.favorites)

        storage.gate?.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("a", "b"), store.lists.value.favorites)
        assertEquals(listOf("a", "b"), storage.saved["me"]?.current?.favorites)
    }

    @Test
    fun doesNotOverwriteWhenLoadingFails() = runTest {
        val storage = FakeStorage(failLoad = true)
        val store = FeedUserListStore("me", this, storage).also { it.start() }
        store.setFavorite("a", true)
        advanceUntilIdle()

        assertNull(storage.saved["me"])
        assertFalse(store.lists.value.favorites.isEmpty())
    }

    private class FakeStorage(val gate: CompletableDeferred<Unit>? = null, val failLoad: Boolean = false) : FeedUserListStorage {
        val saved = mutableMapOf<String, FeedUserListRecord>()
        override suspend fun load(ownPubkey: String): FeedUserListRecord? {
            gate?.await()
            if (failLoad) error("broken")
            return saved[ownPubkey]
        }
        override suspend fun save(ownPubkey: String, record: FeedUserListRecord) { saved[ownPubkey] = record }
    }
}
