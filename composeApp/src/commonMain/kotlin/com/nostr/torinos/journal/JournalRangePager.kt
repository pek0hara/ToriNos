package com.nostr.torinos.journal

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.network.RelayTarget
import kotlinx.datetime.LocalDate

/**
 * 1ページで取り切れた日と、その日のイベント。
 * [allRelaysFinished]は、ここまでのページをすべてのリレーが取り終えたか（取得結果で置き換えてよいか）。
 */
internal data class JournalPageOutcome(
    val closedDates: List<LocalDate>,
    val events: List<NostrEvent>,
    val allRelaysFinished: Boolean = true,
)

/**
 * 範囲の取得を、件数の上限に届くたびに`until`を下げて繰り返す。1ページ目は元のリクエストのまま送り、
 * 2ページ目からは上限に届いたリレーにだけ、そのリレーの続きの位置を`until`にして送る
 * （docs/journal-range-paging-per-relay-design.md）。
 * 取り切れた日（0:00 が、続きを取っているリレーのいちばん新しい位置より後の日）だけを返し、それ以外の日は保留する。
 * 更新では取り切れた日の既存の行を消してから足すため、日の途中までのイベントを先に返してはいけない。
 */
internal class JournalRangePager(
    private val request: JournalFetchRequest,
    private val clock: JournalClock,
    private val maxPages: Int = MAX_PAGES,
) {
    /**
     * 上限に届いたリレーの続き。[until]より新しいイベントは届いている。[stopped]なら続きは取らず、
     * [until]以前の日を取り切れたことにしない。[largest]はフィルターごとに、上限に届いたページで返った件数の最大。
     */
    private class RelayProgress(var until: Long, var pages: Int = 0, var stopped: Boolean = false) {
        val largest = mutableMapOf<Int, Int>()
    }

    private var pendingDates: List<LocalDate> = request.dates
    private val pendingEvents = linkedMapOf<String, NostrEvent>()
    private val relays = linkedMapOf<String, RelayProgress>()
    private var started = false
    private var finished = false
    private var allRelaysFinished = true
    private val failedRelays = linkedSetOf<String>()

    /** どれかのページで取り終えず、間を空けて取り直すリレー。 */
    val retryRelays: Set<String> get() = failedRelays

    /** 次に送るリクエスト。並べて送り、結果をまとめて[accept]に渡す。終わったら空。 */
    fun next(): List<JournalFetchRequest> {
        if (finished || pendingDates.isEmpty()) return emptyList()
        if (!started) return listOf(request)
        return relays.filterValues { !it.stopped }.map { (relayUrl, progress) ->
            request.copy(
                dates = pendingDates,
                filters = request.filters.map { it.copy(until = progress.until) },
                target = RelayTarget.Explicit(setOf(relayUrl)),
            )
        }
    }

    fun accept(results: List<JournalFetchResult>): JournalPageOutcome {
        val firstPage = !started
        started = true
        results.forEach { result ->
            result.events.forEach { pendingEvents.getOrPut(it.id) { it } }
            failedRelays += result.retryRelays
            allRelaysFinished = allRelaysFinished && result.allRelaysFinished
        }
        if (firstPage) {
            val result = results.single()
            if (!result.complete) {
                finished = true
                return JournalPageOutcome(emptyList(), emptyList(), allRelaysFinished = false)
            }
            result.cutOffs.groupBy { it.relayUrl }.forEach { (relayUrl, cutOffs) ->
                val progress = RelayProgress(until = result.request.until() ?: Long.MAX_VALUE)
                relays[relayUrl] = progress
                advance(relayUrl, progress, cutOffs, result.request)
            }
        } else {
            results.forEach { result ->
                val relayUrl = (result.request.target as RelayTarget.Explicit).urls.single()
                val progress = relays[relayUrl] ?: return@forEach
                if (result.complete) {
                    advance(relayUrl, progress, result.cutOffs.filter { it.relayUrl == relayUrl }, result.request)
                } else {
                    // 続きを取り終えなかった。位置はそのままにし、それ以前の日は取り切れたことにしない。
                    progress.stopped = true
                }
            }
        }
        val cutOff = relays.values.maxOfOrNull { it.until }
        val closed = if (cutOff == null) pendingDates else pendingDates.filter { clock.startOfDay(it) > cutOff }
        pendingDates = pendingDates - closed.toSet()
        val closedSet = closed.toSet()
        val events = pendingEvents.values.filter { clock.dateOf(it.createdAt) in closedSet }
        events.forEach { pendingEvents.remove(it.id) }
        return JournalPageOutcome(closed, events, allRelaysFinished)
    }

    /** 終わった時点で取り切れなかった日のイベント。取得済みにはせず、足すだけにする。 */
    fun leftovers(): List<NostrEvent> = pendingEvents.values.toList().also { pendingEvents.clear() }

    /** [relayUrl]のページの結果で位置を進める。上限に届いた組がなければ、そのリレーは範囲を取り切った。 */
    private fun advance(relayUrl: String, progress: RelayProgress, cutOffs: List<JournalFilterTally>, page: JournalFetchRequest) {
        progress.pages += 1
        val reached = cutOffs.filter { cutOff ->
            val previous = progress.largest[cutOff.filterIndex]
            val requested = page.filters.getOrNull(cutOff.filterIndex)?.limit
            // 前にもっと多く返したリレーが、それより少なく、求めた件数にも届かずに返したなら、残りは全部届いた。
            previous == null || cutOff.count >= previous || (requested != null && cutOff.count >= requested)
        }
        cutOffs.forEach { cutOff ->
            progress.largest[cutOff.filterIndex] = maxOf(progress.largest[cutOff.filterIndex] ?: 0, cutOff.count)
        }
        if (reached.isEmpty()) {
            relays.remove(relayUrl)
            return
        }
        val position = reached.maxOf { it.oldest }
        val pageUntil = page.until()
        progress.until = position
        when {
            // 同じ秒に上限以上のイベントがあると、続きを頼んでも進まない。
            pageUntil != null && position >= pageUntil -> progress.stopped = true
            progress.pages >= maxPages -> progress.stopped = true
        }
    }

    private fun JournalFetchRequest.until(): Long? = filters.firstNotNullOfOrNull { it.until }

    private companion object {
        /** リレーごとのページ数の上限。 */
        const val MAX_PAGES = 20
    }
}

