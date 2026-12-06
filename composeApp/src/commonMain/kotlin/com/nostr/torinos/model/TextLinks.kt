package com.nostr.torinos.model

import com.nostr.torinos.emoji.EmojiSetAddress

/**
 * 本文の中の押せるリンク。フィードの本文（[com.nostr.torinos.ui.components.LinkedText]）と
 * Buzz の Markdown の本文（[com.nostr.torinos.chat.withAutolinks]）で同じものを拾い、同じ文字で出す。
 */
sealed class TextLink(val start: Int, val endExclusive: Int) {
    /** Web の URL など。[text] は本文の文字、[uri] は開く先。 */
    class Uri(start: Int, endExclusive: Int, val uri: String, val text: String) : TextLink(start, endExclusive)

    /** 人へのリンク（`nostr:npub1…` / `npub1…`）。 */
    class Profile(start: Int, endExclusive: Int, val pubkey: String, val npub: String) : TextLink(start, endExclusive)

    class Hashtag(start: Int, endExclusive: Int, val tag: String) : TextLink(start, endExclusive)

    /** グループへのリンク（kind 39000 の naddr、`buzz://message`・`buzz://channel`）。 */
    class Group(start: Int, endExclusive: Int, val uri: String) : TextLink(start, endExclusive)

    /**
     * 人・記事・グループ以外を指す naddr（絵文字セット、ライブ配信、予定など）。長い文字列の代わりに
     * 種類の名前（[addressLinkLabel]）を出し、押したら [addressLinkTarget] で開く。[naddr] は `nostr:` を除いた小文字。
     */
    class Address(start: Int, endExclusive: Int, val naddr: String, val reference: NostrAddressReference) :
        TextLink(start, endExclusive) {
        val kind: Int get() = reference.kind
    }
}

private val addressLinkRegex = Regex("""\b(?:nostr:)?(naddr1[qpzry9x8gf2tvdw0s3jn54khce6mua7l]+)""", RegexOption.IGNORE_CASE)

private val hashtagTextRegex = Regex("""(?<![\p{L}\p{N}_])#[\p{L}\p{N}_]+""")

/**
 * 本文の中のリンクを、重ならないように出現順で返す。
 * グループへのリンクを先に取り、残りは先に始まるもの（同じ位置なら長いもの）を取る。
 */
fun findTextLinks(
    text: String,
    web: Boolean = true,
    profiles: Boolean = true,
    groups: Boolean = true,
    hashtags: Boolean = false,
    addresses: Boolean = true,
): List<TextLink> {
    val groupLinks = if (groups) {
        com.nostr.torinos.chat.extractGroupLinks(text).map { TextLink.Group(it.start, it.endExclusive, it.uri) }
    } else {
        emptyList()
    }
    val others = buildList {
        if (web) {
            extractClickableUriMatches(text).forEach { add(TextLink.Uri(it.start, it.endExclusive, it.uri, it.text)) }
        }
        if (profiles) {
            extractNpubReferences(text).forEach { add(TextLink.Profile(it.start, it.endExclusive, it.pubkey, it.npub.lowercase())) }
        }
        if (addresses) {
            addressLinkRegex.findAll(text).forEach { match ->
                val naddr = match.groupValues[1].lowercase()
                val reference = addressLinkReference(naddr) ?: return@forEach
                add(TextLink.Address(match.range.first, match.range.last + 1, naddr, reference))
            }
        }
        if (hashtags) {
            hashtagTextRegex.findAll(text).forEach { add(TextLink.Hashtag(it.range.first, it.range.last + 1, it.value.removePrefix("#"))) }
        }
    }
    val kept = groupLinks.toMutableList<TextLink>()
    others.sortedWith(compareBy<TextLink> { it.start }.thenByDescending { it.endExclusive }).forEach { link ->
        if (kept.none { link.start < it.endExclusive && link.endExclusive > it.start }) kept += link
    }
    return kept.sortedBy { it.start }
}

/**
 * グループへのリンクを本文に出す文字。Buzz のチャンネルへのリンクは、名前が分かれば `#名前`。
 * [channelName] はチャンネル ID から名前を引く（同じコミュニティの中だけで分かる）。
 */
fun groupLinkLabel(uri: String, channelName: (String) -> String? = { null }): String {
    if (!uri.startsWith("buzz://", ignoreCase = true)) return "💬 チャンネルへのリンク"
    val channel = com.nostr.torinos.chat.parseBuzzLink(uri) as? com.nostr.torinos.chat.BuzzLink.Channel
    val name = channel?.let { channelName(it.channelId) }?.takeIf { it.isNotBlank() }
    return if (name != null) "#$name" else "💬 Buzz のメッセージ"
}

/** 人へのリンクを本文に出す文字。名前が分からなければ pubkey を短くして出す。 */
fun profileLinkLabel(pubkey: String, name: String?): String =
    "@" + (name?.takeIf { it.isNotBlank() } ?: (pubkey.take(8) + "…" + pubkey.takeLast(8)))

/** グループへのリンク（[findTextLinks] が [TextLink.Group] にするもの）か。 */
fun isGroupLinkUri(uri: String): Boolean =
    com.nostr.torinos.chat.extractGroupLinks(uri).singleOrNull()?.let { it.start == 0 && it.endExclusive == uri.length } == true

/** naddr のリンク（[TextLink.Address]）を本文に出す文字。種類が分からなければ kind の番号を出す。 */
fun addressLinkLabel(kind: Int): String = when (kind) {
    30311 -> "📺 ライブ配信"
    31922, 31923 -> "📅 予定"
    30030 -> "😀 絵文字セット"
    34235, 34236 -> "🎬 動画"
    30402, 30403 -> "🏷️ 出品"
    34550 -> "👥 コミュニティ"
    31990, 32267 -> "📱 アプリ"
    30024 -> "📝 記事の下書き"
    3, in 10000..19999, in 30000..30009 -> "📋 リスト"
    39000 -> "💬 チャンネル"
    else -> "📎 Nostr のデータ（kind $kind）"
}

/**
 * `naddr1…`（`nostr:` 付きも可）が [TextLink.Address] にする naddr なら、その参照。
 * プロフィール（kind 0、人へのリンクにする）と記事（記事カードで出す）は除く。
 */
fun addressLinkReference(uri: String): NostrAddressReference? =
    decodeNaddr(uri.trim().removePrefix("nostr:").removePrefix("NOSTR:"))
        ?.takeIf { it.kind != 0 && it.kind != NIP23_ARTICLE_KIND }

/** naddr のリンクを押したときに開く先。 */
sealed interface AddressLinkTarget {
    /** 絵文字セット。アプリの絵文字設定でセットの画面を開く。 */
    data class EmojiSet(val address: EmojiSetAddress) : AddressLinkTarget

    /** アプリに画面が無い種類。njump の Web ページで中身を見せる。 */
    data class Web(val url: String) : AddressLinkTarget
}

fun addressLinkTarget(naddr: String, reference: NostrAddressReference): AddressLinkTarget {
    if (reference.kind == EmojiSetAddress.KIND_EMOJI_SET) {
        EmojiSetAddress.of(reference.pubkey, reference.identifier)?.let { return AddressLinkTarget.EmojiSet(it) }
    }
    return AddressLinkTarget.Web("https://njump.me/" + naddr.removePrefix("nostr:").lowercase())
}
