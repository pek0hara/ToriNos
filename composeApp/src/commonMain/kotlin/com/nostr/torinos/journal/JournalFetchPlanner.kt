package com.nostr.torinos.journal

import com.nostr.torinos.model.COMMENT_EVENT_KIND
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.network.RelayTarget
import kotlinx.datetime.LocalDate

/**
 * 1回の有限取得。全リレーが完了したときだけ、[members]の[dates]の[kinds]を取得済みにする。
 * 結果は[accepts]を満たすイベントだけを使う。
 */
internal data class JournalFetchRequest(
    val dates: List<LocalDate>,
    val kinds: Set<JournalActivityKind>,
    val members: Set<String>,
    val filters: List<NostrFilter>,
    val target: RelayTarget,
) {
    /** [roles]（メンバーごとの種類）のうち、このリクエストのメンバーと種類に当たるものがあるか。 */
    fun accepts(roles: Map<String, Set<JournalActivityKind>>): Boolean =
        roles.any { (member, kinds) -> member in members && kinds.any { it in this.kinds } }
}

/**
 * [cutOffs]は、取り終えたリレーのうち件数の上限に届いた組（リレー・フィルター）。
 * その組の最古の時刻より新しいイベントは全部届いたが、その時刻以前には届いていないものがある。
 * [complete]・[allRelaysFinished]・[retryRelays]は[JournalFetchStatus]と同じ。
 */
internal data class JournalFetchResult(
    val request: JournalFetchRequest,
    val events: List<NostrEvent>,
    val complete: Boolean,
    val allRelaysFinished: Boolean = complete,
    val retryRelays: Set<String> = emptySet(),
    val cutOffs: List<JournalFilterTally> = emptyList(),
) {
    /** null でなければ打ち切られた。この時刻より新しいイベントは、どのリレーからも全部届いた。 */
    val truncatedAt: Long? get() = cutOffs.maxOfOrNull { it.oldest }
}

/** 日付・種類・取得済み範囲から、リレーへ送るフィルターを組み立てる純粋処理。 */
internal object JournalFetchPlanner {
    const val DATE_LIMIT = 500
    /** 範囲の取得の1ページの上限。打ち切られたら`until`を下げて続きを取る。 */
    const val PAGE_LIMIT = 500

    /**
     * [date]で、メンバーごとに足りない種類[missingByMember]を取得する。
     * 足りない種類が同じメンバーは1つのリクエストにまとめる（普段は全員同じなので1本になる）。
     * どの種類も選択中のリレーから取る。もらった種類はフィルター（`#p`）が違うので別のリクエストにする。
     */
    fun forDate(
        date: LocalDate,
        missingByMember: Map<String, Set<JournalActivityKind>>,
        relayUrl: String?,
        clock: JournalClock,
    ): List<JournalFetchRequest> {
        val since = clock.startOfDay(date)
        val until = clock.endOfDay(date)
        fun grouped(select: (Set<JournalActivityKind>) -> Set<JournalActivityKind>) = missingByMember
            .mapValues { (_, kinds) -> select(kinds) }
            .filterValues { it.isNotEmpty() }
            .entries
            .groupBy({ it.value }, { it.key })
        val authoredRequests = grouped { it - ReceivedJournalKinds }.mapNotNull { (kinds, members) ->
            authored(listOf(date), kinds, members.toSet(), relayUrl, since, until, DATE_LIMIT)
        }
        val receivedRequests = grouped { it intersect ReceivedJournalKinds }.mapNotNull { (kinds, members) ->
            received(listOf(date), kinds, members.toSet(), relayUrl, since, until, DATE_LIMIT)
        }
        return authoredRequests + receivedRequests
    }

    /**
     * [days]のうち足りない分を、日ごとではなく範囲で取る。足りない種類が同じメンバーを1つのリクエストにまとめ、
     * 範囲はそのメンバーたちに足りない日がある最初の日から最後の日までにする。範囲内の取得済みの日も取り直すが、
     * 結果はIDで重複を除くため害はなく、リクエストを分けるより安い。もらった種類はフィルターが違うため別にする。
     */
    fun forRange(
        days: List<LocalDate>,
        coverage: JournalCoverage,
        kinds: Set<JournalActivityKind>,
        members: Collection<String>,
        relayUrl: String?,
        clock: JournalClock,
    ): List<JournalFetchRequest> {
        fun requests(
            selected: Set<JournalActivityKind>,
            build: (List<LocalDate>, Set<JournalActivityKind>, Set<String>, Long, Long) -> JournalFetchRequest?,
        ) = members
            .associateWith { member -> days.flatMapTo(mutableSetOf()) { coverage.missing(it, selected, member) } }
            .filterValues { it.isNotEmpty() }
            .entries
            .groupBy({ it.value }, { it.key })
            .mapNotNull { (missingKinds, group) ->
                val range = days.missingRange(coverage, missingKinds, group) ?: return@mapNotNull null
                build(range, missingKinds, group.toSet(), clock.startOfDay(range.first()), clock.endOfDay(range.last()))
            }
        val authoredRequests = requests(kinds - ReceivedJournalKinds) { range, missing, group, since, until ->
            authored(range, missing, group, relayUrl, since, until, PAGE_LIMIT)
        }
        val receivedRequests = requests(kinds intersect ReceivedJournalKinds) { range, missing, group, since, until ->
            received(range, missing, group, relayUrl, since, until, PAGE_LIMIT)
        }
        return authoredRequests + receivedRequests
    }

