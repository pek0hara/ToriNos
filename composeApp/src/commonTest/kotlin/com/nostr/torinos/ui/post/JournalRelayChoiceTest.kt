package com.nostr.torinos.ui.post

import com.nostr.torinos.journal.JournalRelayProbeResult.Empty
import com.nostr.torinos.journal.JournalRelayProbeResult.HasPosts
import com.nostr.torinos.journal.JournalRelayProbeResult.Refused
import com.nostr.torinos.journal.JournalRelayProbeState
import com.nostr.torinos.journal.JournalClock
import kotlinx.datetime.TimeZone
import kotlin.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertNull

class JournalRelayChoiceTest {
    private val own = listOf("wss://own1", "wss://own2")

    @Test
    fun profileReadsTheFirstRelayOfTheirList() {
        val choice = journalRelayChoice(
            profileRelays = JournalProfileRelays(listOf("wss://theirs1", "wss://theirs2"), isResolved = true),
            chosenProfileRelay = null,
            ownRelays = own,
            ownSelected = "wss://own2",
        )
        assertEquals(JournalRelayChoice(listOf("wss://theirs1", "wss://theirs2"), "wss://theirs1", isProfileList = true), choice)
    }

    @Test
    fun profileKeepsTheRelayPickedFromTheirList() {
        val profile = JournalProfileRelays(listOf("wss://theirs1", "wss://theirs2"), isResolved = true)
        assertEquals("wss://theirs2", journalRelayChoice(profile, "wss://theirs2", own, null)?.active)
        // リストから消えたら1個目に戻す。
        assertEquals("wss://theirs1", journalRelayChoice(profile, "wss://gone", own, null)?.active)
    }

    @Test
    fun waitsWhileTheirListIsStillLoading() {
        assertNull(journalRelayChoice(JournalProfileRelays(emptyList(), isResolved = false), null, own, "wss://own2"))
    }

    @Test
    fun fallsBackToOwnSelectionWithoutAList() {
        val choice = journalRelayChoice(JournalProfileRelays(emptyList(), isResolved = true), null, own, "wss://own2")
        assertEquals(JournalRelayChoice(own, "wss://own2", isProfileList = false), choice)
        assertEquals(JournalRelayChoice(own, "wss://own1", isProfileList = false), journalRelayChoice(null, null, own, null))
        assertNull(journalRelayChoice(null, null, emptyList(), null))
    }

    private val theirs = listOf("wss://dead", "wss://theirs2", "wss://theirs3")

    @Test
    fun autoRelayPrefersOneAlreadyConnected() {
        // 自分も使っていてつながっているリレーなら、確実に読める。
        assertEquals("wss://theirs3", autoProfileRelay(theirs, null, connected = setOf("wss://theirs3"), failed = emptySet()))
        // どれもつながっていなければ、リストの順。
        assertEquals("wss://dead", autoProfileRelay(theirs, null, connected = emptySet(), failed = emptySet()))
    }

    @Test
    fun autoRelayStaysWhileItWorks() {
        // あとから別のリレーがつながっても、読んでいる途中で移らない。
        assertEquals("wss://dead", autoProfileRelay(theirs, "wss://dead", connected = setOf("wss://theirs3"), failed = emptySet()))
    }

    @Test
    fun autoRelayMovesOnWhenItCannotConnect() {
        assertEquals("wss://theirs2", autoProfileRelay(theirs, "wss://dead", connected = emptySet(), failed = setOf("wss://dead")))
        assertEquals("wss://theirs3", autoProfileRelay(theirs, "wss://dead", connected = setOf("wss://theirs3"), failed = setOf("wss://dead")))
        // 全部つながらなければ、今のままにする（行ったり来たりしない）。
        assertEquals("wss://theirs2", autoProfileRelay(theirs, "wss://theirs2", connected = emptySet(), failed = theirs.toSet()))
        assertNull(autoProfileRelay(emptyList(), null, emptySet(), emptySet()))
    }

    @Test
    fun waitsForTheProbeBeforeTheFirstAutoChoice() {
        val profile = JournalProfileRelays(listOf("wss://theirs1", "wss://theirs2"), isResolved = true)
        assertNull(journalRelayChoice(profile, null, own, null, awaitingAutoRelay = true))
        // 自分で選んだものは待たない。
        assertEquals("wss://theirs2", journalRelayChoice(profile, "wss://theirs2", own, null, awaitingAutoRelay = true)?.active)
        // リストが無ければ自分の設定なので待たない。
        assertEquals("wss://own1", journalRelayChoice(JournalProfileRelays(emptyList(), true), null, own, null, awaitingAutoRelay = true)?.active)
    }

