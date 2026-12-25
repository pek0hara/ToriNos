package com.nostr.torinos.ui.components

import coil3.ComponentRegistry
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DecodeResult
import coil3.decode.DecodeUtils
import coil3.decode.Decoder
import coil3.decode.ImageSource
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import coil3.request.maxBitmapSize
import coil3.size.Precision
import kotlinx.coroutines.yield
import okio.use
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Rect
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * GIF・アニメーション WebP を全コマ読む、iOS・Web 用のデコーダー。docs/gif-support-design.md §3.3。
 *
 * Coil の Skia 版の標準のデコーダーは先頭のコマしか読まない（`coil-gif` は Android 専用）。Skia の [Codec] で全コマを
 * 表示サイズまで縮めて読み、[AnimatedSkiaImage] として返す。1 コマしかなければ普通の Bitmap にする。
 *
 * 全コマを持つので、合計が [maxTotalBytes] を超える大きさなら、さらに縮めて収める。
 */
internal class AnimatedSkiaDecoder(
    private val source: ImageSource,
    private val options: Options,
    private val maxTotalBytes: Long,
) : Decoder {

    override suspend fun decode(): DecodeResult {
        val bytes = source.source().use { it.readByteArray() }
        val codec = Codec.makeFromData(Data.makeFromBytes(bytes))
        try {
            val srcWidth = codec.width
            val srcHeight = codec.height
            require(srcWidth > 0 && srcHeight > 0) { "AnimatedSkiaDecoder: no image size" }
            val frameCount = codec.frameCount.coerceAtLeast(1)
            val (dstWidth, dstHeight) = targetSize(srcWidth, srcHeight, frameCount)
            val isSampled = dstWidth < srcWidth || dstHeight < srcHeight

            // 元の大きさの作業用。前のコマが残っていれば、Skia はその上に次のコマを重ねる。
            val work = Bitmap()
            check(work.allocPixels(ImageInfo.makeN32Premul(srcWidth, srcHeight))) { "AnimatedSkiaDecoder: allocPixels failed" }
            try {
                if (frameCount == 1) {
                    readFrame(codec, work, 0, -1)
                    return DecodeResult(image = scaled(work, dstWidth, dstHeight).asImage(), isSampled = isSampled)
                }
                val infos = codec.framesInfo
                val frames = ArrayList<Image>(frameCount)
                for (index in 0 until frameCount) {
                    val required = infos.getOrNull(index)?.requiredFrame ?: -1
                    // 作業用に前のコマが入っていて、それが今のコマの土台として使えるときだけ priorFrame を渡す。
                    // 使えないとき（-1）は、Skia が必要なコマから描き直す。
                    val prior = if (index > 0 && required != -1 && index - 1 >= required) index - 1 else -1
                    if (required == -1) work.erase(0)
                    val complete = try {
                        readFrame(codec, work, index, prior)
                    } catch (e: Exception) {
                        // 2 コマ目以降が読めなければ、読めたコマだけで動かす。先頭が読めないときは失敗にする。
                        if (index == 0) throw e
                        break
                    }
                    frames += Image.makeFromBitmap(scaled(work, dstWidth, dstHeight))
                    // 途中で切れた GIF は、一部だけ描けたコマまでにする。
                    if (!complete) break
                    // Web は 1 スレッドなので、長い GIF でも画面を止めない。
                    yield()
                }
                val timeline = AnimationTimeline(
                    frameDurationsMillis = List(frames.size) { infos.getOrNull(it)?.duration ?: 0 },
                    repetitionCount = codec.repetitionCount,
                )
                return DecodeResult(image = AnimatedSkiaImage(frames, timeline), isSampled = isSampled)
            } finally {
                work.close()
            }
        } finally {
            codec.close()
        }
    }

    /** Coil の Skia 版と同じ決め方で縮め、全コマの合計がメモリの上限に収まるようにさらに縮める。 */
    private fun targetSize(srcWidth: Int, srcHeight: Int, frameCount: Int): Pair<Int, Int> {
        val dstSize = DecodeUtils.computeDstSize(
            srcWidth = srcWidth,
            srcHeight = srcHeight,
            targetSize = options.size,
            scale = options.scale,
            maxSize = options.maxBitmapSize,
        )
        var multiplier = DecodeUtils.computeSizeMultiplier(
            srcWidth = srcWidth,
            srcHeight = srcHeight,
            dstWidth = dstSize.first,
            dstHeight = dstSize.second,
            scale = options.scale,
            maxSize = options.maxBitmapSize,
        )
        if (options.precision == Precision.INEXACT) multiplier = multiplier.coerceAtMost(1.0)
        val bytesAtMultiplier = 4.0 * frameCount * (srcWidth * multiplier) * (srcHeight * multiplier)
        if (bytesAtMultiplier > maxTotalBytes) multiplier *= sqrt(maxTotalBytes / bytesAtMultiplier)
        return max(1, (srcWidth * multiplier).roundToInt()) to max(1, (srcHeight * multiplier).roundToInt())
    }

    class Factory(private val maxTotalBytes: Long = DefaultMaxTotalBytes) : Decoder.Factory {
        override fun create(result: SourceFetchResult, options: Options, imageLoader: ImageLoader): Decoder? {
            val peek = result.source.source().peek()
            val header = if (peek.request(AnimatableImageHeaderSize.toLong())) {
                peek.readByteArray(AnimatableImageHeaderSize.toLong())
            } else {
                peek.readByteArray()
            }
            return if (hasAnimatableImageHeader(header)) AnimatedSkiaDecoder(result.source, options, maxTotalBytes) else null
        }
    }

    companion object {
        /** 1 枚の画像の全コマの合計の上限。メモリキャッシュ（最大 64MB）を 1 枚で埋めないようにする。 */
        const val DefaultMaxTotalBytes = 16L * 1024 * 1024
    }
}

/**
 * [index] のコマを [work] に描く。途中で切れていて一部だけ描けたときは false を返す
 * （Skia はそのときも例外を投げるが、描けた部分は [work] に入っている）。
 */
private fun readFrame(codec: Codec, work: Bitmap, index: Int, prior: Int): Boolean =
    try {
        codec.readPixels(work, index, prior)
        true
    } catch (e: IllegalArgumentException) {
        if (e.message?.startsWith("Incomplete input") == true) false else throw e
    }

/** [source] を [width]x[height] に描いた不変の Bitmap（大きさが同じなら複製になる）。 */
private fun scaled(source: Bitmap, width: Int, height: Int): Bitmap {
    val result = Bitmap()
    check(result.allocPixels(ImageInfo.makeN32Premul(width, height))) { "AnimatedSkiaDecoder: allocPixels failed" }
    // 作業用は書き換え可能なので、makeFromBitmap はその時点の画素を写し取る。
    val image = Image.makeFromBitmap(source)
    val canvas = Canvas(result)
    try {
        canvas.drawImageRect(
            image,
            Rect.makeWH(source.width.toFloat(), source.height.toFloat()),
            Rect.makeWH(width.toFloat(), height.toFloat()),
            FilterMipmap(FilterMode.LINEAR, MipmapMode.NONE),
            null,
            true,
        )
    } finally {
        canvas.close()
        image.close()
    }
    result.setImmutable()
    return result
}

/** iOS・Web の ImageLoader に、GIF・アニメーション WebP を動かすデコーダーを足す。 */
internal fun ComponentRegistry.Builder.addAnimatedSkiaDecoder() {
    add(AnimatedOnlyDecoderFactory(AnimatedSkiaDecoder.Factory()))
}
