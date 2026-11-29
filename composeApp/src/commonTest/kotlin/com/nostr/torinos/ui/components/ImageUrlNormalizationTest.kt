package com.nostr.torinos.ui.components

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * プロフィールのアイコン・バナーに実際にある書き方でも画像を読めること。
 * 前後の空白・改行が付いた URL と、平文の http:// の URL が実在する(2026-11 に kind:0 を約1.5万件調べた)。
 */
class ImageUrlNormalizationTest {
    @Test
    fun trimsSurroundingWhitespace() {
        assertEquals("https://i.imgur.com/hPkSkPh.jpeg", normalizeImageUrl(" https://i.imgur.com/hPkSkPh.jpeg"))
        assertEquals("https://image.nostr.build/a.jpg", normalizeImageUrl("https://image.nostr.build/a.jpg "))
        assertEquals("https://stat.example.jp/b.jpg", normalizeImageUrl("https://stat.example.jp/b.jpg\n"))
    }

    /** iOS (ATS) も Android (targetSdk 28 以降) も平文の http を既定で通さないので、https で取りに行く。 */
    @Test
    fun upgradesPlainHttpToHttps() {
        assertEquals("https://nostr.build/i/x.jpg", normalizeImageUrl("http://nostr.build/i/x.jpg"))
        assertEquals("https://example.com/y.png", normalizeImageUrl("HTTP://example.com/y.png"))
        assertEquals("https://example.com/z.png", normalizeImageUrl(" http://example.com/z.png "))
    }

    @Test
    fun keepsOtherUrlsAsIs() {
        val https = "https://blossoml3001.site/b38ea522c6f249d003fd07fbc5b50ac80d6609977bad7e7d26ee01cde787ba82"
        assertEquals(https, normalizeImageUrl(https))
        val data = "data:image/png;base64,iVBORw0KGgo="
        assertEquals(data, normalizeImageUrl(data))
        // http で始まるだけの別の文字列は書き換えない
        assertEquals("httpx://example.com/a.png", normalizeImageUrl("httpx://example.com/a.png"))
    }
}
