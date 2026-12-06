package com.nostr.torinos.interaction

import com.nostr.torinos.journal.journalRelayTarget
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.network.NostrRepository
import com.nostr.torinos.network.RelayOutcome
import com.nostr.torinos.network.RelayStore
import com.nostr.torinos.network.RelayTarget
import com.nostr.torinos.network.SubscriptionBehavior
import com.nostr.torinos.network.SubscriptionSession
import com.nostr.torinos.network.SubscriptionSpec
import com.nostr.torinos.network.fetchFiniteEvents
import kotlin.random.Random

/**
 * やりとりをリレーから取る（docs/interaction-ranking-design.md 2.2）。
 * ジャーナルと同じく選択中のリレーから取る（未選択なら有効な全リレー）。全リレーに聞くと同じイベントを
 * リレーの数だけ受け取る（2026-12-05 の計測で受信の約4/5が重複だった）。
 * 最初のリレーが取り終えてから[settleMillis]待って、残りは待たずに終える。
 */
internal class NostrInteractionSource(
    private val open: suspend (SubscriptionSpec) -> SubscriptionSession = NostrRepository::openSubscription,
    private val relayTarget: () -> RelayTarget = { journalRelayTarget(RelayStore.selectedMemoRelayUrl.value) },
    private val timeoutMillis: Long = FETCH_TIMEOUT_MS,
    private val settleMillis: Long = SETTLE_MS,
) : InteractionSource {
    override suspend fun fetch(subject: String, since: Long, onEvent: (NostrEvent) -> Unit): InteractionFetchResult {
        val result = fetchFiniteEvents(
            spec = SubscriptionSpec(
                id = subscriptionId("interactions"),
                filters = listOf(
                    NostrFilter(kinds = InteractionEventKinds, authors = listOf(subject), since = since, limit = LIMIT),
                    NostrFilter(kinds = InteractionEventKinds, pTags = listOf(subject), since = since, limit = LIMIT),
                ),
                target = relayTarget(),
                behavior = SubscriptionBehavior.Fetch(timeoutMillis),
            ),
            open = open,
            settleAfterEoseMillis = settleMillis,
            onEvent = { _, event -> onEvent(event) },
        )
        // 落ちているリレー（つながらない・断られた）は待っても答えないので、そろったかの判断に入れない。
        // 入れると、そのリレーがある限り毎回取り直すことになる。時間切れのリレーがあれば、次に取り直す。
        val outcomes = result.expectedRelays.associateWith { result.relays[it]?.outcome }
        val complete = result.anyAnswered && outcomes.values.none { it == null || it == RelayOutcome.TimedOut }
        return InteractionFetchResult(
            events = result.events,
            complete = complete,
            relaySummary = outcomes.entries.joinToString(" ") { (url, outcome) ->
                "${url.removePrefix("wss://").trimEnd('/')}=${outcome?.let { it::class.simpleName } ?: "none"}:${result.relays[url]?.receivedIds?.size ?: 0}"
            },
        )
    }

    override suspend fun resolveAuthors(ids: Set<String>): Map<String, String> =
        fetchEvents(ids).associate { it.id to it.pubkey }

    override suspend fun fetchEvents(ids: Set<String>): List<NostrEvent> =
        ids.chunked(RESOLVE_CHUNK).flatMap { chunk ->
            fetchFiniteEvents(
                spec = SubscriptionSpec(
                    id = subscriptionId("interaction-refs"),
                    filters = listOf(NostrFilter(ids = chunk, limit = chunk.size)),
                    target = relayTarget(),
                    behavior = SubscriptionBehavior.Fetch(RESOLVE_TIMEOUT_MS),
                ),
                open = open,
                requestedIds = chunk.toSet(),
            ).events.filter { it.id in chunk }
        }

    override suspend fun fetchBetween(subject: String, other: String, since: Long): InteractionFetchResult {
        val result = fetchFiniteEvents(
            spec = SubscriptionSpec(
                id = subscriptionId("interaction-pair"),
                filters = listOf(
                    NostrFilter(kinds = InteractionEventKinds, authors = listOf(subject), pTags = listOf(other), since = since, limit = PAIR_LIMIT),
                    NostrFilter(kinds = InteractionEventKinds, authors = listOf(other), pTags = listOf(subject), since = since, limit = PAIR_LIMIT),
                ),
                target = relayTarget(),
                behavior = SubscriptionBehavior.Fetch(timeoutMillis),
            ),
            open = open,
            settleAfterEoseMillis = settleMillis,
        )
        return InteractionFetchResult(result.events, result.anyAnswered)
    }

    private fun subscriptionId(prefix: String) = "$prefix-${Random.nextLong().toULong()}"

    private companion object {
        const val LIMIT = 1_000
        const val PAIR_LIMIT = 500
        const val FETCH_TIMEOUT_MS = 15_000L
        const val SETTLE_MS = 2_000L
        const val RESOLVE_CHUNK = 200
        const val RESOLVE_TIMEOUT_MS = 8_000L
    }
}
