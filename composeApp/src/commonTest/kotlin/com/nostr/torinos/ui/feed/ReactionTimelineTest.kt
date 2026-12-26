package com.nostr.torinos.ui.feed

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.ReactionOption
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** docs/reaction-feed-design.md 第2版 F3・F6・F7、第3版 G2・G4・G5。 */
class ReactionTimelineTest {
    private val note = "a".repeat(64)
    private val alice = "1".repeat(64)
    private val bob = "2".repeat(64)

    @Test
    fun headerSaysWhoReactedAndHowManyOthers() {
        val fox = ReactionOption.Unicode("🦊")
        assertEquals(" がリアクション", reactionHeaderSuffix(listOf(FeedReactor(alice, fox))))
        assertEquals(" 他1人がリアクション", reactionHeaderSuffix(listOf(FeedReactor(alice, fox), FeedReactor(bob, null))))
    }

    @Test
    fun likesAlsoSayReaction() {
        // いいね（`+`）も「リアクション」で統一する（通知・ジャーナルと同じ）。
        val like = ReactionOption.Unicode("+")
        assertEquals(" がリアクション", reactionHeaderSuffix(listOf(FeedReactor(alice, like))))
        assertEquals(" 他1人がリアクション", reactionHeaderSuffix(listOf(FeedReactor(alice, like), FeedReactor(bob, like))))
    }

    @Test
    fun aReactionToANoteHasATarget() {
        assertEquals(note, reaction(tags = listOf(listOf("e", note))).reactionTimelineTargetId())
        assertEquals(note, reaction(tags = listOf(listOf("e", note), listOf("k", "1"))).reactionTimelineTargetId())
        // 最後の e タグが反応先（NIP-25）。
        assertEquals(note, reaction(tags = listOf(listOf("e", "b".repeat(64)), listOf("e", note))).reactionTimelineTargetId())
    }

    @Test
    fun reactionsOutsideTheTimelineHaveNoTarget() {
        assertNull(reaction(tags = listOf(listOf("e", note), listOf("h", "group"))).reactionTimelineTargetId())
        assertNull(reaction(tags = listOf(listOf("e", note), listOf("k", "30023"))).reactionTimelineTargetId())
        assertNull(reaction(tags = listOf(listOf("a", "30023:$alice:x"))).reactionTimelineTargetId())
        assertNull(reaction(tags = listOf(listOf("e", "short"))).reactionTimelineTargetId())
        assertNull(reaction(kind = 30023, tags = listOf(listOf("e", note))).reactionTimelineTargetId())
    }

    // --- 第4版：人気順 ---

    @Test
    fun tallyCountsPeopleWithinTheWindow() {
        val book = ReactionHeaderBook()
        fun add(id: String, pubkey: String, at: Long) = book.add(
            note,
            NostrEvent(id = id, pubkey = pubkey, createdAt = at, kind = 7, tags = listOf(listOf("e", note)), content = "+", sig = "s"),
        )
        add("r1", alice, 100)
        add("r2", alice, 110)
        add("r3", bob, 50)

        assertEquals(ReactorTally(1, 110), book.tallySince(note, 100))
        assertEquals(ReactorTally(2, 110), book.tallySince(note, 50))
        assertEquals(ReactorTally(0, 0), book.tallySince(note, 111))
        assertEquals(ReactorTally(0, 0), book.tallySince("unknown", 0))
    }

    @Test
    fun rankingPutsMoreReactorsFirstThenTheLatestReaction() {
        val tallies = mapOf(
            "old" to ReactorTally(2, 10),
            "one" to ReactorTally(1, 99),
            "none" to ReactorTally(0, 0),
            "b" to ReactorTally(2, 20),
            "a" to ReactorTally(2, 20),
        )
        assertEquals(listOf("a", "b", "old", "one"), rankByReactors(tallies.keys.toList(), tallies::getValue))
    }

    // --- 第3版：リポストと返信もきっかけにする ---

