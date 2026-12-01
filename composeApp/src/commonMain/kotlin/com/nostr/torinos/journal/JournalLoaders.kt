package com.nostr.torinos.journal

import com.nostr.torinos.network.collectRecovering

import com.nostr.torinos.model.COMMENT_EVENT_KIND
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.network.EventByIdFetcher
import com.nostr.torinos.network.NostrRepository
import com.nostr.torinos.network.RelayLimits
import com.nostr.torinos.network.RelayStore
import com.nostr.torinos.network.RelayTarget
import com.nostr.torinos.network.SubscriptionBehavior
import com.nostr.torinos.network.SubscriptionSession
import com.nostr.torinos.network.SubscriptionSignal
import com.nostr.torinos.network.SubscriptionSpec
import com.nostr.torinos.util.journalTraceLog
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.random.Random

/** [JournalFetchRequest]を1回の有限購読で実行する。 */
internal fun interface JournalEventSource {
    suspend fun fetch(request: JournalFetchRequest): JournalFetchResult
}

/** 投稿IDの集合に付いたリアクション・返信・リポスト・引用を取得する。 */
internal fun interface JournalEngagementSource {
    suspend fun fetch(noteIds: Set<String>, relayUrl: String?, onEvent: (NostrEvent) -> Unit): JournalFetchStatus
}

/**
 * リレーごと・フィルターごとの件数から、件数の上限で打ち切られたかを判定する。
 * 件数を数えるため、他のリレーで受信済みのイベントを省く重複排除とキャッシュの再生を切る。結果はIDで重複を除く。
 */
internal class NostrJournalEventSource(
    private val openSession: suspend (SubscriptionSpec) -> SubscriptionSession = NostrRepository::openSubscription,
    private val timeoutMillis: Long = JOURNAL_FETCH_TIMEOUT_MS,
    private val maxLimit: (relayUrl: String) -> Int? = RelayLimits::maxLimit,
    private val settleMillis: Long = JOURNAL_SETTLE_MS,
) : JournalEventSource {
    override suspend fun fetch(request: JournalFetchRequest): JournalFetchResult {
        val received = mutableListOf<Pair<String, NostrEvent>>()
        val startedAt = kotlin.time.TimeSource.Monotonic.markNow()
        val completed = collectFetch(
            openSession = openSession,
            spec = SubscriptionSpec(
                id = journalSubscriptionId("journal"),
                filters = request.filters,
                target = request.target,
                behavior = SubscriptionBehavior.Fetch(timeoutMillis),
                deduplicateEvents = false,
                replayCachedEvents = false,
            ),
            onRelayEvent = { relayUrl, event -> received += relayUrl to event },
            settleMillis = settleMillis,
        )
        val requested = request.filters.mapNotNull { it.limit }.minOrNull()
        val truncatedAt = requested?.let {
            journalTruncatedAt(journalFilterTallies(received, request.filters)) { relayUrl ->
                journalPageThreshold(maxLimit(relayUrl), requested)
            }
        }
        journalTraceLog { journalFetchStatLine(request, received, completed, truncatedAt, requested, startedAt.elapsedNow().inWholeMilliseconds) }
        return JournalFetchResult(
            request = request,
            events = completed.events,
            complete = completed.status.complete,
            truncatedAt = truncatedAt,
            allRelaysFinished = completed.status.allRelaysFinished,
            retryRelays = completed.status.retryRelays,
        )
    }
}

internal class NostrJournalEngagementSource(
    private val openSession: suspend (SubscriptionSpec) -> SubscriptionSession = NostrRepository::openSubscription,
    private val timeoutMillis: Long = JOURNAL_ENGAGEMENT_TIMEOUT_MS,
    private val settleMillis: Long = JOURNAL_SETTLE_MS,
) : JournalEngagementSource {
    override suspend fun fetch(
        noteIds: Set<String>,
        relayUrl: String?,
        onEvent: (NostrEvent) -> Unit,
    ): JournalFetchStatus {
        val ids = noteIds.toList()
        // TODO(調査用・一時): どこから何件届いたか（キャッシュ再生を含む）。
        val byRelay = linkedMapOf<String, Int>()
        val startedAt = kotlin.time.TimeSource.Monotonic.markNow()
        return collectFetch(
            openSession = openSession,
            spec = SubscriptionSpec(
                id = journalSubscriptionId("journal-engagement"),
                filters = listOf(
                    NostrFilter(kinds = listOf(1, 6, 16, 7), eTags = ids, limit = ENGAGEMENT_LIMIT),
                    NostrFilter(
                        kinds = listOf(COMMENT_EVENT_KIND),
                        rootKindTags = listOf("1"),
                        eTags = ids,
                        limit = ENGAGEMENT_LIMIT,
                    ),
                    NostrFilter(
                        kinds = listOf(COMMENT_EVENT_KIND),
                        rootKindTags = listOf("1"),
                        rootEventTags = ids,
                        limit = ENGAGEMENT_LIMIT,
                    ),
                    NostrFilter(kinds = listOf(1), qTags = ids, limit = ENGAGEMENT_LIMIT),
                ),
                target = relayUrl?.let(RelayTarget::Single) ?: RelayTarget.AllEnabled,
                behavior = SubscriptionBehavior.Fetch(timeoutMillis),
            ),
            onEvent = onEvent,
            onRelayEvent = { url, _ -> byRelay[url] = (byRelay[url] ?: 0) + 1 },
            settleMillis = settleMillis,
        ).status.also { status ->
            journalTraceLog {
                "engagement-source notes=${ids.size} target=${relayUrl ?: "all"} byRelay=$byRelay " +
                    "complete=${status.complete} allRelays=${status.allRelaysFinished} retry=${status.retryRelays} " +
                    "elapsed=${startedAt.elapsedNow().inWholeMilliseconds}ms"
            }
        }
    }
}

