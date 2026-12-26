package com.nostr.torinos.journal

import com.nostr.torinos.network.RelayTarget
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class JournalReferenceSourceTest {
    private val selected = "wss://selected"
    private val other = "wss://other"
    private val another = "wss://another"

    @Test
    fun asksOnlyTheSelectedRelayWhenItHasEverything() = runTest {
        val relays = FakeRelays(selected to setOf(hexId(1), hexId(2)))
        val received = mutableListOf<String>()

        relays.source().fetch(setOf(hexId(1), hexId(2)), setOf(selected)) { received += it.id }

        assertEquals(listOf<Request>(RelayTarget.Explicit(setOf(selected)) to setOf(hexId(1), hexId(2))), relays.requests)
        assertEquals(setOf(hexId(1), hexId(2)), received.toSet())
    }

    @Test
    fun fetchAsksOnlyTheSelectedRelayEvenWhenItLacksSome() = runTest {
        // ほかのリレーへの問い合わせは fetchElsewhere に分け、一覧を出すのを待たせない。
        val relays = FakeRelays(selected to setOf(hexId(1)), other to setOf(hexId(2)))
        val received = mutableListOf<String>()

        relays.source().fetch(setOf(hexId(1), hexId(2)), setOf(selected)) { received += it.id }

        assertEquals(listOf<Request>(RelayTarget.Explicit(setOf(selected)) to setOf(hexId(1), hexId(2))), relays.requests)
        assertEquals(setOf(hexId(1)), received.toSet())
    }

    @Test
    fun fetchElsewhereAsksTheOtherEnabledRelays() = runTest {
        val relays = FakeRelays(selected to setOf(hexId(1)), other to setOf(hexId(2)))
        val received = mutableListOf<String>()

        relays.source().fetchElsewhere(setOf(hexId(2)), setOf(selected)) { received += it.id }

        assertEquals(listOf<Request>(RelayTarget.Explicit(setOf(other, another)) to setOf(hexId(2))), relays.requests)
        assertEquals(setOf(hexId(2)), received.toSet())
    }

    @Test
    fun asksTheRelaysReadTogetherFirstAndTheRestElsewhere() = runTest {
        val relays = FakeRelays(selected to setOf(hexId(1)), other to setOf(hexId(2)), another to setOf(hexId(3)))
        val received = mutableListOf<String>()

        relays.source().fetch(setOf(hexId(1), hexId(2), hexId(3)), setOf(selected, other)) { received += it.id }
        assertEquals(setOf(hexId(1), hexId(2)), received.toSet())
        relays.source().fetchElsewhere(setOf(hexId(3)), setOf(selected, other)) { received += it.id }

        assertEquals(
            listOf<RelayTarget>(RelayTarget.Explicit(setOf(selected, other)), RelayTarget.Explicit(setOf(another))),
            relays.requests.map { it.first },
        )
        assertEquals(setOf(hexId(1), hexId(2), hexId(3)), received.toSet())
    }

    @Test
    fun fetchElsewhereDoesNothingWithoutASelectedRelay() = runTest {
        // 選んだリレーがなければ fetch がもう全リレーに聞いている。
        val relays = FakeRelays(other to setOf(hexId(1)))

        relays.source().fetchElsewhere(setOf(hexId(1)), relayUrls = null) {}

        assertTrue(relays.requests.isEmpty())
    }

    @Test
    fun withoutASelectedRelayAsksEveryEnabledRelayOnce() = runTest {
        val relays = FakeRelays(other to setOf(hexId(1)))

        relays.source().fetch(setOf(hexId(1)), relayUrls = null) {}

        assertEquals(listOf<Request>(RelayTarget.AllEnabled to setOf(hexId(1))), relays.requests)
    }

    @Test
    fun doesNotFallBackWhenTheSelectedRelayIsTheOnlyOne() = runTest {
        val relays = FakeRelays(enabled = listOf(selected))

        relays.source().fetchElsewhere(setOf(hexId(1)), setOf(selected)) {}

        assertTrue(relays.requests.isEmpty())
    }

    @Test
    fun splitsLargeRequestsIntoChunks() = runTest {
        val ids = (1..250).mapTo(mutableSetOf(), ::hexId)
        val relays = FakeRelays(selected to ids)

        relays.source(chunkSize = 100).fetch(ids, setOf(selected)) {}

        assertEquals(listOf(100, 100, 50), relays.requests.map { it.second.size })
        assertTrue(relays.requests.all { it.first == RelayTarget.Explicit(setOf(selected)) })
    }

    /** リレーごとに持っているIDだけを返す。[enabled]は有効なリレーの一覧。 */
    private inner class FakeRelays(
        vararg holdings: Pair<String, Set<String>>,
        private val enabled: List<String> = listOf(selected, other, another),
    ) {
        private val held = holdings.toMap()
        val requests = mutableListOf<Request>()

        fun source(chunkSize: Int = 200) = NostrJournalReferenceSource(
            fetchFrom = { ids, target, onEvent ->
                requests += target to ids
                val urls = when (target) {
                    RelayTarget.AllEnabled -> enabled
                    is RelayTarget.Single -> listOf(target.url)
                    is RelayTarget.Explicit -> target.urls.toList()
                }
                urls.flatMap { held[it].orEmpty() }.filter { it in ids }.distinct().forEach { id ->
                    onEvent(event(id, kind = 1))
                }
            },
            enabledRelayUrls = { enabled },
            chunkSize = chunkSize,
        )
    }
}

private typealias Request = Pair<RelayTarget, Set<String>>
