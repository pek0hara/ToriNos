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
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import okio.BufferedSource
import okio.use
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFRetain
import platform.CoreFoundation.CFStringRef
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGColorSpaceCreateWithName
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextDrawImage
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageGetHeight
import platform.CoreGraphics.CGImageGetWidth
import platform.CoreGraphics.CGImageRef
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.kCGBitmapByteOrder32Little
import platform.CoreGraphics.kCGColorSpaceSRGB
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSNumber
import platform.ImageIO.CGImageSourceCopyPropertiesAtIndex
import platform.ImageIO.CGImageSourceCreateThumbnailAtIndex
import platform.ImageIO.CGImageSourceCreateWithData
import platform.ImageIO.kCGImagePropertyOrientation
import platform.ImageIO.kCGImagePropertyPixelHeight
import platform.ImageIO.kCGImagePropertyPixelWidth
import platform.ImageIO.kCGImageSourceCreateThumbnailFromImageAlways
import platform.ImageIO.kCGImageSourceCreateThumbnailWithTransform
import platform.ImageIO.kCGImageSourceShouldCacheImmediately
import platform.ImageIO.kCGImageSourceThumbnailMaxPixelSize
import kotlin.math.ceil
import kotlin.math.max

internal actual fun ComponentRegistry.Builder.addPlatformImageDecoders() {
    add(ImageIoDecoder.Factory())
    addAnimatedSkiaDecoder()
}

/**
 * AVIF・HEIC を iOS の ImageIO で読むデコーダー。
 *
 * iOS の Coil は Skia で画像を読むが、Skia (Skiko) は AVIF・HEIC を読めず `Image::makeFromEncoded` で失敗する。
 * プロフィールのアイコンを AVIF にしている人がいて(blossoml3001.site など)、iOS ではアイコンだけが出なかった。
 * ImageIO は iOS 16 以降で AVIF を読めるので、HEIF 系の画像だけここで読み、他は今までどおり Skia に任せる。
 *
 * アイコンは大きな写真のこともあるので、ImageIO のサムネイル作成で表示サイズまで縮めてから取り出す
 * (元の大きさで一度展開しない)。向き(EXIF の Orientation)もここで反映する。
 */
internal class ImageIoDecoder(
    private val source: ImageSource,
    private val options: Options,
) : Decoder {

    override suspend fun decode(): DecodeResult {
        val bytes = source.source().use { it.readByteArray() }
        return decodeWithImageIo(bytes, options)
    }

    class Factory : Decoder.Factory {
        override fun create(result: SourceFetchResult, options: Options, imageLoader: ImageLoader): Decoder? =
            if (isHeifImage(result.source.source())) ImageIoDecoder(result.source, options) else null
    }
}

/** ISO BMFF の `ftyp` の主ブランドが HEIF 系(AVIF・HEIC)か。読み進めずに先頭だけ見る。 */
internal fun isHeifImage(source: BufferedSource): Boolean {
    val peek = source.peek()
    if (!peek.request(12)) return false
    val header = peek.readByteArray(12)
    if (header.decodeToString(4, 8) != "ftyp") return false
    return header.decodeToString(8, 12) in HeifBrands
}

private val HeifBrands = setOf(
    "avif", "avis",
    "heic", "heix", "heim", "heis", "hevc", "hevx", "hevm", "hevs",
    "mif1", "msf1",
)

@OptIn(ExperimentalForeignApi::class)
private fun decodeWithImageIo(bytes: ByteArray, options: Options): DecodeResult {
    require(bytes.isNotEmpty()) { "ImageIO: empty image" }
    val data = bytes.usePinned { CFDataCreate(null, it.addressOf(0).reinterpret(), bytes.size.convert()) }
        ?: error("ImageIO: CFDataCreate failed")
    try {
        val imageSource = CGImageSourceCreateWithData(data, null)
            ?: throw IllegalArgumentException("ImageIO: cannot open image")
        try {
            val (srcWidth, srcHeight) = displayedSize(imageSource)
                ?: throw IllegalArgumentException("ImageIO: no image size")
            val maxPixelSize = targetMaxPixelSize(srcWidth, srcHeight, options)
            val thumbnailOptions = cfDictionary(
                kCGImageSourceCreateThumbnailFromImageAlways to true,
                kCGImageSourceCreateThumbnailWithTransform to true,
                kCGImageSourceShouldCacheImmediately to true,
                kCGImageSourceThumbnailMaxPixelSize to maxPixelSize,
            )
            val image = try {
                CGImageSourceCreateThumbnailAtIndex(imageSource, 0u, thumbnailOptions?.reinterpret())
            } finally {
                thumbnailOptions?.let(::CFRelease)
            } ?: throw IllegalArgumentException("ImageIO: cannot decode image")
            try {
                val bitmap = image.toSkiaBitmap()
                return DecodeResult(
                    image = bitmap.asImage(),
                    isSampled = bitmap.width < srcWidth || bitmap.height < srcHeight,
                )
            } finally {
                CGImageRelease(image)
            }
        } finally {
            CFRelease(imageSource)
        }
    } finally {
        CFRelease(data)
    }
}

