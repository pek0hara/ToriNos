package com.nostr.torinos.interaction

import com.nostr.torinos.journal.embeddedRepostTarget
import com.nostr.torinos.model.COMMENT_EVENT_KIND
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.decodeNostrEventReference
import com.nostr.torinos.model.decodeNprofile
import com.nostr.torinos.model.extractNostrAddressReferences
import com.nostr.torinos.model.extractNpubReferences
import com.nostr.torinos.model.replyTargetId
import com.nostr.torinos.ui.notification.isQuoteNote
import kotlinx.serialization.Serializable

/** やりとりとして数えるイベントの種類。返信・コメント・リポスト・リアクション。 */
internal val InteractionEventKinds = listOf(1, COMMENT_EVENT_KIND, 6, 16, 7)

/** やりとりの種類。メンション（返信先のない呼びかけ）は返信に含める。 */
enum class InteractionType { Reply, Quote, Repost, Like }

@Serializable
/** 1つの種類の件数。[outgoing]は対象から相手へ、[incoming]は相手から対象へ。 */
data class InteractionCount(val outgoing: Int = 0, val incoming: Int = 0) {
    val total: Int get() = outgoing + incoming
}

@Serializable
/** 1人の相手とのやりとり。[lastAt]はいちばん新しいやりとりの時刻（秒）。 */
data class InteractionStats(
    val counts: Map<InteractionType, InteractionCount> = emptyMap(),
    val lastAt: Long = 0,
) {
    val total: Int get() = counts.values.sumOf { it.total }

    fun count(type: InteractionType): InteractionCount = counts[type] ?: InteractionCount()
}

/**
 * [subject]と相手ごとのやりとりを数える（docs/interaction-ranking-design.md 1章）。
 *
 * 相手は`p`タグを全部ではなく、返信先・反応先の作者で決める。スレッドで`p`タグに並んでいるだけの人は数えない。
 * 返信先・引用先の作者は、[events]にあるイベントと[targetAuthors]（ID→作者）から引く。分からないものは数えない。
 * 自分自身、[muted]の人、よくないね（`-`）は数えない。
 */
internal fun countInteractions(
    events: Collection<NostrEvent>,
    subject: String,
    targetAuthors: Map<String, String> = emptyMap(),
    muted: Set<String> = emptySet(),
): Map<String, InteractionStats> {
    val unique = events.distinctBy { it.id }
    val authors = unique.associate { it.id to it.pubkey } + targetAuthors
    val result = mutableMapOf<String, InteractionStats>()
    fun add(pubkey: String, type: InteractionType, outgoing: Boolean, at: Long) {
        if (pubkey == subject || pubkey in muted || !isHexId(pubkey)) return
        val current = result[pubkey] ?: InteractionStats()
        val count = current.count(type)
        val next = if (outgoing) count.copy(outgoing = count.outgoing + 1) else count.copy(incoming = count.incoming + 1)
        result[pubkey] = InteractionStats(current.counts + (type to next), maxOf(current.lastAt, at))
    }
    unique.forEach { event ->
        val type = event.interactionType() ?: return@forEach
        if (event.pubkey == subject) {
            event.counterparts(type, authors).forEach { add(it, type, outgoing = true, at = event.createdAt) }
        } else if (subject in event.counterparts(type, authors)) {
            add(event.pubkey, type, outgoing = false, at = event.createdAt)
        }
    }
    return result
}

/** [subject]と[other]の間のやりとり1件。[outgoing]は[subject]から[other]へ。 */
data class InteractionItem(val event: NostrEvent, val type: InteractionType, val outgoing: Boolean)

/**
 * [subject]と[other]の間のやりとりだけを、新しい順に返す（docs/interaction-ranking-design.md 3.2）。
 * 数え方は[countInteractions]と同じ。スレッドで`p`タグに並んでいるだけのものは入れない。
 */
internal fun interactionsBetween(
    events: Collection<NostrEvent>,
    subject: String,
    other: String,
    targetAuthors: Map<String, String> = emptyMap(),
): List<InteractionItem> {
    val unique = events.distinctBy { it.id }
    val authors = unique.associate { it.id to it.pubkey } + targetAuthors
    return unique.mapNotNull { event ->
        val type = event.interactionType() ?: return@mapNotNull null
        when {
            event.pubkey == subject && other in event.counterparts(type, authors) -> InteractionItem(event, type, outgoing = true)
            event.pubkey == other && subject in event.counterparts(type, authors) -> InteractionItem(event, type, outgoing = false)
            else -> null
        }
    }.sortedWith(compareByDescending<InteractionItem> { it.event.createdAt }.thenBy { it.event.id })
}

