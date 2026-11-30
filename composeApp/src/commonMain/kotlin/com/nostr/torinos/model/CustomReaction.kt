package com.nostr.torinos.model

import com.nostr.torinos.emoji.emojiTagSetAddress
import com.nostr.torinos.emoji.EmojiSetAddress
import com.nostr.torinos.emoji.normalizeShortcode
import com.nostr.torinos.emoji.parseEmojiTag
import com.nostr.torinos.emoji.toEmojiTag
import com.nostr.torinos.emoji.CustomEmoji

data class CustomReaction(
    val shortcode: String,
    val imageUrl: String,
    val count: Int = 1,
    /** リアクションの `emoji` タグの4要素目（NIP-30）。タップで所属セットを開くのに使う。 */
    val setAddress: EmojiSetAddress? = null,
)

/** カスタム絵文字以外のリアクション。Unicode絵文字と通常の文字列を含む。 */
data class UnicodeReaction(
    val content: String,
    val count: Int = 1,
)

sealed interface ReactionOption {
    val key: String
    val eventContent: String

    data class Unicode(
        val value: String,
    ) : ReactionOption {
        override val key: String = unicodeReactionKey(value)
        override val eventContent: String = value
    }

    /** [setAddress] は送信タグの4要素目。同一性（[key]）には含めない。 */
    data class Custom(
        val shortcode: String,
        val imageUrl: String,
        val setAddress: EmojiSetAddress? = null,
    ) : ReactionOption {
        override val key: String = customReactionKey(shortcode, imageUrl)
        override val eventContent: String = ":${normalizeShortcode(shortcode)}:"
    }
}

fun unicodeReactionKey(value: String): String = "unicode:${value.trim()}"

fun customReactionKey(shortcode: String, imageUrl: String): String =
    "custom:${normalizeShortcode(shortcode)}:${imageUrl.trim()}"

fun ReactionOption.eventTags(eventId: String, eventPubkey: String): List<List<String>> = buildList {
    add(listOf("e", eventId))
    add(listOf("p", eventPubkey))
    if (this@eventTags is ReactionOption.Custom) {
        add(CustomEmoji(shortcode, imageUrl).toEmojiTag(setAddress))
    }
}

fun NostrEvent.toReactionOption(): ReactionOption? =
    toCustomReaction()?.let { ReactionOption.Custom(it.shortcode, it.imageUrl, it.setAddress) }
        ?: toUnicodeReaction()?.let { ReactionOption.Unicode(it.content) }

fun NostrEvent.toCustomReaction(): CustomReaction? {
    if (kind != 7) return null
    val value = content.trim()
    if (value.length < 3 || !value.startsWith(":") || !value.endsWith(":")) return null
    val shortcode = value.substring(1, value.length - 1).takeIf { it.isNotBlank() && ':' !in it } ?: return null
    val tag = tags.firstOrNull { tag -> parseEmojiTag(tag)?.shortcode == shortcode } ?: return null
    val emoji = parseEmojiTag(tag) ?: return null
    return CustomReaction(shortcode = shortcode, imageUrl = emoji.imageUrl, setAddress = emojiTagSetAddress(tag))
}

fun List<CustomReaction>.incrementedWith(reaction: CustomReaction): List<CustomReaction> {
    val existingIndex = indexOfFirst {
        it.shortcode == reaction.shortcode && it.imageUrl == reaction.imageUrl
    }
    if (existingIndex < 0) return this + reaction
    return mapIndexed { index, current ->
        if (index == existingIndex) {
            current.copy(count = current.count + reaction.count, setAddress = current.setAddress ?: reaction.setAddress)
        } else {
            current
        }
    }
}

fun List<CustomReaction>.decrementedWith(reaction: ReactionOption.Custom): List<CustomReaction> =
    mapNotNull { current ->
        if (
            current.shortcode == normalizeShortcode(reaction.shortcode) &&
            current.imageUrl == reaction.imageUrl.trim()
        ) {
            current.copy(count = current.count - 1).takeIf { it.count > 0 }
        } else {
            current
        }
    }

