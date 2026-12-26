package com.nostr.torinos.ui.post

import com.nostr.torinos.journal.JournalRelayProbeResult
import com.nostr.torinos.journal.JournalRelayProbeResult.Empty
import com.nostr.torinos.journal.JournalRelayProbeResult.HasPosts
import kotlin.test.Test
import com.nostr.torinos.journal.JournalRelayProbeState
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** プロフィールのジャーナルで読むリレー（docs/relay-selection-outbox-design.md 5.2）。 */
class ProfileJournalReadRelaysTest {
    private val urls = listOf("wss://a", "wss://b", "wss://c")

    @Test
    fun readsTheTopRelaysByNewestPost() {
        val read = profileJournalReadRelays(
            urls = urls,
            current = emptyList(),
            connected = emptySet(),
            failed = emptySet(),
            probe = mapOf("wss://a" to HasPosts(1_000), "wss://b" to HasPosts(2_000)),
            count = 2,
        )

        assertEquals(listOf("wss://b", "wss://a"), read)
    }

    @Test
    fun avoidedRelaysAreNotRead() {
        val read = profileJournalReadRelays(
            urls = urls,
            current = emptyList(),
            connected = emptySet(),
            failed = setOf("wss://c"),
            probe = mapOf("wss://a" to Empty, "wss://b" to HasPosts(2_000)),
            count = 2,
        )

        // a は投稿が無く、c はつながらない。読めるのは b だけ。
        assertEquals(listOf("wss://b"), read)
    }

    @Test
    fun keepsTheRelaysAlreadyBeingRead() {
        // 読んでいる途中で入れ替えない。
        val read = profileJournalReadRelays(
            urls = urls,
            current = listOf("wss://c", "wss://a"),
            connected = emptySet(),
            failed = emptySet(),
            probe = mapOf("wss://b" to HasPosts(2_000)),
            count = 2,
        )

        assertEquals(listOf("wss://c", "wss://a"), read)
    }

    @Test
    fun readOnlyRelaysComeLast() {
        val read = profileJournalReadRelays(
            urls = urls,
            current = emptyList(),
            connected = setOf("wss://b"),
            failed = emptySet(),
            readOnly = setOf("wss://a"),
            probe = emptyMap(),
            count = 2,
        )

        // 結果がまだ無いときは、受信用でないもの・つながっているものを先に。
        assertEquals(listOf("wss://b", "wss://c"), read)
    }

    @Test
    fun allReadsEveryUsableRelay() {
        val read = profileJournalReadRelays(
            urls = urls,
            current = emptyList(),
            connected = emptySet(),
            failed = setOf("wss://a"),
            probe = emptyMap(),
            count = null,
        )

        assertEquals(setOf("wss://b", "wss://c"), read.toSet())
    }

    @Test
    fun outsideRelayIsReadOnlyWhenItHasPosts() {
        val read = profileJournalReadRelays(
            urls = listOf("wss://a"),
            current = emptyList(),
            connected = emptySet(),
            failed = emptySet(),
            probe = mapOf("wss://a" to HasPosts(1_000), "wss://own" to HasPosts(1_500)),
            outside = listOf("wss://own", "wss://quiet"),
            count = 3,
        )

        // 投稿が見つからないリスト外（quiet）は読まない。
        assertEquals(listOf("wss://own", "wss://a"), read)
    }

    @Test
    fun recreatedScreenKeepsTheRelaysInsteadOfChoosingAgain() {
        fun read(current: List<String>, probe: Map<String, HasPosts>) = profileJournalReadRelays(
            urls = listOf("wss://a", "wss://b"),
            current = current,
            connected = emptySet(),
            failed = emptySet(),
            probe = probe,
            outside = listOf("wss://own"),
            count = 2,
        )
        // 最初は、先に答えたリスト外と、まだ答えていない a を選ぶ。
        val first = read(emptyList(), mapOf("wss://own" to HasPosts(1_000)))
        assertEquals(listOf("wss://own", "wss://a"), first)

        // 全部の答えがそろってから選び直すと別の組になる。前の組を渡せば変わらない。
        val complete = mapOf("wss://own" to HasPosts(1_000), "wss://a" to HasPosts(900), "wss://b" to HasPosts(1_100))
        assertEquals(listOf("wss://b", "wss://own"), read(emptyList(), complete))
        assertEquals(first, read(first, complete))
    }

    @Test
    fun restoredRelaysAreHeldUntilTheProbeCompletes() {
        val restored = listOf("wss://own", "wss://a")
        assertTrue(keepsRestoredReadRelays(restored, probe = null))
        assertTrue(keepsRestoredReadRelays(restored, JournalRelayProbeState(emptyMap(), isComplete = false)))
        assertFalse(keepsRestoredReadRelays(restored, JournalRelayProbeState(emptyMap(), isComplete = true)))
        // 初めて開いたときは今までどおり選ぶ。
        assertFalse(keepsRestoredReadRelays(emptyList(), probe = null))
    }

    @Test
    fun inboxRelaysFillUpToTwoIncludingTheOnesAlreadyRead() {
        fun pick(
            reading: List<String>,
            inbox: List<String> = listOf("wss://both", "wss://in1", "wss://in2"),
            failed: Set<String> = emptySet(),
            probe: Map<String, JournalRelayProbeResult> = emptyMap(),
            count: Int? = 2,
        ) = journalInboxRelays(inbox, reading, failed, readOnly = setOf("wss://in1", "wss://in2"), probe, count)

        // 書き込み用だけを読んでいるなら、受信用だけのリレーから2本。
        assertEquals(setOf("wss://in1", "wss://in2"), pick(listOf("wss://out")))
        // 読んでいるリレーが受信用も兼ねていれば、その分を減らす。
        assertEquals(setOf("wss://in1"), pick(listOf("wss://out", "wss://both")))
        assertEquals(emptySet(), pick(listOf("wss://a", "wss://b"), inbox = listOf("wss://a", "wss://b", "wss://c")))
        // 本人の投稿が無いのは避ける理由にならない。つながらない・断るものは避ける。
        assertEquals(
            setOf("wss://in2", "wss://both"),
            pick(listOf("wss://out"), failed = setOf("wss://in1"), probe = mapOf("wss://in2" to JournalRelayProbeResult.Empty)),
        )
        assertEquals(
            setOf("wss://in2", "wss://both"),
            pick(listOf("wss://out"), probe = mapOf("wss://in1" to JournalRelayProbeResult.Refused)),
        )
        assertEquals(setOf("wss://in1"), pick(listOf("wss://out"), count = 1))
        assertEquals(2, pick(listOf("wss://out"), count = null).size)
    }
}
