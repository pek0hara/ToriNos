package com.nostr.torinos.network.outbox

import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.network.RelayTarget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FilterRoutingTest {
    private val relays = listOf("wss://yabu", "wss://wired", "wss://kojira")

    @Test
    fun authoredFilterIsNarrowedToEachRelaysAssignees() {
        val filter = NostrFilter(kinds = listOf(1), authors = listOf("a", "b", "c"), limit = 30)
        val routed = routeFilters(
            filters = listOf(filter),
            relays = relays,
            authorRelays = mapOf(
                "a" to setOf("wss://yabu", "wss://wired"),
                "b" to setOf("wss://yabu"),
                "c" to setOf("wss://wired"),
            ),
        )

        assertEquals(listOf(filter.copy(authors = listOf("a", "b"))), routed.relayFilters["wss://yabu"])
        assertEquals(listOf(filter.copy(authors = listOf("a", "c"))), routed.relayFilters["wss://wired"])
        // 担当のいないリレーには送らない。
        assertNull(routed.relayFilters["wss://kojira"])
        assertEquals(RelayTarget.Explicit(setOf("wss://yabu", "wss://wired")), routed.target)
        // 元の広い条件は残す（キャッシュの再生と取り直しのため）。
        assertEquals(listOf(filter), routed.filters)
    }

    @Test
    fun authorsWithoutAssignmentAreAskedEverywhere() {
        val filter = NostrFilter(kinds = listOf(1), authors = listOf("a", "unknown"))
        val routed = routeFilters(listOf(filter), relays, authorRelays = mapOf("a" to setOf("wss://yabu")))

        assertEquals(listOf(filter), routed.relayFilters["wss://yabu"])
        assertEquals(listOf(filter.copy(authors = listOf("unknown"))), routed.relayFilters["wss://wired"])
        assertEquals(listOf(filter.copy(authors = listOf("unknown"))), routed.relayFilters["wss://kojira"])
    }

    @Test
    fun filterWithoutAuthorsOrRecipientsGoesToEveryRelay() {
        val authored = NostrFilter(kinds = listOf(1), authors = listOf("a"))
        val open = NostrFilter(kinds = listOf(30315), limit = 10)
        val routed = routeFilters(listOf(authored, open), relays, authorRelays = mapOf("a" to setOf("wss://wired")))

        assertEquals(listOf(open), routed.relayFilters["wss://yabu"])
        assertEquals(listOf(authored, open), routed.relayFilters["wss://wired"])
        assertEquals(listOf(open), routed.relayFilters["wss://kojira"])
    }

    @Test
    fun recipientFilterIsRoutedByReadRelays() {
        val received = NostrFilter(kinds = listOf(7), pTags = listOf("a", "b"))
        val routed = routeFilters(
            filters = listOf(received),
            relays = relays,
            authorRelays = emptyMap(),
            recipientRelays = mapOf("a" to setOf("wss://kojira"), "b" to setOf("wss://kojira", "wss://yabu")),
        )

        assertEquals(listOf(received.copy(pTags = listOf("b"))), routed.relayFilters["wss://yabu"])
        assertNull(routed.relayFilters["wss://wired"])
        assertEquals(listOf(received), routed.relayFilters["wss://kojira"])
    }

    @Test
    fun filterWithAuthorsAndRecipientsIsRoutedByAuthors() {
        val pair = NostrFilter(kinds = listOf(1), authors = listOf("a"), pTags = listOf("b"))
        val routed = routeFilters(
            filters = listOf(pair),
            relays = relays,
            authorRelays = mapOf("a" to setOf("wss://yabu")),
            recipientRelays = mapOf("b" to setOf("wss://kojira")),
        )

        assertEquals(mapOf("wss://yabu" to listOf(pair)), routed.relayFilters)
    }

    @Test
    fun relayFiltersForReplacesAuthorsOnlyOnListedRelays() {
        val authored = NostrFilter(kinds = listOf(1), authors = listOf("a", "b", "c"))
        val open = NostrFilter(kinds = listOf(1), pTags = listOf("me"))
        val result = relayFiltersFor(
            filters = listOf(authored, open),
            authorsByRelay = mapOf("wss://yabu" to listOf("a"), "wss://wired" to listOf("b", "c")),
        )

        assertEquals(
            mapOf(
                "wss://yabu" to listOf(authored.copy(authors = listOf("a")), open),
                "wss://wired" to listOf(authored.copy(authors = listOf("b", "c")), open),
            ),
            result,
        )
    }

    @Test
    fun unroutedAsksEveryRelayWithTheOriginalFilters() {
        val filter = NostrFilter(kinds = listOf(1), authors = listOf("a"))
        val routed = RoutedFilters.unrouted(listOf(filter), relays)

        assertEquals(RelayTarget.Explicit(relays.toSet()), routed.target)
        assertEquals(emptyMap(), routed.relayFilters)
        assertEquals(listOf(filter), routed.filters)
    }
}
