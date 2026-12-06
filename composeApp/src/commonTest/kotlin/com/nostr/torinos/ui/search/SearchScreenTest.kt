package com.nostr.torinos.ui.search

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SearchScreenTest {
    @Test
    fun spotifySearchUriOrNull_encodesSearchText() {
        assertEquals(
            "spotify:search:King%20Gnu",
            spotifySearchUriOrNull("spotify:search:King Gnu"),
        )
    }

    @Test
    fun spotifySearchUriOrNull_preservesExistingPercentEncodedBytes() {
        assertEquals(
            "spotify:search:King%20Gnu",
            spotifySearchUriOrNull("spotify:search:King%20Gnu"),
        )
    }

    @Test
    fun spotifySearchUriOrNull_encodesNonAsciiSearchText() {
        assertEquals(
            "spotify:search:%E6%96%B0%E5%AE%9D%E5%B3%B6",
            spotifySearchUriOrNull("spotify:search:新宝島"),
        )
    }

    @Test
    fun spotifySearchUriOrNull_returnsNullForNormalSearchText() {
        assertNull(spotifySearchUriOrNull("King Gnu"))
    }

    @Test
    fun engagementFilters_areFiniteAndTimeBounded() {
        val eventIds = listOf("event-1", "event-2")
        val since = 1234L

        val filters = engagementFilters(eventIds, since, limit = 200)

        assertEquals(6, filters.size)
        assertTrue(filters.all { it.limit == 200 })
        assertTrue(filters.all { it.since == since })
        assertTrue(filters.all { filter ->
            filter.eTags == eventIds || filter.rootEventTags == eventIds || filter.qTags == eventIds
        })
    }

    @Test
    fun profilePubkeyFromSearchInput_opensNpubAndNprofile() {
        val hex = "3bf0c63fcb93463407af97a5e5ee64fa883d107ef9e558472c4eb9aaaefa459d"
        val npub = com.nostr.torinos.crypto.hexToNpub(hex)
        assertEquals(hex, profilePubkeyFromSearchInput(npub))
        assertEquals(hex, profilePubkeyFromSearchInput("  nostr:$npub \n"))
        assertEquals(hex, profilePubkeyFromSearchInput("@$npub"))
        assertEquals(hex, profilePubkeyFromSearchInput(npub.uppercase()))
        assertEquals(hex, profilePubkeyFromSearchInput("https://njump.me/$npub"))
        // nprofile（公開鍵 + リレーの TLV）
        val nprofile = com.nostr.torinos.crypto.Bech32.encode("nprofile", byteArrayOf(0, 32) + hex.hexBytes())
        assertEquals(hex, profilePubkeyFromSearchInput(nprofile))
    }

    @Test
    fun profilePubkeyFromSearchInput_leavesOtherTextToSearch() {
        assertNull(profilePubkeyFromSearchInput("npub"))
        assertNull(profilePubkeyFromSearchInput("npub1abc"))
        assertNull(profilePubkeyFromSearchInput("#nostr"))
        assertNull(profilePubkeyFromSearchInput("こんにちは npub1"))
    }

    private fun String.hexBytes(): ByteArray = chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
