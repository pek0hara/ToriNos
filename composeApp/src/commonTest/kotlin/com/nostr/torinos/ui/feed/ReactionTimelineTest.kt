package com.nostr.torinos.ui.feed

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.ReactionOption
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** docs/reaction-feed-design.md 第2版 F3・F6・F7。 */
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
    fun headerSaysLikedWhenEveryReactionIsALike() {
        val like = ReactionOption.Unicode("+")
        assertEquals(" がいいね", reactionHeaderSuffix(listOf(FeedReactor(alice, like))))
        assertEquals(" 他1人がいいね", reactionHeaderSuffix(listOf(FeedReactor(alice, like), FeedReactor(bob, like))))
        // いいね以外が1人でも混ざれば「リアクション」。
        assertEquals(
            " 他1人がリアクション",
            reactionHeaderSuffix(listOf(FeedReactor(alice, like), FeedReactor(bob, ReactionOption.Unicode("🦊")))),
        )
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
        assertNull(reaction(kind = 1, tags = listOf(listOf("e", note))).reactionTimelineTargetId())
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
