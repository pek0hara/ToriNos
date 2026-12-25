package com.nostr.torinos.ui.components

// GIF・アニメーション WebP の見分け。docs/gif-support-design.md §3.3・§4。

/**
 * アニメーション用のデコーダーに回す形式か、先頭のバイト列だけで決める。
 * GIF は 1 コマかどうかを読み進めないと分からないのですべて true、WebP は VP8X のアニメーションのビットで決める。
 */
internal fun hasAnimatableImageHeader(header: ByteArray): Boolean = isGif(header) || isAnimatedWebp(header)

/** デコーダーを選ぶときに読む先頭のバイト数（WebP の VP8X の flags まで）。 */
internal const val AnimatableImageHeaderSize = 21

/** 2 コマ以上ある GIF、またはアニメーション WebP か。投稿で JPEG にせずそのまま上げるかを決める。 */
internal fun isAnimatedImage(bytes: ByteArray): Boolean = animatedImageMimeType(bytes) != null

/** 動く画像ならその MIME タイプ、そうでなければ null。 */
internal fun animatedImageMimeType(bytes: ByteArray): String? = when {
    isGif(bytes) -> "image/gif".takeIf { gifHasMultipleFrames(bytes) }
    isAnimatedWebp(bytes) -> "image/webp"
    else -> null
}

private fun isGif(bytes: ByteArray): Boolean =
    bytes.size >= 6 && bytes.startsWithAscii(0, "GIF8") && (bytes[4] == '7'.code.toByte() || bytes[4] == '9'.code.toByte()) &&
        bytes[5] == 'a'.code.toByte()

/** `RIFF....WEBPVP8X` の flags（20 バイト目）のアニメーションのビット。 */
private fun isAnimatedWebp(bytes: ByteArray): Boolean =
    bytes.size >= 21 && bytes.startsWithAscii(0, "RIFF") && bytes.startsWithAscii(8, "WEBPVP8X") &&
        (bytes[20].toInt() and 0x02) != 0

/** GIF のブロックをたどり、画像ブロック（0x2C）が 2 つ以上あるか。壊れていたら false。 */
private fun gifHasMultipleFrames(bytes: ByteArray): Boolean {
    var pos = 13
    if (bytes.size < pos) return false
    val screenFlags = bytes[10].toInt() and 0xFF
    if (screenFlags and 0x80 != 0) pos += 3 * (1 shl ((screenFlags and 0x07) + 1))
    var frames = 0
    while (pos < bytes.size) {
        when (bytes[pos].toInt() and 0xFF) {
            // 拡張ブロック: 種類の 1 バイトの後にサブブロックが続く。
            0x21 -> pos = skipSubBlocks(bytes, pos + 2) ?: return false
            0x2C -> {
                if (pos + 10 > bytes.size) return false
                val imageFlags = bytes[pos + 9].toInt() and 0xFF
                pos += 10
                if (imageFlags and 0x80 != 0) pos += 3 * (1 shl ((imageFlags and 0x07) + 1))
                // LZW の最小コードサイズの 1 バイトの後に画像データのサブブロックが続く。
                pos = skipSubBlocks(bytes, pos + 1) ?: return false
                frames++
                if (frames >= 2) return true
            }
            else -> return false // 0x3B（終わり）か、壊れている
        }
    }
    return false
}

/** [start] から始まるサブブロックの並びを読み飛ばし、終わりの 0 の次の位置を返す。途中で切れていたら null。 */
private fun skipSubBlocks(bytes: ByteArray, start: Int): Int? {
    var pos = start
    while (pos < bytes.size) {
        val size = bytes[pos].toInt() and 0xFF
        pos += 1
        if (size == 0) return pos
        pos += size
    }
    return null
}

private fun ByteArray.startsWithAscii(offset: Int, text: String): Boolean =
    size >= offset + text.length && text.indices.all { this[offset + it] == text[it].code.toByte() }
