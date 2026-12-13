package com.nostr.torinos.journal

import com.nostr.torinos.model.COMMENT_EVENT_KIND
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.network.NostrRepository
import com.nostr.torinos.network.RelayOutcome
import com.nostr.torinos.network.RelayTarget
import com.nostr.torinos.network.RetryDisposition
import com.nostr.torinos.network.SubscriptionBehavior
import com.nostr.torinos.network.SubscriptionSession
import com.nostr.torinos.network.SubscriptionSignal
import com.nostr.torinos.network.SubscriptionSpec
import com.nostr.torinos.util.journalTraceLog
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlin.random.Random
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** 1つのリレーに、その人のジャーナルの投稿があるか。分からない（時間切れ・接続できない）ものは結果に入れない。 */
internal sealed interface JournalRelayProbeResult {
    /**
     * 1件以上あった。[newestAt]はいちばん新しいものの時刻（リアクションを含む）。
     * [newestPostAt]は投稿の種類（[PROBE_POST_KINDS]）のいちばん新しいもの。リアクションしか無ければ null。
     */
    data class HasPosts(val newestAt: Long, val newestPostAt: Long? = newestAt) : JournalRelayProbeResult

    /** 何も返さずに EOSE。このリレーには無い。 */
    data object Empty : JournalRelayProbeResult

    /** 送り直しても通らない CLOSED（認証できない・制限・ブロック）。 */
    data object Refused : JournalRelayProbeResult
}

internal data class JournalRelayProbeState(
    val results: Map<String, JournalRelayProbeResult>,
    val isComplete: Boolean,
)

/**
 * プロフィールのジャーナルで読むリレーを選ぶため、その人のリレーリストの各リレーに最新の1件を尋ねる。
 * 詳しくは docs/profile-journal-relay-probe-design.md。
 */
internal class JournalRelayProbe(
    private val openSession: suspend (SubscriptionSpec) -> SubscriptionSession = NostrRepository::openSubscription,
    private val timeoutMillis: Long = PROBE_TIMEOUT_MS,
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    private class Cached(val urls: List<String>, val state: JournalRelayProbeState, val at: TimeMark)

    private val cache = mutableMapOf<String, Cached>()

    /** 届くたびに途中経過を流し、最後に[JournalRelayProbeState.isComplete]が true のものを流して終わる。 */
    fun probe(pubkey: String, urls: List<String>): Flow<JournalRelayProbeState> = flow {
        val targets = urls.distinct().take(MAX_PROBE_RELAYS)
        cache[pubkey]?.takeIf { it.urls == targets && it.at.elapsedNow() < CACHE_TTL }?.let {
            emit(it.state)
            return@flow
        }
        if (targets.isEmpty()) {
            emit(JournalRelayProbeState(emptyMap(), isComplete = true))
            return@flow
        }
        val newest = mutableMapOf<String, Long>()
        val newestPost = mutableMapOf<String, Long>()
        val results = linkedMapOf<String, JournalRelayProbeResult>()
        suspend fun set(relayUrl: String, result: JournalRelayProbeResult) {
            if (results[relayUrl] == result) return
            results[relayUrl] = result
            emit(JournalRelayProbeState(results.toMap(), isComplete = false))
        }
        val session = openSession(
            SubscriptionSpec(
                id = "journal-probe-${Random.nextLong().toULong()}",
                // リアクションが投稿の最新1件を押しのけないよう、別々に尋ねる。
                filters = listOf(
                    NostrFilter(kinds = PROBE_POST_KINDS, authors = listOf(pubkey), limit = 1),
                    NostrFilter(kinds = PROBE_REACTION_KINDS, authors = listOf(pubkey), limit = 1),
                ),
                target = RelayTarget.Explicit(targets.toSet()),
                behavior = SubscriptionBehavior.Fetch(timeoutMillis),
                deduplicateEvents = false,
                replayCachedEvents = false,
            ),
        )
        var outcomes: Map<String, RelayOutcome> = emptyMap()
        try {
            session.signals.collect { signal ->
                when (signal) {
                    is SubscriptionSignal.Event -> if (signal.event.pubkey == pubkey) {
                        val relayUrl = signal.relayUrl
                        val createdAt = signal.event.createdAt
                        newest[relayUrl] = maxOf(newest[relayUrl] ?: Long.MIN_VALUE, createdAt)
                        if (signal.event.kind in PROBE_POST_KINDS) {
                            newestPost[relayUrl] = maxOf(newestPost[relayUrl] ?: Long.MIN_VALUE, createdAt)
                        }
                        set(relayUrl, JournalRelayProbeResult.HasPosts(newest.getValue(relayUrl), newestPost[relayUrl]))
                    }
                    is SubscriptionSignal.Eose ->
                        if (signal.relayUrl !in newest) set(signal.relayUrl, JournalRelayProbeResult.Empty)
                    is SubscriptionSignal.Closed ->
                        if (signal.relayUrl !in newest && signal.retry.isRefusal()) {
                            set(signal.relayUrl, JournalRelayProbeResult.Refused)
                        }
                    is SubscriptionSignal.FetchCompleted -> outcomes = signal.outcomes
                    else -> Unit
                }
            }
        } finally {
            runCatching { session.close() }
        }
        // 完了の知らせだけに載った結果（途中の知らせが来なかったもの）も拾う。
        outcomes.forEach { (url, outcome) ->
            if (url in results) return@forEach
            when {
                outcome == RelayOutcome.Eose -> results[url] = JournalRelayProbeResult.Empty
                outcome is RelayOutcome.Closed && outcome.retry.isRefusal() -> results[url] = JournalRelayProbeResult.Refused
            }
        }
        val state = JournalRelayProbeState(results.toMap(), isComplete = true)
        journalTraceLog { "relay-probe pubkey=${pubkey.take(8)} results=${state.results} outcomes=$outcomes" }
        cache[pubkey] = Cached(targets, state, timeSource.markNow())
        emit(state)
    }

    companion object {
        const val MAX_PROBE_RELAYS = 10

        /** 画面をまたいで結果を使い回すための共有の1つ。 */
        val Shared = JournalRelayProbe()
    }
}

/** `rate-limited` など、間を空ければ通るものは「分からない」にする。 */
private fun RetryDisposition.isRefusal(): Boolean = this != RetryDisposition.RetryWithBackoff

/** ジャーナルに出る、本人が書く種類。 */
private val PROBE_POST_KINDS = listOf(1, 6, 16, COMMENT_EVENT_KIND)
private val PROBE_REACTION_KINDS = listOf(7)
private const val PROBE_TIMEOUT_MS = 6_000L
private val CACHE_TTL = 10.minutes