    @Test
    fun aRepostOfANoteHasATarget() {
        assertEquals(note, reaction(kind = 6, tags = listOf(listOf("e", note), listOf("p", alice))).reactionTimelineTargetId())
        assertEquals(note, reaction(kind = 6, tags = listOf(listOf("e", note), listOf("k", "1"))).reactionTimelineTargetId())
        assertNull(reaction(kind = 6, tags = listOf(listOf("e", note), listOf("k", "30023"))).reactionTimelineTargetId())
        assertNull(reaction(kind = 6, tags = listOf(listOf("e", note), listOf("h", "group"))).reactionTimelineTargetId())
        assertNull(reaction(kind = 6, tags = listOf(listOf("p", alice))).reactionTimelineTargetId())
    }

    @Test
    fun aReplyHasItsParentAsTheTarget() {
        val root = "b".repeat(64)
        assertEquals(note, reaction(kind = 1, tags = listOf(listOf("e", note))).reactionTimelineTargetId())
        assertEquals(note, reaction(kind = 1, tags = listOf(listOf("e", root, "", "root"), listOf("e", note, "", "reply"))).reactionTimelineTargetId())
        assertNull(reaction(kind = 1, tags = listOf(listOf("e", note), listOf("h", "group"))).reactionTimelineTargetId())
    }

    @Test
    fun aNoteThatIsNotAReplyHasNoTarget() {
        assertNull(reaction(kind = 1, tags = emptyList()).reactionTimelineTargetId())
        // mention だけの e タグは引用で、返信ではない。
        assertNull(reaction(kind = 1, tags = listOf(listOf("e", note, "", "mention"))).reactionTimelineTargetId())
        assertNull(reaction(kind = 1, tags = listOf(listOf("q", note))).reactionTimelineTargetId())
    }

    @Test
    fun aReplyToSomethingOtherThanANoteHasNoTarget() {
        // 記事など（`a` タグ）への返信や、返信先が kind 1 でないと分かる返信は、返信先をカードに添えられないので出さない。
        assertNull(reaction(kind = 1, tags = listOf(listOf("e", note), listOf("a", "30023:$alice:x"))).reactionTimelineTargetId())
        assertNull(reaction(kind = 1, tags = listOf(listOf("e", note), listOf("k", "30023"))).reactionTimelineTargetId())
        assertEquals(note, reaction(kind = 1, tags = listOf(listOf("e", note), listOf("k", "1"))).reactionTimelineTargetId())
    }

    @Test
    fun aCommentOnANoteHasItsParentAsTheTarget() {
        val root = "b".repeat(64)
        val comment = { parentKind: String -> reaction(kind = 1111, tags = listOf(
            listOf("E", root), listOf("K", "1"), listOf("e", note), listOf("k", parentKind), listOf("p", alice),
        )) }
        assertEquals(note, comment("1").reactionTimelineTargetId())
        // 親がコメント（kind 1111）なら、反応先は kind 1 でないので対象外。
        assertNull(comment("1111").reactionTimelineTargetId())
        assertNull(reaction(kind = 1111, tags = listOf(listOf("E", root), listOf("K", "30023"), listOf("e", note), listOf("k", "1"))).reactionTimelineTargetId())
    }

    @Test
    fun headerSaysTheNewestPersonsAction() {
        val repost = FeedReactor(alice, null, FeedReactorAction.Repost)
        val fox = FeedReactor(bob, ReactionOption.Unicode("🦊"))
        assertEquals(" がリポスト", reactionHeaderSuffix(listOf(repost)))
        // 「他N人」は動きの種類を問わない人数（G5）。
        assertEquals(" 他1人がリポスト", reactionHeaderSuffix(listOf(repost, fox)))
        assertEquals(" 他1人がリアクション", reactionHeaderSuffix(listOf(fox, repost)))
    }

