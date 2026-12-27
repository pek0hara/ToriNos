package com.nostr.torinos.model

import com.nostr.torinos.crypto.Bech32
import com.nostr.torinos.crypto.fromHex
import com.nostr.torinos.crypto.hexToNpub
import com.nostr.torinos.crypto.toHex

data class NostrEventReference(
    val eventId: String,
    val relayUrls: List<String> = emptyList(),
    val authorPubkey: String? = null,
)

/** naddr が指すアドレス指定可能イベント。[address]は `kind:pubkey:identifier`。 */
data class NostrAddressReference(
    val kind: Int,
    val pubkey: String,
    val identifier: String,
    val relayUrls: List<String> = emptyList(),
) {
    val address: String get() = "$kind:$pubkey:$identifier"
}

data class NostrProfileReference(
    val npub: String,
    val pubkey: String,
    val start: Int = 0,
    val endExclusive: Int = npub.length,
)

private val nostrUriRegex = Regex(
    pattern = """\b(?:nostr:)?([a-z0-9]+1[qpzry9x8gf2tvdw0s3jn54khce6mua7l]+)""",
    option = RegexOption.IGNORE_CASE,
)

private val profileReferenceRegex = Regex(
    pattern = """\b(?:nostr:)?((?:npub|nprofile|naddr)1[qpzry9x8gf2tvdw0s3jn54khce6mua7l]+)""",
    option = RegexOption.IGNORE_CASE,
)

/**
 * 本文中の人への参照。`npub`、`nprofile`、プロフィール（kind 0）を指す `naddr` を拾う。
 * [NostrProfileReference.npub] は元の書き方によらず npub にそろえ、範囲は本文に書かれた文字全体を指す。
 */
fun extractNpubReferences(text: String): List<NostrProfileReference> =
    profileReferenceRegex.findAll(text)
        .mapNotNull { match ->
            val value = match.groupValues[1]
            val pubkey = when (value.substringBefore('1').lowercase()) {
                "npub" -> decodeNpub(value)
                "nprofile" -> decodeNprofile(value)
                else -> decodeNaddr(value)?.takeIf { it.kind == PROFILE_METADATA_KIND }?.pubkey
            } ?: return@mapNotNull null
            NostrProfileReference(
                npub = if (value.startsWith("npub", ignoreCase = true)) value else hexToNpub(pubkey),
                pubkey = pubkey,
                start = match.range.first,
                endExclusive = match.range.last + 1,
            )
        }
        .toList()

private const val PROFILE_METADATA_KIND = 0

fun extractNostrEventReferences(text: String): List<NostrEventReference> =
    nostrUriRegex.findAll(text)
        .mapNotNull { decodeNostrEventReference(it.groupValues[1]) }
        .distinctBy { it.eventId }
        .toList()

/** 本文中の `nostr:naddr1...` を出現順に重複なく取り出す。 */
fun extractNostrAddressReferences(text: String): List<NostrAddressReference> =
    nostrUriRegex.findAll(text)
        .mapNotNull { decodeNaddr(it.groupValues[1]) }
        .distinctBy { it.address }
        .toList()

fun decodeNaddr(bech32: String): NostrAddressReference? = runCatching {
    val (hrp, bytes) = Bech32.decode(bech32.removePrefix("nostr:"))
    if (hrp != "naddr") return@runCatching null
    var index = 0
    var identifier: String? = null
    val relays = mutableListOf<String>()
    var pubkey: String? = null
    var kind: Int? = null
    while (index + 2 <= bytes.size) {
        val type = bytes[index].toInt() and 0xFF
        val length = bytes[index + 1].toInt() and 0xFF
        index += 2
        if (index + length > bytes.size) return@runCatching null
        val value = bytes.copyOfRange(index, index + length)
        index += length
        when (type) {
            0 -> if (identifier == null) identifier = value.decodeToString()
            1 -> relays += value.decodeToString()
            2 -> if (length == 32 && pubkey == null) pubkey = value.toHex()
            3 -> if (length == 4 && kind == null) {
                kind = value.fold(0) { acc, byte -> (acc shl 8) or (byte.toInt() and 0xFF) }
            }
        }
    }
    NostrAddressReference(
        kind = kind ?: return@runCatching null,
        pubkey = pubkey ?: return@runCatching null,
        identifier = identifier ?: return@runCatching null,
        relayUrls = relays.distinct(),
    )
}.getOrNull()