/** Coil の Skia 版と同じ決め方で縮める倍率を出し、長い辺の画素数にする。 */
private fun targetMaxPixelSize(srcWidth: Int, srcHeight: Int, options: Options): Int {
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
    return max(1, ceil(max(srcWidth, srcHeight) * multiplier).toInt())
}

/** 向きを反映した後の幅と高さ。Orientation 5〜8 は 90 度回すので縦横が入れ替わる。 */
@OptIn(ExperimentalForeignApi::class)
private fun displayedSize(imageSource: platform.ImageIO.CGImageSourceRef): Pair<Int, Int>? {
    val properties = CGImageSourceCopyPropertiesAtIndex(imageSource, 0u, null) ?: return null
    val map = CFBridgingRelease(properties) as? Map<*, *> ?: return null
    val width = map[kCGImagePropertyPixelWidth.toKey()].toIntOrNull() ?: return null
    val height = map[kCGImagePropertyPixelHeight.toKey()].toIntOrNull() ?: return null
    val orientation = map[kCGImagePropertyOrientation.toKey()].toIntOrNull() ?: 1
    return if (orientation in 5..8) height to width else width to height
}

private fun Any?.toIntOrNull(): Int? = when (this) {
    is Number -> toInt()
    is NSNumber -> intValue
    else -> null
}

/** ImageIO の定数(CFString)を、Kotlin の Map のキーとして使える文字列にする。 */
@OptIn(ExperimentalForeignApi::class)
private fun CFStringRef?.toKey(): Any? = CFBridgingRelease(CFRetain(this))

/** 呼んだ側で CFRelease する。 */
@OptIn(ExperimentalForeignApi::class)
private fun cfDictionary(vararg entries: Pair<CFStringRef?, Any>): CFDictionaryRef? =
    CFBridgingRetain(entries.associate { (key, value) -> key.toKey() to value })?.reinterpret()

/** Skia の N32 (iOS では BGRA・乗算済みアルファ) と同じ並びで描き出す。 */
@OptIn(ExperimentalForeignApi::class)
private fun CGImageRef.toSkiaBitmap(): Bitmap {
    val width = CGImageGetWidth(this).toInt()
    val height = CGImageGetHeight(this).toInt()
    val rowBytes = width * 4
    val pixels = ByteArray(rowBytes * height)
    val colorSpace = CGColorSpaceCreateWithName(kCGColorSpaceSRGB)
    try {
        pixels.usePinned { pinned ->
            val context = CGBitmapContextCreate(
                data = pinned.addressOf(0),
                width = width.convert(),
                height = height.convert(),
                bitsPerComponent = 8u,
                bytesPerRow = rowBytes.convert(),
                space = colorSpace,
                bitmapInfo = CGImageAlphaInfo.kCGImageAlphaPremultipliedFirst.value or kCGBitmapByteOrder32Little,
            ) ?: error("ImageIO: CGBitmapContextCreate failed")
            try {
                CGContextDrawImage(context, CGRectMake(0.0, 0.0, width.toDouble(), height.toDouble()), this)
            } finally {
                CGContextRelease(context)
            }
        }
    } finally {
        CGColorSpaceRelease(colorSpace)
    }
    val bitmap = Bitmap()
    val info = ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.PREMUL)
    check(bitmap.installPixels(info, pixels, rowBytes)) { "ImageIO: installPixels failed" }
    bitmap.setImmutable()
    return bitmap
}
