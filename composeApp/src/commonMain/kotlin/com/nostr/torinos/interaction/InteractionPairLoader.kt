package com.nostr.torinos.interaction

import com.nostr.torinos.journal.activityTargetId
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.quotedEventIds
import com.nostr.torinos.model.replyTargetId
import com.nostr.torinos.network.isFullEventId

/** 2人の間のやりとり。[answered]はどれかのリレーが答えたか（false なら、無いとは言い切れない）。 */
internal data class PairInteractions(
    val items: List<InteractionItem>,
    /** 返信先・引用先・いいねやリポストの対象。 */
    val referenced: Map<String, NostrEvent>,
    val answered: Boolean,
)

/**
 * [subject]と[other]の間のやりとりを[since]（秒）から取る（2人のやりとりの一覧、docs/interaction-ranking-design.md 3.2）。
 */
internal suspend fun InteractionSource.loadPairInteractions(subject: String, other: String, since: Long): PairInteractions {
    val result = fetchBetween(subject, other, since)
    val events = result.events
    // 返信先・引用先・反応の対象。表示に使い、作者で2人の間のやりとりかを確かめる。
    val referenceIds = events.flatMapTo(mutableSetOf()) { it.referencedIds() } + interactionTargetsToResolve(events, subject)
    val known = events.associateBy { it.id }
    val fetched = (referenceIds - known.keys).takeIf { it.isNotEmpty() }
        ?.let { ids ->
            try {
                fetchEvents(ids)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Throwable) {
                emptyList()
            }
        }
        .orEmpty()
    val referenced = known + fetched.associateBy { it.id }
    val items = interactionsBetween(events, subject, other, referenced.mapValues { it.value.pubkey })
    return PairInteractions(items, referenced, result.complete)
}

/** 向きのある件数。[from]が[to]に送った分。 */
internal data class DirectedPair(val from: String, val to: String)

/** [people]の間で、[since]（秒）から誰が誰に何件送ったか。0件の組は含めない（docs/connection-map-design.md C23）。 */
internal suspend fun InteractionSource.loadInteractionsAmong(people: List<String>, since: Long): Map<DirectedPair, Int> {
    val events = fetchAmong(people, since).events
    val missing = people.flatMapTo(mutableSetOf()) { interactionTargetsToResolve(events, it) }
    val authors = if (missing.isEmpty()) emptyMap() else resolveAuthors(missing)
    return buildMap {
        people.forEach { from ->
            val byPerson = countInteractions(events, from, authors)
            people.forEach { to ->
                val sent = byPerson[to]?.counts?.values?.sumOf { it.outgoing } ?: 0
                if (sent > 0) put(DirectedPair(from, to), sent)
            }
        }
    }
}

private fun NostrEvent.referencedIds(): Set<String> = buildSet {
    replyTargetId()?.let(::add)
    addAll(quotedEventIds(this@referencedIds))
    if (kind in listOf(6, 16, 7)) activityTargetId()?.let(::add)
}.filterTo(mutableSetOf(), ::isFullEventId)
