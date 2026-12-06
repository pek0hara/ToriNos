package com.nostr.torinos.network

import com.nostr.torinos.account.AccountSigner
import com.nostr.torinos.account.SignerMethod
import com.nostr.torinos.model.MediaMetadata
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.ui.post.ImageAttachment
import com.nostr.torinos.ui.post.imetaTagsForAttachments
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class MediaUploadRunnerTest {
    private val blossomA = UploadServer("https://a.example", UploadServerType.Blossom)
    private val blossomB = UploadServer("https://b.example", UploadServerType.Blossom)
    private val blossomC = UploadServer("https://c.example", UploadServerType.Blossom)

    private class Signer(override val method: SignerMethod = SignerMethod.PrivateKey) : AccountSigner {
        override val pubkey: String = "2".repeat(64)
        override suspend fun nip44Encrypt(plaintext: String, peerPubkey: String): String = plaintext
        override suspend fun nip44Decrypt(payload: String, peerPubkey: String): String = payload
        override suspend fun sign(content: String, kind: Int, tags: List<List<String>>, createdAt: Long?) =
            NostrEvent("1".repeat(64), pubkey, createdAt ?: 1000L, kind, tags, content, "3".repeat(128))
    }

    private class FakeTransport(
        private val failing: Set<UploadServer> = emptySet(),
        private val mirrorGate: CompletableDeferred<Unit>? = null,
    ) : MediaUploadTransport {
        val uploads = mutableListOf<UploadServer>()
        val mirrorsRequested = mutableListOf<UploadServer>()
        var lastBytes: ByteArray? = null

        override suspend fun upload(server: UploadServer, bytes: ByteArray, mimeType: String, signer: AccountSigner): MediaMetadata {
            uploads += server
            lastBytes = bytes
            if (server in failing) error("down")
            return MediaMetadata(url = "${server.url}/abc.jpg", mimeType = mimeType, sha256 = "abc")
        }

        override suspend fun mirror(server: UploadServer, source: MediaMetadata, signer: AccountSigner): String {
            mirrorsRequested += server
            mirrorGate?.await()
            if (server in failing) error("mirror down")
            return "${server.url}/abc.jpg"
        }

        override suspend fun detect(url: String): UploadServerDetection = UploadServerDetection.NotUploadServer
    }

    private fun config(prefs: UploadPreferences) = UploadServerConfig(
        blossom = listOf(blossomA.url, blossomB.url, blossomC.url),
        preferences = prefs,
    )

    @Test
    fun uploadsToNostrBuildWhenNothingIsConfigured() = runTest {
        val transport = FakeTransport()
        val runner = MediaUploadRunner(transport, { UploadServerConfig() }, MediaMirrorRegistry(), backgroundScope)
        runner.upload(byteArrayOf(1), "image/png", Signer())
        assertEquals(listOf(NOSTR_BUILD_UPLOAD_SERVER), transport.uploads)
    }

    @Test
    fun fallsBackToBackupOnlyWhenMainFails() = runTest {
        val transport = FakeTransport(failing = setOf(blossomA))
        val runner = MediaUploadRunner(
            transport,
            { config(UploadPreferences(main = blossomA, backup = YABUME_UPLOAD_SERVER)) },
            MediaMirrorRegistry(),
            backgroundScope,
        )
        val media = runner.upload(byteArrayOf(1), "image/png", Signer())
        assertEquals(listOf(blossomA, YABUME_UPLOAD_SERVER), transport.uploads)
        assertEquals("https://yabu.me/abc.jpg", media.url)
    }

    @Test
    fun withoutBackupFailureIsReportedAndNoOtherServerIsTried() = runTest {
        val transport = FakeTransport(failing = setOf(blossomA))
        val runner = MediaUploadRunner(
            transport,
            { config(UploadPreferences(main = blossomA)) },
            MediaMirrorRegistry(),
            backgroundScope,
        )
        val error = assertFailsWith<IllegalStateException> { runner.upload(byteArrayOf(1), "image/png", Signer()) }
        assertTrue(error.message!!.contains("a.example"))
        assertEquals(listOf(blossomA), transport.uploads)
    }

    @Test
    fun uploadReturnsBeforeMirrorsFinish() = runTest {
        val gate = CompletableDeferred<Unit>()
        val transport = FakeTransport(failing = setOf(blossomC), mirrorGate = gate)
        val registry = MediaMirrorRegistry()
        val runner = MediaUploadRunner(
            transport,
            { config(UploadPreferences(main = blossomA, mirror = true)) },
            registry,
            backgroundScope,
        )
        val media = runner.upload(byteArrayOf(1), "image/png", Signer())
        testScheduler.runCurrent()
        assertEquals(setOf(blossomB, blossomC), transport.mirrorsRequested.toSet())
        assertEquals(emptyList(), registry.completed("abc"))

        gate.complete(Unit)
        testScheduler.runCurrent()
        // 失敗したミラー（c）は載らない。
        assertEquals(listOf("https://b.example/abc.jpg"), registry.withCompleted(media).fallbackUrls)
    }

    @Test
    fun externalSignerDoesNotMirror() = runTest {
        val transport = FakeTransport()
        val runner = MediaUploadRunner(
            transport,
            { config(UploadPreferences(main = blossomA, mirror = true)) },
            MediaMirrorRegistry(),
            backgroundScope,
        )
        runner.upload(byteArrayOf(1), "image/png", Signer(method = SignerMethod.Nip46))
        testScheduler.runCurrent()
        assertEquals(emptyList(), transport.mirrorsRequested)
    }

    @Test
    fun jpegIsSanitizedBeforeSending() = runTest {
        val transport = FakeTransport()
        val runner = MediaUploadRunner(transport, { UploadServerConfig() }, MediaMirrorRegistry(), backgroundScope)
        fun b(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
        val comment = b(0xFF, 0xFE, 0, 7) + "hello".encodeToByteArray()
        val sos = b(0xFF, 0xDA, 0, 8, 1, 1, 0, 0, 0x3F, 0, 0x12)
        val jpeg = b(0xFF, 0xD8) + comment + sos + b(0xFF, 0xD9)
        runner.upload(jpeg, "image/jpeg", Signer())
        assertEquals((b(0xFF, 0xD8) + sos + b(0xFF, 0xD9)).toList(), transport.lastBytes?.toList())
    }

    @Test
    fun postImetaIncludesOnlyFinishedMirrors() {
        val registry = MediaMirrorRegistry()
        registry.record("abc", "https://b.example/abc.jpg")
        val media = MediaMetadata(url = "https://a.example/abc.jpg", mimeType = "image/jpeg", sha256 = "abc")
        val attachment = ImageAttachment(
            id = 1,
            previewBytes = byteArrayOf(),
            uploadBytes = byteArrayOf(),
            uploadedUrl = media.url,
            isUploading = false,
            mediaMetadata = media,
        )
        val tags = imetaTagsForAttachments("見て ${media.url}", listOf(attachment), registry)
        assertTrue("fallback https://b.example/abc.jpg" in tags.single())
    }
}
