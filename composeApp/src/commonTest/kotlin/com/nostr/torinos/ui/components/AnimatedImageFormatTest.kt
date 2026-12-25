package com.nostr.torinos.ui.components

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AnimatedImageFormatTest {

    @Test
    fun animatedGifHasMoreThanOneFrame() {
        assertTrue(isAnimatedImage(AnimatedImageTestData.animatedGif))
        assertTrue(isAnimatedImage(AnimatedImageTestData.animatedGifPlayOnce))
    }

    @Test
    fun stillGifIsNotAnimated() {
        assertFalse(isAnimatedImage(AnimatedImageTestData.stillGif))
    }

    @Test
    fun animatedWebpIsDetectedFromTheVp8xFlag() {
        assertTrue(isAnimatedImage(AnimatedImageTestData.animatedWebp))
        assertFalse(isAnimatedImage(AnimatedImageTestData.stillWebp))
    }

    @Test
    fun brokenOrOtherImagesAreNotAnimated() {
        // 途中で切れた GIF は 2 コマ目までたどれない。
        assertFalse(isAnimatedImage(AnimatedImageTestData.animatedGif.copyOf(60)))
        assertFalse(isAnimatedImage(ByteArray(0)))
        assertFalse(isAnimatedImage("GIF89a".encodeToByteArray()))
        // JPEG の先頭。
        assertFalse(isAnimatedImage(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())))
    }

    @Test
    fun headerCheckAcceptsEveryGifAndOnlyAnimatedWebp() {
        // デコーダーを選ぶときは先頭だけ見る。動く GIF かはデコードしてみないと分からないので、GIF はすべて受ける。
        assertTrue(hasAnimatableImageHeader(AnimatedImageTestData.animatedGif))
        assertTrue(hasAnimatableImageHeader(AnimatedImageTestData.stillGif))
        assertTrue(hasAnimatableImageHeader(AnimatedImageTestData.animatedWebp))
        assertFalse(hasAnimatableImageHeader(AnimatedImageTestData.stillWebp))
        assertFalse(hasAnimatableImageHeader(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())))
    }

    @Test
    fun mimeTypeOfAnimatedImages() {
        assertEquals("image/gif", animatedImageMimeType(AnimatedImageTestData.animatedGif))
        assertEquals("image/webp", animatedImageMimeType(AnimatedImageTestData.animatedWebp))
        assertNull(animatedImageMimeType(AnimatedImageTestData.stillGif))
        assertNull(animatedImageMimeType(AnimatedImageTestData.stillWebp))
    }
}
