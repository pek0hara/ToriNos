package com.nostr.torinos.ui.connection

import com.nostr.torinos.model.NostrProfile

/** 候補の出どころ（docs/connection-map-design.md C15）。上ほど先に並べる。 */
internal enum class CandidateSource { OnMap, Interaction, Follow, Search }

internal data class ConnectionCandidate(val pubkey: String, val source: CandidateSource, val interactions: Int? = null)

/** 候補の上限。 */
internal const val MAX_CONNECTION_CANDIDATES = 40

/**
 * 検索の候補（C15）。図にいる人 → 中心とやりとりのある人 → フォロー中の人 → リレーで探した人の順。
 * [query]が空なら、図にまだいない、やりとりのある人とフォロー中の人だけを出す。
 * 手元の候補は名前・表示名・NIP-05 に[query]を含む人。リレーの結果は、リレーが選んだのでそのまま出す。
 */
internal fun connectionCandidates(
    query: String,
    graph: ConnectionGraph,
    rootRanked: List<Pair<String, Int>>,
    follows: Set<String>,
    profiles: Map<String, NostrProfile>,
    searchResults: List<String>,
    muted: Set<String>,
    limit: Int = MAX_CONNECTION_CANDIDATES,
): List<ConnectionCandidate> {
    val trimmed = query.trim()
    val onMap = graph.nodes.toSet()
    val result = LinkedHashMap<String, ConnectionCandidate>()
    fun matches(pubkey: String): Boolean {
        if (trimmed.isEmpty()) return true
        val profile = profiles[pubkey] ?: return false
        return listOfNotNull(profile.displayName, profile.name, profile.nip05)
            .any { it.contains(trimmed, ignoreCase = true) }
    }
    fun offer(candidate: ConnectionCandidate) {
        if (candidate.pubkey in muted || candidate.pubkey in result) return
        result[candidate.pubkey] = candidate
    }
    val weights = rootRanked.toMap()
    if (trimmed.isNotEmpty()) {
        graph.nodes.filter(::matches).forEach { offer(ConnectionCandidate(it, CandidateSource.OnMap, weights[it])) }
    }
    rootRanked.forEach { (pubkey, weight) ->
        if (pubkey != graph.root && pubkey !in onMap && matches(pubkey)) {
            offer(ConnectionCandidate(pubkey, CandidateSource.Interaction, weight))
        }
    }
    follows.asSequence()
        .filter { it != graph.root && it !in onMap && matches(it) }
        .sortedWith(compareBy<String> { profiles[it]?.bestName == null }.thenBy { profiles[it]?.bestName?.lowercase().orEmpty() }.thenBy { it })
        .forEach { offer(ConnectionCandidate(it, CandidateSource.Follow, weights[it])) }
    if (trimmed.isNotEmpty()) {
        searchResults.forEach { offer(ConnectionCandidate(it, if (it in onMap) CandidateSource.OnMap else CandidateSource.Search, weights[it])) }
    }
    return result.values.take(limit)
}