/** 行の表示に必要な参照先（返信の親・引用・アクティビティの対象）をIDで取得する。 */
internal interface JournalReferenceSource {
    /** [relayUrl]だけに問い合わせる（null なら有効な全リレー）。 */
    suspend fun fetch(ids: Set<String>, relayUrl: String?, onEvent: (NostrEvent) -> Unit)

    /**
     * [relayUrl]になかったものを、ほかの有効なリレーに問い合わせる。[relayUrl]が null なら[fetch]が全リレーに聞いているので何もしない。
     * 遅いリレーの答えまで待つことがあるので、一覧を出すのは待たせない（呼ぶ側で裏で動かす）。
     */
    suspend fun fetchElsewhere(ids: Set<String>, relayUrl: String?, onEvent: (NostrEvent) -> Unit) = Unit
}

/**
 * 参照先はまず指定のリレーに問い合わせ（[fetch]）、見つからなかったIDだけをほかの有効なリレーへ問い合わせる（[fetchElsewhere]）。
 * ジャーナルの参照先はほとんどが指定のリレーにあるため、最初から全リレーへ送ると大半が無駄になる。
 * 指定がなければ有効な全リレーへ1回で問い合わせる。
 */
internal class NostrJournalReferenceSource(
    private val fetchFrom: suspend (Set<String>, RelayTarget, (NostrEvent) -> Unit) -> Unit =
        EventByIdFetcher().let { fetcher -> { ids, target, onEvent -> fetcher.fetch(ids, target, onEvent) } },
    private val enabledRelayUrls: () -> List<String> = RelayStore::enabledRelayUrlsSnapshot,
    private val chunkSize: Int = REFERENCE_CHUNK_SIZE,
) : JournalReferenceSource {
    override suspend fun fetch(ids: Set<String>, relayUrl: String?, onEvent: (NostrEvent) -> Unit) {
        if (ids.isEmpty()) return
        fetchChunked(ids, relayUrl?.let(RelayTarget::Single) ?: RelayTarget.AllEnabled, onEvent)
    }

    override suspend fun fetchElsewhere(ids: Set<String>, relayUrl: String?, onEvent: (NostrEvent) -> Unit) {
        if (ids.isEmpty() || relayUrl == null) return
        val others = enabledRelayUrls().filterTo(linkedSetOf()) { it != relayUrl }
        if (others.isEmpty()) return
        fetchChunked(ids, RelayTarget.Explicit(others), onEvent)
    }

    private suspend fun fetchChunked(ids: Set<String>, target: RelayTarget, onEvent: (NostrEvent) -> Unit) {
        ids.chunked(chunkSize).forEach { chunk -> fetchFrom(chunk.toSet(), target, onEvent) }
    }
}

/**
 * [pubkey]が出した・受けたやりとりを[since]以降から集める。メンバー候補の並び替えに使う。
 * 届いたイベントは[onEvent]で1件ずつ渡す（同じイベントは1回）。戻り値は取得し終えた全件。
 */
internal fun interface JournalInteractionSource {
    suspend fun fetch(pubkey: String, since: Long, onEvent: (NostrEvent) -> Unit): List<NostrEvent>
}

internal class NostrJournalInteractionSource(
    private val openSession: suspend (SubscriptionSpec) -> SubscriptionSession = NostrRepository::openSubscription,
    private val timeoutMillis: Long = JOURNAL_FETCH_TIMEOUT_MS,
) : JournalInteractionSource {
    override suspend fun fetch(pubkey: String, since: Long, onEvent: (NostrEvent) -> Unit): List<NostrEvent> =
        collectFetch(
            openSession = openSession,
            spec = SubscriptionSpec(
                id = journalSubscriptionId("journal-interactions"),
                filters = listOf(
                    NostrFilter(
                        kinds = JournalInteractionEventKinds,
                        authors = listOf(pubkey),
                        since = since,
                        limit = INTERACTION_LIMIT,
                    ),
                    NostrFilter(
                        kinds = JournalInteractionEventKinds,
                        pTags = listOf(pubkey),
                        since = since,
                        limit = INTERACTION_LIMIT,
                    ),
                ),
                target = RelayTarget.AllEnabled,
                behavior = SubscriptionBehavior.Fetch(timeoutMillis),
            ),
            onEvent = onEvent,
        ).events
}

