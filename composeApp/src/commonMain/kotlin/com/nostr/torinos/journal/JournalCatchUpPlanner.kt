package com.nostr.torinos.journal

import kotlinx.datetime.LocalDate

/** 開き直したときの取り直しの計画（docs/journal-catch-up-design.md 4.2）。 */
internal sealed interface JournalCatchUpPlan {
    /** 取り直すものがない（まだ読み込んでいない分は月の読み込みに任せる）。 */
    data object None : JournalCatchUpPlan

    /** 空きが長すぎる。[dates]を取得済みから外し、月の読み込みで取り直す。 */
    data class Reload(val dates: List<LocalDate>) : JournalCatchUpPlan

    /**
     * [since]から今日の終わりまでを[requests]で取る。[members]は対象にしたメンバー。
     * 取り終えたら、各リクエストの`dates`を取得済みにし、[members]の同期点を取得を始めた時刻にする。
     */
    data class Fetch(
        val since: Long,
        val members: Set<String>,
        val requests: List<JournalFetchRequest>,
    ) : JournalCatchUpPlan
}

internal object JournalCatchUpPlanner {
    /** 同期点が新しくても、少なくともこれだけさかのぼる。遅れて届くイベントを拾うため。 */
    const val LOOKBACK_SECONDS = 2 * 60 * 60L

    /** 同期点がこれより古ければ、取り直しではなく読み込み直しにする。 */
    const val MAX_GAP_SECONDS = 24 * 60 * 60L

    fun plan(
        coverage: JournalCoverage,
        kinds: Set<JournalActivityKind>,
        members: Collection<String>,
        relayUrl: String?,
        clock: JournalClock,
    ): JournalCatchUpPlan {
        if (kinds.isEmpty()) return JournalCatchUpPlan.None
        val today = clock.today()
        val now = clock.nowMillis() / 1_000
        // メンバーごとの起点。どれかの種類で起点が分からない人は対象外（月の読み込みに任せる）。
        val starts = members.mapNotNull { member ->
            val perKind = kinds.map { kind ->
                coverage.syncPoint(member, kind)?.at
                    ?: clock.startOfDay(today).takeIf { kind !in coverage.missing(today, setOf(kind), member) }
            }
            if (perKind.any { it == null }) null else member to perKind.filterNotNull().min()
        }.toMap()
        if (starts.isEmpty()) return JournalCatchUpPlan.None
        val oldest = starts.values.min()
        val oldestDate = clock.dateOf(oldest)
        if (now - oldest > MAX_GAP_SECONDS) {
            return JournalCatchUpPlan.Reload(generateSequence(oldestDate) { it.plusDays(1) }.takeWhile { it <= today }.toList())
        }
        val since = minOf(now - LOOKBACK_SECONDS, oldest)
        val sinceDate = clock.dateOf(since)
        // 範囲に丸ごと入る日だけを取得済みにする。起点の日は途中からしか取らない（0:00 ちょうどなら丸ごと）。
        val firstWholeDate = if (since == clock.startOfDay(sinceDate)) sinceDate else sinceDate.plusDays(1)
        val wholeDates = generateSequence(firstWholeDate) { it.plusDays(1) }.takeWhile { it <= today }.toList()
        val targets = starts.keys
        val requests = JournalFetchPlanner.forWindow(
            dates = wholeDates,
            kinds = kinds,
            members = targets,
            relayUrl = relayUrl,
            since = since,
            until = clock.endOfDay(today),
        )
        if (requests.isEmpty()) return JournalCatchUpPlan.None
        return JournalCatchUpPlan.Fetch(since, targets, requests)
    }
}
