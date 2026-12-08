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
}
