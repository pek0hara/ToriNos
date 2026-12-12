package com.nostr.torinos.ui.connection

import kotlin.math.ln

/** 1人から伸ばす人数（docs/connection-map-design.md C2）。 */
internal const val CONNECTIONS_PER_PERSON = 5

/** 図に出す人数の上限（C5）。 */
internal const val MAX_CONNECTION_NODES = 50

/** [from]が広げたときに[to]へ伸ばした糸。[weight]はやりとりの件数。 */
internal data class ConnectionEdge(val from: String, val to: String, val weight: Int) {
    fun connects(a: String, b: String): Boolean = (from == a && to == b) || (from == b && to == a)
}

/**
 * つながりマップの図。[root]が中心、[nodes]は出てきた順、[expanded]は広げた人。
 * [pinned]は検索から手で足した人（C15）。中心と同じく起点として扱い、中心からたどれなくても消さない。
 */
internal data class ConnectionGraph(
    val root: String,
    val nodes: List<String>,
    val edges: List<ConnectionEdge>,
    val expanded: Set<String> = emptySet(),
    val pinned: Set<String> = emptySet(),
) {
    data class ExpandResult(val graph: ConnectionGraph, val added: Int, val limitReached: Boolean)

    /**
     * [pubkey]から、[ranked]（相手 → 件数、多い順）の上位[perPerson]人へ糸を伸ばす（C2・C4・C5）。
     * 本人と[muted]は除く。すでに図にいる人は糸だけ足し、6人目以降で埋めない。
     */
    fun expand(
        pubkey: String,
        ranked: List<Pair<String, Int>>,
        muted: Set<String> = emptySet(),
        perPerson: Int = CONNECTIONS_PER_PERSON,
        maxNodes: Int = MAX_CONNECTION_NODES,
    ): ExpandResult {
        val picked = topConnections(pubkey, ranked, muted, perPerson)
        val nextNodes = nodes.toMutableList()
        val nextEdges = edges.toMutableList()
        var added = 0
        var limitReached = false
        picked.forEach { (other, weight) ->
            if (other !in nextNodes) {
                if (nextNodes.size >= maxNodes) {
                    limitReached = true
                    return@forEach
                }
                nextNodes += other
            }
            // 2人の間の線は1本（C16）。相手側から引いた線があれば、件数の多いほうにそろえる。
            val existing = nextEdges.indexOfFirst { it.connects(pubkey, other) }
            if (existing < 0) {
                nextEdges += ConnectionEdge(pubkey, other, weight)
                added++
            } else if (nextEdges[existing].weight < weight) {
                nextEdges[existing] = nextEdges[existing].copy(weight = weight)
            }
        }
        return ExpandResult(copy(nodes = nextNodes, edges = nextEdges, expanded = expanded + pubkey), added, limitReached)
    }

    /**
     * [pubkey]が伸ばした糸を外し、[root]からたどれなくなった人を消す（C6）。
     * ほかの人の糸でつながっている人は残す。
     */
    fun collapse(pubkey: String): ConnectionGraph = pruned(edges.filterNot { it.from == pubkey }, expanded - pubkey, pinned)

    /**
     * 検索から人を足す（C15）。線は引かずに置く（つながりはその人を広げて決まる）。
     * すでに図にいれば何もしない。上限なら null。
     */
    fun addPerson(pubkey: String, maxNodes: Int = MAX_CONNECTION_NODES): ConnectionGraph? {
        if (pubkey in nodes) return this
        if (nodes.size >= maxNodes) return null
        return copy(nodes = nodes + pubkey, pinned = pinned + pubkey)
    }

    /** 手で足した人を外す。その人の糸をすべて外し、起点からたどれなくなった人も消す。 */
    fun removePerson(pubkey: String): ConnectionGraph {
        if (pubkey == root) return this
        return pruned(edges.filterNot { it.from == pubkey || it.to == pubkey }, expanded - pubkey, pinned - pubkey, drop = pubkey)
    }

    private fun pruned(
        keptEdges: List<ConnectionEdge>,
        keptExpanded: Set<String>,
        keptPinned: Set<String>,
        drop: String? = null,
    ): ConnectionGraph {
        val starts = (keptPinned + root) - setOfNotNull(drop)
        val reachable = starts.toMutableSet()
        val queue = ArrayDeque(starts.toList())
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            keptEdges.forEach { edge ->
                val next = when (current) {
                    edge.from -> edge.to
                    edge.to -> edge.from
                    else -> null
                }
                if (next != null && reachable.add(next)) queue += next
            }
        }
        return copy(
            nodes = nodes.filter { it in reachable },
            edges = keptEdges.filter { it.from in reachable && it.to in reachable },
            expanded = keptExpanded.filterTo(mutableSetOf()) { it in reachable },
            pinned = keptPinned.filterTo(mutableSetOf()) { it in reachable },
        )
    }

    companion object {
        fun start(root: String) = ConnectionGraph(root, listOf(root), emptyList())
    }
}

/** [pubkey]から見た上位[count]人。本人と[muted]は除く（C2）。 */
private fun topConnections(
    pubkey: String,
    ranked: List<Pair<String, Int>>,
    muted: Set<String>,
    count: Int,
): List<Pair<String, Int>> = ranked.asSequence()
    .filter { (other, _) -> other != pubkey && other !in muted }
    .take(count)
    .toList()

/** 糸の太さ（dp）。件数の対数で 1〜6（C12）。1件で1dp、10件で約2.8dp、50件で約4.1dp、150件で約5dp。 */
internal fun connectionEdgeWidthDp(weight: Int): Float =
    (1f + ln(weight.coerceAtLeast(1).toFloat()) * 0.8f).coerceIn(1f, 6f)
