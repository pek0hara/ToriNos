package com.nostr.torinos.emoji

import com.nostr.torinos.model.NostrEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** docs/recent-emoji-from-reactions-design.md「本文から絵文字を読む」。 */
class RecentReactionParsingTest {
    private val catUrl = "https://example.com/cat.png"

    private fun reaction(content: String, tags: List<List<String>> = emptyList(), kind: Int = 7) = NostrEvent(
        id = "id",
        pubkey = "f".repeat(64),
        createdAt = 100,
        kind = kind,
        tags = listOf(listOf("e", "e".repeat(64)), listOf("p", "p".repeat(64))) + tags,
        content = content,
        sig = "sig",
    )

    @Test
    fun likeDislikeAndEmptyAreSkipped() {
        listOf("+", "", " ", "-").forEach { assertNull(reaction(it).toRecentReactionOrNull(), "content=[$it]") }
    }

    @Test
    fun customEmojiNeedsMatchingEmojiTag() {
        assertEquals(
            RecentReaction.Custom(CustomEmoji("cat", catUrl)),
            reaction(":cat:", listOf(listOf("emoji", "cat", catUrl))).toRecentReactionOrNull(),
        )
        assertNull(reaction(":cat:").toRecentReactionOrNull())
        assertNull(reaction(":cat:", listOf(listOf("emoji", "dog", catUrl))).toRecentReactionOrNull())
        assertNull(reaction(":cat:", listOf(listOf("emoji", "cat", ""))).toRecentReactionOrNull())
    }

    @Test
    fun unicodeEmojiIsTrimmed() {
        assertEquals(RecentReaction.Unicode("👍"), reaction(" 👍 ").toRecentReactionOrNull())
        assertEquals(RecentReaction.Unicode("🤙"), reaction("🤙").toRecentReactionOrNull())
    }

    @Test
    fun combinedEmojiAreAccepted() {
        listOf("👍🏽", "👨‍👩‍👧", "🇯🇵", "1️⃣", "❤️", "♡", "🏴󠁧󠁢󠁳󠁣󠁴󠁿", "🔥🔥").forEach {
            assertEquals(RecentReaction.Unicode(it), reaction(it).toRecentReactionOrNull(), "content=[$it]")
        }
    }

    @Test
    fun textIsSkipped() {
        listOf("わかる", "わかる😀", "nice 👍", "1", "#", ":not closed").forEach {
            assertNull(reaction(it).toRecentReactionOrNull(), "content=[$it]")
        }
    }

    @Test
    fun longEmojiRunIsSkipped() {
        assertNull(reaction("😀".repeat(20)).toRecentReactionOrNull())
    }

    @Test
    fun groupReactionIsSkipped() {
        assertNull(reaction("👍", listOf(listOf("h", "group-id"))).toRecentReactionOrNull())
    }

    @Test
    fun otherKindsAreSkipped() {
        assertNull(reaction("👍", kind = 1).toRecentReactionOrNull())
    }
}
