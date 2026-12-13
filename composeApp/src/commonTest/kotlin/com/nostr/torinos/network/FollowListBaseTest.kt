package com.nostr.torinos.network

import com.nostr.torinos.model.NostrEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class FollowListBaseTest {
    private val me = "me"
    private val relays = setOf("wss://a", "wss://b")

    @Test
    fun asksBeyondOwnRelaysForOwnFollowList() {
        // Damus のアカウントは kind:10002 の書き込みリレー（nos.lol など）に kind:3 が無く、
        // yabu.me や purplepag.es にだけあることがある。設定中のリレーだけに聞くと見つからない。
        val urls = ownFollowListQueryRelayUrls(
            enabledRelayUrls = listOf("wss://nos.lol", "wss://nostr.wine/"),
            defaultRelayUrls = listOf("wss://yabu.me", "wss://nos.lol"),
        )
        assertEquals(
            listOf("wss://nos.lol", "wss://nostr.wine", "wss://yabu.me", "wss://purplepag.es", "wss://directory.yabu.me"),
            urls.toList(),
        )
    }

    @Test
    fun usesLoadedEventWhenPresent() {
        val event = kind3(tags = listOf(listOf("p", "alice")))
        val base = resolveFollowListBase(me, event, emptySet(), relays, emptySet())
        assertEquals(FollowListBase.Existing(event), base)
    }

    @Test
    fun startsFromEmptyWhenEveryRelayAnsweredWithoutAFollowList() {
        val base = resolveFollowListBase(me, null, emptySet(), relays, relays)
        assertIs<FollowListBase.ConfirmedEmpty>(base)
    }

    @Test
    fun refusesWhenSomeRelayDidNotAnswer() {
        // 落ちているリレーに既存の kind:3 がある可能性を捨てない
        val base = resolveFollowListBase(me, null, emptySet(), relays, setOf("wss://a"))
        assertIs<FollowListBase.Unknown>(base)
    }

    @Test
    fun refusesWhenFollowsAreKnownWithoutTheirEvent() {
        // 古い形式の控え（pubkey だけ）がある場合に空から作ると既存のフォローが消える
        val base = resolveFollowListBase(me, null, setOf("alice"), relays, relays)
        assertIs<FollowListBase.Unknown>(base)
    }

    @Test
    fun refusesWithNoRelays() {
        val base = resolveFollowListBase(me, null, emptySet(), emptySet(), emptySet())
        assertIs<FollowListBase.Unknown>(base)
    }

    @Test
    fun ignoresEventsOfOtherAccountsOrKinds() {
        val other = kind3(pubkey = "someone")
        assertIs<FollowListBase.Unknown>(resolveFollowListBase(me, other, emptySet(), relays, setOf("wss://a")))
        assertIs<FollowListBase.ConfirmedEmpty>(resolveFollowListBase(me, other, emptySet(), relays, relays))
    }

    @Test
    fun emptyTemplateCanBeEditedIntoTheFirstFollowList() {
        val edit = editFollowEvent(emptyFollowListTemplate(me), "bob", shouldFollow = true)!!
        assertEquals(listOf(listOf("p", "bob")), edit.tags)
        assertEquals("", edit.content)
    }

    @Test
    fun unknownListIsReportedSoTheUserCanBeAsked() {
        assertFailsWith<FollowListNotFoundException> {
            followEditBaseEvent(me, FollowListBase.Unknown, allowStartingNewList = false, knownFollows = emptySet())
        }
    }

    @Test
    fun userCanChooseToStartTheirFirstListWhenRelaysDidNotAnswer() {
        val base = followEditBaseEvent(me, FollowListBase.Unknown, allowStartingNewList = true, knownFollows = emptySet())
        assertEquals(emptyFollowListTemplate(me), base)
    }

    @Test
    fun choosingToStartIsIgnoredWhenFollowsAreAlreadyKnown() {
        // 画面にフォローが出ている状態で空から作ると、それが消える
        assertFailsWith<FollowListNotFoundException> {
            followEditBaseEvent(me, FollowListBase.Unknown, allowStartingNewList = true, knownFollows = setOf("alice"))
        }
    }

    @Test
    fun existingAndConfirmedEmptyNeedNoChoice() {
        val event = kind3(tags = listOf(listOf("p", "alice")))
        assertEquals(event, followEditBaseEvent(me, FollowListBase.Existing(event), false, emptySet()))
        assertEquals(
            emptyFollowListTemplate(me),
            followEditBaseEvent(me, FollowListBase.ConfirmedEmpty, false, emptySet()),
        )
    }

    private fun kind3(pubkey: String = me, tags: List<List<String>> = emptyList()) = NostrEvent(
        id = "id",
        pubkey = pubkey,
        createdAt = 100,
        kind = 3,
        tags = tags,
        content = "",
        sig = "sig",
    )
}
