package com.nostr.torinos.ui.profile

import com.nostr.torinos.interaction.InteractionCount
import com.nostr.torinos.interaction.InteractionStats
import com.nostr.torinos.interaction.InteractionSummary
import com.nostr.torinos.interaction.InteractionType
import kotlin.test.Test
import kotlin.test.assertEquals

class FollowListOrderingTest {
    private fun summary(vararg people: Pair<String, Int>) = InteractionSummary(
        subject = "me",
        byPerson = people.associate { (pubkey, likes) ->
            pubkey to InteractionStats(mapOf(InteractionType.Like to InteractionCount(incoming = likes)), lastAt = 1)
        },
        fetchedAtMillis = 1,
        complete = true,
    )

    @Test
    fun interactingPeopleComeFirstThenNewestFollowsFromTheEndOfTheContactList() {
        // kind 3 の p タグは後ろほど新しくフォローした人。
        val members = listOf("a", "b", "c", "d", "e")

        val order = desiredFollowOrder(members, followedAt = null, summary = summary("c" to 1, "a" to 5, "x" to 9))

        // x は一覧にいないので出さない。
        assertEquals(listOf("a", "c", "e", "d", "b"), order)
    }

    @Test
    fun followersWithoutInteractionsAreOrderedByTheirContactListTime() {
        val members = listOf("a", "b", "c")

        val order = desiredFollowOrder(members, followedAt = mapOf("a" to 10, "b" to 30, "c" to 20), summary = null)

        assertEquals(listOf("b", "c", "a"), order)
    }

    @Test
    fun reordersFreelyWhenAllowed() {
        val result = reconcileFollowOrder(listOf("a", "b", "c"), listOf("c", "a", "b"), allowReorder = true)

        assertEquals(ReconciledFollowOrder(listOf("c", "a", "b"), pendingReorder = false), result)
    }

    @Test
    fun keepsTheShownOrderAndAppendsNewPeopleWhenNotAllowed() {
        val result = reconcileFollowOrder(
            current = listOf("a", "b", "c"),
            desired = listOf("d", "c", "a"),
            allowReorder = false,
        )

        // b はいなくなったので除き、新しい d は後ろに足す。並びは保つので、並べ替えを待つ。
        assertEquals(ReconciledFollowOrder(listOf("a", "c", "d"), pendingReorder = true), result)
    }

    @Test
    fun nothingIsPendingWhenTheOrderAlreadyMatches() {
        val result = reconcileFollowOrder(listOf("a", "b"), listOf("a", "b", "c"), allowReorder = false)

        assertEquals(ReconciledFollowOrder(listOf("a", "b", "c"), pendingReorder = false), result)
    }

    @Test
    fun theFirstOrderIsAlwaysTaken() {
        assertEquals(
            ReconciledFollowOrder(listOf("b", "a"), pendingReorder = false),
            reconcileFollowOrder(emptyList(), listOf("b", "a"), allowReorder = false),
        )
    }
}
