package com.nostr.torinos.pin

import com.nostr.torinos.account.AccountSigner
import com.nostr.torinos.model.NostrEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest

/** docs/pinned-notes-design.md「自分のリスト」。 */
@OptIn(ExperimentalCoroutinesApi::class)
class PinnedNotesStoreTest {
    private val pubkey = "f".repeat(64)
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)
    private val c = "c".repeat(64)

    @Test
    fun pinAppliesToTheLatestListFromRelays() = runTest {
        val env = environment()
        env.transport.remote = pinList(100, listOf(a))
        env.start()

        // ほかの端末で b を固定した。
        env.transport.remote = pinList(200, listOf(a, b))
        val outcome = env.store.change(PinChange.Pin(c))

        assertEquals(PinChangeOutcome.Updated, outcome)
        assertEquals(listOf(a, b, c), parsePinnedNoteIds(env.transport.published.single().tags))
        assertEquals(listOf(a, b, c), env.store.pinnedIds.value)
    }

    @Test
    fun keepsContentAndUnknownTags() = runTest {
        val env = environment()
        env.transport.remote = pinList(100, listOf(a), extraTags = listOf(listOf("client", "other")), content = "encrypted")
        env.start()

        env.store.change(PinChange.Pin(b))

        val published = env.transport.published.single()
        assertEquals("encrypted", published.content)
        assertEquals(listOf(listOf("client", "other"), listOf("e", a), listOf("e", b)), published.tags)
        assertEquals(10001, published.kind)
        assertTrue(published.createdAt > 100)
    }

    @Test
    fun noRelayAnsweringMeansNoPublishAndTheViewGoesBack() = runTest {
        val env = environment()
        env.transport.remote = pinList(100, listOf(a))
        env.start()

        env.transport.answered = false
        val outcome = env.store.change(PinChange.Pin(b))

        assertEquals(PinChangeOutcome.Failed, outcome)
        assertEquals(emptyList(), env.transport.published)
        assertEquals(listOf(a), env.store.pinnedIds.value)
    }

    @Test
    fun emptyAnswerIsAnEmptyList() = runTest {
        val env = environment()
        env.start()

        assertEquals(PinChangeOutcome.Updated, env.store.change(PinChange.Pin(a)))
        assertEquals(listOf(listOf("e", a)), env.transport.published.single().tags)
    }

    @Test
    fun publishFailureRevertsTheView() = runTest {
        val env = environment()
        env.start()
        env.transport.accept = false

        assertEquals(PinChangeOutcome.Failed, env.store.change(PinChange.Pin(a)))
        assertEquals(emptyList(), env.store.pinnedIds.value)
    }

    @Test
    fun limitReachedDoesNotPublish() = runTest {
        val env = environment()
        val full = (1..MAX_PINNED_NOTES).map { it.toString().padStart(64, '0') }
        env.transport.remote = pinList(100, full)
        env.start()

        assertEquals(PinChangeOutcome.LimitReached, env.store.change(PinChange.Pin(a)))
        assertEquals(emptyList(), env.transport.published)
        assertEquals(full, env.store.pinnedIds.value)
    }

    @Test
    fun viewChangesBeforeTheRelayAnswers() = runTest {
        val env = environment()
        env.start()
        val gate = CompletableDeferred<Unit>()
        env.transport.fetchGate = gate

        val pending = async { env.store.change(PinChange.Pin(a)) }
        testScheduler.runCurrent()
        assertEquals(listOf(a), env.store.pinnedIds.value)
        assertEquals(setOf(a), env.store.pendingIds.value)

        gate.complete(Unit)
        assertEquals(PinChangeOutcome.Updated, pending.await())
        assertEquals(emptySet(), env.store.pendingIds.value)
    }

    @Test
    fun twoChangesAtOnceAreBothKept() = runTest {
        val env = environment()
        env.start()

        val first = async { env.store.change(PinChange.Pin(a)) }
        val second = async { env.store.change(PinChange.Pin(b)) }
        first.await()
        second.await()

        assertEquals(listOf(a, b), env.store.pinnedIds.value)
        assertEquals(listOf(a, b), parsePinnedNoteIds(env.transport.published.last().tags))
    }

    @Test
    fun savedListIsShownBeforeRelaysAnswer() = runTest {
        val storage = FakeStorage()
        storage.saved = pinList(100, listOf(a))
        val env = environment(storage)
        env.transport.fetchGate = CompletableDeferred()

        env.store.start()
        testScheduler.runCurrent()

        assertEquals(listOf(a), env.store.pinnedIds.value)
    }

    @Test
    fun successfulChangeIsSaved() = runTest {
        val env = environment()
        env.start()

        env.store.change(PinChange.Pin(a))

        assertEquals(listOf(a), parsePinnedNoteIds(env.storage.saved!!.tags))
    }

    @Test
    fun deletingAPinnedNoteUnpinsIt() = runTest {
        val env = environment()
        env.transport.remote = pinList(100, listOf(a, b))
        env.start()

        env.deletions.emit(b)
        testScheduler.runCurrent()

        assertEquals(listOf(a), parsePinnedNoteIds(env.transport.published.single().tags))
    }

    @Test
    fun deletingAnUnpinnedNoteSendsNothing() = runTest {
        val env = environment()
        env.transport.remote = pinList(100, listOf(a))
        env.start()

        env.deletions.emit(c)
        testScheduler.runCurrent()

        assertEquals(emptyList(), env.transport.published)
    }

    private class Environment(
        val scope: TestScope,
        val store: PinnedNotesStore,
        val transport: FakeTransport,
        val storage: FakeStorage,
        val deletions: MutableSharedFlow<String>,
    ) {
        fun start() {
            store.start()
            scope.testScheduler.runCurrent()
        }
    }

    private fun TestScope.environment(storage: FakeStorage = FakeStorage()): Environment {
        val transport = FakeTransport()
        val deletions = MutableSharedFlow<String>(extraBufferCapacity = 8)
        val store = PinnedNotesStore(
            pubkey = pubkey,
            signer = FakeSigner(pubkey),
            scope = backgroundScope,
            transport = transport,
            storage = storage,
            deletedEventIds = deletions,
            ensureActive = {},
            now = { 1_000_000L },
        )
        return Environment(this, store, transport, storage, deletions)
    }

    private fun pinList(
        createdAt: Long,
        ids: List<String>,
        extraTags: List<List<String>> = emptyList(),
        content: String = "",
    ) = NostrEvent("list-$createdAt", pubkey, createdAt, 10001, extraTags + ids.map { listOf("e", it) }, content, "sig")

    private class FakeTransport : PinnedNotesTransport {
        var remote: NostrEvent? = null
        var answered = true
        var accept = true
        var fetchGate: CompletableDeferred<Unit>? = null
        val published = mutableListOf<NostrEvent>()

        override suspend fun awaitRelaysLoaded() = Unit
        override suspend fun fetchLatest(pubkey: String): PinListFetch {
            fetchGate?.await()
            return if (answered) PinListFetch(remote, answered = true) else PinListFetch(null, answered = false)
        }
        override fun writableRelays(): List<String> = listOf("wss://a.example")
        override suspend fun publish(event: NostrEvent, relayUrls: Collection<String>): Set<String> {
            if (!accept) return emptySet()
            published += event
            remote = event
            return relayUrls.toSet()
        }
    }

    private class FakeStorage : PinnedNotesStorage {
        var saved: NostrEvent? = null
        override suspend fun load(pubkey: String): NostrEvent? = saved
        override suspend fun save(pubkey: String, event: NostrEvent) {
            saved = event
        }
    }

    private class FakeSigner(override val pubkey: String) : AccountSigner {
        private var counter = 0
        override suspend fun nip44Encrypt(plaintext: String, peerPubkey: String) = plaintext
        override suspend fun nip44Decrypt(content: String, peerPubkey: String) = content
        override suspend fun sign(content: String, kind: Int, tags: List<List<String>>, createdAt: Long?) =
            NostrEvent("signed-${counter++}", pubkey, createdAt ?: 0, kind, tags, content, "sig")
    }
}
