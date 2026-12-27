package com.nostr.torinos.poll

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.model.POLL_RESPONSE_KIND
import com.nostr.torinos.model.PollDetails
import com.nostr.torinos.model.PollTally
import com.nostr.torinos.model.pollDetails
import com.nostr.torinos.model.pollVoteTags
import com.nostr.torinos.model.tallyPoll
import com.nostr.torinos.network.NostrRepository
import com.nostr.torinos.network.RelayLimits
import com.nostr.torinos.network.RelayStore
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
import kotlinx.coroutines.flow.update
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
    /** 数えた票。自分が投票したときに数え直すのに使う。 */
    val responses: List<NostrEvent> = emptyList(),
    val isVoting: Boolean = false,
    val voteError: String? = null,
) {
    /** [voter] が選んだもの。結果を集められていなくても、この端末から送れた票があれば分かる。 */
    fun choicesOf(pollId: String, poll: PollDetails, voter: String): List<String> =
        (tally ?: tallyPoll(pollId, poll, responses)).choices[voter].orEmpty()
}

/** 集めた票。どのリレーも答えなければ null を返す。 */
internal data class PollResponses(val events: List<NostrEvent>, val truncated: Boolean)

/** 投票の結果を集めて、画面をまたいで持つ（docs/poll-design.md V3〜V9）。 */
internal class PollResultStore(
    private val scope: CoroutineScope,
    private val fetch: suspend (pollId: String, PollDetails) -> PollResponses? = ::fetchPollResponses,
    /** 票を送る。どのリレーにも受け付けられなければ例外にする。 */
    private val publish: suspend (vote: NostrEvent, PollDetails) -> Unit = ::publishPollVote,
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
                null
            } else {
                PollResult(tallyPoll(event.id, poll, responses.events), responses.truncated, fetchedAt = now(), responses = responses.events)
            }
            mutableResults.update { results ->
                // 集めている間に投票していれば、その状態と票を残す。
                val current = results[event.id] ?: PollResult()
                val merged = next?.let { fetched ->
                    val own = current.responses.filter { it.id in ownVoteIds.value }
                    fetched.withResponses(event.id, poll, fetched.responses + own)
                        .copy(isVoting = current.isVoting, voteError = current.voteError)
                } ?: current.copy(isLoading = false, failed = true)
                results + (event.id to merged)
            }
        }
    }

    /** この端末から送った票。リレーから集めた結果にまだ無くても数える。 */
    private val ownVoteIds = MutableStateFlow<Set<String>>(emptySet())

    /**
     * 投票する。締め切り前なら何度でも送れて、新しい票が前の票に置き換わる（docs/poll-design.md V12〜V15）。
     * [sign] は作成時刻とタグから票を作る。画面を離れても最後まで送る。
     */
    fun vote(event: NostrEvent, optionIds: List<String>, voter: String, sign: suspend (createdAt: Long, tags: List<List<String>>) -> NostrEvent) {
        val poll = event.pollDetails() ?: return
        val selected = poll.options.map { it.id }.filter { it in optionIds }.let { if (poll.allowsMultiple) it else it.take(1) }
        if (selected.isEmpty()) return
        val before = mutableResults.getAndUpdate { results ->
            val current = results[event.id] ?: PollResult()
            if (current.isVoting) results else results + (event.id to current.copy(isVoting = true, voteError = null))
        }[event.id] ?: PollResult()
        if (before.isVoting) return
        scope.launch {
            val error = try {
                // 前の票と同じ秒だと、どちらが新しいか決まらない。
                val previousAt = before.responses.filter { it.pubkey == voter }.maxOfOrNull { it.createdAt } ?: 0
                val createdAt = maxOf(now(), previousAt + 1)
                if (poll.endsAt != null && createdAt > poll.endsAt) {
                    "この投票は締め切られました"
                } else {
                    val vote = sign(createdAt, pollVoteTags(event.id, selected))
                    publish(vote, poll)
                    ownVoteIds.update { it + vote.id }
                    mutableResults.update { results ->
                        val current = results[event.id] ?: PollResult()
                        results + (event.id to current.withResponses(event.id, poll, current.responses + vote, keepUnloaded = true))
                    }
                    null
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                appLog("[Poll] vote failed: ${failure.message}")
                failure.message ?: "投票を送れませんでした"
            }
            mutableResults.update { results ->
                results + (event.id to (results[event.id] ?: PollResult()).copy(isVoting = false, voteError = error))
            }
            // まだ結果を集めていなければ、投票した後に見せる。
            if (error == null) load(event)
        }
    }

    /** [keepUnloaded] なら、まだ集めていない結果を自分の票だけで「1人」と見せないよう、集計はしない。 */
    private fun PollResult.withResponses(
        pollId: String, poll: PollDetails, events: List<NostrEvent>, keepUnloaded: Boolean = false,
    ): PollResult {
        val unique = events.distinctBy { it.id }
        return copy(responses = unique, tally = if (keepUnloaded && tally == null) null else tallyPoll(pollId, poll, unique))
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

/** 結果を集めるのと同じリレーに送る。指定がなければ自分の書き込みリレー。1つに受け付けられたら完了し、残りは裏で続ける。 */
private suspend fun publishPollVote(vote: NostrEvent, poll: PollDetails) {
    val relays = pollRelays(poll) ?: RelayStore.writableRelayUrlsSnapshot().toSet()
    check(relays.isNotEmpty()) { "送信先のリレーがありません" }
    val result = NostrRepository.publishToRelaysUntilFirstSuccess(
        vote, relays, respectRelayWritePolicy = false, awaitAcceptance = true,
    )
    check(result.succeededRelays.isNotEmpty()) { "投票を送れませんでした。時間をおいて、もう一度お試しください" }
}

private const val MAX_POLL_RELAYS = 5
private const val RESPONSE_LIMIT = 1_000
private const val FETCH_TIMEOUT_MS = 8_000L
private const val SETTLE_MS = 1_500L
