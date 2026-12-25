package com.nostr.torinos.bookmark

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.network.EventByIdResult
import com.nostr.torinos.network.TargetFetchFailure
import com.nostr.torinos.network.TargetLoadState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest

/** docs/bookmark-design.md「ブックマークのタブ」「フォロー中」「項目の読み込み」。 */
class BookmarkViewTest {
    private val me = "f".repeat(64)
    private val alice = "1".repeat(64)
    private val bob = "2".repeat(64)
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)
    private val c = "c".repeat(64)

    private fun list(pubkey: String, kind: Int, tags: List<List<String>>, createdAt: Long = 100, content: String = "") =
        NostrEvent("$pubkey-$kind-${tags.hashCode()}-$createdAt", pubkey, createdAt, kind, tags, content, "sig")

    private fun lists(): List<BookmarkList> = listOf(
        list(me, KIND_BOOKMARKS, listOf(listOf("e", a))),
        list(me, KIND_BOOKMARK_SETS, listOf(listOf("d", "t"), listOf("title", "技術"), listOf("e", b))),
        list(me, KIND_BOOKMARK_SETS, listOf(listOf("d", "k"), listOf("title", "技術/Kotlin"), listOf("e", c), listOf("e", a))),
    ).map { parseBookmarkList(it, null) }

    @Test
    fun refsAndFoldersAtEachLocation() {
        val lists = lists()
        assertEquals(listOf(a), bookmarkRefsAt(lists, BookmarkLocation.Root).map { it.key })
        assertEquals(listOf(b), bookmarkRefsAt(lists, BookmarkLocation.Folder(listOf("技術"))).map { it.key })
        assertEquals(listOf(a, c), bookmarkRefsAt(lists, BookmarkLocation.Folder(listOf("技術", "Kotlin"))).map { it.key })
        assertEquals(setOf(a, b, c), bookmarkRefsAt(lists, BookmarkLocation.All).map { it.key }.toSet())
        assertEquals(listOf("技術"), bookmarkChildFolders(lists, BookmarkLocation.Root).map { it.name })
        assertEquals(listOf("Kotlin"), bookmarkChildFolders(lists, BookmarkLocation.Folder(listOf("技術"))).map { it.name })
        assertEquals(3, bookmarkFolderTree(lists).find(listOf("技術"))!!.totalItemCount())

        // 項目の無いフォルダ（人のリストなど）は、ほかの人のブックマークでは出さない。
        val withPeople = lists + parseBookmarkList(list(me, KIND_BOOKMARK_SETS, listOf(listOf("d", "p"), listOf("title", "公式"), listOf("p", alice))), null)
        assertEquals(listOf("公式", "技術"), bookmarkChildFolders(withPeople, BookmarkLocation.Root).map { it.name })
        assertEquals(listOf("技術"), bookmarkChildFolders(withPeople, BookmarkLocation.Root, includeEmpty = false).map { it.name })
    }

    @Test
    fun trailAndParent() {
        val here = BookmarkLocation.Folder(listOf("技術", "Kotlin"))
        assertEquals(
            listOf(BookmarkLocation.Root, BookmarkLocation.Folder(listOf("技術")), here),
            here.trail,
        )
        assertEquals(BookmarkLocation.Folder(listOf("技術")), here.parent)
        assertEquals(BookmarkLocation.Root, BookmarkLocation.All.parent)
        assertEquals(null, BookmarkLocation.Root.parent)
    }

    @Test
    fun removedItemsStayInPlaceAndNewOnesComeFirst() {
        val d = "d".repeat(64)
        val previous = listOf(BookmarkRef.note(a), BookmarkRef.note(b), BookmarkRef.note(c))
        // b を外し、d を足した。
        val current = listOf(BookmarkRef.note(d), BookmarkRef.note(a), BookmarkRef.note(c))
        assertEquals(listOf(d, a, b, c), retainRemovedBookmarks(previous, current).map { it.key })
        // 前の表示が無ければ今のまま。
        assertEquals(listOf(d, a, c), retainRemovedBookmarks(null, current).map { it.key })
    }

    @Test
    fun allIsSortedByCreatedAtWithUnknownLast() {
        val refs = listOf(BookmarkRef.note(a), BookmarkRef.note(b), BookmarkRef.note(c))
        val times = mapOf(a to 10L, c to 30L)
        assertEquals(listOf(c, a, b), sortAllByCreatedAt(refs) { times[it.key] }.map { it.key })
    }

    @Test
    fun allShowsOnePageAndKeepsEarlierBlocksInPlace() {
        val refs = (0 until 10).map { BookmarkRef.note(it.toString().repeat(64)) }
        val times = refs.mapIndexed { index, ref -> ref.key to index.toLong() }.toMap()
        fun shown(count: Int) = visibleAllRefs(refs, count, blockSize = 4) { times[it.key] }.map { times.getValue(it.key) }
        assertEquals(listOf(3L, 2L), shown(2))
        assertEquals(listOf(3L, 2L, 1L, 0L, 7L, 6L), shown(6))
        assertEquals(listOf(3L, 2L, 1L, 0L, 7L, 6L, 5L, 4L, 9L, 8L), shown(12))
        assertEquals(listOf(4, 4, 8), listOf(1, 4, 5).map { allFetchCount(it, blockSize = 4) })
    }

    @Test
    fun othersListsUsePublicItemsOnly() {
        val events = listOf(
            list(alice, KIND_BOOKMARKS, listOf(listOf("e", a)), content = "secret"),
            list(alice, KIND_BOOKMARKS, listOf(listOf("e", b)), createdAt = 50),
        )
        val parsed = publicBookmarkLists(events, alice).single()
        assertEquals(listOf(a), parsed.publicItems.map { it.key })
        assertEquals(emptyList(), parsed.privateItems)
    }

    @Test
    fun followedSummariesSkipEmptyMutedAndSortByUpdate() {
        val carol = "3".repeat(64)
        val events = listOf(
            list(alice, KIND_BOOKMARKS, listOf(listOf("e", a)), createdAt = 100),
            list(alice, KIND_BOOKMARK_SETS, listOf(listOf("d", "x"), listOf("title", "X"), listOf("e", a), listOf("e", b)), createdAt = 300),
            list(bob, KIND_BOOKMARKS, listOf(listOf("e", c)), createdAt = 200),
            list(carol, KIND_BOOKMARKS, emptyList(), content = "private only", createdAt = 400),
            list("9".repeat(64), KIND_BOOKMARKS, listOf(listOf("e", c)), createdAt = 500), // フォローしていない
        )
        val summaries = followedBookmarkSummaries(events, follows = setOf(alice, bob, carol), muted = emptySet())
        assertEquals(listOf(alice, bob), summaries.map { it.pubkey })
        assertEquals(UserBookmarkSummary(alice, folderCount = 1, itemCount = 2, updatedAt = 300), summaries.first())

        assertEquals(listOf(alice), followedBookmarkSummaries(events, setOf(alice, bob), muted = setOf(bob)).map { it.pubkey })
    }

    @Test
    fun loaderMarksMissingOnlyWhenEveryRelayAnswered() = runTest {
        val note = NostrEvent(a, alice, 10, 1, emptyList(), "hi", "sig")
        var missing: TargetLoadState = TargetLoadState.NotFoundInQueriedRelays
        val loader = BookmarkItemLoader(
            fetchNotes = NoteByIdFetcher { ids, _, onEvent ->
                if (a in ids) onEvent(note)
                EventByIdResult(missing)
            },
            fetchArticles = { _, _ -> true },
        )
        loader.load(listOf(BookmarkRef.note(a), BookmarkRef.note(b)))
        assertEquals(BookmarkItemState.Loaded(note), loader.states.value[a])
        assertEquals(BookmarkItemState.Missing, loader.states.value[b])

        missing = TargetLoadState.Unavailable(TargetFetchFailure.Incomplete)
        loader.load(listOf(BookmarkRef.note(c)))
        assertEquals(BookmarkItemState.Failed, loader.states.value[c])

        // 取れたもの・無いと分かったものは取り直さない。失敗したものは取り直せる。
        missing = TargetLoadState.NotFoundInQueriedRelays
        loader.load(listOf(BookmarkRef.note(b), BookmarkRef.note(c)))
        assertEquals(BookmarkItemState.Failed, loader.states.value[c])
        loader.retryFailed(listOf(BookmarkRef.note(c)))
        assertEquals(BookmarkItemState.Missing, loader.states.value[c])
    }

    @Test
    fun loaderAsksHintAndOwnerRelaysForWhatItCouldNotFind() = runTest {
        val note = NostrEvent(b, alice, 10, 1, emptyList(), "old", "sig")
        val asked = mutableListOf<Set<String>?>()
        val loader = BookmarkItemLoader(
            fetchNotes = NoteByIdFetcher { ids, relays, onEvent ->
                asked += relays
                if (relays != null && b in ids) onEvent(note)
                EventByIdResult(TargetLoadState.NotFoundInQueriedRelays)
            },
            fetchArticles = { _, _ -> true },
            extraRelays = { setOf("wss://owner.example") },
        )
        loader.load(listOf(BookmarkRef.Note(b, listOf("e", b, "wss://hint.example")), BookmarkRef.note(c)))
        assertEquals(listOf(null, setOf("wss://hint.example", "wss://owner.example")), asked)
        assertEquals(BookmarkItemState.Loaded(note), loader.states.value[b])
        assertEquals(BookmarkItemState.Missing, loader.states.value[c])
    }

    @Test
    fun loaderTakesTheNewestArticle() = runTest {
        val ref = BookmarkRef.article(alice, "post")
        val old = NostrEvent("old", alice, 10, KIND_LONG_FORM, listOf(listOf("d", "post")), "v1", "sig")
        val new = NostrEvent("new", alice, 20, KIND_LONG_FORM, listOf(listOf("d", "post")), "v2", "sig")
        val loader = BookmarkItemLoader(
            fetchNotes = NoteByIdFetcher { _, _, _ -> EventByIdResult(TargetLoadState.Idle) },
            fetchArticles = { _, onEvent ->
                onEvent(new)
                onEvent(old)
                true
            },
        )
        loader.load(listOf(ref))
        assertEquals(BookmarkItemState.Loaded(new), loader.states.value[ref.key])
    }

    @Test
    fun filtersAreSplitByAuthorCount() {
        val authors = (0 until 450).map { it.toString().padStart(64, '0') }
        val filters = bookmarkListFilters(authors)
        assertEquals(listOf(200, 200, 50), filters.map { it.authors!!.size })
        assertEquals(listOf(KIND_BOOKMARKS, KIND_BOOKMARK_SETS), filters.first().kinds)
    }
}