    @Test
    fun theBookKeepsEachPersonsNewestActionAcrossKinds() {
        val book = ReactionHeaderBook()
        book.add(note, reaction("r1", alice, 100, "🎉"))
        book.add(note, reaction(id = "p1", pubkey = alice, createdAt = 200, content = "", kind = 6))
        book.add(note, reaction("r2", bob, 300, "🔥"))

        assertEquals(
            listOf(FeedReactor(bob, ReactionOption.Unicode("🔥")), FeedReactor(alice, null, FeedReactorAction.Repost)),
            book.reactors(note),
        )
        // 古い動きでは置き換わらない。
        book.add(note, reaction("r3", alice, 150, "👍"))
        assertEquals(FeedReactorAction.Repost, book.reactors(note).last().action)
    }

    @Test
    fun onePersonIsKeptOnceWithTheirNewestReaction() {
        val book = ReactionHeaderBook()
        book.add(note, reaction("r1", alice, 100, "👍"))
        book.add(note, reaction("r2", alice, 200, "🎉"))
        book.add(note, reaction("r3", alice, 150, "+"))

        assertEquals(listOf(FeedReactor(alice, ReactionOption.Unicode("🎉"))), book.reactors(note))
        assertEquals(200, book.latestAt(note))
    }

    @Test
    fun reactorsAreNewestFirst() {
        val book = ReactionHeaderBook()
        book.add(note, reaction("r1", alice, 100, "+"))
        book.add(note, reaction("r2", bob, 300, "🔥"))

        assertEquals(listOf(bob, alice), book.reactors(note).map { it.pubkey })
    }

    @Test
    fun addReportsWhetherTheTargetGotNewer() {
        val book = ReactionHeaderBook()
        assertTrue(book.add(note, reaction("r1", alice, 100, "+")))
        assertFalse(book.add(note, reaction("r2", bob, 50, "+")))
        assertTrue(book.add(note, reaction("r3", bob, 150, "+")))
    }

    @Test
    fun theSameEventTwiceChangesNothing() {
        val book = ReactionHeaderBook()
        val event = reaction("r1", alice, 100, "+")
        assertTrue(book.add(note, event))
        assertFalse(book.add(note, event))
        assertEquals(1, book.reactors(note).size)
    }

    @Test
    fun dislikesShowThePersonWithoutAnEmoji() {
        val book = ReactionHeaderBook()
        book.add(note, reaction("r1", alice, 100, "-"))

        assertEquals(listOf(FeedReactor(alice, null)), book.reactors(note))
    }

    @Test
    fun theOldestTargetsAreForgottenOverTheLimit() {
        val book = ReactionHeaderBook(maxTargets = 2)
        book.add("t1", reaction("r1", alice, 100, "+"))
        book.add("t2", reaction("r2", alice, 200, "+"))
        book.add("t3", reaction("r3", alice, 300, "+"))

        assertEquals(emptyList(), book.reactors("t1"))
        assertEquals(1, book.reactors("t3").size)
    }

    @Test
    fun removingAnEventTakesThePersonOff() {
        val book = ReactionHeaderBook()
        book.add(note, reaction("r1", alice, 100, "+"))
        book.add(note, reaction("r2", bob, 200, "🔥"))

        assertTrue(book.removeEvent("r2"))
        assertEquals(listOf(alice), book.reactors(note).map { it.pubkey })
        assertFalse(book.removeEvent("unknown"))
    }

    @Test
    fun forgetRemovesATarget() {
        val book = ReactionHeaderBook()
        book.add(note, reaction("r1", alice, 100, "+"))
        book.forget(note)

        assertEquals(emptyList(), book.reactors(note))
        assertNull(book.latestAt(note))
    }

    private fun reaction(
        id: String = "r".repeat(64),
        pubkey: String = alice,
        createdAt: Long = 100,
        content: String = "+",
        kind: Int = 7,
        tags: List<List<String>> = listOf(listOf("e", note)),
    ) = NostrEvent(id, pubkey, createdAt, kind, tags, content, "")

    private fun reaction(id: String, pubkey: String, createdAt: Long, content: String) =
        reaction(id = id, pubkey = pubkey, createdAt = createdAt, content = content, tags = listOf(listOf("e", note)))
}
