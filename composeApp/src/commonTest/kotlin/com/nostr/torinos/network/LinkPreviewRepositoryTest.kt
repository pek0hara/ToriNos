package com.nostr.torinos.network

import io.ktor.http.ContentType
import io.ktor.utils.io.charsets.Charsets
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LinkPreviewRepositoryTest {
    @Test
    fun safeUrl_allowsPublicHttpsHost() {
        assertTrue(isSafeLinkPreviewUrl("https://example.com/post"))
    }

    @Test
    fun safeUrl_rejectsPlainHttp() {
        assertFalse(isSafeLinkPreviewUrl("http://example.com/post"))
    }

    @Test
    fun safeUrl_rejectsLocalhost() {
        assertFalse(isSafeLinkPreviewUrl("https://localhost/status"))
        assertFalse(isSafeLinkPreviewUrl("https://app.localhost/status"))
    }

    @Test
    fun safeUrl_rejectsPrivateIpv4Literals() {
        assertFalse(isSafeLinkPreviewUrl("https://127.0.0.1/status"))
        assertFalse(isSafeLinkPreviewUrl("https://10.0.0.1/status"))
        assertFalse(isSafeLinkPreviewUrl("https://172.16.0.1/status"))
        assertFalse(isSafeLinkPreviewUrl("https://192.168.0.1/status"))
        assertFalse(isSafeLinkPreviewUrl("https://169.254.1.1/status"))
    }

    @Test
    fun onlyHtmlBodiesAreRead() {
        assertTrue(isHtmlContentType(null))
        assertTrue(isHtmlContentType(ContentType.parse("text/html; charset=utf-8")))
        assertTrue(isHtmlContentType(ContentType.parse("application/xhtml+xml")))
        assertFalse(isHtmlContentType(ContentType.parse("video/mp4")))
        assertFalse(isHtmlContentType(ContentType.parse("application/pdf")))
    }

    @Test
    fun truncatedBodyIsStillDecoded() {
        val utf8 = "<title>題名</title>あ".encodeToByteArray()
        assertTrue(decodeHtml(utf8.copyOf(utf8.size - 1), null).startsWith("<title>題名</title>"))
        val latin = "<title>caf".encodeToByteArray() + 0xE9.toByte() + "</title>\n<p>".encodeToByteArray()
        assertEquals("<title>café</title>", decodeHtml(latin, Charsets.ISO_8859_1))
    }
}
