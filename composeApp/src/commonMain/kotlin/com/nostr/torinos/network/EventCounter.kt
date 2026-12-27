package com.nostr.torinos.network

import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.util.appLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 条件に合うイベントの件数だけをリレーに聞く（NIP-45）。イベントそのものは受け取らない。
 * 対応をリレー情報（NIP-11）で公表しているリレーにだけ、同時に聞く。公表していても答えないリレーがあるので、
 * [timeoutMillis] で区切り、1つ答えた後は [settleMillis] だけ待つ。答えたリレーごとの件数を返し、どこも答えなければ空。
 */
internal class EventCounter(
    private val targetRelays: suspend () -> Set<String> = { NostrRepository.targetRelayUrls(RelayTarget.AllEnabled) },
    private val supportsCount: suspend (String) -> Boolean = { url ->
        RelayInformationRepository.fetch(url).getOrNull()?.supportedNips?.contains(COUNT_NIP) == true
    },
    private val count: suspend (String, NostrFilter) -> Long? = NostrRepository::countOnRelay,
    private val timeoutMillis: Long = TIMEOUT_MS,
    private val settleMillis: Long = SETTLE_MS,
) {
    suspend fun count(filter: NostrFilter, onCount: (Long) -> Unit = {}): Map<String, Long> = coroutineScope {
        val relays = targetRelays()
        val answers = Channel<Pair<String, Long?>>(Channel.UNLIMITED)
        val requests = relays.map { url -> launch { answers.send(url to ask(url, filter)) } }
        val counts = linkedMapOf<String, Long>()
        var remaining = relays.size
        suspend fun receive() {
            val (url, value) = answers.receive()
            remaining--
            if (value != null) {
                counts[url] = value
                onCount(value)
            }
        }
        while (remaining > 0 && counts.isEmpty()) receive()
        // 1つ答えたら、残りは少しだけ待つ。答えないリレーのために、出ている人数を読み込み中のままにしない。
        withTimeoutOrNull(settleMillis) { while (remaining > 0) receive() }
        requests.forEach { it.cancel() }
        counts
    }

    private suspend fun ask(url: String, filter: NostrFilter): Long? = withTimeoutOrNull(timeoutMillis) {
        try {
            if (supportsCount(url)) count(url, filter) else null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            appLog("[EventCounter] $url failed: ${error.message}")
            null
        }
    }

    private companion object {
        const val COUNT_NIP = 45
        const val TIMEOUT_MS = 4_000L
        const val SETTLE_MS = 1_500L
    }
}
