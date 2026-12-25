package com.nostr.torinos.emoji

import com.nostr.torinos.network.collectRecovering

import com.nostr.torinos.crypto.isValidEvent
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.network.NostrRepository
import com.nostr.torinos.network.RelayOutcome
import com.nostr.torinos.network.RelayTarget
import com.nostr.torinos.network.SubscriptionBehavior
import com.nostr.torinos.network.SubscriptionSession
import com.nostr.torinos.network.SubscriptionSignal
import com.nostr.torinos.network.SubscriptionSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext

internal data class EmojiDiscoveryFetch(val events: List<NostrEvent>, val complete: Boolean)

/**
 * 実リレーからの検証済み応答だけを返す。キャッシュ再生は今回の取得人数に含めない。
 *
 * [EmojiDiscoveryFetch.complete] は、1本以上が最後まで答え、時間切れのリレーが無いこと。
 * つながらない・断られたリレーは待っても答えないので数えない（docs/relay-selection-outbox-design.md 5.5）。
 */
internal class EmojiDiscoveryTransport(
    private val open: suspend (SubscriptionSpec) -> SubscriptionSession = NostrRepository::openSubscription,
    private val validate: (NostrEvent) -> Boolean = ::isValidEvent,
) {
    suspend fun fetch(
        id: String,
        target: RelayTarget,
        filters: List<NostrFilter>,
        relayFilters: Map<String, List<NostrFilter>> = emptyMap(),
    ): EmojiDiscoveryFetch {
        var session: SubscriptionSession? = null
        val events = linkedMapOf<String, NostrEvent>()
        var complete = false
        try {
            session = open(SubscriptionSpec(
                id = id,
                filters = filters,
                target = target,
                behavior = SubscriptionBehavior.Fetch(10_000),
                deduplicateEvents = false,
                // キャッシュの再生は数えない。リレーからの応答だけを受け取る。
                replayCachedEvents = false,
                relayFilters = relayFilters,
            ))
            session.collectRecovering { signal ->
                when (signal) {
                    is SubscriptionSignal.Event -> {
                        val event = signal.event
                        if (event.id !in events &&
                            filters.any { it.acceptsEmojiDiscoveryEvent(event) } && withContext(Dispatchers.Default) { validate(event) }
                        ) events[event.id] = event
                    }
                    is SubscriptionSignal.FetchCompleted -> {
                        val outcomes = signal.outcomes.values
                        complete = !signal.timedOut && outcomes.any { it == RelayOutcome.Eose } &&
                            outcomes.none { it == RelayOutcome.TimedOut }
                    }
                    else -> Unit
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // 部分応答は保持し、正常EOSEとは区別する。
        } finally {
            withContext(NonCancellable) { session?.close() }
        }
        return EmojiDiscoveryFetch(events.values.toList(), complete)
    }
}

internal fun NostrFilter.acceptsEmojiDiscoveryEvent(event: NostrEvent): Boolean =
    (kinds == null || event.kind in kinds) &&
        (authors == null || event.pubkey in authors) &&
        (dTags == null || event.dTag() in dTags)
