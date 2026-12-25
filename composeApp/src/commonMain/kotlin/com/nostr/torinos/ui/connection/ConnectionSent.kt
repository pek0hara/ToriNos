package com.nostr.torinos.ui.connection

import com.nostr.torinos.interaction.DirectedPair
import com.nostr.torinos.interaction.InteractionStats
import com.nostr.torinos.interaction.InteractionSummary
import androidx.compose.ui.geometry.Offset
import kotlin.math.sqrt

/**
 * その人が送った相手を、送った件数の多い順に（docs/connection-map-design.md C1・C2）。
 * 同じ件数なら最後に送ったのが新しい順。送っていない人は入れない。値は送った件数。
 */
internal fun sentPartners(byPerson: Map<String, InteractionStats>): List<Pair<String, Int>> =
    byPerson.entries
        .map { it.key to it.value }
        .filter { (_, stats) -> stats.sent() > 0 }
        .sortedWith(
            compareByDescending<Pair<String, InteractionStats>> { it.second.sent() }
                .thenByDescending { it.second.lastAt }
                .thenBy { it.first },
        )
        .map { (pubkey, stats) -> pubkey to stats.sent() }

/**
 * [from]が[to]に送った件数（C12）。[windows]は人ごとの「その人が出した直近500件」の集計で、[from]の分だけを見る。
 * [from]の窓がまだないか、1件も見つからなくても窓がそろっていない（答えないリレーがある・上限で古い分が抜けている）ときは、送っていないと言い切れないので null。
 */
internal fun connectionSentCount(from: String, to: String, windows: Map<String, InteractionSummary>): Int? {
    val window = windows[from] ?: return null
    val sent = window.byPerson[to].sent()
    return if (sent == 0 && (!window.complete || window.truncated)) null else sent
}

/** 線の太さに使う、[from]が[to]に送った件数。窓の件数と、知人どうしの件数[links]（C23）の多いほう。どちらもなければ null。 */
internal fun connectionLineCount(
    from: String,
    to: String,
    windows: Map<String, InteractionSummary>,
    links: Map<DirectedPair, Int>,
): Int? = listOfNotNull(connectionSentCount(from, to, windows), links[DirectedPair(from, to)]).maxOrNull()

private fun InteractionStats?.sent(): Int = this?.counts?.values?.sumOf { it.outgoing } ?: 0

/** 線の半分（C12）。[dashed]は、その端の人の窓がまだなく、送った数が分からない。 */
internal data class ConnectionHalfEdge(val widthDp: Float, val dashed: Boolean)

/**
 * 線の、ある端の人の側の半分（C12）。[sent]はその人が相手に送った件数（窓がなければ null）。
 * 太さは件数の平方根に比例し、1件で[MIN_SENT_WIDTH_DP]、[FULL_WIDTH_SENT]件以上で[MAX_SENT_WIDTH_DP]。
 * 送っていなければ細い実線、分からなければ細い点線。
 */
internal fun connectionHalfEdge(sent: Int?): ConnectionHalfEdge = when {
    sent == null -> ConnectionHalfEdge(THIN_WIDTH_DP, dashed = true)
    sent <= 0 -> ConnectionHalfEdge(THIN_WIDTH_DP, dashed = false)
    else -> {
        val ratio = (sqrt(sent.coerceAtMost(FULL_WIDTH_SENT).toFloat()) - 1f) / (sqrt(FULL_WIDTH_SENT.toFloat()) - 1f)
        ConnectionHalfEdge(MIN_SENT_WIDTH_DP + (MAX_SENT_WIDTH_DP - MIN_SENT_WIDTH_DP) * ratio, dashed = false)
    }
}

private const val THIN_WIDTH_DP = 1f
private const val MIN_SENT_WIDTH_DP = 1.5f
private const val MAX_SENT_WIDTH_DP = 7f
private const val FULL_WIDTH_SENT = 100

/**
 * [start]から[end]へ、太さが[startWidth]から[endWidth]へなめらかに変わる線の4つの角（C12）。
 * 順に「始点の片側・終点の片側・終点の反対側・始点の反対側」。2点が同じなら空。
 */
internal fun taperedEdgeCorners(start: Offset, end: Offset, startWidth: Float, endWidth: Float): List<Offset> {
    val dx = end.x - start.x
    val dy = end.y - start.y
    val length = sqrt(dx * dx + dy * dy)
    if (length < 0.0001f) return emptyList()
    val normal = Offset(-dy / length, dx / length)
    return listOf(
        start + normal * (startWidth / 2f),
        end + normal * (endWidth / 2f),
        end - normal * (endWidth / 2f),
        start - normal * (startWidth / 2f),
    )
}
