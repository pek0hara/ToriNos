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

    @Test
    fun longProfileMentionCountsAsOneCharacterAndIsNotCollapsed() {
        val nprofile = com.nostr.torinos.crypto.Bech32.encode(
            "nprofile",
            byteArrayOf(0, 32) + ByteArray(32) { 7 } +
                listOf("wss://relay.example.com", "wss://another-relay.example.org", "wss://third.example.net")
                    .flatMap { url -> listOf<Byte>(1, url.length.toByte()) + url.encodeToByteArray().toList() }
                    .toByteArray(),
        )
        val text = "nostr:$nprofile"
        assertEquals(true, text.length > 140)
        assertEquals(1, countTextWithCustomEmojis(text, emptySet()))
        assertEquals(text, truncateTextPreservingWebUrlsAndCustomEmojis(text, 140, emptySet()))
    }

    @Test
    fun truncationKeepsProfileMentionWhole() {
        val npub = com.nostr.torinos.crypto.hexToNpub("ab".repeat(32))
        val text = "a".repeat(10) + " nostr:$npub " + "b".repeat(20)
        // 文字数ではメンションを1文字と数えるので、メンションの後ろの文字で切る。
        assertEquals("a".repeat(10) + " nostr:$npub " + "b".repeat(2) + "…", truncateTextPreservingWebUrlsAndCustomEmojis(text, 15, emptySet()))
        // 文字そのものの途中で切る位置になっても、参照は丸ごと残す。
        val event = "nostr:" + com.nostr.torinos.model.encodeNaddr(30023, "c".repeat(64), "x", emptyList())
        val withEvent = "a".repeat(5) + event + " tail"
        assertEquals("a".repeat(5) + event + "…", truncateTextPreservingWebUrlsAndCustomEmojis(withEvent, 10, emptySet()))
    }
}
