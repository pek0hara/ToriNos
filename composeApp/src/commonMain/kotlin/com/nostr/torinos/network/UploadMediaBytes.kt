package com.nostr.torinos.network

import com.nostr.torinos.chat.stripJpegMetadata

/**
 * 送る前の JPEG から、位置情報などの付加情報を外す。
 *
 * Blossom はファイルを受け取ったまま置くので、EXIF の位置情報もそのまま公開される。NIP-96 のサーバーも消すとは限らない。
 * 向き（EXIF の Orientation）を消すと写真が横倒しになるため、向きだけは小さな EXIF に入れ直す。
 * 色味が変わらないよう、ICC プロファイルは残す。JPEG でないもの、JPEG として読めないものはそのまま返す。
 */
fun sanitizeJpegForUpload(bytes: ByteArray): ByteArray {
    val stripped = stripJpegMetadata(bytes, keepIcc = true) ?: return bytes
    val orientation = readJpegExifOrientation(bytes)?.takeIf { it in 2..8 } ?: return stripped
    return insertAfterJfifHeader(stripped, minimalOrientationExif(orientation))
}

/** 画像の幅と高さ（向きを反映した見た目の大きさ）。JPEG と PNG だけ読む。 */
fun readImageDimensions(bytes: ByteArray): Pair<Int, Int>? =
    readPngDimensions(bytes) ?: readJpegDimensions(bytes)?.let { (w, h) ->
        if (readJpegExifOrientation(bytes) in 5..8) h to w else w to h
    }

private fun ByteArray.u(i: Int): Int = this[i].toInt() and 0xFF

private fun readPngDimensions(bytes: ByteArray): Pair<Int, Int>? {
    val signature = intArrayOf(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    if (bytes.size < 24 || signature.indices.any { bytes.u(it) != signature[it] }) return null
    if (bytes.decodeToString(12, 16) != "IHDR") return null
    fun int(at: Int) = (bytes.u(at) shl 24) or (bytes.u(at + 1) shl 16) or (bytes.u(at + 2) shl 8) or bytes.u(at + 3)
    val width = int(16)
    val height = int(20)
    return if (width > 0 && height > 0) width to height else null
}

/** JPEG の区切りを順に見る。[visit] が値を返したらそこで止める。 */
private inline fun <T> walkJpegSegments(bytes: ByteArray, visit: (marker: Int, start: Int, length: Int) -> T?): T? {
    if (bytes.size < 4 || bytes.u(0) != 0xFF || bytes.u(1) != 0xD8) return null
    var i = 2
    while (i + 3 < bytes.size) {
        if (bytes.u(i) != 0xFF) return null
        while (i < bytes.size && bytes.u(i) == 0xFF) i++
        if (i + 2 >= bytes.size) return null
        val marker = bytes.u(i)
        i++
        if (marker == 0xD9 || marker == 0xDA) return null
        if (marker == 0x01 || marker in 0xD0..0xD7) continue
        val length = (bytes.u(i) shl 8) or bytes.u(i + 1)
        if (length < 2 || i + length > bytes.size) return null
        visit(marker, i + 2, length - 2)?.let { return it }
        i += length
    }
    return null
}

private fun readJpegDimensions(bytes: ByteArray): Pair<Int, Int>? =
    walkJpegSegments(bytes) { marker, start, length ->
        val isFrame = marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC
        if (!isFrame || length < 5) return@walkJpegSegments null
        val height = (bytes.u(start + 1) shl 8) or bytes.u(start + 2)
        val width = (bytes.u(start + 3) shl 8) or bytes.u(start + 4)
        if (width > 0 && height > 0) width to height else null
    }

/** EXIF の Orientation（1〜8）。なければ null。 */
internal fun readJpegExifOrientation(bytes: ByteArray): Int? =
    walkJpegSegments(bytes) { marker, start, length ->
        if (marker != 0xE1 || length < 14) return@walkJpegSegments null
        if (bytes.decodeToString(start, start + 6) != "Exif\u0000\u0000") return@walkJpegSegments null
        val tiff = start + 6
        val end = start + length
        val bigEndian = when (bytes.decodeToString(tiff, tiff + 2)) {
            "MM" -> true
            "II" -> false
            else -> return@walkJpegSegments null
        }
        fun u16(at: Int) = if (bigEndian) (bytes.u(at) shl 8) or bytes.u(at + 1) else (bytes.u(at + 1) shl 8) or bytes.u(at)
        fun u32(at: Int) = if (bigEndian) {
            (bytes.u(at).toLong() shl 24) or (bytes.u(at + 1).toLong() shl 16) or (bytes.u(at + 2).toLong() shl 8) or bytes.u(at + 3).toLong()
        } else {
            (bytes.u(at + 3).toLong() shl 24) or (bytes.u(at + 2).toLong() shl 16) or (bytes.u(at + 1).toLong() shl 8) or bytes.u(at).toLong()
        }
        val ifd = tiff + u32(tiff + 4)
        if (ifd + 2 > end) return@walkJpegSegments null
        val ifdStart = ifd.toInt()
        val count = u16(ifdStart)
        for (n in 0 until count) {
            val entry = ifdStart + 2 + n * 12
            if (entry + 12 > end) break
            if (u16(entry) == 0x0112) return@walkJpegSegments u16(entry + 8).takeIf { it in 1..8 }
        }
        0 // EXIF はあるが向きがない。探すのをやめる。
    }?.takeIf { it in 1..8 }

/** 向きだけを持つ EXIF の APP1 区切り。 */
private fun minimalOrientationExif(orientation: Int): ByteArray {
    val payload = byteArrayOf(
        0x45, 0x78, 0x69, 0x66, 0x00, 0x00, // "Exif\0\0"
        0x4D, 0x4D, 0x00, 0x2A, // "MM", 42
        0x00, 0x00, 0x00, 0x08, // IFD0 の位置
        0x00, 0x01, // 項目の数
        0x01, 0x12, 0x00, 0x03, 0x00, 0x00, 0x00, 0x01, 0x00, orientation.toByte(), 0x00, 0x00,
        0x00, 0x00, 0x00, 0x00, // 次の IFD はない
    )
    val length = payload.size + 2
    return byteArrayOf(0xFF.toByte(), 0xE1.toByte(), (length shr 8).toByte(), length.toByte()) + payload
}

/** SOI と、あれば JFIF の APP0 の後ろに [segment] を入れる。 */
private fun insertAfterJfifHeader(jpeg: ByteArray, segment: ByteArray): ByteArray {
    var at = 2
    if (jpeg.size > 6 && jpeg.u(2) == 0xFF && jpeg.u(3) == 0xE0) {
        at = 4 + ((jpeg.u(4) shl 8) or jpeg.u(5))
    }
    if (at > jpeg.size) at = 2
    return jpeg.copyOfRange(0, at) + segment + jpeg.copyOfRange(at, jpeg.size)
}
