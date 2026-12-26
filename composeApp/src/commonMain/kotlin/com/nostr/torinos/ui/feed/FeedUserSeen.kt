package com.nostr.torinos.ui.feed

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.network.LocalSettingsStorage
import com.nostr.torinos.util.SynchronousLock
import com.nostr.torinos.util.appLog
import com.nostr.torinos.util.withLock as withStateLock
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * ユーザーの列の未読の印に使う、人ごとの「見た投稿のうち最新の時刻」（docs/feed-user-bar-design.md「未読の印」）。
 * [since] は使い始めた時刻。それより前の投稿は見たことにし、初めて使うときに全員へ印が付くのを防ぐ。
 */
@Serializable
internal data class FeedUserSeen(val since: Long, val seenAt: Map<String, Long> = emptyMap()) {
    fun isUnread(pubkey: String, latestPostAt: Long): Boolean = latestPostAt > maxOf(since, seenAt[pubkey] ?: 0L)

    /** 変わらなければ同じ値を返す。[limit] を超えたら、古いものから捨てる。 */
    fun withSeen(events: List<NostrEvent>, limit: Int = MAX_PEOPLE): FeedUserSeen {
        val newer = mergeLatestPostAt(seenAt, events.filter { it.createdAt > since })
        if (newer === seenAt) return this
        val kept = if (newer.size <= limit) newer else {
            newer.entries.sortedByDescending { it.value }.take(limit).associate { it.key to it.value }
        }
        return copy(seenAt = kept)
    }

    companion object {
        const val MAX_PEOPLE = 500
    }
}

internal interface FeedUserSeenStorage {
    suspend fun load(ownPubkey: String): FeedUserSeen?
    suspend fun save(ownPubkey: String, seen: FeedUserSeen)

    object Local : FeedUserSeenStorage {
        private val json = Json { ignoreUnknownKeys = true }

        override suspend fun load(ownPubkey: String): FeedUserSeen? = LocalSettingsStorage.getString(key(ownPubkey))
            ?.let { saved -> runCatching { json.decodeFromString(FeedUserSeen.serializer(), saved) }.getOrNull() }

        override suspend fun save(ownPubkey: String, seen: FeedUserSeen) =
            LocalSettingsStorage.putString(key(ownPubkey), json.encodeToString(FeedUserSeen.serializer(), seen))

        private fun key(ownPubkey: String) = "feed_user_seen_v1_$ownPubkey"
    }
}

/** アカウントごとに端末内だけへ保存する。スクロール中に何度も呼ばれるので、保存はまとめて行う。 */
internal class FeedUserSeenStore(
    private val pubkey: String,
    private val scope: CoroutineScope,
    private val storage: FeedUserSeenStorage = FeedUserSeenStorage.Local,
    private val now: () -> Long = { Clock.System.now().epochSeconds },
) {
    private val stateLock = SynchronousLock()
    private val saveMutex = Mutex()
    private val seenBeforeLoad = mutableListOf<NostrEvent>()
    private var saved: FeedUserSeen? = null
    private var saveJob: Job? = null
    private var started = false

    private val _seen = MutableStateFlow<FeedUserSeen?>(null)

    /** 読み込むまでは null。印を出さない。 */
    val seen: StateFlow<FeedUserSeen?> = _seen.asStateFlow()

    fun start() {
        if (started) return
        started = true
        scope.launch {
            val stored = attempt("load") { storage.load(pubkey) }
            stateLock.withStateLock {
                saved = stored
                _seen.value = (stored ?: FeedUserSeen(since = now())).withSeen(seenBeforeLoad)
                seenBeforeLoad.clear()
            }
            flush()
        }
    }

    fun markSeen(events: List<NostrEvent>) {
        if (events.isEmpty()) return
        stateLock.withStateLock {
            val current = _seen.value
            if (current == null) {
                seenBeforeLoad += events
                return
            }
            val next = current.withSeen(events)
            if (next === current) return
            _seen.value = next
            if (saveJob?.isActive == true) return
            saveJob = scope.launch {
                delay(SAVE_DELAY_MS)
                stateLock.withStateLock { saveJob = null }
                flush()
            }
        }
    }

    suspend fun flush() = saveMutex.withLock {
        val target = _seen.value?.takeIf { it != saved } ?: return@withLock
        attempt("save") {
            storage.save(pubkey, target)
            saved = target
        }
        Unit
    }

    private suspend fun <T> attempt(label: String, block: suspend () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        appLog("[FeedUserSeenStore] $label failed: ${error.message}")
        null
    }

    private companion object {
        const val SAVE_DELAY_MS = 2_000L
    }
}
