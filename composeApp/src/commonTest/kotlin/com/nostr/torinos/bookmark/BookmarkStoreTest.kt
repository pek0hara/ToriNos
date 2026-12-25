package com.nostr.torinos.bookmark

import com.nostr.torinos.account.AccountSigner
import com.nostr.torinos.model.NostrEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest

/** docs/bookmark-design.md「自分のリスト」。 */
@OptIn(ExperimentalCoroutinesApi::class)
class BookmarkStoreTest {
    private val me = "f".repeat(64)
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)
    private val c = "c".repeat(64)
    private val default = BookmarkListKey.Default

    @Test
    fun addAppliesToTheLatestListFromRelays() = runTest {
        val env = environment()
        env.transport.put(defaultList(100, listOf(a)))
        env.start()

        // ほかの端末で b を足した。
        env.transport.put(defaultList(200, listOf(a, b)))
        assertEquals(BookmarkOutcome.Updated, env.store.change(default, BookmarkChange.Add(BookmarkRef.note(c))))

        val published = env.transport.published.single()
        assertEquals(KIND_BOOKMARKS, published.kind)
        assertEquals(listOf(listOf("e", a), listOf("e", b), listOf("e", c)), published.tags)
        assertEquals("", published.content) // 既定は公開（B4）
        assertTrue(published.createdAt > 200)
        assertEquals(setOf(default), env.store.membership.value[c])
    }

    @Test
    fun noAnswerMeansNoPublishAndTheViewGoesBack() = runTest {
        val env = environment()
        env.transport.put(defaultList(100, listOf(a)))
        env.start()

        env.transport.answered = false
        assertEquals(BookmarkOutcome.Failed, env.store.change(default, BookmarkChange.Add(BookmarkRef.note(b))))
        assertEquals(emptyList(), env.transport.published)
        assertNull(env.store.membership.value[b])
    }

    @Test
    fun unreadablePrivateContentIsNotOverwritten() = runTest {
        val env = environment()
        env.signer.failDecrypt = true
        env.transport.put(defaultList(100, listOf(a), content = "cipher"))
        env.start()

        assertEquals(BookmarkOutcome.Failed, env.store.change(default, BookmarkChange.Add(BookmarkRef.note(b))))
        assertEquals(emptyList(), env.transport.published)
        // 公開の項目は読めている
        assertEquals(setOf(default), env.store.membership.value[a])
    }

    @Test
    fun privateItemsStayPrivateAndContentIsKeptWhenUnchanged() = runTest {
        val env = environment()
        val privatePart = encodePrivateTags(listOf(listOf("e", b)))
        env.transport.put(defaultList(100, listOf(a), content = "enc:$privatePart"))
        env.start()

        env.store.change(default, BookmarkChange.Add(BookmarkRef.note(c)))
        val first = env.transport.published.single()
        assertEquals("enc:$privatePart", first.content)
        assertEquals(listOf(listOf("e", a), listOf("e", c)), first.tags)

        env.store.change(default, BookmarkChange.Remove(b))
        assertEquals("", env.transport.published.last().content)
    }

    @Test
    fun viewChangesBeforeTheRelayAnswers() = runTest {
        val env = environment()
        env.start()
        val gate = CompletableDeferred<Unit>()
        env.transport.fetchGate = gate

        val pending = async { env.store.change(default, BookmarkChange.Add(BookmarkRef.note(a))) }
        testScheduler.runCurrent()
        assertEquals(setOf(default), env.store.membership.value[a])
        assertEquals(setOf(a), env.store.pendingItemKeys.value)

        gate.complete(Unit)
        assertEquals(BookmarkOutcome.Updated, pending.await())
        assertEquals(emptySet(), env.store.pendingItemKeys.value)
    }

    @Test
    fun tapTogglesLikeAReaction() = runTest {
        val env = environment()
        env.transport.put(folder("f1", "技術", listOf(c), 100))
        env.start()
        val notices = mutableListOf<BookmarkNotice>()
        backgroundScope.launch { BookmarkNotices.results.collect { notices += it } }
        testScheduler.runCurrent()

        env.store.tap(BookmarkRef.note(a))
        testScheduler.runCurrent()
        assertEquals(setOf(default), env.store.membership.value[a])

        env.store.tap(BookmarkRef.note(a))
        testScheduler.runCurrent()
        assertNull(env.store.membership.value[a])

        // フォルダに入っているものも、タップで全部から外す。
        env.store.tap(BookmarkRef.note(c))
        testScheduler.runCurrent()
        assertNull(env.store.membership.value[c])

        // 成功したときは知らせを出さない（リアクションと同じ）。
        assertEquals(emptyList(), notices)
    }

    @Test
    fun tapWhileSendingIsIgnored() = runTest {
        val env = environment()
        env.start()
        val gate = CompletableDeferred<Unit>()
        env.transport.fetchGate = gate

        assertEquals(BookmarkTapAction.Add, env.store.tap(BookmarkRef.note(a)))
        testScheduler.runCurrent()
        // 送信中のもう一度は無視し、触覚も鳴らさないよう null を返す（docs/haptic-feedback-design.md H4）
        assertNull(env.store.tap(BookmarkRef.note(a)))
        testScheduler.runCurrent()
        assertEquals(setOf(default), env.store.membership.value[a])

        gate.complete(Unit)
        testScheduler.runCurrent()
        assertEquals(1, env.transport.published.size)
        assertEquals(setOf(default), env.store.membership.value[a])
    }

    @Test
    fun failureRevertsAndReportsLikeAReaction() = runTest {
        val env = environment()
        env.start()
        val notices = mutableListOf<BookmarkNotice>()
        backgroundScope.launch { BookmarkNotices.results.collect { notices += it } }
        testScheduler.runCurrent()

        env.transport.acceptKeys = emptySet()
        env.store.tap(BookmarkRef.note(a))
        testScheduler.runCurrent()

        assertNull(env.store.membership.value[a])
        assertEquals(listOf("ブックマークの保存に失敗しました"), notices.map { it.message })
        assertNull(notices.single().undo)
    }

    @Test
    fun createFolderPublishesTitleAndInitialItem() = runTest {
        val env = environment()
        env.start()

        val key = env.store.createFolder(listOf("技術", "Kotlin"), BookmarkRef.note(a))
        assertEquals(BookmarkListKey.folder("new0"), key)
        val published = env.transport.published.single()
        assertEquals(KIND_BOOKMARK_SETS, published.kind)
        assertEquals(listOf(listOf("d", "new0"), listOf("title", "技術/Kotlin"), listOf("e", a)), published.tags)

        assertNull(env.store.createFolder(listOf("a", "b", "c", "d")))
        assertNull(env.store.createFolder(listOf("a/b")))
    }

    @Test
    fun renameRewritesDescendantsAndReportsPartialFailure() = runTest {
        val env = environment()
        env.transport.put(folder("p", "技術", listOf(a), 100))
        env.transport.put(folder("k", "技術/Kotlin", listOf(b), 100))
        env.transport.put(folder("o", "あとで", listOf(c), 100))
        env.start()

        val outcome = env.store.renameFolder(listOf("技術"), listOf("開発"))
        assertEquals(BookmarkBulkOutcome(2, 2), outcome)
        val titles = env.transport.published.map { ev -> ev.tags.first { it[0] == "title" }[1] }.toSet()
        assertEquals(setOf("開発", "開発/Kotlin"), titles)

        // 3段を超える移動は断る
        env.transport.put(folder("deep", "開発/Kotlin/X", listOf(c), 300))
        env.store.refresh()
        assertNull(env.store.renameFolder(listOf("開発"), listOf("あとで", "開発")))

        env.transport.acceptKeys = setOf("p")
        assertEquals(1, env.store.renameFolder(listOf("開発"), listOf("技術"))!!.succeeded)
    }

    @Test
    fun deleteMovesItemsThenEmptiesAndSendsDeletion() = runTest {
        val env = environment()
        env.transport.put(folder("p", "技術", listOf(a), 100))
        env.transport.put(folder("k", "技術/Kotlin", listOf(b), 100))
        env.start()

        val outcome = env.store.deleteFolder(listOf("技術"), moveItemsTo = default)
        assertEquals(BookmarkBulkOutcome(2, 2), outcome)
        val moved = env.transport.published.first()
        assertEquals(KIND_BOOKMARKS, moved.kind)
        assertEquals(setOf(a, b), moved.tags.map { it[1] }.toSet())
        assertTrue(env.transport.published.any { it.kind == 5 && it.tags.any { t -> t == listOf("a", "30003:$me:p") } })
        assertTrue(env.transport.published.any { it.kind == KIND_BOOKMARK_SETS && it.tags == listOf(listOf("d", "k")) })
        assertEquals(listOf(default), env.store.lists.value!!.map { it.key })
    }

    @Test
    fun deleteDoesNotRemoveWhenMovingFails() = runTest {
        val env = environment()
        env.transport.put(folder("p", "技術", listOf(a), 100))
        env.start()

        env.transport.acceptKeys = emptySet()
        assertEquals(BookmarkBulkOutcome(1, 0), env.store.deleteFolder(listOf("技術"), moveItemsTo = default))
        assertTrue(env.transport.published.isEmpty())
        assertNotNull(env.store.lists.value!!.firstOrNull { it.key.d == "p" })
    }

    @Test
    fun setPrivateMovesItemsIntoContent() = runTest {
        val env = environment()
        env.transport.put(folder("p", "技術", listOf(a, b), 100))
        env.start()

        assertEquals(BookmarkOutcome.Updated, env.store.setPrivate(BookmarkListKey.folder("p"), true))
        val published = env.transport.published.single()
        assertEquals(listOf(listOf("d", "p"), listOf("title", "技術")), published.tags)
        assertEquals("enc:" + encodePrivateTags(listOf(listOf("e", a), listOf("e", b))), published.content)

        // 非公開のフォルダへ足したものは非公開に入る
        env.store.change(BookmarkListKey.folder("p"), BookmarkChange.Add(BookmarkRef.note(c)))
        assertTrue(env.transport.published.last().content.contains(c))
    }

    @Test
    fun savedListsAreShownBeforeRelaysAnswer() = runTest {
        val env = environment()
        env.storage.saved = StoredBookmarks(listOf(StoredBookmarkList(defaultList(100, listOf(a)))))
        env.transport.fetchGate = CompletableDeferred()

        env.store.start()
        testScheduler.runCurrent()

        assertEquals(setOf(default), env.store.membership.value[a])
    }

    // ---- 偽物 ----

    private class Environment(val scope: TestScope, val store: BookmarkStore, val transport: FakeTransport, val storage: FakeStorage, val signer: FakeSigner) {
        fun start() {
            store.start()
            scope.testScheduler.runCurrent()
        }
    }

    private fun TestScope.environment(): Environment {
        val transport = FakeTransport()
        val storage = FakeStorage()
        val signer = FakeSigner(me)
        var counter = 0
        val store = BookmarkStore(
            pubkey = me,
            signer = signer,
            scope = backgroundScope,
            transport = transport,
            storage = storage,
            ensureActive = {},
            now = { 1_000_000L },
            newFolderId = { "new${counter++}" },
        )
        return Environment(this, store, transport, storage, signer)
    }

    private fun defaultList(createdAt: Long, ids: List<String>, content: String = "") =
        NostrEvent("default-$createdAt", me, createdAt, KIND_BOOKMARKS, ids.map { listOf("e", it) }, content, "sig")

    private fun folder(d: String, title: String, ids: List<String>, createdAt: Long) =
        NostrEvent("set-$d-$createdAt", me, createdAt, KIND_BOOKMARK_SETS, listOf(listOf("d", d), listOf("title", title)) + ids.map { listOf("e", it) }, "", "sig")

    private class FakeTransport : BookmarkTransport {
        val remote = linkedMapOf<BookmarkListKey, NostrEvent>()
        var answered = true
        var fetchGate: CompletableDeferred<Unit>? = null

        /** null なら全部受け付ける。フォルダの d（未分類は ""）で絞る。 */
        var acceptKeys: Set<String>? = null
        val published = mutableListOf<NostrEvent>()

        fun put(event: NostrEvent) {
            remote[keyOf(event)] = event
        }

        override suspend fun awaitRelaysLoaded() = Unit
        override suspend fun fetchAll(pubkey: String): BookmarkFetch {
            fetchGate?.await()
            return if (answered) BookmarkFetch(remote.values.toList(), true) else BookmarkFetch(emptyList(), false)
        }
        override suspend fun fetchList(pubkey: String, key: BookmarkListKey): BookmarkFetch {
            fetchGate?.await()
            return if (answered) BookmarkFetch(listOfNotNull(remote[key]), true) else BookmarkFetch(emptyList(), false)
        }
        override fun writableRelays(): List<String> = listOf("wss://a.example")
        override suspend fun publish(event: NostrEvent, relayUrls: Collection<String>): Set<String> {
            val allowed = acceptKeys
            if (allowed != null && event.kind != 5 && keyOf(event).d.orEmpty() !in allowed) return emptySet()
            published += event
            if (event.kind != 5) put(event)
            return relayUrls.toSet()
        }
    }

    private class FakeStorage : BookmarkStorage {
        var saved: StoredBookmarks? = null
        override suspend fun load(pubkey: String): StoredBookmarks? = saved
        override suspend fun save(pubkey: String, value: StoredBookmarks) {
            saved = value
        }
    }

    private class FakeSigner(override val pubkey: String) : AccountSigner {
        private var counter = 0
        var failDecrypt = false
        override suspend fun nip44Encrypt(plaintext: String, peerPubkey: String) = "enc:$plaintext"
        override suspend fun nip44Decrypt(payload: String, peerPubkey: String): String {
            if (failDecrypt) error("broken")
            return payload.removePrefix("enc:")
        }
        override suspend fun sign(content: String, kind: Int, tags: List<List<String>>, createdAt: Long?) =
            NostrEvent("signed-${counter++}", pubkey, createdAt ?: 0, kind, tags, content, "sig")
    }
}
