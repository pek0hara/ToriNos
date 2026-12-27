package com.nostr.torinos.ui.profile

import com.nostr.torinos.model.NostrEvent
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals

class InteractionRowsTest {
    private val post = "a".repeat(64)
    private val otherPost = "b".repeat(64)

    private fun event(id: String, kind: Int, at: Long, target: String? = post, actor: String = "me") =
        NostrEvent(id, actor, at, kind, listOfNotNull(target?.let { listOf("e", it) }), "", "")

    private fun rows(vararg events: NostrEvent) =
        interactionRows(events.toList(), TimeZone.UTC).map { it.event.id to it.mergedRepost?.id }

    @Test
    fun reactionAndRepostOfTheSamePostBecomeOneRowInEitherOrder() {
        assertEquals(
            listOf<Pair<String, String?>>("like" to "repost", "note" to null),
            rows(event("repost", 6, 300), event("note", 1, 200, target = null), event("like", 7, 100)),
        )
        assertEquals(listOf<Pair<String, String?>>("like" to "repost"), rows(event("like", 7, 300), event("repost", 6, 100)))
    }

    @Test
    fun otherPeoplePostsAndDaysAreNotMerged() {
        val day = 86_400L
        val separate = listOf(
            event("like", 7, day + 10),
            event("other-post", 6, day + 9, target = otherPost),
            event("other-actor", 6, day + 8, actor = "you"),
            event("day-before", 6, day - 10),
        )
        assertEquals(separate.map { it.id to null }, rows(*separate.toTypedArray()))
    }

    @Test
    fun severalReactionsStaySeparateAndOnlyOneTakesTheRepost() {
        assertEquals(
            listOf<Pair<String, String?>>("like2" to "repost", "like1" to null),
            rows(event("like2", 7, 300), event("like1", 7, 200), event("repost", 6, 100)),
        )
    }
}