private class CollectedFetch(val events: List<NostrEvent>, val status: JournalFetchStatus)

private suspend fun collectFetch(
    openSession: suspend (SubscriptionSpec) -> SubscriptionSession,
    spec: SubscriptionSpec,
    onEvent: (NostrEvent) -> Unit = {},
    onRelayEvent: (relayUrl: String, NostrEvent) -> Unit = { _, _ -> },
    settleMillis: Long? = null,
): CollectedFetch = coroutineScope {
    if (spec.filters.isEmpty()) return@coroutineScope CollectedFetch(emptyList(), JournalFetchStatus.Finished)
    val session = openSession(spec)
    val events = linkedMapOf<String, NostrEvent>()
    var completion: SubscriptionSignal.FetchCompleted? = null
    var settleJob: Job? = null
    try {
        session.collectRecovering { signal ->
            when (signal) {
                is SubscriptionSignal.Event -> {
                    onRelayEvent(signal.relayUrl, signal.event)
                    if (events.put(signal.event.id, signal.event) == null) onEvent(signal.event)
                }
                // フィードの履歴と同じく、最初のリレーが取り終えてから[settleMillis]たっても終わらないリレーは待たない。
                // 待たなかったリレーは時間切れとして完了の知らせに入り、取り直しに回る。
                is SubscriptionSignal.Eose -> if (settleMillis != null && settleJob == null) {
                    settleJob = launch {
                        delay(settleMillis)
                        session.finishPendingRelays()
                    }
                }
                is SubscriptionSignal.FetchCompleted -> completion = signal
                else -> Unit
            }
        }
    } finally {
        settleJob?.cancel()
        runCatching { session.close() }
    }
    val status = JournalFetchStatus.of(completion)
    if (!status.allRelaysFinished) {
        journalTraceLog {
            "incomplete ${spec.id} complete=${status.complete} retry=${status.retryRelays} " +
                "outcomes=${completion?.outcomes?.entries?.joinToString { (url, outcome) -> "$url=$outcome" }}"
        }
    }
    CollectedFetch(events = events.values.toList(), status = status)
}

/**
 * TODO(調査用・一時): 取り方の効率を比べるための1取得ごとの記録。
 * リレーごとの件数・最古の時刻と、重複を除いた件数、日ごとの最多件数（UTC の日で数える）、所要時間を出す。
 * `grep '\[Journal\] stat'` で拾う。
 */
private fun journalFetchStatLine(
    request: JournalFetchRequest,
    received: List<Pair<String, NostrEvent>>,
    completed: CollectedFetch,
    truncatedAt: Long?,
    requested: Int?,
    elapsedMs: Long,
): String {
    val dates = request.dates.let {
        when {
            it.isEmpty() -> "-"
            it.size == 1 -> "${it.single()}"
            else -> "${it.first()}..${it.last()}(${it.size}d)"
        }
    }
    val byRelay = received.groupBy({ it.first }, { it.second }).entries.joinToString(" ") { (url, events) ->
        val unique = events.distinctBy { it.id }
        "${url.removePrefix("wss://")}:n=${unique.size},oldest=${unique.minOf { it.createdAt }}"
    }.ifEmpty { "none" }
    val perDay = completed.events.groupingBy { it.createdAt / 86_400 }.eachCount().values
    return "stat fetch dates=$dates kinds=${request.kinds.joinToString(",")} until=${request.filters.firstOrNull()?.until} " +
        "limit=$requested elapsedMs=$elapsedMs received=${received.size} unique=${completed.events.size} " +
        "maxPerDay=${perDay.maxOrNull() ?: 0} truncatedAt=$truncatedAt complete=${completed.status.complete} byRelay=[$byRelay]"
}

private fun journalSubscriptionId(prefix: String): String =
    "$prefix-${Random.nextLong().toULong()}"

private const val JOURNAL_FETCH_TIMEOUT_MS = 8_000L
private const val JOURNAL_ENGAGEMENT_TIMEOUT_MS = 8_000L
/** 最初のリレーが取り終えてから、ほかのリレーを待つ時間。フィードの履歴（`HISTORY_RELAY_SETTLE_DELAY_MS`）と同じ。 */
private const val JOURNAL_SETTLE_MS = 1_000L
private const val ENGAGEMENT_LIMIT = 500
private const val INTERACTION_LIMIT = 1_000
private const val REFERENCE_CHUNK_SIZE = 200
