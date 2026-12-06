package com.nostr.torinos.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UploadServersTest {
    private val blossomA = UploadServer("https://a.example", UploadServerType.Blossom)
    private val blossomB = UploadServer("https://b.example", UploadServerType.Blossom)

    @Test
    fun normalizesServerUrlToHttpsOrigin() {
        assertEquals("https://blossom.example", normalizeUploadServerUrl("https://Blossom.example/"))
        assertEquals("https://blossom.example", normalizeUploadServerUrl("  blossom.example/upload?x=1 "))
        assertEquals("https://blossom.example:8443", normalizeUploadServerUrl("https://blossom.example:8443/path"))
        assertNull(normalizeUploadServerUrl("http://blossom.example"))
        assertNull(normalizeUploadServerUrl("wss://blossom.example"))
        assertNull(normalizeUploadServerUrl(""))
        assertNull(normalizeUploadServerUrl("not a host"))
        assertNull(normalizeUploadServerUrl("https://user@blossom.example"))
        assertNull(normalizeUploadServerUrl("blossom"))
    }

    @Test
    fun readsServerTagsInOrderWithoutInvalidOrDuplicates() {
        val tags = listOf(
            listOf("server", "https://b.example/"),
            listOf("alt", "list"),
            listOf("server", "http://insecure.example"),
            listOf("server", "https://a.example"),
            listOf("server", "https://B.example"),
            listOf("server"),
        )
        assertEquals(listOf("https://b.example", "https://a.example"), uploadServerUrlsFromTags(tags))
    }

    @Test
    fun updatingTagsKeepsOtherTagsAndMovesSelectedFirst() {
        val tags = listOf(
            listOf("server", "https://a.example"),
            listOf("client", "other"),
            listOf("server", "https://b.example"),
        )
        assertEquals(
            listOf(
                listOf("server", "https://b.example"),
                listOf("server", "https://a.example"),
                listOf("client", "other"),
            ),
            updatedUploadServerTags(tags, first = "https://b.example"),
        )
        assertEquals(
            listOf(
                listOf("server", "https://a.example"),
                listOf("server", "https://b.example"),
                listOf("server", "https://c.example"),
                listOf("client", "other"),
            ),
            updatedUploadServerTags(tags, add = "https://c.example"),
        )
        assertEquals(
            listOf(listOf("server", "https://b.example"), listOf("client", "other")),
            updatedUploadServerTags(tags, remove = "https://a.example"),
        )
        assertEquals(
            listOf(listOf("server", "https://c.example")),
            updatedUploadServerTags(emptyList(), add = "https://c.example", first = "https://c.example"),
        )
    }

    @Test
    fun availableServersStartWithBuiltins() {
        val available = availableUploadServers(blossom = listOf("https://a.example"), nip96 = listOf("https://yabu.me"))
        assertEquals(
            listOf(NOSTR_BUILD_UPLOAD_SERVER, YABUME_UPLOAD_SERVER, BLOSSOM_BAND_UPLOAD_SERVER, blossomA),
            available,
        )
    }

    @Test
    fun planDefaultsToNostrBuild() {
        val available = availableUploadServers(emptyList(), emptyList())
        assertEquals(listOf(NOSTR_BUILD_UPLOAD_SERVER), uploadPlan(available, UploadPreferences()))
    }

    @Test
    fun planUsesMainThenBackupOnly() {
        val available = availableUploadServers(listOf(blossomA.url, blossomB.url), emptyList())
        assertEquals(
            listOf(blossomA, YABUME_UPLOAD_SERVER),
            uploadPlan(available, UploadPreferences(main = blossomA, backup = YABUME_UPLOAD_SERVER)),
        )
        assertEquals(listOf(blossomB), uploadPlan(available, UploadPreferences(main = blossomB)))
    }

    @Test
    fun planFallsBackWhenSelectedServerWasRemoved() {
        val available = availableUploadServers(listOf(blossomB.url), emptyList())
        assertEquals(
            listOf(NOSTR_BUILD_UPLOAD_SERVER),
            uploadPlan(available, UploadPreferences(main = blossomA, backup = blossomA)),
        )
        assertEquals(
            listOf(blossomB),
            uploadPlan(available, UploadPreferences(main = blossomB, backup = blossomB)),
        )
    }

    @Test
    fun mirrorsOnlyToOtherListedBlossomServersWhenEnabledAndSilent() {
        val listed = listOf(blossomA.url, blossomB.url)
        val on = UploadPreferences(main = blossomA, mirror = true)
        assertEquals(listOf(blossomB), mirrorTargets(listed, blossomA, on, signsSilently = true))
        assertEquals(emptyList(), mirrorTargets(listed, blossomA, on, signsSilently = false))
        assertEquals(emptyList(), mirrorTargets(listed, blossomA, on.copy(mirror = false), signsSilently = true))
        assertEquals(emptyList(), mirrorTargets(listed, YABUME_UPLOAD_SERVER, on, signsSilently = true))
        // 一覧にない blossom.band へはコピーしないが、blossom.band に上げたものは一覧のサーバーへコピーする。
        assertEquals(listOf(blossomA, blossomB), mirrorTargets(listed, BLOSSOM_BAND_UPLOAD_SERVER, on, signsSilently = true))
    }

    @Test
    fun mirrorNeedsTwoBlossomServersCountingTheMain() {
        assertFalse(mirrorAvailable(emptyList(), BLOSSOM_BAND_UPLOAD_SERVER))
        assertTrue(mirrorAvailable(listOf(blossomA.url), BLOSSOM_BAND_UPLOAD_SERVER))
        assertFalse(mirrorAvailable(listOf(blossomA.url), blossomA))
        assertFalse(mirrorAvailable(listOf(blossomA.url), NOSTR_BUILD_UPLOAD_SERVER))
        assertTrue(mirrorAvailable(listOf(blossomA.url, blossomB.url), NOSTR_BUILD_UPLOAD_SERVER))
    }

    @Test
    fun detectsBlossomFromUploadProbe() {
        assertTrue(looksLikeBlossomUploadProbe(401, "text/plain", hasReasonHeader = true))
        assertTrue(looksLikeBlossomUploadProbe(400, "text/plain; charset=utf-8", hasReasonHeader = false))
        assertTrue(looksLikeBlossomUploadProbe(200, null, hasReasonHeader = false))
        assertFalse(looksLikeBlossomUploadProbe(200, "text/html; charset=UTF-8", hasReasonHeader = false))
        assertFalse(looksLikeBlossomUploadProbe(404, "text/html", hasReasonHeader = false))
        assertFalse(looksLikeBlossomUploadProbe(405, null, hasReasonHeader = false))
    }
}
