package com.nostr.torinos.network

import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.util.appLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 条件に合うイベントの件数だけをリレーに聞く（NIP-45）。イベントそのものは受け取らない。
 * 対応をリレー情報（NIP-11）で公表しているリレーにだけ、同時に聞く。公表していても答えないリレーがあるので、
 * [timeoutMillis] で区切る。答えたリレーごとの件数を返し、どこも答えなければ空。
 */
internal class EventCounter(
    private val targetRelays: suspend () -> Set<String> = { NostrRepository.targetRelayUrls(RelayTarget.AllEnabled) },
    private val supportsCount: suspend (String) -> Boolean = { url ->
        RelayInformationRepository.fetch(url).getOrNull()?.supportedNips?.contains(COUNT_NIP) == true
    },
    private val count: suspend (String, NostrFilter) -> Long? = NostrRepository::countOnRelay,
    private val timeoutMillis: Long = TIMEOUT_MS,
) {
    suspend fun count(filter: NostrFilter, onCount: (Long) -> Unit = {}): Map<String, Long> = coroutineScope {
        targetRelays().map { url ->
            async {
                val value = withTimeoutOrNull(timeoutMillis) {
                    try {
                        if (supportsCount(url)) count(url, filter) else null
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Throwable) {
                        appLog("[EventCounter] $url failed: ${error.message}")
                        null
                    }
                }
                value?.let { onCount(it); url to it }
            }
        }.awaitAll().filterNotNull().toMap()
    }

    private companion object {
        const val COUNT_NIP = 45
        const val TIMEOUT_MS = 4_000L
    }
}