/** 本文から、引用として別に表示する参照（投稿の note/nevent と記事の naddr）を取り除く。 */
fun stripNostrEventUris(text: String): String =
    nostrUriRegex.replace(text) { match ->
        val value = match.groupValues[1]
        val quoted = decodeNostrEventReference(value) != null ||
            decodeNaddr(value)?.kind == NIP23_ARTICLE_KIND
        if (quoted) "" else match.value
    }.trim()

/** 本文中で引用している記事（kind 30023 の naddr）。出現順に重複なく返す。 */
fun extractArticleQuoteReferences(text: String): List<NostrAddressReference> =
    extractNostrAddressReferences(text).filter { it.kind == NIP23_ARTICLE_KIND }

fun NostrEvent.replyTargetId(): String? {
    if (kind == COMMENT_EVENT_KIND) {
        return tags.lastOrNull { it.firstOrNull() == "e" }?.getOrNull(1)
            ?: tags.firstOrNull { it.firstOrNull() == "E" }?.getOrNull(1)
    }
    // NIP-10: `reply` の印、無ければ `root` の印（ルートへの直接の返信）。印の無い古い書き方は最後の e タグ。
    // `mention` の印は引用なので返信先にしない。
    val eTags = tags.filter { it.firstOrNull() == "e" }
    return eTags.firstOrNull { it.getOrNull(3) == "reply" }?.getOrNull(1)
        ?: eTags.firstOrNull { it.getOrNull(3) == "root" }?.getOrNull(1)
        ?: eTags.lastOrNull { it.getOrNull(3) != "mention" }?.getOrNull(1)
}

const val COMMENT_EVENT_KIND = 1111

/** タイムラインの返信として読むコメントの、スレッドの元（`K`）の種類。投稿と投票。 */
val TIMELINE_COMMENT_ROOT_KINDS = listOf("1", POLL_EVENT_KIND.toString())

fun NostrEvent.channelRootId(): String? {
    val eTags = tags.filter { it.firstOrNull() == "e" }
    return eTags.firstOrNull { it.getOrNull(3) == "root" }?.getOrNull(1)
        ?: eTags.firstOrNull()?.getOrNull(1)
}

/**
 * タグで引用先として指しているもの。`q` タグと、`mention` の印の `e` タグ（NIP-18 の `q` より前の書き方）。
 * `q` の値は記事などのアドレスのこともある。
 */
fun NostrEvent.quoteTagTargets(): List<String> = tags
    .filter { it.isQuoteTag() }
    .mapNotNull { it.getOrNull(1) }
    .distinct()

/** `q` タグか `mention` の印の `e` タグ。 */
fun List<String>.isQuoteTag(): Boolean =
    firstOrNull() == "q" || (firstOrNull() == "e" && getOrNull(3) == "mention")

/** 引用タグの作者ヒント。`q` は添字3、`e` は添字3が印なので添字4（NIP-10）。 */
fun List<String>.quoteTagAuthorHint(): String? =
    if (firstOrNull() == "q") getOrNull(3) else getOrNull(4)

fun quotedEventIds(event: NostrEvent): List<String> {
    val qTagIds = event.tags
        .filter { it.firstOrNull() == "q" }
        .mapNotNull { it.getOrNull(1) }
    val uriIds = extractNostrEventReferences(event.content).map { it.eventId }
    return (qTagIds + uriIds).distinct()
}

fun decodeNostrEventReference(bech32: String): NostrEventReference? = runCatching {
    val (hrp, bytes) = Bech32.decode(bech32)
    when (hrp) {
        "note" -> {
            require(bytes.size == 32) { "note payload must be 32 bytes" }
            NostrEventReference(eventId = bytes.toHex())
        }
        "nevent" -> decodeNevent(bytes)
        else -> null
    }
}.getOrNull()

fun decodeNpub(bech32: String): String? = runCatching {
    val (hrp, bytes) = Bech32.decode(bech32)
    require(hrp == "npub") { "npub payload expected" }
    require(bytes.size == 32) { "npub payload must be 32 bytes" }
    bytes.toHex()
}.getOrNull()

