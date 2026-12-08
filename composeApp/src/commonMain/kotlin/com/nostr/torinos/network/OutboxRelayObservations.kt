package com.nostr.torinos.network

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 投稿者が kind:10002 で宣言していないのに、投稿が実際にあったリレー（docs/feed-outbox-assignment-design.md 6章）。
 * 自分のアカウントごとに端末へ保存し、最後に見てから [TTL_SECONDS] で忘れる。
 */
internal object OutboxRelayObservations {
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    /** 投稿者 → 観測したリレー。期限を過ぎたものは含めない。 */
    suspend fun observed(ownPubkey: String, nowSeconds: Long): Map<String, Set<String>> =
        mutex.withLock { load(ownPubkey) }
            .seenAt
            .mapValues { (_, relays) -> relays.filterValues { nowSeconds - it < TTL_SECONDS }.keys }
            .filterValues { it.isNotEmpty() }

    suspend fun remember(ownPubkey: String, observations: Map<String, String>, nowSeconds: Long) {
        if (observations.isEmpty()) return
        mutex.withLock {
            val current = load(ownPubkey).seenAt
            val next = current
                .mapValues { (_, relays) -> relays.filterValues { nowSeconds - it < TTL_SECONDS } }
                .toMutableMap()
            observations.forEach { (author, relay) ->
                next[author] = next[author].orEmpty() + (relay to nowSeconds)
            }
            LocalSettingsStorage.putString(
                key(ownPubkey),
                json.encodeToString(Stored(next.filterValues { it.isNotEmpty() })),
            )
        }
    }

    private suspend fun load(ownPubkey: String): Stored =
        runCatching {
            LocalSettingsStorage.getString(key(ownPubkey))?.let { json.decodeFromString<Stored>(it) }
        }.getOrNull() ?: Stored()

    private fun key(ownPubkey: String) = "outbox_observed_relays_v1_$ownPubkey"

    @Serializable
    private data class Stored(val seenAt: Map<String, Map<String, Long>> = emptyMap())

    private const val TTL_SECONDS = 30 * 24 * 60 * 60L
}
