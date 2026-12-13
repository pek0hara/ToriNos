package com.nostr.torinos.network

import com.nostr.torinos.model.NostrEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** docs/author-relay-evidence-design.md 3章。 */
class RelayEvidenceTest {
    private val damus = listOf("wss://relay.damus.io", "wss://nostr.land", "wss://nostr.wine", "wss://nos.lol")

    @Test
    fun damusDefaultListIsRecognizedRegardlessOfOrderAndSlash() {
        assertTrue(isClientDefaultRelayList(damus))
        assertTrue(isClientDefaultRelayList(listOf("wss://nos.lol/", "wss://nostr.wine/", "wss://nostr.land/", "wss://relay.damus.io/")))
    }

    @Test
    fun anyEditMakesItTheirOwnList() {
        assertFalse(isClientDefaultRelayList(damus + "wss://yabu.me"))
        assertFalse(isClientDefaultRelayList(damus.drop(1)))
        assertFalse(isClientDefaultRelayList(emptyList()))
        // 2本だけの組（nostter の既定など）は、本当にそれだけ使う人と区別できないので入れない。
        assertFalse(isClientDefaultRelayList(listOf("wss://nos.lol", "wss://relay.damus.io")))
    }

    @Test
    fun trustedWriteRelaysAreEmptyForADefaultList() {
        // npub1n9r0p7… の実際の kind:10002（2025-07-05）。
        assertEquals(emptyList(), trustedWriteRelayUrlsOf(relayList(damus.map { listOf("r", it) })))
        // 受信用だけを足しても、write は既定のまま。
        assertEquals(
            emptyList(),
            trustedWriteRelayUrlsOf(relayList(damus.map { listOf("r", it) } + listOf(listOf("r", "wss://yabu.me", "read")))),
        )
    }

    @Test
    fun trustedWriteRelaysAreTheWriteRelaysOtherwise() {
        val tags = listOf(listOf("r", "wss://yabu.me"), listOf("r", "wss://inbox", "read"), listOf("r", "wss://kojira/", "write"))
        assertEquals(listOf("wss://yabu.me", "wss://kojira"), trustedWriteRelayUrlsOf(relayList(tags)))
        assertEquals(setOf("wss://yabu.me"), trustedWriteRelays(setOf("wss://yabu.me")))
        assertEquals(emptySet(), trustedWriteRelays(damus.toSet()))
    }

    @Test
    fun recommendedRelaysIncludeTheJapaneseDefaultsAndIndexersAreSeparate() {
        val recommended = recommendedRelayUrls()
        assertTrue(listOf("wss://yabu.me", "wss://relay-jp.nostr.wirednet.jp", "wss://r.kojira.io").all { it in recommended })
        assertEquals(listOf("wss://purplepag.es", "wss://directory.yabu.me"), INDEXER_RELAYS)
    }

    private fun relayList(tags: List<List<String>>) = NostrEvent("id", "pk", 1, 10002, tags, "", "")
}
