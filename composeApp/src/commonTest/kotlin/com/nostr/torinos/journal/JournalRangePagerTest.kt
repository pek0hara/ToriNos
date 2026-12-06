package com.nostr.torinos.journal

import com.nostr.torinos.journal.JournalActivityKind.Post
import com.nostr.torinos.journal.JournalActivityKind.Reply
import com.nostr.torinos.model.COMMENT_EVENT_KIND
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.network.RelayTarget
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class JournalRangePagerTest {
    private val clock = utcClock()
    private val sep1 = LocalDate(2026, 9, 1)
    private val sep2 = LocalDate(2026, 9, 2)
    private val sep3 = LocalDate(2026, 9, 3)
    private val sep4 = LocalDate(2026, 9, 4)

    private val A = "wss://a"
    private val B = "wss://b"
    private val C = "wss://c"

    private fun request(relayUrl: String? = "wss://memo"): JournalFetchRequest = JournalFetchPlanner.forRange(
        listOf(sep1, sep2, sep3, sep4), JournalCoverage(), setOf(Post), setOf(OWNER), relayUrl, clock,
    ).single()

    /** [relay]のフィルター0が[count]件返し、上限に届いて[oldest]で打ち切られた。 */
    private fun cut(relay: String, oldest: Long, count: Int = 500) = JournalFilterTally(relay, 0, count, oldest)

    private fun result(
        request: JournalFetchRequest,
        vararg events: NostrEvent,
        cutOffs: List<JournalFilterTally> = emptyList(),
        complete: Boolean = true,
        retryRelays: Set<String> = emptySet(),
    ) = JournalFetchResult(
        request, events.toList(), complete,
        cutOffs = cutOffs,
        allRelaysFinished = complete && retryRelays.isEmpty(),
        retryRelays = retryRelays,
    )

    private fun JournalFetchRequest.until(): Long? = filters.first().until

    @Test
    fun aPageThatWasNotCutOffClosesEveryDay() {
        val pager = JournalRangePager(request(), clock)
        val page = pager.next().single()
        val note = post("a", createdAt = epochOf(sep2))

        val outcome = pager.accept(listOf(result(page, note)))

        assertEquals(listOf(sep1, sep2, sep3, sep4), outcome.closedDates)
        assertEquals(listOf(note), outcome.events)
        assertTrue(pager.next().isEmpty())
        assertTrue(pager.leftovers().isEmpty())
    }

    @Test
    fun aCutOffPageHoldsTheBoundaryDayAndAsksThatRelayForOlderEvents() {
        val pager = JournalRangePager(request(relayUrl = null), clock)
        val newest = post("newest", createdAt = epochOf(sep4))
        val boundary = post("boundary", createdAt = epochOf(sep2, hour = 15))

        val first = pager.accept(listOf(result(pager.next().single(), newest, boundary, cutOffs = listOf(cut(A, boundary.createdAt)))))

        assertEquals(listOf(sep3, sep4), first.closedDates)
        assertEquals(listOf(newest), first.events)
        val second = pager.next().single()
        assertEquals(listOf(sep1, sep2), second.dates)
        assertEquals(RelayTarget.Explicit(setOf(A)), second.target)
        assertTrue(second.filters.all { it.until == boundary.createdAt })

        // 境目の秒のイベントはもう一度届く。同じ日の古いイベントと合わせて、その日が取り切れたときに返す。
        val older = post("older", createdAt = epochOf(sep2, hour = 9))
        val rest = pager.accept(listOf(result(second, boundary, older)))

        assertEquals(listOf(sep1, sep2), rest.closedDates)
        assertEquals(setOf("boundary", "older"), rest.events.map { it.id }.toSet())
        assertTrue(pager.next().isEmpty())
    }

    @Test
    fun onlyRelaysThatReachedTheirLimitAreAskedAgainFromTheirOwnPosition() {
        val pager = JournalRangePager(request(relayUrl = null), clock)
        val atA = epochOf(sep3, hour = 15)
        val atB = epochOf(sep2, hour = 15)

        pager.accept(listOf(result(pager.next().single(), cutOffs = listOf(cut(A, atA), cut(B, atB)))))

        // C は上限に届かず範囲を取り切ったので、もう送らない。
        val pages = pager.next().associateBy { (it.target as RelayTarget.Explicit).urls.single() }
        assertEquals(setOf(A, B), pages.keys)
        assertEquals(atA, pages.getValue(A).until())
        assertEquals(atB, pages.getValue(B).until())
    }

    @Test
    fun daysCloseOnlyAfterTheNewestPositionStillBeingFetched() {
        val pager = JournalRangePager(request(relayUrl = null), clock)
        val atA = epochOf(sep3, hour = 15)
        val atB = epochOf(sep2, hour = 15)

        val first = pager.accept(listOf(result(pager.next().single(), cutOffs = listOf(cut(A, atA), cut(B, atB)))))
        assertEquals(listOf(sep4), first.closedDates)

        // A は取り切り、B はまだ続く。
        val second = pager.accept(
            pager.next().map { page ->
                val relay = (page.target as RelayTarget.Explicit).urls.single()
                if (relay == B) result(page, cutOffs = listOf(cut(B, epochOf(sep1, hour = 20)))) else result(page)
            },
        )
        assertEquals(listOf(sep2, sep3), second.closedDates)

        val last = pager.accept(listOf(result(pager.next().single())))
        assertEquals(listOf(sep1), last.closedDates)
        assertTrue(pager.next().isEmpty())
    }

    @Test
    fun aRelayWithASmallLimitDoesNotDragTheOthersAlong() {
        val pager = JournalRangePager(request(relayUrl = null), clock)
        var position = epochOf(sep4, hour = 20)
        pager.accept(listOf(result(pager.next().single(), cutOffs = listOf(cut(A, position, count = 100), cut(B, epochOf(sep4, hour = 22))))))
        pager.accept(pager.next().map { page ->
            if (page.target == RelayTarget.Explicit(setOf(B))) result(page) else result(page, cutOffs = listOf(cut(A, position - 3_600, count = 100)))
        })
        position -= 3_600

        repeat(3) {
            val page = pager.next().single()
            assertEquals(RelayTarget.Explicit(setOf(A)), page.target)
            assertEquals(position, page.until())
            position -= 3_600
            pager.accept(listOf(result(page, cutOffs = listOf(cut(A, position, count = 100)))))
        }
    }

    @Test
    fun aPageSmallerThanOneTheRelayAlreadyReturnedMeansTheRelayIsDone() {
        val pager = JournalRangePager(request(relayUrl = null), clock)
        val first = epochOf(sep2, hour = 15)
        pager.accept(listOf(result(pager.next().single(), cutOffs = listOf(cut(A, first, count = 500)))))

        // 上限の分からないリレーはしきい値100で届いたとされるが、前に500件返したので101件は取り切り。
        val outcome = pager.accept(listOf(result(pager.next().single(), cutOffs = listOf(cut(A, epochOf(sep1), count = 101)))))

        assertEquals(listOf(sep1, sep2), outcome.closedDates)
        assertTrue(pager.next().isEmpty())
    }

    @Test
    fun aPageAsLargeAsBeforeStillAsksForMore() {
        val pager = JournalRangePager(request(relayUrl = null), clock)
        pager.accept(listOf(result(pager.next().single(), cutOffs = listOf(cut(A, epochOf(sep3), count = 100)))))

        pager.accept(listOf(result(pager.next().single(), cutOffs = listOf(cut(A, epochOf(sep2), count = 100)))))

        assertEquals(epochOf(sep2), pager.next().single().until())
    }

    @Test
    fun anIncompleteFollowUpStopsOnlyThatRelay() {
        val pager = JournalRangePager(request(relayUrl = null), clock)
        val atA = epochOf(sep3, hour = 15)
        val atB = epochOf(sep2, hour = 15)
        pager.accept(listOf(result(pager.next().single(), cutOffs = listOf(cut(A, atA), cut(B, atB)))))
        val olderFromB = post("b-older", createdAt = epochOf(sep2, hour = 9))

        val outcome = pager.accept(
            pager.next().map { page ->
                if (page.target == RelayTarget.Explicit(setOf(A))) {
                    result(page, complete = false, retryRelays = setOf(A))
                } else {
                    result(page, olderFromB)
                }
            },
        )

        // A の位置（9/3 15時）以前は A から取り切れていないので、取得済みにしない。
        assertTrue(outcome.closedDates.isEmpty())
        assertTrue(pager.next().isEmpty())
        assertEquals(setOf(A), pager.retryRelays)
        assertEquals(listOf(olderFromB), pager.leftovers())
    }

    @Test
    fun anIncompleteFirstPageStopsAndLeavesItsEventsUnrecorded() {
        val pager = JournalRangePager(request(), clock)
        val note = post("a", createdAt = epochOf(sep3))

        val outcome = pager.accept(listOf(result(pager.next().single(), note, complete = false)))

        assertTrue(outcome.closedDates.isEmpty())
        assertTrue(pager.next().isEmpty())
        assertEquals(listOf(note), pager.leftovers())
    }

    @Test
    fun aRelayWhosePositionDoesNotMoveBackStopsWithoutStoppingTheOthers() {
        val pager = JournalRangePager(request(relayUrl = null), clock)
        val first = pager.next().single()
        val until = first.until()!!

        // 同じ秒に上限以上のイベントがあると、続きを頼んでも進まない。
        val crowded = post("crowded", createdAt = until)
        pager.accept(listOf(result(first, crowded, cutOffs = listOf(cut(A, until), cut(B, epochOf(sep3))))))

        assertEquals(RelayTarget.Explicit(setOf(B)), pager.next().single().target)
        pager.accept(listOf(result(pager.next().single())))
        assertTrue(pager.next().isEmpty())
        assertEquals(listOf(crowded), pager.leftovers())
    }

    @Test
    fun eachRelayStopsAfterTheMaximumNumberOfPages() {
        val pager = JournalRangePager(request(relayUrl = null), clock, maxPages = 2)
        pager.accept(listOf(result(pager.next().single(), cutOffs = listOf(cut(A, epochOf(sep3, hour = 20))))))
        pager.accept(listOf(result(pager.next().single(), cutOffs = listOf(cut(A, epochOf(sep3, hour = 10))))))

        assertTrue(pager.next().isEmpty())
    }

    @Test
    fun truncationIsTheLatestOldestEventAmongFiltersThatReachedTheThreshold() {
        val tallies = listOf(
            JournalFilterTally("wss://a", filterIndex = 0, count = 500, oldest = 100),
            JournalFilterTally("wss://a", filterIndex = 1, count = 20, oldest = 50),
            JournalFilterTally("wss://b", filterIndex = 0, count = 300, oldest = 200),
        )

        assertNull(journalTruncatedAt(tallies) { 501 })
        assertEquals(100, journalTruncatedAt(tallies) { relay -> if (relay == "wss://a") 500 else 1_000 })
        assertEquals(200, journalTruncatedAt(tallies) { 300 })
    }

    @Test
    fun thresholdUsesTheRelayLimitOrAConservativeDefault() {
        assertEquals(300, journalPageThreshold(maxLimit = 300, requested = 500))
        assertEquals(500, journalPageThreshold(maxLimit = 5_000, requested = 500))
        // 上限が分からないリレーは、既定の上限が求めた件数より小さいかもしれない。
        assertEquals(100, journalPageThreshold(maxLimit = null, requested = 500))
        assertEquals(50, journalPageThreshold(maxLimit = null, requested = 50))
    }

    @Test
    fun talliesCountEventsPerRelayAndFilterByKind() {
        val filters = JournalFetchPlanner.forRange(
            listOf(sep1), JournalCoverage(), setOf(Post, Reply), setOf(OWNER), null, clock,
        ).single().filters
        val note = post("note", createdAt = 300)
        val older = post("older", createdAt = 100)
        val comment = event("comment", kind = COMMENT_EVENT_KIND, createdAt = 200)

        val tallies = journalFilterTallies(
            listOf("wss://a" to note, "wss://a" to older, "wss://a" to comment, "wss://b" to note),
            filters,
        )

        assertEquals(
            setOf(
                JournalFilterTally("wss://a", 0, count = 2, oldest = 100),
                JournalFilterTally("wss://a", 1, count = 1, oldest = 200),
                JournalFilterTally("wss://b", 0, count = 1, oldest = 300),
            ),
            tallies.toSet(),
        )
    }
}
