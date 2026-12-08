package com.nostr.torinos.model

import com.nostr.torinos.emoji.CustomEmojiCodeRegex

private val webUrlRegex = Regex("""https?://\S+""")
private val spotifySearchUriRegex = Regex("""spotify:search:[^\r\n]+""")
private val toriNosUriRegex = Regex("""torinos://\S+""", RegexOption.IGNORE_CASE)

data class ExtractedWebUrl(
    val url: String,
    val start: Int,
    val endExclusive: Int,
)

data class ExtractedClickableUri(
    val uri: String,
    val text: String,
    val start: Int,
    val endExclusive: Int,
)

fun extractWebUrls(content: String): List<String> =
    extractWebUrlMatches(content)
        .map { it.url }
        .distinct()
        .toList()

fun extractWebUrlMatches(content: String): List<ExtractedWebUrl> =
    webUrlRegex.findAll(content)
        .mapNotNull { match ->
            val url = match.value.trimUrlBoundary()
            if (url.isBlank()) {
                null
            } else {
                ExtractedWebUrl(
                    url = url,
                    start = match.range.first,
                    endExclusive = match.range.first + url.length,
                )
            }
        }
        .toList()

fun extractClickableUriMatches(content: String): List<ExtractedClickableUri> =
    (extractWebUrlMatches(content).map { match ->
        ExtractedClickableUri(
            uri = match.url,
            text = match.url,
            start = match.start,
            endExclusive = match.endExclusive,
        )
    } + extractSpotifySearchUriMatches(content) + extractToriNosInviteMatches(content))
        .sortedBy { it.start }

/** 本文の `torinos://join?…`。押すとアプリの中で参加シートを開く。招待でない `torinos://` はリンクにしない。 */
private fun extractToriNosInviteMatches(content: String): List<ExtractedClickableUri> =
    toriNosUriRegex.findAll(content)
        .mapNotNull { match ->
            val uri = match.value.trimUrlBoundary()
            if (!com.nostr.torinos.chat.isToriNosInviteLink(uri)) return@mapNotNull null
            ExtractedClickableUri(uri = uri, text = uri, start = match.range.first, endExclusive = match.range.first + uri.length)
        }
        .toList()

private fun extractSpotifySearchUriMatches(content: String): List<ExtractedClickableUri> =
    spotifySearchUriRegex.findAll(content)
        .mapNotNull { match ->
            val text = match.value.trimSpotifySearchBoundary()
            val query = text.removePrefix("spotify:search:").trim()
            if (query.isBlank()) {
                null
            } else {
                ExtractedClickableUri(
                    uri = "spotify:search:${query.encodeSpotifySearchQuery()}",
                    text = text,
                    start = match.range.first,
                    endExclusive = match.range.first + text.length,
                )
            }
        }
        .toList()

fun truncateTextPreservingWebUrls(
    text: String,
    maxLength: Int,
    ellipsis: String = "…",
): String {
    if (text.length <= maxLength) return text

    val end = extractWebUrlMatches(text)
        .firstOrNull { match -> match.start < maxLength && maxLength < match.endExclusive }
        ?.endExclusive
        ?: maxLength

    return text.take(end).trimEnd() + ellipsis
}

/**
 * 折りたたむかどうかを決める文字数。登録済みのカスタム絵文字と人へのメンション（`nostr:npub…`・`nostr:nprofile…`）は、
 * 画面では絵文字1つ・`@名前` になるので、元の長い文字列ではなく1文字として数える。
 */
fun countTextWithCustomEmojis(
    text: String,
    customEmojiShortcodes: Set<String>,
): Int {
    val tokens = collapsedAtomicTokens(text, customEmojiShortcodes)
    return text.length - tokens.sumOf { it.last - it.first + 1 } + tokens.size
}