/** 件数の多い順。同じなら最後のやりとりが新しい順、それも同じなら pubkey 順。 */
internal fun rankInteractions(stats: Map<String, InteractionStats>): List<Pair<String, InteractionStats>> =
    stats.entries
        .filter { it.value.total > 0 }
        .sortedWith(
            compareByDescending<Map.Entry<String, InteractionStats>> { it.value.total }
                .thenByDescending { it.value.lastAt }
                .thenBy { it.key },
        )
        .map { it.key to it.value }

/**
 * 作者を確かめるために ID で取りに行く必要があるイベント。
 * [subject]の返信・引用の行き先と、[subject]宛ての返信・引用のうち、作者が分からないもの。
 */
internal fun interactionTargetsToResolve(
    events: Collection<NostrEvent>,
    subject: String,
    targetAuthors: Map<String, String> = emptyMap(),
): Set<String> {
    val known = events.mapTo(mutableSetOf()) { it.id } + targetAuthors.keys
    return events.distinctBy { it.id }.flatMapTo(mutableSetOf()) { event ->
        val relevant = event.pubkey == subject || event.tags.any { it.firstOrNull() == "p" && it.getOrNull(1) == subject }
        if (!relevant || event.kind != 1) return@flatMapTo emptyList()
        when (event.interactionType()) {
            InteractionType.Reply -> listOfNotNull(event.replyTargetId())
            InteractionType.Quote -> if (event.quoteAuthorsFromTags().isEmpty()) event.quotedIds() else emptyList()
            else -> emptyList()
        }.filter { it !in known && isHexId(it) }
    }
}

private fun NostrEvent.interactionType(): InteractionType? = when (kind) {
    7 -> if (content.trim() == "-") null else InteractionType.Like
    6, 16 -> InteractionType.Repost
    COMMENT_EVENT_KIND -> InteractionType.Reply
    1 -> if (isQuoteNote(this)) InteractionType.Quote else InteractionType.Reply
    else -> null
}

/** このイベントが向いている相手（作者から見た相手）。 */
private fun NostrEvent.counterparts(type: InteractionType, authors: Map<String, String>): Set<String> = when (type) {
    InteractionType.Like -> setOfNotNull(lastPTag())
    InteractionType.Repost -> setOfNotNull(embeddedRepostTarget()?.pubkey ?: lastPTag())
    InteractionType.Quote -> quoteAuthorsFromTags().ifEmpty { quotedIds().mapNotNullTo(mutableSetOf()) { authors[it] } }
    InteractionType.Reply -> when {
        kind == COMMENT_EVENT_KIND -> setOfNotNull(lastPTag())
        replyTargetId() != null -> setOfNotNull(replyTargetId()?.let { authors[it] })
        else -> mentionedPubkeys()
    }
}

private fun NostrEvent.lastPTag(): String? =
    tags.lastOrNull { it.firstOrNull() == "p" }?.getOrNull(1)

/** 引用先の作者がタグや本文から分かるもの（`q`タグの4番目、`q`のアドレス、nevent の作者、naddr）。 */
private fun NostrEvent.quoteAuthorsFromTags(): Set<String> = buildSet {
    tags.filter { it.firstOrNull() == "q" }.forEach { tag ->
        val value = tag.getOrNull(1).orEmpty()
        if (':' in value) {
            value.split(':').getOrNull(1)?.takeIf(::isHexId)?.let(::add)
        } else {
            tag.getOrNull(3)?.takeIf(::isHexId)?.let(::add)
        }
    }
    nostrUriValues(content).forEach { value ->
        decodeNostrEventReference(value)?.authorPubkey?.takeIf(::isHexId)?.let(::add)
    }
    extractNostrAddressReferences(content).forEach { add(it.pubkey) }
}

/** 引用している投稿の ID（`q`タグ、`mention`の`e`タグ、本文の note / nevent）。 */
private fun NostrEvent.quotedIds(): List<String> = (
    tags.filter { it.firstOrNull() == "q" || (it.firstOrNull() == "e" && it.getOrNull(3) == "mention") }
        .mapNotNull { it.getOrNull(1) } +
        nostrUriValues(content).mapNotNull { decodeNostrEventReference(it)?.eventId }
    ).filter(::isHexId).distinct()

/** 本文で`nostr:npub` / `nostr:nprofile`として呼んでいる人。 */
private fun NostrEvent.mentionedPubkeys(): Set<String> = buildSet {
    extractNpubReferences(content).forEach { add(it.pubkey) }
    nostrUriValues(content).filter { it.startsWith("nprofile1", ignoreCase = true) }
        .mapNotNull { decodeNprofile(it.lowercase()) }
        .forEach(::add)
}

private val nostrUriRegex = Regex("""nostr:([a-z0-9]+1[qpzry9x8gf2tvdw0s3jn54khce6mua7l]+)""", RegexOption.IGNORE_CASE)

private fun nostrUriValues(text: String): List<String> =
    nostrUriRegex.findAll(text).map { it.groupValues[1] }.toList()

private fun isHexId(value: String): Boolean =
    value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }
