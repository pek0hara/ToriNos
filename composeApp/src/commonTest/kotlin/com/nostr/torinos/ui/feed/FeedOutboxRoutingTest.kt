package com.nostr.torinos.ui.feed

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.network.RelayOutcome
import com.nostr.torinos.network.RelayTarget
import com.nostr.torinos.network.SubscriptionBehavior
import com.nostr.torinos.network.SubscriptionSession
import com.nostr.torinos.network.SubscriptionSignal
import com.nostr.torinos.network.SubscriptionSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock

/**
 * フォロー中フィードの割り当て（docs/feed-outbox-assignment-design.md）を、投稿者で絞って応答する擬似リレーで確かめる。
 *
 * - a は r1・r2、b は r2・r3、c は r1 に書くと宣言し、そのとおりに投稿がある。
 * - u は kind:10002 を持たず、r1・r3 に投稿がある。
 * - w は r1 に書くと宣言しているが、投稿は r3 にしかない（宣言とずれた投稿。実測の WORD5 など）。
 *
 * 冗長度 1 の割り当ては r1=[a, c, u, w]、r2=[b, u]、r3=[u]。
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class FeedOutboxRoutingTest {
    @kotlin.test.BeforeTest
    fun clearSharedEngagementStore() = com.nostr.torinos.engagement.EngagementStore.shared.clearForTest()

    private val newest = Clock.System.now().epochSeconds - 3_600
    private val authors = listOf("a", "b", "c", "u", "w")
    private val write = mapOf(
        "a" to setOf("r1", "r2"),
        "b" to setOf("r2", "r3"),
        "c" to setOf("r1"),
        "w" to setOf("r1"),
    )
    private val posts: Map<String, List<NostrEvent>> = mapOf(
        "a" to (0 until 40).map { event("a-$it", "a", newest - 7 - it * 50L) },
        "b" to (0 until 40).map { event("b-$it", "b", newest - 11 - it * 50L) },
        "c" to (0 until 40).map { event("c-$it", "c", newest - 13 - it * 50L) },
        "u" to (0 until 40).map { event("u-$it", "u", newest - 17 - it * 50L) },
        // w の投稿は r3 にしかない。最新の投稿は各リレーの最初のページに入る新しさにする。
        "w" to (0 until 40).map { event("w-$it", "w", newest - 3 - it * 50L) },
    )
    private val placement = mapOf(
        "r1" to listOf("a", "c", "u"),
        "r2" to listOf("a", "b"),
        "r3" to listOf("b", "u", "w"),
    )
    private val truth = posts.values.flatten()

    private fun stores() = placement.mapValues { (_, owners) -> owners.flatMap { posts.getValue(it) } }

    @Test
    fun everyPostIsShownIncludingAnAuthorPostingOutsideTheirDeclaredRelays() = runTest {
        val relays = SimulatedRelays(stores())
        val source = FakeOutboxSource(redundancy = 1, write = write)
        val controller = controller(relays, source)
        settle(relays)
        loadToTheEnd(controller, relays)

        assertNoMissing(controller)
        // w の投稿が r3 にあると覚えた。
        assertEquals(listOf(mapOf("w" to "r3")), source.remembered)
        controller.close()
    }

    @Test
    fun historyPagesAfterTheFirstAskOnlyTheAssignedAuthors() = runTest {
        val relays = SimulatedRelays(stores())
        val controller = controller(relays, FakeOutboxSource(redundancy = 1, write = write))
        settle(relays)
        loadToTheEnd(controller, relays)

        val history = relays.historyRequests()
        // 最初のページは全員分。
        assertTrue(history.filter { it.relay == "r1" }.any { it.authors == authors })
        val narrowed = history.filter { it.authors != authors }.groupBy({ it.relay }, { it.authors }).mapValues { (_, list) -> list.toSet() }
        assertEquals(setOf(listOf("a", "c", "u", "w")), narrowed["r1"])
        assertEquals(setOf(listOf("b", "u")), narrowed["r2"])
        // r3 は元の担当 u と、覚えた w の2本のレーン。
        assertEquals(setOf(listOf("u"), listOf("w")), narrowed["r3"])
        controller.close()
    }

    @Test
    fun liveSubscriptionSendsEachRelayOnlyItsAuthors() = runTest {
        val relays = SimulatedRelays(stores())
        val controller = controller(relays, FakeOutboxSource(redundancy = 1, write = write))
        settle(relays)

        val live = relays.liveSessions().single()
        assertEquals(
            mapOf("r1" to listOf("a", "c", "u", "w"), "r2" to listOf("b", "u"), "r3" to listOf("u", "w")),
            live.currentRelayFilters.mapValues { (_, filters) -> filters.single().authors },
        )
        assertEquals(RelayTarget.Explicit(setOf("r1", "r2", "r3")), live.currentTarget)
        controller.close()
    }

    @Test
    fun authorsOfAFailingRelayAreFetchedFromAnotherDeclaredRelay() = runTest {
        // b は r2 と r3 に書いている。割り当て先の r2 につながらなくなっても、r3 から取る。
        val relays = SimulatedRelays(stores())
        relays.failing += "r2"
        relays.connectionFailed += "r2"
        val controller = controller(relays, FakeOutboxSource(redundancy = 1, write = write))
        repeat(4) { settle(relays) }
        loadToTheEnd(controller, relays)

        val shown = controller.state.value.events.map { it.id }.toSet()
        val missing = truth.filter { it.pubkey in setOf("b") && it.id !in shown }
        assertEquals(emptyList(), missing.map { it.id })
        assertTrue(relays.historyRequests().any { it.relay == "r3" && it.authors == listOf("b") })
        controller.close()
    }

    @Test
    fun slowButConnectedRelayKeepsItsAuthors() = runTest {
        // 起動直後などに時間切れが続いても、つながっているリレーの担当は付け替えない。
        val relays = SimulatedRelays(stores())
        relays.failing += "r2"
        val controller = controller(relays, FakeOutboxSource(redundancy = 1, write = write))
        repeat(4) { settle(relays) }

        assertTrue(relays.historyRequests().none { it.authors == listOf("b") })
        relays.failing.clear()
        repeat(4) { settle(relays) }
        loadToTheEnd(controller, relays)

        assertNoMissing(controller)
        controller.close()
    }

    @Test
    fun everyoneIsAskedOnlyOnceAndRetriesAskOnlyTheAssignedAuthors() = runTest {
        // 起動直後の時間切れで最初のページを取り直すとき、全員分を何度も取らない。
        val relays = SimulatedRelays(stores())
        relays.failing += "r2"
        val controller = controller(relays, FakeOutboxSource(redundancy = 1, write = write))
        repeat(3) { settle(relays) }
        relays.failing.clear()
        repeat(3) { settle(relays) }
        loadToTheEnd(controller, relays)

        val r2 = relays.historyRequests().filter { it.relay == "r2" }.map { it.authors }
        assertEquals(authors, r2.first())
        assertTrue(r2.drop(1).all { it == listOf("b", "u") }, "取り直しで全員分を取った: $r2")
        assertNoMissing(controller)
        controller.close()
    }

    @Test
    fun allRelaysSettingKeepsTheOldRequests() = runTest {
        val relays = SimulatedRelays(stores())
        val controller = controller(relays, FakeOutboxSource(redundancy = null, write = write))
        settle(relays)
        loadToTheEnd(controller, relays)

        assertNoMissing(controller)
        assertTrue(relays.historyRequests().all { it.authors == authors })
        val live = relays.liveSessions().single()
        assertEquals(emptyMap(), live.currentRelayFilters)
        assertEquals(RelayTarget.AllEnabled, live.currentTarget)
        controller.close()
    }

    @Test
    fun withoutOutboxSourceNothingChanges() = runTest {
        val relays = SimulatedRelays(stores())
        val controller = FeedController(
            authorPubkeys = authors,
            computeDispatcher = Dispatchers.Unconfined,
            scope = backgroundScope,
            subscriptions = relays,
        )
        settle(relays)
        loadToTheEnd(controller, relays)

        assertNoMissing(controller)
        assertTrue(relays.historyRequests().all { it.authors == authors })
        controller.close()
    }

    @Test
    fun changingTheSettingRestartsWithTheNewAssignment() = runTest {
        val relays = SimulatedRelays(stores())
        val source = FakeOutboxSource(redundancy = null, write = write)
        val controller = controller(relays, source)
        settle(relays)
        assertNull(relays.liveSessions().single().currentRelayFilters["r1"])

        source.redundancy = 1
        source.changes.tryEmit(Unit)
        settle(relays)

        assertEquals(listOf("a", "c", "u", "w"), relays.liveSessions().single().currentRelayFilters["r1"]?.single()?.authors)
        controller.close()
    }

    private fun TestScope.controller(relays: SimulatedRelays, source: FeedOutboxSource) = FeedController(
        authorPubkeys = authors,
        computeDispatcher = Dispatchers.Unconfined,
        scope = backgroundScope,
        subscriptions = relays,
        outboxSource = source,
    )

    private fun TestScope.settle(relays: SimulatedRelays) {
        repeat(5) {
            runCurrent()
            relays.serveFeedFetches()
            runCurrent()
            advanceTimeBy(3_000)
            runCurrent()
        }
    }

    private fun TestScope.loadToTheEnd(controller: FeedController, relays: SimulatedRelays) {
        repeat(80) {
            if (!controller.state.value.canLoadMore) return
            controller.loadMore()
            settle(relays)
        }
    }

    private fun assertNoMissing(controller: FeedController) {
        val shownIds = controller.state.value.events.map { it.id }.toSet()
        val missing = truth.filter { it.id !in shownIds }
        assertEquals(emptyList(), missing.map { it.id }, "表示されていない投稿: ${missing.size} 件 / 全 ${truth.size} 件")
    }

    private class FakeOutboxSource(
        var redundancy: Int?,
        private val write: Map<String, Set<String>>,
    ) : FeedOutboxSource {
        val remembered = mutableListOf<Map<String, String>>()
        val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        override val redundancyChanges: Flow<Unit> = changes

        override suspend fun redundancy(): Int? = redundancy
        override suspend fun writeRelays(authors: List<String>): Map<String, Set<String>> = write
        override suspend fun observedRelays(): Map<String, Set<String>> = emptyMap()
        override fun rememberObserved(observations: Map<String, String>) {
            remembered += observations
        }
    }

    private data class HistoryRequest(val relay: String, val authors: List<String>?)

    /** 投稿者・時刻・件数で絞って、各リレーの手持ちから新しい順に応答する。 */
    private class SimulatedRelays(private val stores: Map<String, List<NostrEvent>>) : FeedSubscriptionGateway {
        private val sessions = mutableListOf<Session>()
        private val served = mutableSetOf<Session>()
        val failing = mutableSetOf<String>()
        val connectionFailed = mutableSetOf<String>()

        override fun isRelayConnectionFailing(url: String): Boolean = url in connectionFailed

        override val readableRelayUrls: Flow<Set<String>> = MutableStateFlow(stores.keys)
        private val eventStreams = mutableMapOf<String, MutableSharedFlow<NostrEvent>>()

        override fun events(subscriptionId: String): Flow<NostrEvent> =
            eventStreams.getOrPut(subscriptionId) { MutableSharedFlow(extraBufferCapacity = 64) }

        override suspend fun targetRelayUrls(target: RelayTarget): Set<String> = urlsOf(target)

        private fun urlsOf(target: RelayTarget): Set<String> = when (target) {
            RelayTarget.AllEnabled -> stores.keys
            is RelayTarget.Single -> setOf(target.url).intersect(stores.keys)
            is RelayTarget.Explicit -> target.urls.intersect(stores.keys)
        }

        override suspend fun open(spec: SubscriptionSpec): SubscriptionSession = Session(spec).also(sessions::add)

        override suspend fun subscribe(subscriptionId: String, filter: NostrFilter, target: RelayTarget): Set<String> = emptySet()

        override fun close(subscriptionId: String) = Unit

        fun liveSessions(): List<Session> =
            sessions.filter { it.spec.behavior is SubscriptionBehavior.Live && !it.closed && it.spec.id.startsWith("feed-") }

        fun historyRequests(): List<HistoryRequest> = sessions
            .filter { it.spec.behavior is SubscriptionBehavior.Fetch && it.spec.filters.all { f -> f.isFeedFilter() } }
            .map { HistoryRequest((it.spec.target as RelayTarget.Single).url, it.spec.filters.single().authors) }

        fun serveFeedFetches() {
            sessions.filter { it.spec.behavior is SubscriptionBehavior.Fetch && it !in served && !it.closed }.forEach { session ->
                served += session
                val urls = urlsOf(session.spec.target)
                val feed = session.spec.filters.all { it.isFeedFilter() }
                if (feed && urls.any { it in failing }) {
                    session.emit(
                        SubscriptionSignal.FetchCompleted(
                            outcomes = urls.associateWith { url -> if (url in failing) RelayOutcome.TimedOut else RelayOutcome.Eose },
                            timedOut = true,
                        ),
                    )
                    return@forEach
                }
                urls.forEach { url ->
                    if (feed) {
                        query(stores.getValue(url), session.spec.filters).forEach { event ->
                            session.emit(SubscriptionSignal.Event(url, event, isLive = false))
                        }
                    }
                    session.emit(SubscriptionSignal.Eose(url))
                }
                session.emit(SubscriptionSignal.FetchCompleted(outcomes = urls.associateWith { RelayOutcome.Eose }, timedOut = false))
            }
        }

        private fun query(store: List<NostrEvent>, filters: List<NostrFilter>): List<NostrEvent> =
            filters.flatMap { filter ->
                store
                    .filter { event ->
                        (filter.kinds?.contains(event.kind) ?: true) &&
                            (filter.authors?.contains(event.pubkey) ?: true) &&
                            (filter.since?.let { event.createdAt >= it } ?: true) &&
                            (filter.until?.let { event.createdAt <= it } ?: true)
                    }
                    .sortedByDescending { it.createdAt }
                    .take(filter.limit ?: 500)
            }.distinctBy { it.id }

        private fun NostrFilter.isFeedFilter(): Boolean =
            ids == null && eTags == null && qTags == null && rootEventTags == null && kinds?.contains(1) == true
    }

    private class Session(val spec: SubscriptionSpec) : SubscriptionSession {
        private val channel = Channel<SubscriptionSignal>(Channel.UNLIMITED)
        override val id: String = spec.id
        override val signals: Flow<SubscriptionSignal> = channel.receiveAsFlow()
        var closed = false
        var currentTarget: RelayTarget = spec.target
        var currentRelayFilters: Map<String, List<NostrFilter>> = spec.relayFilters

        fun emit(signal: SubscriptionSignal) {
            channel.trySend(signal)
        }

        override suspend fun update(filters: List<NostrFilter>, target: RelayTarget) {
            update(filters, target, emptyMap())
        }

        override suspend fun update(filters: List<NostrFilter>, target: RelayTarget, relayFilters: Map<String, List<NostrFilter>>) {
            currentTarget = target
            currentRelayFilters = relayFilters
        }

        override suspend fun close() {
            closed = true
        }
    }

    private fun event(id: String, pubkey: String, createdAt: Long) = NostrEvent(
        id = id,
        pubkey = pubkey,
        createdAt = createdAt,
        kind = 1,
        tags = emptyList(),
        content = id,
        sig = "signature",
    )
}