    @Test
    fun probeIsSettledByAnyRelayWithPostsOrWhenDoneOrWaitedOut() {
        assertFalse(isAutoRelayProbeSettled(null, waitedOut = false))
        assertFalse(isAutoRelayProbeSettled(JournalRelayProbeState(mapOf("wss://a" to Empty), isComplete = false), waitedOut = false))
        assertTrue(isAutoRelayProbeSettled(JournalRelayProbeState(mapOf("wss://a" to HasPosts(1)), isComplete = false), waitedOut = false))
        assertTrue(isAutoRelayProbeSettled(JournalRelayProbeState(emptyMap(), isComplete = true), waitedOut = false))
        assertTrue(isAutoRelayProbeSettled(null, waitedOut = true))
    }

    @Test
    fun autoRelayPutsReadOnlyRelaysLast() {
        val urls = listOf("wss://inbox", "wss://outbox1", "wss://outbox2")
        assertEquals("wss://outbox1", autoProfileRelay(urls, null, emptySet(), emptySet(), readOnly = setOf("wss://inbox")))
        // 受信用しか無ければ受信用を読む。
        assertEquals("wss://inbox", autoProfileRelay(listOf("wss://inbox"), null, emptySet(), emptySet(), readOnly = setOf("wss://inbox")))
        // 投稿があると分かれば受信用でも先に選ぶ。
        assertEquals(
            "wss://inbox",
            autoProfileRelay(urls, null, emptySet(), emptySet(), readOnly = setOf("wss://inbox"), probe = mapOf("wss://inbox" to HasPosts(10))),
        )
    }

    @Test
    fun autoRelayPrefersTheRelayWithTheNewestPost() {
        val probe = mapOf("wss://theirs2" to HasPosts(100), "wss://theirs3" to HasPosts(200))
        assertEquals("wss://theirs3", autoProfileRelay(theirs, null, connected = setOf("wss://theirs2"), failed = emptySet(), probe = probe))
    }

    @Test
    fun autoRelayMovesOnFromARelayKnownToHaveNoPosts() {
        assertEquals("wss://theirs2", autoProfileRelay(theirs, "wss://dead", emptySet(), emptySet(), probe = mapOf("wss://dead" to Empty)))
        assertEquals("wss://theirs2", autoProfileRelay(theirs, "wss://dead", emptySet(), emptySet(), probe = mapOf("wss://dead" to Refused)))
    }

    @Test
    fun autoRelayMovesOnFromARelayWithOnlyOldPosts() {
        val day = 86_400L
        val stale = mapOf("wss://dead" to HasPosts(1_000_000), "wss://theirs3" to HasPosts(1_000_000 + 2 * day))
        assertEquals("wss://theirs3", autoProfileRelay(theirs, "wss://dead", emptySet(), emptySet(), probe = stale))
        // 1日以内のずれは同じとみなして移らない。
        val close = mapOf("wss://dead" to HasPosts(1_000_000), "wss://theirs3" to HasPosts(1_000_000 + day / 2))
        assertEquals("wss://dead", autoProfileRelay(theirs, "wss://dead", emptySet(), emptySet(), probe = close))
    }

    @Test
    fun autoRelayDoesNotTreatUnknownAsEmpty() {
        // 答えの無いリレー（時間切れなど）は結果に入らない。読んでいるなら移らない。
        assertEquals("wss://dead", autoProfileRelay(theirs, "wss://dead", emptySet(), emptySet(), probe = mapOf("wss://theirs2" to Empty)))
    }

    @Test
    fun autoRelayStaysWhenEveryRelayIsBad() {
        val probe = theirs.associateWith { Empty }
        assertEquals("wss://theirs2", autoProfileRelay(theirs, "wss://theirs2", emptySet(), emptySet(), probe = probe))
        assertEquals("wss://theirs2", autoProfileRelay(theirs, null, emptySet(), emptySet(), readOnly = setOf("wss://dead"), probe = probe))
    }

    @Test
    fun relayNotesTellWhatEachRelayHas() {
        val clock = JournalClock(TimeZone.UTC) { Instant.parse("2026-12-04T12:00:00Z") }
        val notes = journalRelayNotes(
            urls = listOf("wss://new", "wss://old", "wss://empty", "wss://refused", "wss://inbox", "wss://unknown"),
            readOnly = setOf("wss://inbox"),
            probe = mapOf(
                "wss://new" to HasPosts(Instant.parse("2026-12-03T10:00:00Z").epochSeconds),
                "wss://old" to HasPosts(Instant.parse("2025-03-01T10:00:00Z").epochSeconds),
                "wss://empty" to Empty,
                "wss://refused" to Refused,
            ),
            clock = clock,
        )
        assertEquals(
            mapOf(
                "wss://new" to "最新 12/3",
                "wss://old" to "最新 2025/3/1",
                "wss://empty" to "投稿なし",
                "wss://refused" to "読めません",
                "wss://inbox" to "受信用",
            ),
            notes,
        )
    }
}
