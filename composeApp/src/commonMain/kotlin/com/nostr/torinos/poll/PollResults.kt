package com.nostr.torinos.poll

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.model.POLL_RESPONSE_KIND
import com.nostr.torinos.model.PollDetails
import com.nostr.torinos.model.PollTally
import com.nostr.torinos.model.pollDetails
import com.nostr.torinos.model.tallyPoll
import com.nostr.torinos.network.RelayLimits
import com.nostr.torinos.network.RelayTarget
import com.nostr.torinos.network.SubscriptionBehavior
import com.nostr.torinos.network.SubscriptionSpec
import com.nostr.torinos.network.fetchFiniteEvents
import com.nostr.torinos.network.normalizeRelayUrls
import com.nostr.torinos.util.appLog
import com.nostr.torinos.util.loggingExceptionHandler
import kotlin.random.Random
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.launch

data class PollResult(
    /** 集めた結果。まだ一度も集められていなければ null。 */
    val tally: PollTally? = null,
    /** リレーが件数の上限で切った可能性がある。 */
    val truncated: Boolean = false,
    /** 集めた時刻（epoch 秒）。 */
    val fetchedAt: Long = 0,
    val isLoading: Boolean = false,
    /** 直近の取得で、どのリレーも答えなかった。 */
    val failed: Boolean = false,
)

/** 集めた票。どのリレーも答えなければ null を返す。 */
internal data class PollResponses(val events: List<NostrEvent>, val truncated: Boolean)

/** 投票の結果を集めて、画面をまたいで持つ（docs/poll-design.md V3〜V9）。 */
internal class PollResultStore(
    private val scope: CoroutineScope,
    private val fetch: suspend (pollId: String, PollDetails) -> PollResponses? = ::fetchPollResponses,
    private val now: () -> Long = { Clock.System.now().epochSeconds },
) {
    private val mutableResults = MutableStateFlow<Map<String, PollResult>>(emptyMap())
    val results: StateFlow<Map<String, PollResult>> = mutableResults.asStateFlow()

    /** 結果がないか古ければ集める。[force] なら古くなくても集め直す（締め切り後に集めたものは変わらないので取り直さない）。 */
    fun load(event: NostrEvent, force: Boolean = false) {
        val poll = event.pollDetails() ?: return
        val previous = mutableResults.getAndUpdate { results ->
            val current = results[event.id] ?: PollResult()
            if (!needsFetch(current, poll, force)) return@getAndUpdate results
            // 新しく触ったものを末尾に置き、古いものから外す。
            (results - event.id + (event.id to current.copy(isLoading = true, failed = false)))
                .let { next -> if (next.size > MAX_RESULTS) next.entries.drop(next.size - MAX_RESULTS).associate { it.toPair() } else next }
        }[event.id] ?: PollResult()
        if (!needsFetch(previous, poll, force)) return
        scope.launch {
            val responses = try {
                fetch(event.id, poll)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                appLog("[Poll] fetch failed: ${error.message}")
                null
            }
            val next = if (responses == null) {
                previous.copy(isLoading = false, failed = true)
            } else {
                PollResult(tallyPoll(event.id, poll, responses.events), responses.truncated, fetchedAt = now())
            }
            mutableResults.getAndUpdate { it + (event.id to next) }
        }
    }

    private fun needsFetch(current: PollResult, poll: PollDetails, force: Boolean): Boolean = when {
        current.isLoading -> false
        current.tally == null -> true
        poll.endsAt != null && current.fetchedAt > poll.endsAt -> false
        else -> force || now() - current.fetchedAt >= STALE_SECONDS
    }

    companion object {
        private const val MAX_RESULTS = 100
        private const val STALE_SECONDS = 60L

        val shared: PollResultStore by lazy {
            PollResultStore(
                CoroutineScope(SupervisorJob() + Dispatchers.Default + loggingExceptionHandler("Poll", "Uncaught coroutine exception")),
            )
        }
    }
}

/** 票を集めるリレー。投票に書かれたもののうち、つなげられる形の先頭 [limit] 個。なければ null（有効な全リレー）。 */
internal fun pollRelays(poll: PollDetails, limit: Int = MAX_POLL_RELAYS): Set<String>? =
    normalizeRelayUrls(poll.relays.filterNot(::isOnionUrl), limit).toSet().ifEmpty { null }

private fun isOnionUrl(url: String): Boolean =
    url.substringAfter("://").substringBefore('/').substringBefore(':').trimEnd('.').endsWith(".onion", ignoreCase = true)

private suspend fun fetchPollResponses(pollId: String, poll: PollDetails): PollResponses? {
    val result = fetchFiniteEvents(
        SubscriptionSpec(
            id = "poll-${Random.nextLong().toULong().toString(36)}",
            filters = listOf(
                NostrFilter(kinds = listOf(POLL_RESPONSE_KIND), eTags = listOf(pollId), until = poll.endsAt, limit = RESPONSE_LIMIT),
            ),
            target = pollRelays(poll)?.let(RelayTarget::Explicit) ?: RelayTarget.AllEnabled,
            behavior = SubscriptionBehavior.Fetch(FETCH_TIMEOUT_MS),
        ),
        settleAfterEoseMillis = SETTLE_MS,
    )
    if (!result.anyAnswered) return null
    val truncated = result.relays.any { (url, page) ->
        page.receivedIds.size >= minOf(RESPONSE_LIMIT, RelayLimits.maxLimit(url) ?: RESPONSE_LIMIT)
    }
    return PollResponses(result.events, truncated)
}

private const val MAX_POLL_RELAYS = 5
private const val RESPONSE_LIMIT = 1_000
private const val FETCH_TIMEOUT_MS = 8_000L
private const val SETTLE_MS = 1_500L
