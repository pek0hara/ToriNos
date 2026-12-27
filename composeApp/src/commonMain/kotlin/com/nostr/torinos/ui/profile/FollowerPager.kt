package com.nostr.torinos.ui.profile

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.network.NostrRepository
import com.nostr.torinos.network.RelayLimits
import com.nostr.torinos.network.RelayOutcome
import com.nostr.torinos.network.RelayTarget
import com.nostr.torinos.network.SubscriptionBehavior
import com.nostr.torinos.network.SubscriptionSession
import com.nostr.torinos.network.SubscriptionSignal
import com.nostr.torinos.network.SubscriptionSpec
import kotlin.random.Random
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * フォロワー（[pubkey] を含む kind 3）を、リレー1つずつ、新しい順に1ページずつ取る。
 * kind 3 は相手のフォロー全員が入っていて1件が平均30KBほどある。全リレーに同時に聞くと、ほとんど同じものを
 * 台数分受け取る（フォロワー約400人・5台で約40MB。実機、2026-12-27）。
 * 1つの呼び出し元から順に呼ぶこと。
 */
internal class FollowerPager(
    private val pubkey: String,
    private val targetRelays: suspend () -> Collection<String> = { NostrRepository.targetRelayUrls(RelayTarget.AllEnabled) },
    private val open: suspend (SubscriptionSpec) -> SubscriptionSession = NostrRepository::openSubscription,
    private val maxLimit: (String) -> Int? = RelayLimits::maxLimit,
    private val pageSize: Int = PAGE_SIZE,
    /** 最初に取れるまでの1ページの件数。取って数えるときだけ多くする。 */
    firstPageSize: Int = pageSize,
) {
    private class Cursor(val relay: String, val until: Long)
    private class Page(val received: Int, val answered: Boolean, val nextUntil: Long?)

    /** まだ聞いていないリレー。最初に取るまでは null。 */
    private var waiting: ArrayDeque<String>? = null
    private var cursor: Cursor? = null
    private var limit = firstPageSize
    /** いま取っているリレーから届いたイベント。 */
    private val seenIds = hashSetOf<String>()

    /** 件数の上限で切られていて、同じリレーに続きがある。 */
    val isTruncated: Boolean get() = cursor != null

    /** 続き、またはまだ聞いていないリレーがある。 */
    val hasMore: Boolean get() = isTruncated || waiting?.isNotEmpty() ?: true

    /**
     * 続きがあればその1ページを、なければ次のリレーの最初のページを取る。フォロワーを1件も返さない・答えない
     * リレーは飛ばして次へ進む。どのリレーも答えなければ false。
     */
    suspend fun loadNext(onEvent: (NostrEvent) -> Unit): Boolean {
        val queue = waiting ?: ArrayDeque(targetRelays()).also { waiting = it }
        var answered = false
        while (true) {
            val current = cursor
            val relay = current?.relay ?: queue.firstOrNull() ?: return answered
            if (current == null) seenIds.clear()
            val page = fetchPage(relay, current?.until, onEvent)
            // 途中で取り消されたときは進めず、次に同じところから取り直す。
            if (current == null) queue.removeFirst()
            cursor = page.nextUntil?.let { Cursor(relay, it) }
            if (page.received > 0) {
                limit = pageSize
                return true
            }
            answered = answered || page.answered
        }
    }

    private suspend fun fetchPage(relay: String, until: Long?, onEvent: (NostrEvent) -> Unit): Page = coroutineScope {
        var received = 0
        var added = 0
        var oldest = Long.MAX_VALUE
        var outcome: RelayOutcome? = null
        val session = open(
            SubscriptionSpec(
                id = "followers-${Random.nextLong().toULong().toString(16)}",
                filters = listOf(NostrFilter(kinds = listOf(3), pTags = listOf(pubkey), until = until, limit = limit)),
                target = RelayTarget.Explicit(setOf(relay)),
                behavior = SubscriptionBehavior.Fetch(TIMEOUT_MS),
                deduplicateEvents = false,
                replayCachedEvents = false,
            ),
        )
        // 何も返さないリレーで長く待たず、次のリレーへ進む。
        val silenceCheck = launch {
            delay(SILENCE_MS)
            if (received == 0) session.finishPendingRelays()
        }
        try {
            session.signals.firstOrNull { signal ->
                when (signal) {
                    is SubscriptionSignal.Event -> if (signal.event.kind == 3) {
                        received++
                        oldest = minOf(oldest, signal.event.createdAt)
                        if (seenIds.add(signal.event.id)) {
                            added++
                            onEvent(signal.event)
                        }
                    }
                    is SubscriptionSignal.FetchCompleted -> outcome = signal.outcomes[relay]
                    else -> Unit
                }
                signal is SubscriptionSignal.FetchCompleted
            }
        } finally {
            silenceCheck.cancel()
            withContext(NonCancellable) { session.close() }
        }
        val answered = outcome == RelayOutcome.Eose
        // 新しいものが届かなければ、続きを求めても同じ結果になる。
        val continues = added > 0 && (!answered || received >= fullPageThreshold(relay))
        Page(received, answered, nextUntil = oldest.takeIf { continues })
    }

    /** この件数以上なら続きがありうる。リレーの上限が分からなければ、求めた件数より小さい上限で切られたと疑う。 */
    private fun fullPageThreshold(relay: String): Int =
        minOf(limit, maxLimit(relay) ?: UNKNOWN_LIMIT_THRESHOLD)

    companion object {
        /** 多くすると、受け取っている間（500件で3秒ほど）同じリレーへのほかの取得が待たされる。 */
        private const val PAGE_SIZE = 100
        /** 人数を出すために取って数えるときの件数。 */
        const val COUNTING_PAGE_SIZE = 500
        private const val UNKNOWN_LIMIT_THRESHOLD = 100
        /** 1件が大きく、途中で打ち切ってもリレーは送り続けるので、長めに待つ。 */
        private const val TIMEOUT_MS = 30_000L
        private const val SILENCE_MS = 5_000L
    }
}
