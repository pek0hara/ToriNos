package com.nostr.torinos.network.outbox

/**
 * 投稿者ごとに取得先のリレーを選ぶ（docs/feed-outbox-assignment-design.md 3.2）。戻り値は投稿者 → リレー。
 *
 * - write リレーが分からない人、使えるリレーのどれにも書いていない人は、[relays] すべて。
 * - それ以外は `min(redundancy, 候補数)` 本を貪欲法で選び、観測した取得先を別に足す。
 * - 同点は [relays] の順で決める。
 */
internal fun assignAuthorsToRelays(
    authors: Collection<String>,
    writeRelays: Map<String, Set<String>>,
    observedRelays: Map<String, Set<String>>,
    relays: List<String>,
    redundancy: Int,
): Map<String, Set<String>> {
    require(redundancy > 0) { "冗長度は1以上" }
    val usable = relays.toSet()
    val result = linkedMapOf<String, MutableSet<String>>()
    val need = linkedMapOf<String, Int>()
    val candidates = mutableMapOf<String, Set<String>>()
    authors.distinct().forEach { author ->
        val declared = writeRelays[author]?.intersect(usable).orEmpty()
        if (declared.isEmpty()) {
            result[author] = relays.toMutableSet()
        } else {
            result[author] = linkedSetOf()
            candidates[author] = declared
            need[author] = minOf(redundancy, declared.size)
        }
    }
    val remaining = relays.toMutableList()
    while (remaining.isNotEmpty() && need.values.any { it > 0 }) {
        // 同点は先に並んでいるリレー。maxBy は最初の最大値を返す。
        val best = remaining.maxBy { relay ->
            need.count { (author, n) -> n > 0 && relay in candidates.getValue(author) }
        }
        val gainers = need.filter { (author, n) -> n > 0 && best in candidates.getValue(author) }.keys
        if (gainers.isEmpty()) break
        remaining.remove(best)
        gainers.forEach { author ->
            result.getValue(author) += best
            need[author] = need.getValue(author) - 1
        }
    }
    observedRelays.forEach { (author, observed) ->
        result[author]?.addAll(observed.intersect(usable))
    }
    return result
}
