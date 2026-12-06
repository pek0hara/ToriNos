package com.nostr.torinos.ui.notification

import com.nostr.torinos.model.NostrEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NotificationReactionsTest {
    @Test
    fun plainLikesIncludingEmptyContentAreLikes() {
        val reactions = actorReactions(listOf(item("a", "+"), item("b", "  ")))
        assertEquals(mapOf("a" to ActorReaction.Like, "b" to ActorReaction.Like), reactions)
    }

    @Test
    fun keepsEachPersonsEmojiSeparately() {
        val tags = listOf(listOf("emoji", "cat", "https://example.com/cat.png", "30030:author:cats"))
        val reactions = actorReactions(listOf(
            item("a", "+"),
            item("b", " 💜 "),
            item("c", ":cat:", tags),
        ))
        assertEquals(ActorReaction.Like, reactions["a"])
        assertEquals(ActorReaction.Text("💜"), reactions["b"])
        assertEquals(ActorReaction.Custom("cat", "https://example.com/cat.png"), reactions["c"])
    }

    @Test
    fun negativeAndUnknownReactionsAreShownAsText() {
        val reactions = actorReactions(listOf(item("a", "-"), item("b", ":missing:"), item("c", "hello")))
        assertEquals(ActorReaction.Text("👎"), reactions["a"])
        assertEquals(ActorReaction.Text(":missing:"), reactions["b"])
        assertEquals(ActorReaction.Text("hello"), reactions["c"])
    }

    @Test
    fun yoIsShownAsYoWithoutItsImage() {
        val tags = listOf(listOf("emoji", "yo", "https://kojira.github.io/nostr-yo/yo.png"))
        val reactions = actorReactions(listOf(
            item("a", ":yo:", tags).copy(type = NotificationType.Yo),
            item("b", "🔥").copy(type = NotificationType.Yo),
        ))
        assertEquals(ActorReaction.Yo, reactions["a"])
        assertEquals(ActorReaction.Text("🔥"), reactions["b"])
    }

    @Test
    fun usesTheNewestReactionWhenOnePersonReactedTwice() {
        // items は新しい順で渡ってくる。
        val reactions = actorReactions(listOf(item("a", "🔥", id = "2"), item("a", "+", id = "1")))
        assertEquals(mapOf("a" to ActorReaction.Text("🔥")), reactions)
    }

    @Test
    fun ignoresItemsWithoutReactionEvents() {
        val repost = item("b", "").copy(event = null)
        val note = item("c", "+").let { it.copy(event = it.event!!.copy(kind = 1)) }
        val reactions = actorReactions(listOf(repost, note))
        assertNull(reactions["b"])
        assertNull(reactions["c"])
    }

    private fun item(
        actor: String,
        content: String,
        tags: List<List<String>> = emptyList(),
        id: String = actor,
    ) = NotificationItem(
        id = id,
        type = NotificationType.Like,
        actorPubkey = actor,
        createdAt = 1,
        receivedAt = 1,
        targetEventId = "t",
        event = NostrEvent(id = id, pubkey = actor, createdAt = 1, kind = 7, tags = tags, content = content, sig = ""),
    )
}
