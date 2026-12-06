package com.nostr.torinos.model

/** [decodeHiddenTexts] の逆。UTF-8 の各バイトを U+E00F0 + byte（サロゲートペア）にする。 */
internal fun encodeHiddenText(text: String): String = buildString {
    text.encodeToByteArray().forEach { byte ->
        append('\uDB40')
        append((0xDCF0 + (byte.toInt() and 0xFF)).toChar())
    }
}

/**
 * 本文に埋め込まれた隠し文字ひとつ。[start] から [end] までが見えない文字で、
 * [carrierStart] から [start] までがそれを運ぶ直前の絵文字（タップで開く対象）。
 * 直前が空白・行頭のときは運ぶ文字がないので [carrierStart] は null。
 */
internal data class HiddenTextRun(
    val carrierStart: Int?,
    val start: Int,
    val end: Int,
    val message: String,
)

internal fun decodeHiddenTexts(text: String): List<String> = findHiddenTextRuns(text).map { it.message }

/** Gyouza encodes each UTF-8 byte as U+E00F0 + byte. No platform regex is needed. */
internal fun findHiddenTextRuns(text: String): List<HiddenTextRun> {
    val results = mutableListOf<HiddenTextRun>()
    var index = 0
    while (index + 1 < text.length) {
        if (!text.isHiddenByteAt(index)) {
            index++
            continue
        }
        val start = index
        while (index + 1 < text.length && text.isHiddenByteAt(index)) index += 2
        val bytes = ByteArray((index - start) / 2) { offset ->
            (text[start + offset * 2 + 1].code - 0xDCF0).toByte()
        }
        // Ignore malformed sequences rather than presenting replacement characters as a message.
        val decoded = try {
            bytes.decodeToString(throwOnInvalidSequence = true)
        } catch (_: CharacterCodingException) {
            null
        }
        if (!decoded.isNullOrBlank() && decoded.any { !it.isISOControl() && !it.isWhitespace() }) {
            results += HiddenTextRun(hiddenCarrierStart(text, start), start, index, decoded)
        }
    }
    return results
}

/**
 * [end] の直前にある1文字（絵文字なら肌色・異体字セレクタ・ZWJ でつながった全体、国旗は2文字）の先頭。
 * 空白か行頭なら null。
 */
internal fun hiddenCarrierStart(text: String, end: Int): Int? {
    var index = end
    fun codePointBefore(at: Int): Pair<Int, Int>? {
        if (at <= 0) return null
        val low = text[at - 1]
        if (low.isLowSurrogate() && at >= 2 && text[at - 2].isHighSurrogate()) {
            val high = text[at - 2]
            return Pair(0x10000 + ((high.code - 0xD800) shl 10) + (low.code - 0xDC00), at - 2)
        }
        return Pair(low.code, at - 1)
    }
    fun isModifier(cp: Int) = cp in 0xFE00..0xFE0F || cp in 0x1F3FB..0x1F3FF || cp == 0x20E3 || cp in 0xE0020..0xE007F
    fun isRegionalIndicator(cp: Int) = cp in 0x1F1E6..0x1F1FF

    while (true) {
        var (cp, cpStart) = codePointBefore(index) ?: return if (index == end) null else index
        // 修飾だけが続く間は戻る（土台の文字まで）。
        while (isModifier(cp)) {
            val previous = codePointBefore(cpStart) ?: return cpStart
            cp = previous.first
            cpStart = previous.second
        }
        if (index == end && (cp.toChar().isWhitespace() && cp < 0x10000)) return null
        index = cpStart
        if (isRegionalIndicator(cp)) {
            val previous = codePointBefore(index)
            if (previous != null && isRegionalIndicator(previous.first)) index = previous.second
            return index
        }
        // ZWJ でつながる前の絵文字も含める。
        if (index > 0 && text[index - 1] == '\u200D' && index >= 2) {
            index -= 1
            continue
        }
        return index
    }
}

/**
 * 入力中の本文で、カーソル [cursor] が運ぶ絵文字に触れている隠し文字（タップでプレビューを出す対象）。
 * カスタム絵文字は本文では `:shortcode:` なので、その全体を運ぶ絵文字とみなす（[HiddenTextRun.carrierStart] を広げる）。
 * 2つが接するときは、カーソルの後ろにある絵文字の方を選ぶ。
 */
internal fun draftHiddenTextAt(text: String, cursor: Int): HiddenTextRun? {
    val runs = draftHiddenTextRuns(text)
    return runs.firstOrNull { cursor == it.carrierStart }
        ?: runs.firstOrNull { cursor > it.carrierStart!! && cursor <= it.end }
}

/** 入力中の本文で、運ぶ絵文字のある隠し文字。[HiddenTextRun.carrierStart] は `:shortcode:` 全体に広げてある。 */
internal fun draftHiddenTextRuns(text: String): List<HiddenTextRun> =
    findHiddenTextRuns(text).mapNotNull { run ->
        val carrierStart = run.carrierStart ?: return@mapNotNull null
        run.copy(carrierStart = shortcodeStartBefore(text, run.start) ?: carrierStart)
    }

/** [end] の直前が `:shortcode:` ならその先頭の `:` の位置。 */
private fun shortcodeStartBefore(text: String, end: Int): Int? {
    if (end < 3 || text[end - 1] != ':') return null
    var index = end - 2
    while (index >= 0 && end - index <= 66) {
        val c = text[index]
        if (c == ':') return index.takeIf { it < end - 2 }
        if (!(c.isLetterOrDigit() && c.code < 128) && c != '_' && c != '-') return null
        index--
    }
    return null
}

private fun String.isHiddenByteAt(index: Int): Boolean =
    this[index] == '\uDB40' && this[index + 1] in '\uDCF0'..'\uDDEF'
