package com.nostr.torinos.ui.components

import androidx.compose.ui.layout.ContentScale
import coil3.BitmapImage
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.toBitmap
import kotlinx.coroutines.test.runTest
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ImageInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** iOS と Web で GIF・アニメーション WebP を全コマ読むこと（Skia の Codec）。 */
class AnimatedSkiaDecoderTest {
    private val context = PlatformContext.INSTANCE
    private val loader = ImageLoader.Builder(context).components { addAppImageComponents() }.build()

    @Test
    fun decodesEveryFrameOfAnimatedGif() = runTest {
        val image = assertIs<AnimatedSkiaImage>(execute(ImageRequest.Builder(context).data(AnimatedImageTestData.animatedGif).build()))
        assertEquals(8, image.width)
        assertEquals(4, image.height)
        assertEquals(2, image.frames.size)
        // 0ms のコマは 100ms として扱う。
        assertEquals(listOf(50L, 100L), image.timeline.durationsMillis)
        assertEquals(-1, image.timeline.repetitionCount)
        assertEquals(2L * 8 * 4 * 4, image.size)
        assertTrue(image.shareable)
        assertRed(colorOf(image.frames[0]))
        assertBlue(colorOf(image.frames[1]))
        // Transformation などで Bitmap にするときは、描き始める前の先頭のコマになる。
        assertRed(image.toBitmap().getColor(4, 2))
    }

    @Test
    fun keepsTheRepetitionCount() = runTest {
        val image = assertIs<AnimatedSkiaImage>(execute(ImageRequest.Builder(context).data(AnimatedImageTestData.animatedGifPlayOnce).build()))
        assertEquals(listOf(100L, 200L), image.timeline.durationsMillis)
        assertEquals(0, image.timeline.repetitionCount)
    }

    @Test
    fun decodesAnimatedWebp() = runTest {
        val image = assertIs<AnimatedSkiaImage>(execute(ImageRequest.Builder(context).data(AnimatedImageTestData.animatedWebp).build()))
        assertEquals(2, image.frames.size)
        assertEquals(listOf(50L, 80L), image.timeline.durationsMillis)
        assertBlue(colorOf(image.frames[1]))
    }

    /** 途中で切れた GIF も、読めたコマまでで表示する（全体を失敗にしない）。 */
    @Test
    fun truncatedGifShowsTheFramesThatCouldBeRead() = runTest {
        val truncated = AnimatedImageTestData.animatedGif.copyOf(AnimatedImageTestData.animatedGif.size - 8)
        val image = execute(ImageRequest.Builder(context).data(truncated).build())
        // Skia が 2 コマ目を数えるかは切れ方しだいなので、1 コマとして読まれたときは Bitmap になる。
        if (image is BitmapImage) {
            assertRed(image.bitmap.getColor(4, 2))
            return@runTest
        }
        val animated = assertIs<AnimatedSkiaImage>(image)
        assertTrue(animated.frames.size in 1..2, "frames=${animated.frames.size}")
        assertEquals(animated.frames.size, animated.timeline.durationsMillis.size)
        assertRed(colorOf(animated.frames[0]))
    }

    @Test
    fun stillGifBecomesBitmap() = runTest {
        val image = assertIs<BitmapImage>(execute(ImageRequest.Builder(context).data(AnimatedImageTestData.stillGif).build()))
        assertEquals(8, image.width)
        assertRed(image.bitmap.getColor(4, 2))
    }

    /** タイムラインの画像（animate = false）は全コマを読まず、標準のデコーダーで先頭のコマだけ読む。 */
    @Test
    fun timelineRequestReadsOnlyTheFirstFrame() = runTest {
        val request = buildNetworkImageRequest(context, url = "", animate = false)
            .newBuilder().data(AnimatedImageTestData.animatedGif).build()
        val image = assertIs<BitmapImage>(execute(request))
        assertRed(image.bitmap.getColor(4, 2))
    }

    @Test
    fun downsamplesToRequestedSize() = runTest {
        val request = buildNetworkImageRequest(context, url = "", contentScale = ContentScale.Fit, maxDecodeSizePx = 4)
            .newBuilder().data(AnimatedImageTestData.animatedGif).build()
        val image = assertIs<AnimatedSkiaImage>(execute(request))
        assertEquals(4, image.width)
        assertEquals(2, image.height)
    }

    /** 全コマを持つので、メモリの上限を超える大きさなら縮めて収める。 */
    @Test
    fun shrinksToFitTheMemoryBudget() = runTest {
        val smallBudgetLoader = ImageLoader.Builder(context)
            .components { add(AnimatedOnlyDecoderFactory(AnimatedSkiaDecoder.Factory(maxTotalBytes = 2L * 4 * 2 * 4))) }
            .build()
        val result = smallBudgetLoader.execute(ImageRequest.Builder(context).data(AnimatedImageTestData.animatedGif).build())
        assertIs<SuccessResult>(result, (result as? ErrorResult)?.throwable?.toString())
        val image = assertIs<AnimatedSkiaImage>(result.image)
        assertEquals(4, image.width)
        assertEquals(2, image.height)
        assertTrue(image.size <= 2L * 4 * 2 * 4)
    }

    private suspend fun execute(request: ImageRequest): coil3.Image {
        val result = loader.execute(request)
        assertIs<SuccessResult>(result, (result as? ErrorResult)?.throwable?.toString())
        return result.image
    }

    private fun colorOf(frame: org.jetbrains.skia.Image): Int {
        val bitmap = Bitmap()
        bitmap.allocPixels(ImageInfo.makeN32Premul(frame.width, frame.height))
        check(frame.readPixels(bitmap, 0, 0))
        return bitmap.getColor(frame.width / 2, frame.height / 2)
    }

    private fun assertRed(color: Int) =
        assertTrue(color.red() > 200 && color.blue() < 60, "color=${color.toUInt().toString(16)}")

    private fun assertBlue(color: Int) =
        assertTrue(color.blue() > 200 && color.red() < 60, "color=${color.toUInt().toString(16)}")

    private fun Int.red() = (this shr 16) and 0xFF
    private fun Int.blue() = this and 0xFF
}