/** リレーごと・フィルターごとに届いた件数と最古の時刻。 */
internal data class JournalFilterTally(
    val relayUrl: String,
    val filterIndex: Int,
    val count: Int,
    val oldest: Long,
)

/**
 * 受け取った（リレー, イベント）を、リレーとフィルターごとに数える。`limit`はフィルターごとにかかる。
 * イベントがどのフィルターに当たるかは種類で決める（1つのリクエストのフィルターは種類が重ならない）。
 */
internal fun journalFilterTallies(
    received: List<Pair<String, NostrEvent>>,
    filters: List<NostrFilter>,
): List<JournalFilterTally> =
    received
        .mapNotNull { (relayUrl, event) ->
            val index = filters.indexOfFirst { it.kinds?.contains(event.kind) != false }
            if (index < 0) null else Triple(relayUrl, index, event)
        }
        .groupBy({ (relayUrl, index, _) -> relayUrl to index }, { (_, _, event) -> event })
        .map { (key, events) ->
            JournalFilterTally(key.first, key.second, events.distinctBy { it.id }.size, events.minOf { it.createdAt })
        }

/**
 * しきい値に届いた組のうち、最古の時刻がいちばん新しいもの。そこより新しい分は全組で取り切れている。
 * どの組も届いていなければ null。
 */
internal fun journalTruncatedAt(tallies: Collection<JournalFilterTally>, threshold: (relayUrl: String) -> Int): Long? =
    journalCutOffs(tallies, threshold).maxOfOrNull { it.oldest }

/** しきい値に届いた組。そのリレーのそのフィルターは、最古の時刻以前に届いていないイベントがあるかもしれない。 */
internal fun journalCutOffs(
    tallies: Collection<JournalFilterTally>,
    threshold: (relayUrl: String) -> Int,
): List<JournalFilterTally> = tallies.filter { it.count >= threshold(it.relayUrl) }

/**
 * 打ち切られたとみなす件数。リレーの`max_limit`が分かればそれと求めた件数の小さい方。
 * 分からなければ、リレー側の既定の上限が求めた件数より小さい可能性があるため控えめにする
 * （続きが空なら1回余分に取るだけで済む）。フィードの履歴取得と同じ規則。
 */
internal fun journalPageThreshold(maxLimit: Int?, requested: Int): Int =
    if (maxLimit != null) minOf(maxLimit, requested) else minOf(UNKNOWN_LIMIT_THRESHOLD, requested)

private const val UNKNOWN_LIMIT_THRESHOLD = 100
