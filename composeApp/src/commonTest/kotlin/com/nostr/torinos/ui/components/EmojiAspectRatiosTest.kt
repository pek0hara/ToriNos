package com.nostr.torinos.ui.components

import kotlin.test.Test
import kotlin.test.assertEquals

class EmojiAspectRatiosTest {
    @Test
    fun unknownEmojiIsSquareUntilLoaded() {
        val url = "https://example.com/unknown-${hashCode()}.png"
        assertEquals(1f, EmojiAspectRatios.of(url))

        EmojiAspectRatios.record(url, width = 240f, height = 80f)

        assertEquals(3f, EmojiAspectRatios.of(url))
    }

    @Test
    fun tallOrBrokenSizesStaySquare() {
        val url = "https://example.com/tall-${hashCode()}.png"
        EmojiAspectRatios.record(url, width = 40f, height = 120f)
        assertEquals(1f, EmojiAspectRatios.of(url))
    }

    /** 横長の絵文字は、縦横比が分かる前の最初の読み込みから、広げた後の枠に足りる大きさで読む。 */
    @Test
    fun onlyKnownSquareEmojiAreDecodedAtTheirHeight() {
        val url = "https://example.com/decode-${hashCode()}.png"
        assertEquals(180, EmojiAspectRatios.decodeSizePx(url, 60))

        EmojiAspectRatios.record(url, width = 240f, height = 80f)
        assertEquals(180, EmojiAspectRatios.decodeSizePx(url, 60))

        EmojiAspectRatios.record(url, width = 80f, height = 80f)
        assertEquals(60, EmojiAspectRatios.decodeSizePx(url, 60))
    }
}
