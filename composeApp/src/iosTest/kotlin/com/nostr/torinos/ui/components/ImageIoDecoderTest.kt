package com.nostr.torinos.ui.components

import androidx.compose.ui.layout.ContentScale
import coil3.BitmapImage
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import kotlinx.coroutines.test.runTest
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Skia では読めない AVIF・HEIC のアイコンを iOS の ImageIO で読めること。
 * 3001さんのアイコン(blossoml3001.site)は AVIF で、iOS ではアイコンだけが出なかった。
 *
 * 画像はどちらも 40x20 で、左半分が赤、右半分が青(macOS の sips で PNG から変換した)。
 */
class ImageIoDecoderTest {
    private val context = PlatformContext.INSTANCE
    private val loader = ImageLoader.Builder(context).components { addAppImageComponents() }.build()

    private val avif = Base64.decode(
        "AAAAIGZ0eXBhdmlmAAAAAE1pUHJhdmlmbWlhZm1pZjEAAAEhbWV0YQAAAAAAAAAhaGRscgAAAAAAAAAAcGljdAAAAAAAAAAAAAAAAAAAAAAkZGluZgAAABxk" +
            "cmVmAAAAAAAAAAEAAAAMdXJsIAAAAAEAAAAOcGl0bQAAAAAAAQAAACNpaW5mAAAAAAABAAAAFWluZmUCAAAAAAEAAGF2MDEAAAAAgWlwcnAAAABgaXBjbwAA" +
            "ABNjb2xybmNseAACAAIABoAAAAAMY2xsaQDLAEAAAAAUaXNwZQAAAAAAAAAoAAAAFAAAAAlpcm90AAAAABBwaXhpAAAAAAMICAgAAAAMYXYxQ4EADAAAAAAZ" +
            "aXBtYQAAAAAAAAABAAEGgQIDBYaEAAAAHmlsb2MAAAAARAAAAQABAAAAAQAAAVEAAAA9AAAAAW1kYXQAAAAAAAAATRIACg0AAAACpPM//gQICBoQMioUAGSA" +
            "AgggiOlBfYDFDgtrRlcBVW/848fZ3TJM/JPEgpOLBM/RZ3Xy0lA=",
    )

    private val heic = Base64.decode(
        "AAAAJGZ0eXBoZWljAAAAAG1pZjFNaVBybWlhZk1pSEJoZWljAAABhm1ldGEAAAAAAAAAIWhkbHIAAAAAAAAAAHBpY3QAAAAAAAAAAAAAAAAAAAAAJGRpbmYA" +
            "AAAcZHJlZgAAAAAAAAABAAAADHVybCAAAAABAAAADnBpdG0AAAAAAAEAAAAjaWluZgAAAAAAAQAAABVpbmZlAgAAAAABAABodmMxAAAAAOZpcHJwAAAAxWlw" +
            "Y28AAAATY29scm5jbHgAAgACAAaAAAAADGNsbGkAywBAAAAAFGlzcGUAAAAAAAAAKAAAABQAAAAJaXJvdAAAAAAQcGl4aQAAAAADCAgIAAAAcWh2Y0MBA3AA" +
            "AACwAAAAAAAe8AD8/fj4AAALA6AAAQAXQAEMAf//A3AAAAMAsAAAAwAAAwAecCShAAEAI0IBAQNwAAADALAAAAMAAAMAHqAUIEHB7C+Ie5FlU3AgIGAIogAB" +
            "AAlEAcBhcshAUyQAAAAZaXBtYQAAAAAAAAABAAEGgQIDBYaEAAAAHmlsb2MAAAAARAAAAQABAAAAAQAAAboAAABZAAAAAW1kYXQAAAAAAAAAaQAAAFUoAa+j" +
            "eSq0//zhP/9DesvINmwHK9AtzlM6XMMmDNwGM9L8Xy7Tmh+BUAbtf3+U68BrPKnXf/124T/xmTDbDWdnZYA/C6jnf/tDfzVRvf7rxNufj2xM",
    )

    @Test
    fun decodesAvif() = runTest { assertRedLeftBlueRight(decode(avif)) }

    @Test
    fun decodesHeic() = runTest { assertRedLeftBlueRight(decode(heic)) }

    /** [AvatarImage] と同じく表示サイズで縮めて読む。切り抜く(Crop)ので短い辺が表示サイズになる。 */
    @Test
    fun downsamplesToRequestedSize() = runTest {
        val result = loader.execute(
            buildNetworkImageRequest(context, url = "", contentScale = ContentScale.Crop, maxDecodeSizePx = 10)
                .newBuilder().data(avif).build(),
        )
        assertIs<SuccessResult>(result, (result as? ErrorResult)?.throwable?.toString())
        assertEquals(20, result.image.width)
        assertEquals(10, result.image.height)
    }

    private suspend fun decode(bytes: ByteArray): BitmapImage {
        val result = loader.execute(ImageRequest.Builder(context).data(bytes).build())
        assertIs<SuccessResult>(result, (result as? ErrorResult)?.throwable?.toString())
        return assertIs<BitmapImage>(result.image)
    }

    private fun assertRedLeftBlueRight(image: BitmapImage) {
        assertEquals(40, image.width)
        assertEquals(20, image.height)
        val left = image.bitmap.getColor(5, 10)
        val right = image.bitmap.getColor(34, 10)
        assertTrue(left.red() > 200 && left.blue() < 60, "left=${left.toUInt().toString(16)}")
        assertTrue(right.blue() > 200 && right.red() < 60, "right=${right.toUInt().toString(16)}")
    }

    private fun Int.red() = (this shr 16) and 0xFF
    private fun Int.blue() = this and 0xFF
}