fun truncateTextPreservingWebUrlsAndCustomEmojis(
    text: String,
    maxLength: Int,
    customEmojiShortcodes: Set<String>,
    ellipsis: String = "…",
): String {
    if (countTextWithCustomEmojis(text, customEmojiShortcodes) <= maxLength) return text

    val rawLimit = findRawEndForCustomEmojiLength(text, maxLength, customEmojiShortcodes)
    // URL・グループへのリンク（naddr・buzz://）・nostr: の参照は途中で切らない。切ると開けなくなり、メンションは生の文字で出る。
    val protectedRanges = extractWebUrlMatches(text).map { it.start until it.endExclusive } +
        com.nostr.torinos.chat.extractGroupLinks(text).map { it.start until it.endExclusive } +
        nostrEntityRegex.findAll(text).map { it.range }
    val end = protectedRanges
        .firstOrNull { range -> range.first < rawLimit && rawLimit <= range.last }
        ?.let { it.last + 1 }
        ?: rawLimit

    return text.take(end).trimEnd() + ellipsis
}

/** [maxLength] 文字（[countTextWithCustomEmojis] の数え方）に収まる本文の終わりの位置。絵文字とメンションの途中では切らない。 */
internal fun findRawEndForCustomEmojiLength(
    text: String,
    maxLength: Int,
    customEmojiShortcodes: Set<String>,
): Int {
    if (maxLength <= 0) return 0

    var count = 0
    var cursor = 0
    collapsedAtomicTokens(text, customEmojiShortcodes).forEach { token ->
        val plainLength = token.first - cursor
        if (count + plainLength >= maxLength) {
            return cursor + (maxLength - count)
        }
        count += plainLength

        if (count + 1 > maxLength) {
            return token.first
        }
        count += 1
        cursor = token.last + 1
    }

    return (cursor + (maxLength - count)).coerceAtMost(text.length)
}

private val nostrEntityRegex = Regex("""nostr:[a-z]+1[qpzry9x8gf2tvdw0s3jn54khce6mua7l]+""", RegexOption.IGNORE_CASE)

/** 1文字として数える範囲（登録済みのカスタム絵文字と人へのメンション）。重なりのないよう先頭から順に並べる。 */
private fun collapsedAtomicTokens(text: String, customEmojiShortcodes: Set<String>): List<IntRange> {
    val mentions = extractNpubReferences(text).map { it.start until it.endExclusive }
    val emojis = if (customEmojiShortcodes.isEmpty()) {
        emptyList()
    } else {
        CustomEmojiCodeRegex.findAll(text)
            .filter { it.groupValues[1] in customEmojiShortcodes }
            .map { it.range }
            .toList()
    }
    if (emojis.isEmpty()) return mentions
    if (mentions.isEmpty()) return emojis
    val result = mutableListOf<IntRange>()
    var lastEnd = -1
    (mentions + emojis).sortedBy { it.first }.forEach { range ->
        if (range.first > lastEnd) {
            result += range
            lastEnd = range.last
        }
    }
    return result
}

// `…` は折りたたんだ本文の末尾に付ける記号（[truncateTextPreservingWebUrls]）。URL に含めると開く先が変わる。
private fun String.trimUrlBoundary(): String =
    trimEnd('.', ',', ';', ':', ')', ']', '}', '>', '"', '\'', '…')

private fun String.trimSpotifySearchBoundary(): String =
    trimEnd('.', ',', ';', ')', ']', '}', '>', '"', '\'')

private fun String.encodeSpotifySearchQuery(): String {
    val bytes = encodeToByteArray()
    return buildString {
        for (byte in bytes) {
            val value = byte.toInt() and 0xff
            if (value.isUriUnreserved()) {
                append(value.toChar())
            } else {
                append('%')
                append(value.toString(16).uppercase().padStart(2, '0'))
            }
        }
    }
}

private fun Int.isUriUnreserved(): Boolean =
    this in 'A'.code..'Z'.code ||
        this in 'a'.code..'z'.code ||
        this in '0'.code..'9'.code ||
        this == '-'.code ||
        this == '.'.code ||
        this == '_'.code ||
        this == '~'.code
