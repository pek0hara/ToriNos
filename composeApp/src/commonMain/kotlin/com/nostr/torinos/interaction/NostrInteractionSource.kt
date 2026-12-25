package com.nostr.torinos.interaction

import com.nostr.torinos.journal.journalRelayTarget
import com.nostr.torinos.model.COMMENT_EVENT_KIND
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
    /** [subject]について問い合わせる条件。既定は直近30日の、出した分と向けられた分（各[LIMIT]件）。 */
    private val filtersFor: (subject: String, since: Long) -> List<NostrFilter> = { subject, since ->
        listOf(
            NostrFilter(kinds = InteractionEventKinds, authors = listOf(subject), since = since, limit = LIMIT),
            NostrFilter(kinds = InteractionEventKinds, pTags = listOf(subject), since = since, limit = LIMIT),
        )
    },
    /** 届いた分が取る件数の上限に達しているか。 */
    private val isTruncated: (List<NostrEvent>) -> Boolean = { false },
) : InteractionSource {
    override suspend fun fetch(subject: String, since: Long, onEvent: (NostrEvent) -> Unit): InteractionFetchResult {
        val result = fetchFiniteEvents(
            spec = SubscriptionSpec(
                id = subscriptionId("interactions"),
                filters = filtersFor(subject, since),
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
            truncated = isTruncated(result.events),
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

    override suspend fun fetchAmong(people: List<String>, since: Long): InteractionFetchResult {
        if (people.size < 2) return InteractionFetchResult(emptyList(), complete = true)
        val result = fetchFiniteEvents(
            spec = SubscriptionSpec(
                id = subscriptionId("interaction-among"),
                // 1人がよく送っていても、ほかの人の分が上限で押し出されないよう、人ごとに分ける。
                filters = people.map { person ->
                    NostrFilter(
                        kinds = InteractionEventKinds,
                        authors = listOf(person),
                        pTags = people - person,
                        since = since,
                        limit = PAIR_LIMIT,
                    )
                },
                target = relayTarget(),
                behavior = SubscriptionBehavior.Fetch(timeoutMillis),
            ),
            open = open,
            settleAfterEoseMillis = settleMillis,
        )
        return InteractionFetchResult(result.events, result.anyAnswered)
    }

    private fun subscriptionId(prefix: String) = "$prefix-${Random.nextLong().toULong()}"

    companion object {
        private const val LIMIT = 1_000
        private const val PAIR_LIMIT = 500
        private const val FETCH_TIMEOUT_MS = 15_000L
        private const val SETTLE_MS = 2_000L
        private const val RESOLVE_CHUNK = 200
        private const val RESOLVE_TIMEOUT_MS = 8_000L

        /** つながりマップ用（docs/connection-map-design.md C17）。その人が出した直近の分だけを取る。 */
        fun connectionWindow(): NostrInteractionSource =
            NostrInteractionSource(
                filtersFor = { subject, _ -> connectionWindowFilters(subject) },
                isTruncated = ::connectionWindowTruncated,
            )
    }
}

/** つながりマップで1人について、種類ごとに取る件数（C17）。 */
internal const val CONNECTION_WINDOW_LIMIT = 500

/**
 * つながりマップで[subject]について問い合わせる条件（docs/connection-map-design.md C17）。
 * その人が出したやりとりを、返信・コメント・引用（kind 1・1111）、リポスト（6・16）、リアクション（7）に分けて、
 * それぞれ直近[CONNECTION_WINDOW_LIMIT]件。数の多いリアクションに埋もれず、返信とリポストは長くさかのぼれる。
 * 期間は区切らず、向けられた分（`#p`）は取らない。2人の件数を「それぞれが出した分」で数えるので、どちらのマップから見ても同じになる。
 */
internal fun connectionWindowFilters(subject: String): List<NostrFilter> =
    connectionWindowKinds.map { kinds ->
        NostrFilter(kinds = kinds, authors = listOf(subject), limit = CONNECTION_WINDOW_LIMIT)
    }

/** どれかの種類が[CONNECTION_WINDOW_LIMIT]件に達していて、それより古い分が抜けているか。 */
internal fun connectionWindowTruncated(events: List<NostrEvent>): Boolean =
    connectionWindowKinds.any { kinds -> events.count { it.kind in kinds } >= CONNECTION_WINDOW_LIMIT }

private val connectionWindowKinds = listOf(listOf(1, COMMENT_EVENT_KIND), listOf(6, 16), listOf(7))
