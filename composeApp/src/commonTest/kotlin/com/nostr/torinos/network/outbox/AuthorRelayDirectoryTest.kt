package com.nostr.torinos.network.outbox

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.network.RelayTarget
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class AuthorRelayDirectoryTest {
    private val relays = listOf("wss://yabu", "wss://wired", "wss://kojira")

    private fun relayList(pubkey: String, vararg tags: List<String>) =
        NostrEvent("id-$pubkey", pubkey, 1, 10002, tags.toList(), "", "")

    private class Fixture(scope: TestScope) {
        var followed = setOf("f1", "f2")
        val followCache = mutableMapOf<String, Set<String>>()
        val followRefreshes = mutableListOf<Set<String>>()
        val store = MemoryStore()
        val fetched = mutableListOf<List<String>>()
        var redundancy: Int? = 2
        var observed: Map<String, Set<String>> = emptyMap()
        var batch: (List<String>) -> List<NostrEvent> = { emptyList() }
        val directory = AuthorRelayDirectory(
            followed = { followed },
            followedWriteRelays = { followCache.toMap() },
            refreshFollowed = { followRefreshes += it },
            relayLists = RelayListFetcher(store, fetchBatch = { fetched += it; RelayListBatch(batch(it), true) }, now = { 0L }),
            scope = scope.backgroundScope,
            redundancySetting = { redundancy },
            observed = { observed },
        )
    }

    @Test
    fun followedPeopleComeFromTheFollowCacheWhichIsOnlyRefreshedWithEveryFollow() = runTest {
        val fixture = Fixture(this)
        fixture.followCache["f1"] = setOf("wss://yabu")

        val result = fixture.directory.writeRelays(listOf("f1", "f2", "member"))
        runCurrent()

        assertEquals(mapOf("f1" to setOf("wss://yabu")), result)
        // フォロー先のキャッシュは、渡した人以外を消すので、必ずフォロー全員で取り直す。
        assertEquals(listOf(setOf("f1", "f2")), fixture.followRefreshes)
        // フォロー外の人だけを別に取る。
        assertEquals(listOf(listOf("member")), fixture.fetched)
    }

    @Test
    fun followCacheIsNotRefreshedWhenEveryFollowedPersonIsKnown() = runTest {
        val fixture = Fixture(this)
        fixture.followCache["f1"] = setOf("wss://yabu")

        fixture.directory.writeRelays(listOf("f1"))
        runCurrent()

        assertEquals(emptyList(), fixture.followRefreshes)
        assertEquals(emptyList(), fixture.fetched)
    }

    @Test
    fun othersComeFromRelayListsOnceFetched() = runTest {
        val fixture = Fixture(this)
        fixture.batch = { listOf(relayList("member", listOf("r", "wss://wired"), listOf("r", "wss://kojira", "read"))) }

        // 最初は分からないので全リレー扱い（キーなし）。裏で取りに行く。
        assertEquals(emptyMap(), fixture.directory.writeRelays(listOf("member")))
        runCurrent()

        assertEquals(mapOf("member" to setOf("wss://wired")), fixture.directory.writeRelays(listOf("member")))
        assertEquals(mapOf("member" to setOf("wss://wired", "wss://kojira")), fixture.directory.readRelays(listOf("member")))
    }

    @Test
    fun aClientDefaultListIsNotTrustedForRouting() = runTest {
        // Damus の既定のままの宣言は信じず、全リレーから読む（docs/author-relay-evidence-design.md 4.1）。
        val damus = listOf("wss://relay.damus.io", "wss://nostr.land", "wss://nostr.wine", "wss://nos.lol")
        val fixture = Fixture(this)
        fixture.followCache["f1"] = damus.toSet()
        fixture.batch = { listOf(relayList("member", *damus.map { listOf("r", it) }.toTypedArray())) }

        fixture.directory.writeRelays(listOf("member"))
        runCurrent()

        assertEquals(
            mapOf("f1" to emptySet(), "member" to emptySet()),
            fixture.directory.writeRelays(listOf("f1", "member")),
        )
    }

    @Test
    fun personWithoutAListIsKnownAsEmpty() = runTest {
        val fixture = Fixture(this)

        fixture.directory.writeRelays(listOf("member"))
        runCurrent()

        assertEquals(mapOf("member" to emptySet()), fixture.directory.writeRelays(listOf("member")))
    }

    @Test
    fun routeAssignsAuthorsWithTheConfiguredRedundancy() = runTest {
        val fixture = Fixture(this)
        fixture.followCache["f1"] = setOf("wss://yabu", "wss://wired", "wss://kojira")
        fixture.followCache["f2"] = setOf("wss://wired", "wss://kojira")
        fixture.observed = mapOf("f2" to setOf("wss://yabu"))
        val filter = NostrFilter(kinds = listOf(1), authors = listOf("f1", "f2"))

        val routed = fixture.directory.route(listOf(filter), relays)

        // 2本ずつ（wired・kojira）に、観測した yabu を足す。
        assertEquals(
            mapOf(
                "wss://yabu" to listOf(filter.copy(authors = listOf("f2"))),
                "wss://wired" to listOf(filter),
                "wss://kojira" to listOf(filter),
            ),
            routed.relayFilters,
        )
    }

    @Test
    fun routeDoesNotAssignWhenRedundancyIsAll() = runTest {
        val fixture = Fixture(this)
        fixture.redundancy = null
        fixture.followCache["f1"] = setOf("wss://yabu")
        val filter = NostrFilter(kinds = listOf(1), authors = listOf("f1"))

        val routed = fixture.directory.route(listOf(filter), relays)

        assertEquals(RoutedFilters.unrouted(listOf(filter), relays), routed)
    }

    @Test
    fun routeSkipsRelaysThatAreLeftOut() = runTest {
        val fixture = Fixture(this)
        fixture.followCache["f1"] = setOf("wss://yabu", "wss://wired")
        val filter = NostrFilter(kinds = listOf(1), authors = listOf("f1"))

        // 接続できなかったリレーを除いて割り当て直す（4.6）。
        val routed = fixture.directory.route(listOf(filter), relays - "wss://yabu")

        assertEquals(RelayTarget.Explicit(setOf("wss://wired")), routed.target)
    }

    private class MemoryStore : RelayListStore {
        val events = mutableMapOf<String, NostrEvent>()
        val absent = mutableMapOf<String, Long>()
        override suspend fun load(pubkey: String) = events[pubkey]
        override suspend fun save(event: NostrEvent) { events[event.pubkey] = event; absent.remove(event.pubkey) }
        override suspend fun absentSince(pubkey: String) = absent[pubkey]
        override suspend fun markAbsent(pubkey: String, at: Long) { absent[pubkey] = at }
    }
}
