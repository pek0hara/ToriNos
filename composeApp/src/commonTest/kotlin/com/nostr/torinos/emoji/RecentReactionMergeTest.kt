package com.nostr.torinos.emoji

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

/** docs/recent-emoji-from-reactions-design.md「混ぜ方」。 */
class RecentReactionMergeTest {
    private val cat = CustomEmoji("cat", "https://example.com/cat.png")
    private val dog = CustomEmoji("dog", "https://example.com/dog.png")
    private val thumbs = RecentReaction.Unicode("👍")
    private val party = RecentReaction.Unicode("🎉")
    private val fire = RecentReaction.Unicode("🔥")

    @Test
    fun remoteAndLocalAreOrderedByTime() {
        val local = EmojiPreferences()
            .recordUse(thumbs, usedAt = 100)
            .recordUse(party, usedAt = 300)

        val merged = local.mergeRemoteReactions(listOf(RecentUse(fire, 200)), fetchedUntil = 200)

        assertEquals(listOf(party, fire, thumbs), merged.recent)
    }

    @Test
    fun sameReactionKeepsNewerTime() {
        val local = EmojiPreferences().recordUse(thumbs, usedAt = 100).recordUse(party, usedAt = 200)

        val merged = local.mergeRemoteReactions(listOf(RecentUse(thumbs, 300)), fetchedUntil = 300)

        assertEquals(listOf(RecentUse(thumbs, 300), RecentUse(party, 200)), merged.recentUses)
    }

    @Test
    fun olderRemoteDoesNotPushBackNewerLocal() {
        val local = EmojiPreferences().recordUse(thumbs, usedAt = 500)

        val merged = local.mergeRemoteReactions(listOf(RecentUse(thumbs, 100)), fetchedUntil = 100)

        assertEquals(listOf(RecentUse(thumbs, 500)), merged.recentUses)
    }

    @Test
    fun localComesFirstOnSameTime() {
        val local = EmojiPreferences().recordUse(thumbs, usedAt = 100)

        val merged = local.mergeRemoteReactions(listOf(RecentUse(party, 100)), fetchedUntil = 100)

        assertEquals(listOf(thumbs, party), merged.recent)
    }

    @Test
    fun legacyEntriesWithoutTimeGoLastInTheirOrder() {
        val local = EmojiPreferences(
            recentUses = listOf(RecentUse(thumbs, 0), RecentUse(party, 0)),
        )

        val merged = local.mergeRemoteReactions(listOf(RecentUse(fire, 50)), fetchedUntil = 50)

        assertEquals(listOf(fire, thumbs, party), merged.recent)
    }

    @Test
    fun keepsAtMost24Entries() {
        val local = (1..20).fold(EmojiPreferences()) { acc, i -> acc.recordUse(RecentReaction.Unicode("L$i"), usedAt = i * 10L) }
        val remote = (1..20).map { RecentUse(RecentReaction.Unicode("R$it"), it * 10L + 5) }

        val merged = local.mergeRemoteReactions(remote, fetchedUntil = 205)

        assertEquals(MAX_RECENT_REACTIONS, merged.recent.size)
        assertEquals(RecentReaction.Unicode("R20"), merged.recent.first())
        assertEquals(RecentReaction.Unicode("L9"), merged.recent.last())
    }

    @Test
    fun remoteSameAsDefaultReactionIsSkippedButLocalStays() {
        val local = EmojiPreferences()
            .setDefaultReaction(RecentReaction.Custom(cat))
            .recordUse(thumbs, usedAt = 100)
            .recordUse(RecentReaction.Custom(cat), usedAt = 50)

        val merged = local.mergeRemoteReactions(
            listOf(RecentUse(RecentReaction.Custom(CustomEmoji(":cat:", " ${cat.imageUrl} ")), 300), RecentUse(party, 200)),
            fetchedUntil = 300,
        )

        assertEquals(listOf(RecentUse(party, 200), RecentUse(thumbs, 100), RecentUse(RecentReaction.Custom(cat), 50)), merged.recentUses)
    }

    @Test
    fun remoteIsNormalizedBeforeDeduplication() {
        val local = EmojiPreferences().recordUse(RecentReaction.Custom(dog), usedAt = 100)

        val merged = local.mergeRemoteReactions(
            listOf(
                RecentUse(RecentReaction.Custom(CustomEmoji(":dog:", dog.imageUrl)), 200),
                RecentUse(RecentReaction.Custom(CustomEmoji("broken", "")), 300),
                RecentUse(RecentReaction.Unicode("  "), 300),
            ),
            fetchedUntil = 300,
        )

        assertEquals(listOf(RecentUse(RecentReaction.Custom(dog), 200)), merged.recentUses)
    }

    @Test
    fun nothingFetchedKeepsTheSameInstance() {
        val local = EmojiPreferences().recordUse(thumbs, usedAt = 100)

        assertSame(local, local.mergeRemoteReactions(emptyList(), fetchedUntil = null))
    }

    @Test
    fun emptyResultKeepsLocalList() {
        val local = EmojiPreferences().recordUse(thumbs, usedAt = 100)

        val merged = local.mergeRemoteReactions(emptyList(), fetchedUntil = 400)

        assertEquals(local.recentUses, merged.recentUses)
        assertEquals(400, merged.reactionsFetchedUntil)
    }

    @Test
    fun fetchedUntilOnlyMovesForward() {
        val local = EmojiPreferences(reactionsFetchedUntil = 500)

        assertEquals(500, local.mergeRemoteReactions(listOf(RecentUse(thumbs, 100)), fetchedUntil = 100).reactionsFetchedUntil)
        assertEquals(600, local.mergeRemoteReactions(emptyList(), fetchedUntil = 600).reactionsFetchedUntil)
    }

    @Test
    fun mergeDoesNotChangeRevision() {
        val local = EmojiPreferences().toggleFavorite(cat)

        val merged = local.mergeRemoteReactions(listOf(RecentUse(thumbs, 100)), fetchedUntil = 100)

        assertEquals(local.revision, merged.revision)
        assertEquals(local.syncedRevision, merged.syncedRevision)
    }
}
