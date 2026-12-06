package com.nostr.torinos.network

import com.nostr.torinos.chat.blossomUploadTags
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MediaUploadTransportTest {
    private val hash = "a".repeat(64)

    @Test
    fun readsBlossomDescriptor() {
        val blob = parseBlossomBlobDescriptor(
            """{"url":"https://cdn.example/$hash.jpg","sha256":"$hash","size":1234,"type":"image/jpeg","uploaded":1,
               "nip94":[["dim","800x600"],["m","image/jpeg"]]}""",
            expectedSha256 = hash,
        )!!
        val media = blob.toMediaMetadata("image/png")
        assertEquals("https://cdn.example/$hash.jpg", media.url)
        assertEquals(hash, media.sha256)
        assertEquals(1234L, media.sizeBytes)
        assertEquals("image/jpeg", media.mimeType)
        assertEquals(800, media.width)
        assertEquals(600, media.height)
    }

    @Test
    fun rejectsDescriptorThatDoesNotMatchWhatWasSent() {
        assertNull(parseBlossomBlobDescriptor("""{"url":"https://cdn.example/x","sha256":"${"b".repeat(64)}"}""", hash))
        assertNull(parseBlossomBlobDescriptor("""{"url":"http://cdn.example/x","sha256":"$hash"}""", hash))
        assertNull(parseBlossomBlobDescriptor("""{"sha256":"$hash"}""", hash))
        assertNull(parseBlossomBlobDescriptor("<html></html>", hash))
    }

    @Test
    fun mimeTypeFallsBackToWhatWasSent() {
        val media = parseBlossomBlobDescriptor("""{"url":"https://cdn.example/x","sha256":"$hash"}""", hash)!!
            .toMediaMetadata("image/PNG")
        assertEquals("image/png", media.mimeType)
        assertNull(media.width)
    }

    @Test
    fun readsNip96Discovery() {
        assertEquals(
            Nip96Discovery.Api("https://yabu.me/api/v2/media"),
            parseNip96Discovery("""{"api_url":"https://yabu.me/api/v2/media","supported_nips":[96,98]}"""),
        )
        assertEquals(
            Nip96Discovery.Delegated("https://media.example"),
            parseNip96Discovery("""{"api_url":"","delegated_to_url":"https://media.example/"}"""),
        )
        assertNull(parseNip96Discovery("""{"api_url":"http://insecure.example/upload"}"""))
        assertNull(parseNip96Discovery("not json"))
    }

    @Test
    fun blossomAuthorizationIsLimitedToTheFile() {
        assertEquals(
            listOf(
                listOf("t", "upload"),
                listOf("x", hash),
                listOf("expiration", "1300"),
                listOf("server", "a.example"),
            ),
            blossomUploadTags("a.example", hash, now = 1000L, ttlSeconds = 300L),
        )
    }

    @Test
    fun correctsTypeAndHashWhenServerConvertedTheFile() {
        // 2026-12-03 にやぶみへ送ったときの応答（一部）。JPEG を送ると WebP になる。
        val body = """{"status":"success","message":"File enqueued for processing","nip94_event":{"tags":[
            ["url","https://share.yabu.me/de11/2eca.webp"],["m","image/jpeg"],["x","2eca"],["ox","2eca"],
            ["size","637"],["dim","16x16"]]}}"""
        val media = ImageUploader.parseMediaMetadata(body, "image/jpeg")!!.correctedForConvertedFile()
        assertEquals("image/webp", media.mimeType)
        assertNull(media.sha256)
        assertEquals("2eca", media.originalSha256)
        assertEquals(16, media.width)
    }

    @Test
    fun keepsMatchingTypeAndUnknownExtensions() {
        val jpeg = com.nostr.torinos.model.MediaMetadata(url = "https://image.nostr.build/a.jpg", mimeType = "image/jpeg", sha256 = "a")
        assertEquals(jpeg, jpeg.correctedForConvertedFile())
        val noExt = com.nostr.torinos.model.MediaMetadata(url = "https://cdn.example/abc", mimeType = "image/jpeg", sha256 = "a")
        assertEquals(noExt, noExt.correctedForConvertedFile())
        val video = com.nostr.torinos.model.MediaMetadata(url = "https://cdn.example/a.webp", mimeType = "video/mp4", sha256 = "a")
        assertEquals(video, video.correctedForConvertedFile())
    }

    @Test
    fun usesExistingFileWhenServerSaysItIsIdentical() {
        val server = UploadServer("https://nostr.download", UploadServerType.Blossom)
        val existing = "45ea32064266c733e030a62735be8744d651f4f74145b4137dbbcce6967a8d21"
        val media = identicalMediaOnServer(server, 409, existing, "image/JPEG")!!
        assertEquals("https://nostr.download/$existing", media.url)
        assertEquals(existing, media.sha256)
        assertEquals("image/jpeg", media.mimeType)
        assertNull(identicalMediaOnServer(server, 409, null, "image/jpeg"))
        assertNull(identicalMediaOnServer(server, 409, "not-a-hash", "image/jpeg"))
        assertNull(identicalMediaOnServer(server, 401, existing, "image/jpeg"))
    }

    @Test
    fun keepsBlurhashThumbAndFallbackFromNip94() {
        // 2026-12-03 に blossom.band へ送ったときの応答の形。
        val blob = parseBlossomBlobDescriptor(
            """{"url":"https://npub1x.blossom.band/$hash.jpg","size":875,"type":"image/jpeg","sha256":"$hash",
               "nip94":[["url","https://npub1x.blossom.band/$hash.jpg"],["x","$hash"],["m","image/jpeg"],["dim","16x16"],
               ["blurhash","LBFPEMECt"],["thumb","https://image.nostr.build/thumb/$hash.jpg"],
               ["fallback","https://image.nostr.build/$hash.jpg"],["fallback","http://insecure.example/x.jpg"]]}""",
            expectedSha256 = hash,
        )!!
        val media = blob.toMediaMetadata("image/jpeg")
        assertEquals("LBFPEMECt", media.blurhash)
        assertEquals("https://image.nostr.build/thumb/$hash.jpg", media.thumbnailUrl)
        assertEquals(listOf("https://image.nostr.build/$hash.jpg"), media.fallbackUrls)
        assertEquals(16, media.width)
    }
}
