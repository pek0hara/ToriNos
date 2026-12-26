package com.nostr.torinos.network

import com.nostr.torinos.model.NostrEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 受け取った kind:0 を短い間隔でまとめて [apply] へ渡す。
 * 全リレーの応答を待ってから反映すると、1台が無応答なだけで、届いている名前やアイコンが時間切れまで出ない。
 * 1件ずつ反映すると変更通知が続くので、最初の1件から [intervalMillis] の間に届いた分を1回にする。
 */
internal class ProfileEventBatcher(
    private val scope: CoroutineScope,
    private val intervalMillis: Long,
    private val apply: (List<NostrEvent>) -> Unit,
) {
    private val mutex = Mutex()
    private val pending = mutableListOf<NostrEvent>()
    private var flushJob: Job? = null

    suspend fun add(event: NostrEvent) = mutex.withLock {
        pending += event
        if (flushJob != null) return@withLock
        flushJob = scope.launch {
            delay(intervalMillis)
            mutex.withLock {
                flushJob = null
                flushLocked()
            }
        }
    }

    /** 残りをすぐに反映する。戻った後に、予約済みの反映が動くことはない。 */
    suspend fun flush() = mutex.withLock {
        flushJob?.cancel()
        flushJob = null
        flushLocked()
    }

    private fun flushLocked() {
        if (pending.isEmpty()) return
        val events = pending.toList()
        pending.clear()
        apply(events)
    }
}
