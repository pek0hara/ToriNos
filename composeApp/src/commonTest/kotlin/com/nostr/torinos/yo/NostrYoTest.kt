package com.nostr.torinos.yo

import com.nostr.torinos.model.NostrEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NostrYoTest {
    private val me = "a".repeat(64)
    private val sender = "b".repeat(64)
    private val profileId = "c".repeat(64)
    private val now = 1_800_000_000L

    private fun yo(
        content: String = ":yo:",
        tags: List<List<String>> = listOf(
            listOf("e", profileId, "wss://r.example", me),
            listOf("p", me, "wss://r.example"),
            listOf("k", "0"),
            listOf("emoji", "yo", "https://kojira.github.io/nostr-yo/yo.png"),
            listOf("t", "yo"),
        ),
        kind: Int = 7,
        createdAt: Long = now,
    ) = NostrEvent(id = "d".repeat(64), pubkey = sender, createdAt = createdAt, kind = kind, tags = tags, content = content, sig = "")

    @Test
    fun recognisesTheSpecExampleAsAYo() {
        val event = yo()
        assertTrue(event.isProfileReactionFor(me, now))
        assertTrue(event.isYo())
    }

    @Test
    fun oldYoWithoutTheTTagIsStillAYo() {
        val event = yo(tags = yo().tags.filterNot { it.first() == "t" })
        assertTrue(event.isProfileReactionFor(me, now))
        assertTrue(event.isYo())
    }

    @Test
    fun anotherEmojiOnAProfileIsAProfileReactionButNotAYo() {
        val event = yo(content = "🔥", tags = yo().tags.filterNot { it.first() == "emoji" })
        assertTrue(event.isProfileReactionFor(me, now))
        assertFalse(event.isYo())
    }

    @Test
    fun yoNeedsExactlyOneYoEmojiTag() {
        val twoEmoji = yo().tags + listOf(listOf("emoji", "yo", "https://example.com/other.png"))
        assertFalse(yo(tags = twoEmoji).isYo())
        val wrongShortcode = yo().tags.map { if (it.first() == "emoji") listOf("emoji", "hi", it[2]) else it }
        assertFalse(yo(tags = wrongShortcode).isYo())
        val httpUrl = yo().tags.map { if (it.first() == "emoji") listOf("emoji", "yo", "http://example.com/yo.png") else it }
        assertFalse(yo(tags = httpUrl).isYo())
    }

    @Test
    fun rejectsReactionsThatAreNotToMyProfile() {
        // 自分宛てでない
        assertFalse(yo().isProfileReactionFor(sender, now))
        // p が2つ
        assertFalse(yo(tags = yo().tags + listOf(listOf("p", sender))).isProfileReactionFor(me, now))
        // e が2つ
        assertFalse(yo(tags = yo().tags + listOf(listOf("e", "e".repeat(64)))).isProfileReactionFor(me, now))
        // e の作者ヒントが自分でない
        val otherHint = yo().tags.map { if (it.first() == "e") listOf("e", profileId, "", sender) else it }
        assertFalse(yo(tags = otherHint).isProfileReactionFor(me, now))
        // e が64桁の16進でない
        val shortId = yo().tags.map { if (it.first() == "e") listOf("e", "abc") else it }
        assertFalse(yo(tags = shortId).isProfileReactionFor(me, now))
        // k が 0 でない
        val kind1 = yo().tags.map { if (it.first() == "k") listOf("k", "1") else it }
        assertFalse(yo(tags = kind1).isProfileReactionFor(me, now))
        // a タグがある
        assertFalse(yo(tags = yo().tags + listOf(listOf("a", "30023:$me:x"))).isProfileReactionFor(me, now))
        // kind 7 でない
        assertFalse(yo(kind = 1).isProfileReactionFor(me, now))
    }

    @Test
    fun eTagWithoutAuthorHintIsAccepted() {
        val noHint = yo().tags.map { if (it.first() == "e") listOf("e", profileId) else it }
        assertTrue(yo(tags = noHint).isProfileReactionFor(me, now))
    }

    @Test
    fun rejectsEventsMoreThanTenMinutesInTheFuture() {
        assertTrue(yo(createdAt = now + 600).isProfileReactionFor(me, now))
        assertFalse(yo(createdAt = now + 601).isProfileReactionFor(me, now))
    }

    @Test
    fun buildsYoTagsForTheRecipientsProfile() {
        val profile = NostrEvent(id = profileId, pubkey = me, createdAt = now, kind = 0, tags = emptyList(), content = "{}", sig = "")
        assertEquals(
            listOf(
                listOf("e", profileId, "wss://hint.example", me),
                listOf("p", me),
                listOf("k", "0"),
                listOf("emoji", "yo", YO_EMOJI_URL),
                listOf("t", "yo"),
            ),
            yoTags(profile, relayHint = "wss://hint.example"),
        )
        assertEquals(listOf("e", profileId, "", me), yoTags(profile, relayHint = null).first())
    }

    @Test
    fun aYoWeBuildIsRecognisedAsAYo() {
        val profile = NostrEvent(id = profileId, pubkey = me, createdAt = now, kind = 0, tags = emptyList(), content = "{}", sig = "")
        val event = yo(content = YO_CONTENT, tags = yoTags(profile, relayHint = null))
        assertTrue(event.isProfileReactionFor(me, now))
        assertTrue(event.isYo())
    }

    @Test
    fun pointsToTheLatestProfile() {
        val older = NostrEvent(id = "1".repeat(64), pubkey = me, createdAt = 10, kind = 0, tags = emptyList(), content = "{}", sig = "")
        val newer = older.copy(id = "2".repeat(64), createdAt = 20)
        assertEquals(newer, latestProfileEvent(me, listOf(older, newer)))
        assertNull(latestProfileEvent(me, listOf(older.copy(pubkey = sender))))
        assertNull(latestProfileEvent(me, listOf(older.copy(kind = 1))))
    }
}
