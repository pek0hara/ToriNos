package com.nostr.torinos.ui.components

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.ReactionOption
import kotlin.test.Test
import kotlin.test.assertEquals

/** 投稿のリアクションの詳細（▽）で、アイコンの右下にその人のリアクションを出す並び。 */
class ReactorBadgeEntriesTest {
    private val alice = "1".repeat(64)
    private val bob = "2".repeat(64)
    private val catUrl = "https://example.com/cat.png"

    @Test
    fun newestFirstWithTheirReaction() {
        val entries = reactorBadgeEntries(
            listOf(
                reaction("r1", alice, 100, "+"),
                reaction("r2", bob, 300, "🔥"),
            ),
        )

        assertEquals(
            listOf(ReactorBadgeEntry(bob, ReactionOption.Unicode("🔥")), ReactorBadgeEntry(alice, ReactionOption.Unicode("+"))),
            entries,
        )
    }

    @Test
    fun likesAreOneHeartAndCustomEmojiKeepTheirImage() {
        val entries = reactorBadgeEntries(
            listOf(
                reaction("r1", alice, 100, ""),
                reaction("r2", bob, 90, ":cat:", listOf(listOf("emoji", "cat", catUrl))),
            ),
        )

        assertEquals(
            listOf(ReactionOption.Unicode("+"), ReactionOption.Custom("cat", catUrl)),
            entries.map { it.reaction },
        )
    }

    @Test
    fun theSameReactionTwiceIsShownOnce() {
        val entries = reactorBadgeEntries(
            listOf(
                reaction("r1", alice, 100, "🔥"),
                reaction("r2", alice, 200, "🔥"),
                reaction("r1", alice, 100, "🔥"),
            ),
        )

        assertEquals(1, entries.size)
    }

    @Test
    fun differentReactionsFromOnePersonAreEachShown() {
        val entries = reactorBadgeEntries(
            listOf(
                reaction("r1", alice, 100, "🔥"),
                reaction("r2", alice, 200, "🎉"),
            ),
        )

        assertEquals(listOf("🎉", "🔥"), entries.map { (it.reaction as ReactionOption.Unicode).value })
    }

    @Test
    fun dislikeIsShownAsItIs() {
        val entries = reactorBadgeEntries(listOf(reaction("r1", alice, 100, "-")))

        assertEquals(listOf(ReactionOption.Unicode("-")), entries.map { it.reaction })
    }

    private fun reaction(
        id: String,
        pubkey: String,
        createdAt: Long,
        content: String,
        extraTags: List<List<String>> = emptyList(),
    ) = NostrEvent(id, pubkey, createdAt, 7, listOf(listOf("e", "a".repeat(64))) + extraTags, content, "")
}
