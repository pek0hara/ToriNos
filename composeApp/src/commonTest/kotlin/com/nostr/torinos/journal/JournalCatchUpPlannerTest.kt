package com.nostr.torinos.journal

import com.nostr.torinos.journal.JournalActivityKind.Post
import com.nostr.torinos.journal.JournalActivityKind.ReceivedLike
import com.nostr.torinos.journal.JournalActivityKind.Reply
import com.nostr.torinos.network.RelayTarget
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class JournalCatchUpPlannerTest {
    private val sep14 = LocalDate(2026, 9, 14)
    private val sep15 = LocalDate(2026, 9, 15)
    private val kinds = setOf(Post, Reply)

    private fun at(date: LocalDate, hour: Int, minute: Int = 0): Long = epochOf(date, hour) + minute * 60L

    private fun synced(
        at: Long,
        members: Set<String> = setOf(OWNER),
        kinds: Set<JournalActivityKind> = this.kinds,
        clock: JournalClock = utcClock(),
    ): JournalCoverage =
        JournalCoverage()
            .markLoaded(listOf(clock.dateOf(at)), kinds, members)
            .markSynced(members, kinds, JournalSyncPoint(clock.dateOf(at), at))

    private fun plan(
        coverage: JournalCoverage,
        now: String = "2026-09-15T14:00:00Z",
        members: Set<String> = setOf(OWNER),
        kinds: Set<JournalActivityKind> = this.kinds,
    ): JournalCatchUpPlan = JournalCatchUpPlanner.plan(coverage, kinds, members, "wss://memo", utcClock(now))

    // --- 同期点 ---

    @Test
    fun syncPointIsNotMovedBackByAnOlderFetch() {
        val coverage = synced(at(sep15, 10))
            .markSynced(setOf(OWNER), kinds, JournalSyncPoint(sep15, at(sep15, 9)))
        assertEquals(at(sep15, 10), coverage.syncPoint(OWNER, Post)?.at)
    }

    @Test
    fun forgettingTheMonthOrTheMemberForgetsTheSyncPoint() {
        val coverage = synced(at(sep15, 10), members = setOf(OWNER, OTHER))
        assertNull(coverage.forgetMonth(sep15).syncPoint(OWNER, Post))
        assertNull(coverage.forgetDate(sep15).syncPoint(OWNER, Post))
        val withoutOther = coverage.forgetMembers(listOf(OTHER))
        assertNull(withoutOther.syncPoint(OTHER, Post))
        assertEquals(at(sep15, 10), withoutOther.syncPoint(OWNER, Post)?.at)
        // ほかの月を忘れても残る。
        assertEquals(at(sep15, 10), coverage.forgetMonth(LocalDate(2026, 8, 1)).syncPoint(OWNER, Post)?.at)
    }

    // --- 計画 ---

    @Test
    fun nothingToCatchUpBeforeTodayIsLoaded() {
        assertIs<JournalCatchUpPlan.None>(plan(JournalCoverage()))
    }

    @Test
    fun todayLoadedWithoutASyncPointCatchesUpFromMidnight() {
        val coverage = JournalCoverage().markLoaded(listOf(sep15), kinds, setOf(OWNER))
        val fetch = assertIs<JournalCatchUpPlan.Fetch>(plan(coverage))
        assertEquals(utcClock().startOfDay(sep15), fetch.since)
        // 0:00 から取るので今日は丸ごと取り直す。
        assertEquals(listOf(sep15), fetch.requests.single().dates)
    }

    @Test
    fun catchesUpFromTheSyncPointWhenItIsOlderThanTheLookback() {
        val fetch = assertIs<JournalCatchUpPlan.Fetch>(plan(synced(at(sep15, 10))))
        assertEquals(at(sep15, 10), fetch.since)
        val request = fetch.requests.single()
        // 途中から取るので、取得済みの日は増やさない（今日は前から取得済み）。
        assertEquals(emptyList(), request.dates)
        assertEquals(RelayTarget.Explicit(setOf("wss://memo")), request.target)
        assertEquals(setOf(OWNER), request.members)
        assertEquals(kinds, request.kinds)
        request.filters.forEach { filter ->
            assertEquals(at(sep15, 10), filter.since)
            assertEquals(utcClock().endOfDay(sep15), filter.until)
            assertEquals(listOf(OWNER), filter.authors)
        }
    }

    @Test
    fun recentSyncPointStillLooksBackTwoHours() {
        val fetch = assertIs<JournalCatchUpPlan.Fetch>(plan(synced(at(sep15, 13, 30))))
        assertEquals(at(sep15, 12), fetch.since)
    }

    @Test
    fun afterMidnightCatchesUpTheRestOfYesterdayAndAllOfToday() {
        val fetch = assertIs<JournalCatchUpPlan.Fetch>(
            plan(synced(at(sep14, 22)), now = "2026-09-15T08:00:00Z"),
        )
        assertEquals(at(sep14, 22), fetch.since)
        assertEquals(listOf(sep15), fetch.requests.single().dates)
    }

    @Test
    fun aLongGapReloadsInsteadOfCatchingUp() {
        val reload = assertIs<JournalCatchUpPlan.Reload>(
            plan(synced(at(sep14, 12, 59)), now = "2026-09-15T13:00:00Z"),
        )
        assertEquals(listOf(sep14, sep15), reload.dates)
    }

    @Test
    fun receivedLikesAreAnotherRequestAndUnloadedMembersAreLeftOut() {
        val all = kinds + ReceivedLike
        val coverage = synced(at(sep15, 10), kinds = all)
        val fetch = assertIs<JournalCatchUpPlan.Fetch>(
            plan(coverage, members = setOf(OWNER, OTHER), kinds = all),
        )
        assertEquals(2, fetch.requests.size)
        assertEquals(setOf(OWNER), fetch.members)
        fetch.requests.forEach { assertEquals(setOf(OWNER), it.members) }
        val likes = fetch.requests.single { it.kinds == setOf(ReceivedLike) }
        assertEquals(listOf(OWNER), likes.filters.single().pTags)
    }

    @Test
    fun theOldestMemberSyncPointDecidesWhereToStart() {
        val coverage = synced(at(sep15, 10), members = setOf(OWNER))
            .let { it.markLoaded(listOf(sep15), kinds, setOf(OTHER)) }
            .markSynced(setOf(OTHER), kinds, JournalSyncPoint(sep15, at(sep15, 8)))
        val fetch = assertIs<JournalCatchUpPlan.Fetch>(plan(coverage, members = setOf(OWNER, OTHER)))
        assertEquals(at(sep15, 8), fetch.since)
        assertEquals(setOf(OWNER, OTHER), fetch.members)
    }
}