/** NIP-19 の nprofile から公開鍵（TLV 0 番）を取り出す。 */
fun decodeNprofile(bech32: String): String? = runCatching {
    val (hrp, bytes) = Bech32.decode(bech32)
    if (hrp != "nprofile") return@runCatching null
    var index = 0
    while (index + 2 <= bytes.size) {
        val type = bytes[index].toInt() and 0xFF
        val length = bytes[index + 1].toInt() and 0xFF
        index += 2
        if (index + length > bytes.size) return@runCatching null
        if (type == 0 && length == 32) return@runCatching bytes.copyOfRange(index, index + length).toHex()
        index += length
    }
    null
}.getOrNull()

/** 本文中の人への参照（[extractNpubReferences]）が指す公開鍵。 */
fun extractMentionedPubkeys(text: String): Set<String> =
    extractNpubReferences(text).mapTo(mutableSetOf()) { it.pubkey }

fun encodeNevent(
    eventId: String,
    relayUrls: List<String> = emptyList(),
    authorPubkey: String? = null,
): String {
    val eventIdBytes = eventId.fromHex()
    require(eventIdBytes.size == 32) { "event id must be 32 bytes" }

    val authorPubkeyBytes = authorPubkey?.fromHex()?.also {
        require(it.size == 32) { "author pubkey must be 32 bytes" }
    }

    val tlv = buildList {
        addTlv(type = 0, value = eventIdBytes)
        relayUrls.distinct().forEach { relayUrl ->
            addTlv(type = 1, value = relayUrl.encodeToByteArray())
        }
        if (authorPubkeyBytes != null) {
            addTlv(type = 2, value = authorPubkeyBytes)
        }
    }.toByteArray()

    return Bech32.encode("nevent", tlv)
}

/**
 * NIP-19 の naddr。記事などのアドレス指定可能イベントを `kind:pubkey:identifier` で指す。
 * TLV は 0: 識別子（d タグ。空でもよい）、1: リレー、2: 作成者、3: kind（32ビット big-endian）。
 */
fun encodeNaddr(
    kind: Int,
    pubkey: String,
    identifier: String,
    relayUrls: List<String> = emptyList(),
): String {
    val pubkeyBytes = pubkey.fromHex()
    require(pubkeyBytes.size == 32) { "author pubkey must be 32 bytes" }
    require(kind >= 0) { "kind must not be negative" }
    val tlv = buildList {
        addTlv(type = 0, value = identifier.encodeToByteArray())
        relayUrls.distinct().forEach { relayUrl ->
            addTlv(type = 1, value = relayUrl.encodeToByteArray())
        }
        addTlv(type = 2, value = pubkeyBytes)
        addTlv(
            type = 3,
            value = byteArrayOf(
                (kind ushr 24).toByte(),
                (kind ushr 16).toByte(),
                (kind ushr 8).toByte(),
                kind.toByte(),
            ),
        )
    }.toByteArray()
    return Bech32.encode("naddr", tlv)
}

private fun MutableList<Byte>.addTlv(type: Int, value: ByteArray) {
    require(type in 0..255) { "TLV type out of range: $type" }
    require(value.size <= 255) { "TLV value too long: ${value.size}" }
    add(type.toByte())
    add(value.size.toByte())
    addAll(value.toList())
}

private fun decodeNevent(bytes: ByteArray): NostrEventReference? {
    var index = 0
    var eventId: String? = null
    val relays = mutableListOf<String>()
    var authorPubkey: String? = null

    while (index + 2 <= bytes.size) {
        val type = bytes[index].toInt() and 0xFF
        val length = bytes[index + 1].toInt() and 0xFF
        index += 2
        if (index + length > bytes.size) return null
        val value = bytes.copyOfRange(index, index + length)
        index += length

        when (type) {
            0 -> if (length == 32 && eventId == null) eventId = value.toHex()
            1 -> relays += value.decodeToString()
            2 -> if (length == 32 && authorPubkey == null) authorPubkey = value.toHex()
        }
    }

    return eventId?.let {
        NostrEventReference(
            eventId = it,
            relayUrls = relays.distinct(),
            authorPubkey = authorPubkey,
        )
    }
}