    /** [members]の誰かに[kinds]が足りない最初の日から最後の日まで。足りない日がなければ null。 */
    private fun List<LocalDate>.missingRange(
        coverage: JournalCoverage,
        kinds: Set<JournalActivityKind>,
        members: Collection<String>,
    ): List<LocalDate>? {
        val first = indexOfFirst { coverage.missingByMember(it, kinds, members).isNotEmpty() }
        if (first < 0) return null
        val last = indexOfLast { coverage.missingByMember(it, kinds, members).isNotEmpty() }
        return subList(first, last + 1).toList()
    }

    /**
     * [members]の[kinds]を[since]〜[until]で取る。投稿などともらった種類は別のリクエストにする（[forDate]と同じ）。
     * [dates]は、取り終えたら取得済みにする日（範囲に丸ごと入る日だけを渡す）。
     */
    fun forWindow(
        dates: List<LocalDate>,
        kinds: Set<JournalActivityKind>,
        members: Set<String>,
        relayUrl: String?,
        since: Long,
        until: Long,
        limit: Int = DATE_LIMIT,
    ): List<JournalFetchRequest> {
        if (members.isEmpty()) return emptyList()
        val authoredRequest = authored(dates, kinds - ReceivedJournalKinds, members, relayUrl, since, until, limit)
        val receivedRequest = received(dates, kinds intersect ReceivedJournalKinds, members, relayUrl, since, until, limit)
        return listOfNotNull(authoredRequest, receivedRequest)
    }

    /** [latestBefore]で一度に取る件数。新しい順に、選んだ種類に当たるものを探す。 */
    const val LATEST_LIMIT = 20

    /**
     * [until]より前で一番新しい、メンバーが書いたイベントを探す（プロフィールで今月が空のときに開く月を決める）。
     * もらった種類は書いた人が違うので探さない。書いた種類がなければ null。
     */
    fun latestBefore(
        kinds: Set<JournalActivityKind>,
        members: Set<String>,
        relayUrl: String?,
        until: Long,
        limit: Int = LATEST_LIMIT,
    ): JournalFetchRequest? = authored(
        dates = emptyList(),
        kinds = kinds - ReceivedJournalKinds,
        members = members,
        relayUrl = relayUrl,
        since = 0L,
        until = until,
        limit = limit,
    )

    /** 月単位でもらった種類を取るなら、選択日の初回取得からは外す。 */
    fun willFetchMonthReceived(
        month: LocalDate,
        today: LocalDate,
        kinds: Set<JournalActivityKind>,
        coverage: JournalCoverage,
        members: Collection<String>,
    ): Boolean {
        val received = kinds intersect ReceivedJournalKinds
        return received.isNotEmpty() && !coverage.hasLoadedMonth(month, received, today, members)
    }

    private fun authored(
        dates: List<LocalDate>,
        kinds: Set<JournalActivityKind>,
        members: Set<String>,
        relayUrl: String?,
        since: Long,
        until: Long,
        limit: Int,
    ): JournalFetchRequest? {
        val eventKinds = buildList {
            if (JournalActivityKind.Post in kinds || JournalActivityKind.Reply in kinds) add(1)
            if (JournalActivityKind.Repost in kinds) addAll(listOf(6, 16))
            if (JournalActivityKind.Like in kinds) add(7)
        }
        val filters = buildList {
            if (eventKinds.isNotEmpty()) {
                add(
                    NostrFilter(
                        kinds = eventKinds,
                        authors = members.sorted(),
                        since = since,
                        until = until,
                        limit = limit,
                    ),
                )
            }
            if (JournalActivityKind.Reply in kinds) {
                add(
                    NostrFilter(
                        kinds = listOf(COMMENT_EVENT_KIND),
                        authors = members.sorted(),
                        rootKindTags = listOf("1"),
                        since = since,
                        until = until,
                        limit = limit,
                    ),
                )
            }
        }
        if (filters.isEmpty()) return null
        return JournalFetchRequest(
            dates = dates,
            kinds = kinds,
            members = members,
            filters = filters,
            target = journalRelayTarget(relayUrl),
        )
    }

    /**
     * もらった種類（[kinds]のうちもらったもの）を`#p`で取る。どれもなければ null。
     * 投稿などと同じく選択中のリレーから取る（未選択なら有効な全リレー）。2026-10-15 に全リレーから変えた。
     */
    private fun received(
        dates: List<LocalDate>,
        kinds: Set<JournalActivityKind>,
        members: Set<String>,
        relayUrl: String?,
        since: Long,
        until: Long,
        limit: Int,
    ): JournalFetchRequest? {
        val receivedKinds = kinds intersect ReceivedJournalKinds
        val eventKinds = buildList {
            if (JournalActivityKind.ReceivedReply in receivedKinds) addAll(listOf(1, COMMENT_EVENT_KIND))
            if (JournalActivityKind.ReceivedRepost in receivedKinds) addAll(listOf(6, 16))
            if (JournalActivityKind.ReceivedLike in receivedKinds) add(7)
        }
        if (eventKinds.isEmpty() || members.isEmpty()) return null
        return JournalFetchRequest(
            dates = dates,
            kinds = receivedKinds,
            members = members,
            filters = listOf(
                NostrFilter(
                    kinds = eventKinds,
                    pTags = members.sorted(),
                    since = since,
                    until = until,
                    limit = limit,
                ),
            ),
            target = journalRelayTarget(relayUrl),
        )
    }
}

/**
 * 選んだリレーだけに聞く（null なら有効な全リレー）。プロフィールではその人のリレーリストのリレーを読むため、
 * 自分のリレー設定に無いリレーも対象にできる[RelayTarget.Explicit]にする。
 */
internal fun journalRelayTarget(relayUrl: String?): RelayTarget =
    relayUrl?.let { RelayTarget.Explicit(setOf(it)) } ?: RelayTarget.AllEnabled
