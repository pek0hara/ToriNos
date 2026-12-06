package com.nostr.torinos.bookmark

import com.nostr.torinos.model.NostrEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** docs/bookmark-design.md「リストの読み書き」。 */
class BookmarksTest {
    private val me = "f".repeat(64)
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)
    private val c = "c".repeat(64)
    private val article = "30023:${"d".repeat(64)}:my-article"

    private fun event(kind: Int, tags: List<List<String>>, content: String = "", createdAt: Long = 100) =
        NostrEvent("id-$createdAt", me, createdAt, kind, tags, content, "sig")

    @Test
    fun readsNotesAndArticlesAndKeepsOtherTags() {
        val list = parseBookmarkList(
            event(
                KIND_BOOKMARKS,
                listOf(
                    listOf("e", a, "wss://hint"),
                    listOf("t", "nostr"),
                    listOf("a", article),
                    listOf("a", "30030:${"d".repeat(64)}:emoji"), // 記事でない a は項目にしない
                    listOf("e", "short"),
                    listOf("e", a), // 重複
                ),
            ),
            privatePlaintext = null,
        )
        assertEquals(listOf(a, article), list.publicItems.map { it.key })
        assertEquals(listOf("e", a, "wss://hint"), list.publicItems.first().tag)
        assertEquals(
            listOf(listOf("t", "nostr"), listOf("a", "30030:${"d".repeat(64)}:emoji"), listOf("e", "short")),
            list.otherTags,
        )
    }

    @Test
    fun readsPrivateItemsFromContent() {
        val plaintext = encodePrivateTags(listOf(listOf("e", b), listOf("r", "https://example.com")))
        val list = parseBookmarkList(event(KIND_BOOKMARKS, listOf(listOf("e", a)), content = "cipher"), plaintext)
        assertEquals(listOf(a), list.publicItems.map { it.key })
        assertEquals(listOf(b), list.privateItems.map { it.key })
        assertEquals(listOf(listOf("r", "https://example.com")), list.privateOtherTags)
        assertFalse(list.privateUnreadable)
        assertEquals(listOf(b, a), list.itemsNewestFirst.map { it.key })
    }

    @Test
    fun brokenPrivateContentIsUnreadable() {
        val list = parseBookmarkList(event(KIND_BOOKMARKS, emptyList(), content = "cipher"), privatePlaintext = "not json")
        assertTrue(list.privateUnreadable)
    }

    @Test
    fun roundTripKeepsTags() {
        val tags = listOf(listOf("d", "x1"), listOf("title", "技術/Kotlin"), listOf("client", "c"), listOf("e", a, "wss://r"), listOf("a", article))
        val list = parseBookmarkList(event(KIND_BOOKMARK_SETS, tags), null)
        assertEquals(BookmarkListKey.folder("x1"), list.key)
        assertEquals(listOf("技術", "Kotlin"), list.path)
        assertEquals(tags, bookmarkPublicTags(list))
    }

    @Test
    fun renamedPathReplacesTitle() {
        val list = parseBookmarkList(event(KIND_BOOKMARK_SETS, listOf(listOf("d", "x1"), listOf("e", a))), null)
        // title が無ければ d を名前にする
        assertEquals(listOf("x1"), list.path)
        assertEquals(
            listOf(listOf("d", "x1"), listOf("title", "A/B"), listOf("e", a)),
            bookmarkPublicTags(list.copy(path = listOf("A", "B"))),
        )
    }

    @Test
    fun folderPathSplitsAndCapsDepth() {
        assertEquals(listOf("技術", "Kotlin"), parseFolderPath(" 技術 / Kotlin "))
        assertEquals(listOf("a", "b"), parseFolderPath("a//b/"))
        assertEquals(listOf("a", "b", "c/d"), parseFolderPath("a/b/c/d"))
        assertEquals(emptyList(), parseFolderPath(null))
        assertEquals(listOf("全角／も名前"), parseFolderPath("全角／も名前"))
        assertFalse(isValidFolderName("a/b"))
        assertFalse(isValidFolderName(" "))
        assertTrue(isValidFolderName("a／b"))
    }

    @Test
    fun addGoesToTheEndOnTheListsSide() {
        val publicList = emptyBookmarkList(me, BookmarkListKey.Default).copy(publicItems = listOf(BookmarkRef.note(a)))
        val added = publicList.applyChange(BookmarkChange.Add(BookmarkRef.note(b)))!!
        assertEquals(listOf(a, b), added.publicItems.map { it.key })

        val privateList = emptyBookmarkList(me, BookmarkListKey.Default).copy(privateItems = listOf(BookmarkRef.note(a)))
        val addedPrivate = privateList.applyChange(BookmarkChange.Add(BookmarkRef.note(b)))!!
        assertEquals(listOf(a, b), addedPrivate.privateItems.map { it.key })
        assertEquals(emptyList(), addedPrivate.publicItems)
    }

    @Test
    fun alreadyThereIsUnchangedAndRemoveTakesBothSides() {
        val list = emptyBookmarkList(me, BookmarkListKey.Default).copy(
            publicItems = listOf(BookmarkRef.note(a)),
            privateItems = listOf(BookmarkRef.note(a), BookmarkRef.note(b)),
        )
        assertNull(list.applyChange(BookmarkChange.Add(BookmarkRef.note(a))))
        assertNull(list.applyChange(BookmarkChange.Remove(c)))
        val removed = list.applyChange(BookmarkChange.Remove(a))!!
        assertEquals(emptyList(), removed.publicItems)
        assertEquals(listOf(b), removed.privateItems.map { it.key })
    }

    @Test
    fun treeMakesVirtualParentsAndMergesSamePaths() {
        fun folder(d: String, title: String, vararg ids: String) =
            parseBookmarkList(event(KIND_BOOKMARK_SETS, listOf(listOf("d", d), listOf("title", title)) + ids.map { listOf("e", it) }), null)
        val tree = bookmarkFolderTree(
            listOf(
                folder("z", "技術/Kotlin", a),
                folder("y", "技術/Kotlin", b),
                folder("x", "あとで読む", c),
                parseBookmarkList(event(KIND_BOOKMARK_SETS, listOf(listOf("d", "deleted"))), null),
            ),
        )
        assertEquals(listOf("あとで読む", "技術"), tree.children.map { it.name })
        val tech = tree.find(listOf("技術"))!!
        assertTrue(tech.lists.isEmpty())
        assertNull(tech.primaryList)
        val kotlin = tree.find(listOf("技術", "Kotlin"))!!
        assertEquals("y", kotlin.primaryList?.key?.d)
        assertEquals(listOf(b, a), kotlin.itemsNewestFirst.map { it.key })
        assertEquals(2, tech.allLists.size)
    }

    @Test
    fun tapAddsOrRemovesLikeAReaction() {
        assertEquals(BookmarkTapAction.Add, bookmarkTapAction(emptySet()))
        assertEquals(BookmarkTapAction.Remove, bookmarkTapAction(setOf(BookmarkListKey.Default)))
        // フォルダに入っていても、タップは外す（リアクションの取り消しと同じ1タップ）。
        assertEquals(BookmarkTapAction.Remove, bookmarkTapAction(setOf(BookmarkListKey.folder("x"))))
        assertEquals(BookmarkTapAction.Remove, bookmarkTapAction(setOf(BookmarkListKey.Default, BookmarkListKey.folder("x"))))
    }
}
