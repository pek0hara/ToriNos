package com.nostr.torinos.ui.feed

import com.nostr.torinos.account.AccountSigner
import com.nostr.torinos.account.SignerException
import com.nostr.torinos.model.NostrEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

/** お気に入りユーザーと固定の同期（docs/feed-user-bar-design.md「同期」）。 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class FeedUserListSyncTest {
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)
    private val c = "c".repeat(64)
    private val d = "d".repeat(64)
    private fun lists(favorites: List<String> = emptyList(), pinned: List<String> = emptyList()) =
        FeedUserLists(pinned = pinned).withFavorites(favorites)

    private fun TestScope.device(relay: FakeRelay, storage: FakeStorage = FakeStorage(), signer: FakeSigner = FakeSigner()) =
        FeedUserListStore("me", this, storage, signer, relay, now = { 1_000_000L }).also { it.start() }

    @Test
    fun mergesChangesFromBothSides() {
        val merged = mergeFeedUserLists(
            base = lists(listOf(a, b), pinned = listOf(a, b)),
            local = lists(listOf(b, c), pinned = listOf(b, a)),
            remote = lists(listOf(a, b, d), pinned = listOf(a)),
        )
        // この端末は a を外して c を足し、相手は d を足した。固定は、この端末が並べ替え、相手が b を外した。
        assertEquals(listOf(b, c, d), merged.favorites)
        assertEquals(listOf(a), merged.pinned)
    }

    @Test
    fun firstSyncKeepsEveryoneFromBothSides() {
        val merged = mergeFeedUserLists(FeedUserLists(), lists(listOf(a)), lists(listOf(b)))
        assertEquals(listOf(a, b), merged.favorites)
    }

    @Test
    fun tagsRoundTripAndIgnoreInvalidEntries() {
        val value = lists(listOf(a, b), pinned = listOf(b))
        assertTrue(value.sameContentAs(parseFeedUserTags(encodeFeedUserTags(value))!!))
        assertEquals(listOf(a), parseFeedUserTags("""[["p","$a"],["p","short"],["p"],"x",["p","$a"]]""")?.favorites)
        assertNull(parseFeedUserTags("not json"))
    }

    @Test
    fun readsTheValueSavedBeforeSyncExisted() {
        val saved = """{"lists":[{"id":"favorites","name":"お気に入り","pubkeys":["$a"]}],"pinned":["$b"]}"""
        val record = FeedUserListStorage.Local.decode(saved)!!
        assertTrue(lists(listOf(a), listOf(b)).sameContentAs(record.current))
        assertNull(record.synced)
        assertEquals(record, FeedUserListStorage.Local.decode(FeedUserListStorage.Local.encode(record)))
    }

    @Test
    fun secondDeviceReceivesAndBothEditsSurvive() = runTest {
        val relay = FakeRelay()
        val first = device(relay)
        advanceUntilIdle()
        assertEquals(0, relay.published.size, "空のリストは送らない")

        first.setFavorite(a, true)
        first.setPinned(b, true)
        advanceUntilIdle()
        assertEquals(1, relay.published.size, "続けた変更は1回で送る")
        val event = relay.published.single()
        assertEquals(listOf(listOf("d", FEED_USER_LIST_D_TAG)), event.tags)
        assertFalse(a in event.content, "だれを選んだかは平文で出さない")

        val second = device(relay)
        advanceUntilIdle()
        assertEquals(listOf(a), second.lists.value.favorites)
        assertEquals(listOf(b), second.lists.value.pinned)

        second.setFavorite(c, true)
        advanceUntilIdle()
        first.setFavorite(d, true)
        advanceUntilIdle()
        assertEquals(listOf(a, d, c), first.lists.value.favorites)
        second.sync()
        assertEquals(listOf(a, d, c), second.lists.value.favorites)
    }

    @Test
    fun keepsChangesAndRetriesWhenNoRelayAnswers() = runTest {
        val relay = FakeRelay().apply { answered = false }
        val storage = FakeStorage()
        val store = device(relay, storage)
        store.setFavorite(a, true)
        advanceUntilIdle()
        assertEquals(0, relay.published.size)
        assertTrue(store.syncFailed.value)
        assertEquals(listOf(a), storage.saved?.current?.favorites)

        relay.answered = true
        val restarted = device(relay, storage)
        advanceUntilIdle()
        assertEquals(1, relay.published.size)
        assertFalse(restarted.syncFailed.value)
    }

    @Test
    fun checksAgainBeforeFirstPublishWhenSomeRelaysDidNotAnswer() = runTest {
        val relay = FakeRelay()
        device(relay).setFavorite(a, true)
        advanceUntilIdle()

        relay.missNextFetches = 1
        val second = device(relay, FakeStorage(FeedUserListRecord(lists(listOf(b)))))
        advanceUntilIdle()
        assertEquals(listOf(b, a), second.lists.value.favorites)
    }

    @Test
    fun neverOverwritesAListItCannotRead() = runTest {
        val relay = FakeRelay()
        relay.stored = NostrEvent("e1", "me", 5, FEED_USER_LIST_KIND, emptyList(), "enc:broken", "sig")
        val store = device(relay)
        store.setFavorite(a, true)
        advanceUntilIdle()
        assertEquals(0, relay.published.size)
        assertTrue(store.syncFailed.value)

        val locked = device(relay, signer = FakeSigner(locked = true))
        locked.setFavorite(a, true)
        advanceUntilIdle()
        assertEquals(0, relay.published.size)
    }

    private class FakeStorage(var saved: FeedUserListRecord? = null) : FeedUserListStorage {
        override suspend fun load(ownPubkey: String) = saved
        override suspend fun save(ownPubkey: String, record: FeedUserListRecord) { saved = record }
    }

    private class FakeRelay : FeedUserListTransport {
        var stored: NostrEvent? = null
        var answered = true
        var missNextFetches = 0
        val published = mutableListOf<NostrEvent>()
        override suspend fun awaitRelaysLoaded() = Unit
        override suspend fun fetchLatest(pubkey: String): FeedUserListFetch = when {
            !answered -> FeedUserListFetch(null, answered = false, complete = false)
            missNextFetches > 0 -> { missNextFetches--; FeedUserListFetch(null, answered = true, complete = false) }
            else -> FeedUserListFetch(stored, answered = true, complete = true)
        }
        override fun writableRelays() = listOf("wss://relay.example")
        override suspend fun publish(event: NostrEvent, relayUrls: List<String>): Set<String> {
            published += event
            stored = event
            return relayUrls.toSet()
        }
    }

    private class FakeSigner(private val locked: Boolean = false) : AccountSigner {
        override val pubkey = "me"
        override suspend fun sign(content: String, kind: Int, tags: List<List<String>>, createdAt: Long?) =
            NostrEvent("id$createdAt", pubkey, createdAt ?: 0, kind, tags, content, "sig")
        override suspend fun nip44Encrypt(plaintext: String, peerPubkey: String): String {
            if (locked) throw SignerException.Locked()
            return "enc:" + plaintext.map { it + 1 }.joinToString("")
        }
        override suspend fun nip44Decrypt(payload: String, peerPubkey: String): String {
            if (locked) throw SignerException.Locked()
            return payload.removePrefix("enc:").map { it - 1 }.joinToString("")
        }
    }
}
