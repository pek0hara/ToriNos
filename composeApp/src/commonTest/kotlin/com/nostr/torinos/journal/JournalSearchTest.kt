package com.nostr.torinos.journal

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrProfile
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class JournalSearchTest {
    private val sep15 = LocalDate(2026, 9, 15)
    private val allKinds = JournalActivityKind.entries.toSet()

    private fun search(
        timeline: JournalTimeline,
        query: String,
        kinds: Set<JournalActivityKind> = allKinds,
        members: Set<String>? = null,
        referenced: Map<String, NostrEvent> = emptyMap(),
        profiles: Map<String, NostrProfile> = emptyMap(),
    ): List<String> =
        timeline.search(JournalSearchQuery.parse(query)!!, kinds, members, referenced, profiles).map { it.event.id }

    @Test
    fun blankQueryIsNotASearch() {
        assertNull(JournalSearchQuery.parse(""))
        assertNull(JournalSearchQuery.parse("   "))
    }

    @Test
    fun matchesPostBodyAcrossMonthsOldestFirst() {
        val timeline = JournalTimeline.Empty.upsert(
            listOf(
                activity(event("aug", 1, createdAt = epochOf(LocalDate(2026, 8, 3)), content = "朝ごはん")),
                activity(event("sep", 1, createdAt = epochOf(sep15), content = "今日の朝ごはん")),
                activity(event("other", 1, createdAt = epochOf(sep15), content = "昼ごはん")),
            ),
        )
        assertEquals(listOf("aug", "sep"), search(timeline, "朝ごはん"))
    }

    @Test
    fun ignoresCaseWidthAndKana() {
        val timeline = JournalTimeline.Empty.upsert(
            listOf(activity(event("a", 1, content = "Nostr のカレー"))),
        )
        assertEquals(listOf("a"), search(timeline, "ｎｏｓｔｒ かれー"))
    }

    @Test
    fun everyWordMustMatchAndMinusExcludes() {
        val timeline = JournalTimeline.Empty.upsert(
            listOf(
                activity(event("a", 1, content = "カレー うどん")),
                activity(event("b", 1, content = "カレー ライス")),
            ),
        )
        assertEquals(listOf("a"), search(timeline, "カレー うどん"))
        assertEquals(listOf("b"), search(timeline, "カレー -うどん"))
    }

    @Test
    fun likeMatchesTheLikedNoteAndItsAuthor() {
        val target = event(hexId(1), 1, pubkey = OTHER, content = "猫の写真")
        val like = reaction("like", targetId = hexId(1), pubkey = OWNER, targetAuthor = OTHER)
        val timeline = JournalTimeline.Empty.upsert(listOf(activity(like)))
        val referenced = mapOf(target.id to target)
        val profiles = mapOf(OTHER to NostrProfile(displayName = "たろう"))

        assertEquals(listOf("like"), search(timeline, "猫", referenced = referenced))
        assertEquals(listOf("like"), search(timeline, "たろう", referenced = referenced, profiles = profiles))
        // 対象がまだ届いていなければ、その本文では当たらない。
        assertEquals(emptyList(), search(timeline, "猫"))
    }

    @Test
    fun repostMatchesTheEmbeddedNoteNotItsJson() {
        val target = event(hexId(2), 1, pubkey = OTHER, content = "犬の散歩")
        val repost = event(
            "rp",
            6,
            tags = listOf(listOf("e", hexId(2))),
            content = Json.encodeToString(NostrEvent.serializer(), target),
        )
        val timeline = JournalTimeline.Empty.upsert(listOf(activity(repost)))

        assertEquals(listOf("rp"), search(timeline, "散歩"))
        // 埋め込みのJSONのキー名では当たらない。
        assertEquals(emptyList(), search(timeline, "pubkey"))
    }

    @Test
    fun matchesOwnNameForMembersView() {
        val timeline = JournalTimeline.Empty.upsert(listOf(activity(event("a", 1, content = "hello"))))
        val profiles = mapOf(OWNER to NostrProfile(name = "owner_name"))
        assertEquals(listOf("a"), search(timeline, "owner_name", profiles = profiles))
    }

    @Test
    fun respectsKindsAndMembers() {
        val members = JournalMembers(OWNER, OTHER)
        val timeline = JournalTimeline.Empty.upsert(
            listOf(
                activity(event("mine", 1, content = "りんご"), members),
                activity(event("theirs", 1, pubkey = OTHER, content = "りんご"), members),
                activity(event("reply", 1, tags = listOf(listOf("e", hexId(3), "", "reply")), content = "りんご"), members),
            ),
        )
        assertEquals(listOf("mine", "reply"), search(timeline, "りんご", members = setOf(OWNER)))
        assertEquals(
            listOf("mine", "theirs"),
            search(timeline, "りんご", kinds = setOf(JournalActivityKind.Post)),
        )
    }

    @Test
    fun queryMatchesNormalizedText() {
        val query = JournalSearchQuery.parse("abc")!!
        assertTrue(query.matches(journalSearchNormalize("xx ABC yy")))
    }
}
