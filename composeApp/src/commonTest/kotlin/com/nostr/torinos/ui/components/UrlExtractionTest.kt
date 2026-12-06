package com.nostr.torinos.ui.components

import com.nostr.torinos.model.*

import kotlin.test.Test
import kotlin.test.assertEquals

class UrlExtractionTest {
    @Test
    fun truncateTextPreservingWebUrls_extendsCutInsideUrlToFullUrl() {
        val url = "https://example.com/articles/very-long-slug"
        val text = "Read this $url for details"

        assertEquals(
            "Read this $url…",
            truncateTextPreservingWebUrls(text, "Read this https://example.com".length),
        )
    }

    @Test
    fun truncateTextPreservingWebUrls_cutsNormallyOutsideUrl() {
        val text = "Read this https://example.com and then continue"

        assertEquals(
            "Read this https://example.com and…",
            truncateTextPreservingWebUrls(text, "Read this https://example.com and".length),
        )
    }

    @Test
    fun truncateTextPreservingWebUrls_doesNotAddEllipsisAtLimit() {
        val text = "Read this https://example.com"

        assertEquals(text, truncateTextPreservingWebUrls(text, text.length))
    }

    @Test
    fun extractClickableUriMatches_includesSpotifySearchUriWithSpaces() {
        val text = "now playing spotify:search:King Gnu"

        assertEquals(
            listOf(
                ExtractedClickableUri(
                    uri = "spotify:search:King%20Gnu",
                    text = "spotify:search:King Gnu",
                    start = "now playing ".length,
                    endExclusive = text.length,
                ),
            ),
            extractClickableUriMatches(text),
        )
    }

    @Test
    fun extractClickableUriMatches_encodesSpotifySearchQueryAsUtf8() {
        assertEquals(
            "spotify:search:%E6%98%9F%E9%87%8E%E6%BA%90",
            extractClickableUriMatches("spotify:search:星野源").single().uri,
        )
    }

    @Test
    fun extractWebUrls_excludesSpotifySearchUri() {
        assertEquals(emptyList(), extractWebUrls("spotify:search:King Gnu"))
    }

    @Test
    fun countTextWithCustomEmojis_countsRegisteredEmojiCodeAsOneCharacter() {
        assertEquals(
            3,
            countTextWithCustomEmojis("a:torinos:b", setOf("torinos")),
        )
    }

    @Test
    fun countTextWithCustomEmojis_countsUnregisteredEmojiCodeAsRawText() {
        assertEquals(
            "a:torinos:b".length,
            countTextWithCustomEmojis("a:torinos:b", emptySet()),
        )
    }

    @Test
    fun truncateTextPreservingWebUrlsAndCustomEmojis_doesNotTruncateWhenConvertedLengthFits() {
        val text = "a:torinos:b"

        assertEquals(
            text,
            truncateTextPreservingWebUrlsAndCustomEmojis(text, 3, setOf("torinos")),
        )
    }

    @Test
    fun truncateTextPreservingWebUrlsAndCustomEmojis_keepsRegisteredEmojiCodeWhole() {
        assertEquals(
            "a:torinos:…",
            truncateTextPreservingWebUrlsAndCustomEmojis("a:torinos:bc", 2, setOf("torinos")),
        )
    }

    @Test
    fun truncationKeepsGroupLinksWhole() {
        val naddr = com.nostr.torinos.model.encodeNaddr(39000, "c".repeat(64), "g1", listOf("wss://g.example"))
        val text = "参加してね nostr:$naddr ほかの文"
        val truncated = truncateTextPreservingWebUrlsAndCustomEmojis(text, maxLength = 20, customEmojiShortcodes = emptySet())
        assertEquals("参加してね nostr:$naddr…", truncated)
    }

    @Test
    fun collapsedTextLinkDoesNotIncludeEllipsis() {
        val url = "https://bitchat.free/invite?v=1&n=%E3%81%9F&k=" + "A".repeat(200)
        val collapsed = truncateTextPreservingWebUrlsAndCustomEmojis(url, 140, emptySet())

        assertEquals("$url…", collapsed)
        assertEquals(listOf(url), extractClickableUriMatches(collapsed).map { it.uri })
    }
}