fun NostrEvent.toUnicodeReaction(): UnicodeReaction? {
    if (kind != 7) return null
    val value = content.trim()
    if (toCustomReaction() != null) return null
    if (value.isBlank() || value == "+" || value == "-") return null
    return UnicodeReaction(value)
}

fun String.isUnicodeEmojiReactionContent(): Boolean {
    val value = trim()
    if (value.isBlank() || value == "+" || value == "-") return false
    if (value.length >= 3 && value.startsWith(":") && value.endsWith(":")) return false
    return value.containsEmojiCodePoint()
}

fun List<UnicodeReaction>.incrementedWithUnicodeReaction(
    reaction: UnicodeReaction,
): List<UnicodeReaction> {
    val existingIndex = indexOfFirst { it.content == reaction.content }
    if (existingIndex < 0) return this + reaction
    return mapIndexed { index, current ->
        if (index == existingIndex) current.copy(count = current.count + reaction.count) else current
    }
}

fun List<UnicodeReaction>.decrementedWithUnicodeReaction(
    reaction: ReactionOption.Unicode,
): List<UnicodeReaction> = mapNotNull { current ->
    if (current.content == reaction.value.trim()) {
        current.copy(count = current.count - 1).takeIf { it.count > 0 }
    } else {
        current
    }
}

/**
 * 絵文字だけでできた短い本文か。肌色・ZWJ・異体字セレクタ・キーキャップ・タグ列を含む結合絵文字を通し、
 * 文字が混ざるもの（「わかる😀」）や長い本文は通さない。「最近使った」に入れるかの判定に使う。
 */
fun String.isEmojiOnlyReactionContent(maxLength: Int = MAX_EMOJI_ONLY_REACTION_LENGTH): Boolean {
    val value = trim()
    if (value.isEmpty() || value.length > maxLength) return false
    if (!value.isUnicodeEmojiReactionContent()) return false
    val keycap = value.contains('\u20E3')
    var index = 0
    while (index < value.length) {
        val codePoint = value.codePointAt(index)
        index += if (codePoint >= 0x10000) 2 else 1
        val allowed = codePoint.isEmojiCodePoint() ||
            codePoint == 0x200D || // ZWJ
            codePoint == 0xFE0F || codePoint == 0xFE0E || // 異体字セレクタ
            codePoint in 0xE0020..0xE007F || // タグ列（地域の旗）
            (keycap && (codePoint in '0'.code..'9'.code || codePoint == '#'.code || codePoint == '*'.code))
        if (!allowed) return false
    }
    return true
}

private const val MAX_EMOJI_ONLY_REACTION_LENGTH = 16

private fun String.codePointAt(index: Int): Int {
    val first = this[index].code
    return if (first in 0xD800..0xDBFF && index + 1 < length && this[index + 1].code in 0xDC00..0xDFFF) {
        0x10000 + ((first - 0xD800) shl 10) + (this[index + 1].code - 0xDC00)
    } else {
        first
    }
}

private fun Int.isEmojiCodePoint(): Boolean =
    this == 0x00A9 ||
        this == 0x00AE ||
        this == 0x203C ||
        this == 0x2049 ||
        this == 0x20E3 ||
        this in 0x2100..0x27FF ||
        this in 0x2B00..0x2BFF ||
        this in 0x1F000..0x1FAFF

private fun String.containsEmojiCodePoint(): Boolean {
    var index = 0
    while (index < length) {
        val codePoint = codePointAt(index)
        if (codePoint.isEmojiCodePoint()) return true
        index += if (codePoint >= 0x10000) 2 else 1
    }
    return false
}

/** NIP-25: 空文字も「いいね」。絵文字や低評価は含めない。 */
fun NostrEvent.isLikeReaction(): Boolean = kind == 7 && content.trim().let { it == "+" || it.isEmpty() }
