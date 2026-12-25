package com.nostr.torinos.network.outbox

import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.network.RelayTarget
import com.nostr.torinos.network.SubscriptionSpec

/**
 * 1つの取得を、リレーごとのフィルターに分けたもの（docs/relay-selection-outbox-design.md 4.3）。
 *
 * [filters] は元の広い条件。[SubscriptionSpec.filters] に入れ、キャッシュの再生と取り直しに使う。
 * [relayFilters] が空なら振り分けていない（[target] の全リレーへ [filters] を送る）。
 */
internal data class RoutedFilters(
    val filters: List<NostrFilter>,
    val target: RelayTarget,
    val relayFilters: Map<String, List<NostrFilter>>,
) {
    companion object {
        /** 振り分けず、[relays] すべてへ [filters] を送る。 */
        fun unrouted(filters: List<NostrFilter>, relays: List<String>): RoutedFilters =
            RoutedFilters(filters, RelayTarget.Explicit(relays.toSet()), emptyMap())
    }
}

/**
 * [filters] を、[relays] のそれぞれへ送るフィルターに分ける。
 *
 * - `authors` のあるフィルターは、そのリレーを受け持つ人だけにする（[authorRelays]。キーの無い人はどのリレーも受け持つ）。
 * - `authors` が無く `#p` があるフィルターは、[recipientRelays] で同じように分ける（4.4）。
 * - どちらも無いフィルターは、全リレーへそのまま送る。
 * - 送るフィルターが1本も無いリレーは問い合わせない。
 */
internal fun routeFilters(
    filters: List<NostrFilter>,
    relays: List<String>,
    authorRelays: Map<String, Set<String>>,
    recipientRelays: Map<String, Set<String>> = emptyMap(),
): RoutedFilters {
    fun List<String>.on(relay: String, assigned: Map<String, Set<String>>): List<String> =
        filter { pubkey -> assigned[pubkey]?.contains(relay) ?: true }

    val byRelay = linkedMapOf<String, List<NostrFilter>>()
    relays.forEach { relay ->
        val routed = filters.mapNotNull { filter ->
            val authors = filter.authors
            val recipients = filter.pTags
            when {
                authors != null -> authors.on(relay, authorRelays).takeIf { it.isNotEmpty() }
                    ?.let { if (it.size == authors.size) filter else filter.copy(authors = it) }
                recipients != null -> recipients.on(relay, recipientRelays).takeIf { it.isNotEmpty() }
                    ?.let { if (it.size == recipients.size) filter else filter.copy(pTags = it) }
                else -> filter
            }
        }
        if (routed.isNotEmpty()) byRelay[relay] = routed
    }
    return RoutedFilters(filters, RelayTarget.Explicit(byRelay.keys.toSet()), byRelay)
}

/**
 * リレーごとの担当者 [authorsByRelay] から、リレーごとのフィルターを作る（フォロー中フィードのレーン用）。
 * `authors` のあるフィルターは担当者に置き換え、無いものはそのまま。[authorsByRelay] に無いリレーには送らない。
 */
internal fun relayFiltersFor(
    filters: List<NostrFilter>,
    authorsByRelay: Map<String, List<String>>,
): Map<String, List<NostrFilter>> =
    authorsByRelay.mapValues { (_, authors) ->
        filters.map { filter -> if (filter.authors != null) filter.copy(authors = authors) else filter }
    }

/** [RoutedFilters] を有限取得・購読の [SubscriptionSpec] にする。 */
internal fun RoutedFilters.applyTo(spec: SubscriptionSpec): SubscriptionSpec =
    spec.copy(filters = filters, target = target, relayFilters = relayFilters)
