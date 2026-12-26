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
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withContext

/**
 * フォロワー（[pubkey] を含む kind 3）を、リレーごとに新しい順で1ページずつ取る。
 * kind 3 は相手のフォロー全員が入っていて1件が大きい。取り終えたリレーの購読はすぐ閉じ、続きは求められたときだけ取る。
 * 1つの呼び出し元から順に呼ぶこと。
 */
internal class FollowerPager(
    private val pubkey: String,
    private val targetRelays: suspend () -> Set<String> = { NostrRepository.targetRelayUrls(RelayTarget.AllEnabled) },
    private val open: suspend (SubscriptionSpec) -> SubscriptionSession = NostrRepository::openSubscription,
    private val maxLimit: (String) -> Int? = RelayLimits::maxLimit,
    private val pageSize: Int = PAGE_SIZE,
) {
    /** 続きがありうるリレーと、次に取る until。最初のページの前は null。 */
    private var remaining: Map<String, Long>? = null
    private val seenIds = mutableMapOf<String, HashSet<String>>()

    /** まだ取っていないフォロワーがいる可能性がある。 */
    val hasMore: Boolean get() = remaining?.isNotEmpty() ?: true

    /** 次のページを取る。[onFirstEnd] は最初のリレーが返し終えたときに1回呼ぶ。 */
    suspend fun loadNext(onFirstEnd: () -> Unit = {}, onEvent: (NostrEvent) -> Unit) {
        val cursors = remaining
        val relays = cursors?.keys ?: targetRelays()
        if (relays.isEmpty()) return
        val base = NostrFilter(kinds = listOf(3), pTags = listOf(pubkey), limit = pageSize)
        val received = mutableMapOf<String, Int>()
        val added = mutableMapOf<String, Int>()
        val oldest = mutableMapOf<String, Long>()
        var outcomes = emptyMap<String, RelayOutcome>()
        var firstEnded = false
        val session = open(
            SubscriptionSpec(
                id = "followers-${Random.nextLong().toULong().toString(16)}",
                filters = listOf(base),
                target = RelayTarget.Explicit(relays),
                behavior = SubscriptionBehavior.Fetch(TIMEOUT_MS),
                // 続きがあるかをリレーごとの件数で決めるため、他のリレーと重なった分も受け取る。
                deduplicateEvents = false,
                replayCachedEvents = false,
                relayFilters = cursors.orEmpty().mapValues { (_, until) -> listOf(base.copy(until = until)) },
            ),
        )
        try {
            session.signals.firstOrNull { signal ->
                when (signal) {
                    is SubscriptionSignal.Event -> if (signal.event.kind == 3) {
                        val relay = signal.relayUrl
                        received[relay] = (received[relay] ?: 0) + 1
                        oldest[relay] = minOf(oldest[relay] ?: Long.MAX_VALUE, signal.event.createdAt)
                        if (seenIds.getOrPut(relay) { hashSetOf() }.add(signal.event.id)) {
                            added[relay] = (added[relay] ?: 0) + 1
                            onEvent(signal.event)
                        }
                    }
                    is SubscriptionSignal.Eose -> if (!firstEnded) {
                        firstEnded = true
                        onFirstEnd()
                    }
                    is SubscriptionSignal.FetchCompleted -> outcomes = signal.outcomes
                    else -> Unit
                }
                signal is SubscriptionSignal.FetchCompleted
            }
        } finally {
            withContext(NonCancellable) { session.close() }
        }
        remaining = relays.filter { relay ->
            // 新しいものが届かなければ、続きを求めても同じ結果になる（応答しないリレーも含む）。
            if ((added[relay] ?: 0) == 0) return@filter false
            outcomes[relay] != RelayOutcome.Eose || (received[relay] ?: 0) >= fullPageThreshold(relay)
        }.associateWith { oldest.getValue(it) }
    }

    /** この件数以上なら続きがありうる。リレーの上限が分からなければ、求めた件数より小さい上限で切られたと疑う。 */
    private fun fullPageThreshold(relay: String): Int =
        minOf(pageSize, maxLimit(relay) ?: UNKNOWN_LIMIT_THRESHOLD)

    private companion object {
        const val PAGE_SIZE = 500
        const val UNKNOWN_LIMIT_THRESHOLD = 100
        /** 1件が大きく、途中で打ち切ってもリレーは送り続けるので、長めに待つ。 */
        const val TIMEOUT_MS = 30_000L
    }
}
