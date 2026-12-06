package com.nostr.torinos.network

import com.nostr.torinos.account.AccountSigner
import com.nostr.torinos.model.NostrEvent
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UploadServerRepositoryTest {
    private val pubkey = "2".repeat(64)
    private val blossomA = UploadServer("https://a.example", UploadServerType.Blossom)
    private val blossomB = UploadServer("https://b.example", UploadServerType.Blossom)

    private val signer = object : AccountSigner {
        override val pubkey: String = this@UploadServerRepositoryTest.pubkey
        override suspend fun nip44Encrypt(plaintext: String, peerPubkey: String): String = plaintext
        override suspend fun nip44Decrypt(payload: String, peerPubkey: String): String = payload
        override suspend fun sign(content: String, kind: Int, tags: List<List<String>>, createdAt: Long?) =
            NostrEvent("1".repeat(64), pubkey, createdAt ?: 1000L, kind, tags, content, "3".repeat(128))
    }

    private fun event(kind: Int, createdAt: Long, tags: List<List<String>>, content: String = "") =
        NostrEvent("9".repeat(64), pubkey, createdAt, kind, tags, content, "3".repeat(128))

    private class Fixture(var lists: MutableMap<Int, LatestListResult>) {
        val storage = mutableMapOf<String, String?>()
        val published = mutableListOf<NostrEvent>()
        val repository = UploadServerRepository(
            readStored = { storage[it] },
            writeStored = { k, v -> storage[k] = v },
            fetchLatest = { _, kind -> lists[kind] ?: LatestListResult(answered = true, event = null) },
            publish = { published += it },
            now = { 500L },
        )
    }

    @Test
    fun addingKeepsOtherTagsContentAndAdvancesCreatedAt() = runTest {
        val existing = event(
            BLOSSOM_SERVER_LIST_KIND,
            createdAt = 900L,
            tags = listOf(listOf("server", blossomA.url), listOf("client", "other")),
            content = "keep",
        )
        val f = Fixture(mutableMapOf(BLOSSOM_SERVER_LIST_KIND to LatestListResult(true, existing)))

        f.repository.addServer(signer, blossomB)

        val sent = f.published.single()
        assertEquals(BLOSSOM_SERVER_LIST_KIND, sent.kind)
        assertEquals(
            listOf(listOf("server", blossomA.url), listOf("server", blossomB.url), listOf("client", "other")),
            sent.tags,
        )
        assertEquals("keep", sent.content)
        assertEquals(901L, sent.createdAt)
        assertEquals(listOf(blossomA.url, blossomB.url), f.repository.current(pubkey).blossom)
    }

    @Test
    fun stopsWhenNoRelayAnswered() = runTest {
        val f = Fixture(mutableMapOf(BLOSSOM_SERVER_LIST_KIND to LatestListResult(answered = false, event = null)))
        assertFailsWith<IllegalStateException> { f.repository.addServer(signer, blossomA) }
        assertTrue(f.published.isEmpty())
        assertEquals(emptyList(), f.repository.current(pubkey).blossom)
    }

    @Test
    fun createsListWhenRelaysAnsweredThatThereIsNone() = runTest {
        val f = Fixture(mutableMapOf())
        f.repository.addServer(signer, UploadServer("https://nip96.example", UploadServerType.Nip96))
        val sent = f.published.single()
        assertEquals(NIP96_SERVER_LIST_KIND, sent.kind)
        assertEquals(listOf(listOf("server", "https://nip96.example")), sent.tags)
        assertEquals(500L, sent.createdAt)
    }

    @Test
    fun choosingListedServerMovesItFirst() = runTest {
        val existing = event(
            BLOSSOM_SERVER_LIST_KIND,
            createdAt = 100L,
            tags = listOf(listOf("server", blossomA.url), listOf("server", blossomB.url)),
        )
        val f = Fixture(mutableMapOf(BLOSSOM_SERVER_LIST_KIND to LatestListResult(true, existing)))
        f.repository.refresh(pubkey)

        f.repository.setMain(signer, blossomB)

        assertEquals(
            listOf(listOf("server", blossomB.url), listOf("server", blossomA.url)),
            f.published.single().tags,
        )
        assertEquals(blossomB, f.repository.current(pubkey).preferences.main)
    }

    @Test
    fun choosingBuiltinServerChangesOnlyThisDevice() = runTest {
        val f = Fixture(mutableMapOf())
        f.repository.setMain(signer, YABUME_UPLOAD_SERVER)
        assertTrue(f.published.isEmpty())
        assertEquals(YABUME_UPLOAD_SERVER, f.repository.current(pubkey).preferences.main)
    }

    @Test
    fun removingSelectedServerResetsSelection() = runTest {
        val existing = event(BLOSSOM_SERVER_LIST_KIND, 100L, listOf(listOf("server", blossomA.url), listOf("server", blossomB.url)))
        val f = Fixture(mutableMapOf(BLOSSOM_SERVER_LIST_KIND to LatestListResult(true, existing)))
        f.repository.refresh(pubkey)
        f.repository.setMain(signer, blossomA)
        f.repository.setBackup(pubkey, blossomB)

        f.repository.removeServer(signer, blossomA)

        val config = f.repository.current(pubkey)
        assertEquals(listOf(blossomB.url), config.blossom)
        assertNull(config.preferences.main)
        assertEquals(blossomB, config.preferences.backup)
        assertEquals(listOf(NOSTR_BUILD_UPLOAD_SERVER, blossomB), uploadPlan(config.available, config.preferences))
    }

    @Test
    fun refreshKeepsCachedListWhenNoRelayAnswered() = runTest {
        val existing = event(BLOSSOM_SERVER_LIST_KIND, 100L, listOf(listOf("server", blossomA.url)))
        val f = Fixture(mutableMapOf(BLOSSOM_SERVER_LIST_KIND to LatestListResult(true, existing)))
        f.repository.refresh(pubkey)
        f.lists[BLOSSOM_SERVER_LIST_KIND] = LatestListResult(answered = false, event = null)

        f.repository.refresh(pubkey)

        assertEquals(listOf(blossomA.url), f.repository.current(pubkey).blossom)
    }

    @Test
    fun settingsSurviveRestart() = runTest {
        val f = Fixture(mutableMapOf())
        f.repository.setMain(signer, YABUME_UPLOAD_SERVER)
        f.repository.setMirror(pubkey, true)

        val restarted = UploadServerRepository(
            readStored = { f.storage[it] },
            writeStored = { _, _ -> },
            fetchLatest = { _, _ -> LatestListResult(false, null) },
            publish = {},
        )
        val prefs = restarted.current(pubkey).preferences
        assertEquals(YABUME_UPLOAD_SERVER, prefs.main)
        assertTrue(prefs.mirror)
        // 別のアカウントには持ち越さない。
        assertNull(restarted.current("4".repeat(64)).preferences.main)
    }

    @Test
    fun backupCannotBeTheMain() = runTest {
        val f = Fixture(mutableMapOf())
        f.repository.setMain(signer, YABUME_UPLOAD_SERVER)
        f.repository.setBackup(pubkey, YABUME_UPLOAD_SERVER)
        assertNull(f.repository.current(pubkey).preferences.backup)
        f.repository.setBackup(pubkey, NOSTR_BUILD_UPLOAD_SERVER)
        f.repository.setMain(signer, NOSTR_BUILD_UPLOAD_SERVER)
        assertNull(f.repository.current(pubkey).preferences.backup)
    }

    @Test
    fun doesNotRepublishWhenOrderIsUnchanged() = runTest {
        val existing = event(BLOSSOM_SERVER_LIST_KIND, 100L, listOf(listOf("server", blossomA.url), listOf("server", blossomB.url)))
        val f = Fixture(mutableMapOf(BLOSSOM_SERVER_LIST_KIND to LatestListResult(true, existing)))
        f.repository.refresh(pubkey)
        f.repository.setMain(signer, blossomA)
        assertTrue(f.published.isEmpty())
        assertEquals(blossomA, f.repository.current(pubkey).preferences.main)
        assertEquals(listOf(blossomA.url, blossomB.url), f.repository.current(pubkey).blossom)
    }

    @Test
    fun keepsOwnLastListWhenRelaysHaveNotReceivedItYet() = runTest {
        // 送ったものがまだどのリレーからも返ってこない（受け取ったリレーが答えない）。
        val f = Fixture(mutableMapOf())
        f.repository.addServer(signer, blossomA)
        f.repository.addServer(signer, blossomB)

        assertEquals(
            listOf(listOf("server", blossomA.url), listOf("server", blossomB.url)),
            f.published.last().tags,
        )
        assertTrue(f.published.last().createdAt > f.published.first().createdAt)
        f.repository.refresh(pubkey)
        assertEquals(listOf(blossomA.url, blossomB.url), f.repository.current(pubkey).blossom)
    }

    @Test
    fun newerListFromAnotherClientWins() = runTest {
        val f = Fixture(mutableMapOf())
        f.repository.addServer(signer, blossomA)
        val fromOtherClient = event(BLOSSOM_SERVER_LIST_KIND, 10_000L, listOf(listOf("server", blossomB.url)))
        f.lists[BLOSSOM_SERVER_LIST_KIND] = LatestListResult(true, fromOtherClient)

        f.repository.refresh(pubkey)

        assertEquals(listOf(blossomB.url), f.repository.current(pubkey).blossom)
    }

    @Test
    fun deviceOnlyChoicesDoNotWaitForSlowRelays() = runTest {
        val relaysAnswer = kotlinx.coroutines.CompletableDeferred<Unit>()
        val storage = mutableMapOf<String, String?>()
        val repository = UploadServerRepository(
            readStored = { storage[it] },
            writeStored = { k, v -> storage[k] = v },
            fetchLatest = { _, _ -> relaysAnswer.await(); LatestListResult(true, null) },
            publish = {},
        )
        val refreshing = launch { repository.refresh(pubkey) }
        testScheduler.runCurrent()

        repository.setMain(signer, YABUME_UPLOAD_SERVER)
        repository.setMirror(pubkey, true)

        val config = repository.current(pubkey)
        assertEquals(YABUME_UPLOAD_SERVER, config.preferences.main)
        assertTrue(storage.values.single()!!.contains("yabu.me"))
        relaysAnswer.complete(Unit)
        refreshing.join()
        assertEquals(YABUME_UPLOAD_SERVER, repository.current(pubkey).preferences.main)
        assertTrue(repository.current(pubkey).preferences.mirror)
    }
}
