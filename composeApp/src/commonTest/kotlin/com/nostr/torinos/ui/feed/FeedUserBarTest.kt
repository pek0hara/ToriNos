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
        bar.togglePerson("a")
        bar.togglePerson("b")
        assertEquals(FollowingFilter.Person("b"), bar.filter)
        bar.togglePerson("b")
        assertEquals(FollowingFilter.All, bar.filter)

        // メニューから選んだお気に入りも、列の★で解除できる。
        bar.select(FollowingFilter.Favorites(fromMenu = true))
        bar.toggleFavorites()
        assertEquals(FollowingFilter.All, bar.filter)
    }

    @Test
    fun personChosenWithinFavoritesReturnsToFavorites() {
        val favorites = FollowingFilter.Favorites(fromMenu = true)
        val bar = FeedUserBarViewModel()
        bar.select(favorites)
        bar.togglePerson("a")
        bar.togglePerson("b")
        assertEquals(FollowingFilter.Person("b", within = favorites), bar.filter)
        assertEquals(favorites, bar.filter.favoritesScope)
        assertEquals(favorites, bar.filter.afterBarHidden())
        // お気に入りから外したら、お気に入り全員に戻る。最後の1人なら全員に戻る。
        assertEquals(favorites, bar.filter.normalized(listOf("a"), setOf("a", "b")))
        assertEquals(FollowingFilter.All, bar.filter.normalized(emptyList(), setOf("a", "b")))

        bar.togglePerson("b")
        assertEquals(favorites, bar.filter)
        bar.togglePerson("a")
        bar.toggleFavorites()
        assertEquals(favorites, bar.filter)
        bar.toggleFavorites()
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
    fun reorderingKeepsHiddenPeopleInPlace() {
        val lists = FeedUserLists(pinned = listOf("a", "hidden", "b", "c")).withFavorites(listOf("x", "y"))

        assertEquals(listOf("c", "hidden", "a", "b"), lists.withPinnedReordered(listOf("c", "a", "b")).pinned)
        assertEquals(listOf("y", "x"), lists.withFavoritesReordered(listOf("y", "x")).favorites)
        // 並べ替えの間に増えた人は残し、いなくなった人は戻さない。
        assertEquals(listOf("y", "x"), lists.withFavoritesReordered(listOf("y", "gone", "x")).favorites)
        assertEquals(listOf("x", "y"), lists.withFavoritesReordered(listOf("y")).favorites)
    }

    @Test
    fun seedKeepsOnlyPostsAndRepostsByTheSelectedPeople() {
        val state = FeedViewModel.UiState(
            events = listOf(note("1", "a", 30), note("2", "b", 20), note("3", "a", 10)),
            // 2 は a が、3 は c がリポストした。
            repostedByPubkeys = mapOf("2" to "a", "3" to "c"),
            newPostCount = 4,
            canLoadMore = true,
        )

        val seed = state.seedFor(setOf("a"))!!
        assertEquals(listOf("1", "2"), seed.events.map { it.id })
        assertEquals(0, seed.newPostCount)
        assertFalse(seed.canLoadMore)
        assertNull(state.seedFor(setOf("nobody")))
    }

    @Test
    fun seeingAPostInTheFullFeedClearsEveryoneUpToIt() {
        val seen = FeedUserSeen(since = 100)
        assertFalse(seen.isUnread("a", 100))
        assertEquals(true, seen.isUnread("a", 101))

        // 列は新しい順なので、印は必ず左から連続する。
        val latest = listOf("a" to 150L, "b" to 140L, "c" to 130L, "d" to 120L)
        val after = seen.withSeen(listOf(note("1", "b", 140)), people = null, now = 1_000)
        assertEquals(listOf(true, false, false, false), latest.map { (who, at) -> after.isUnread(who, at) })
        assertSame(after, after.withSeen(listOf(note("2", "d", 120)), people = null, now = 1_000))
    }

    @Test
    fun seeingANarrowedFeedClearsOnlyThosePeople() {
        val after = FeedUserSeen(since = 100).withSeen(listOf(note("1", "a", 150)), people = setOf("a", "b"), now = 1_000)
        assertFalse(after.isUnread("a", 150))
        assertFalse(after.isUnread("b", 140))
        assertEquals(true, after.isUnread("b", 151))
        assertEquals(true, after.isUnread("c", 110))

        // 全員のフィードで追い越したら、人ごとの記録は要らない。
        assertEquals(FeedUserSeen(200), after.withSeen(listOf(note("2", "z", 200)), people = null, now = 1_000))
    }

    @Test
    fun postFromTheFutureDoesNotHideLaterPostsByOthers() {
        val after = FeedUserSeen(since = 100).withSeen(listOf(note("1", "a", 9_999)), people = null, now = 200)
        assertFalse(after.isUnread("a", 9_999))
        assertFalse(after.isUnread("b", 200))
        assertEquals(true, after.isUnread("b", 201))
    }

    @Test
    fun seenIsRestoredIncludingPostsSeenBeforeLoading() = runTest {
        val storage = object : FeedUserSeenStorage {
            var saved: FeedUserSeen? = null
            var saves = 0
            override suspend fun load(ownPubkey: String) = saved
            override suspend fun save(ownPubkey: String, seen: FeedUserSeen) { saved = seen; saves++ }
        }
        var clock = 100L
        val store = FeedUserSeenStore("me", this, storage, now = { clock })
        store.markSeen(listOf(note("1", "a", 101)), setOf("a"))
        assertNull(store.seen.value)
        store.start()
        advanceUntilIdle()
        clock = 200
        store.markSeen(listOf(note("2", "b", 102)), setOf("b"))
        store.markSeen(listOf(note("3", "c", 103)), setOf("c"))
        advanceUntilIdle()
        assertEquals(2, storage.saves, "続けて見た分は1回で保存する")

        val reloaded = FeedUserSeenStore("me", this, storage, now = { 999 }).also { it.start() }
        advanceUntilIdle()
        assertEquals(FeedUserSeen(100, mapOf("a" to 101L, "b" to 102L, "c" to 103L)), reloaded.seen.value)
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
