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
 * ユーザーの列の未読の印に使う、「どこまで見たか」（docs/feed-user-bar-design.md「未読の印」）。
 *
 * [since] は、全員のフィードで見た投稿のうち最新の時刻。それより前の投稿は、だれのものも見たことにする。
 * 1件ずつ消すと、列の印が歯抜けになるため。初めて使うときは、使い始めた時刻にする。
 * [seenAt] は、絞り込んで見たときの人ごとの時刻。
 */
@Serializable
internal data class FeedUserSeen(val since: Long, val seenAt: Map<String, Long> = emptyMap()) {
    fun isUnread(pubkey: String, latestPostAt: Long): Boolean = latestPostAt > maxOf(since, seenAt[pubkey] ?: 0L)

    /**
     * [events] が見えた。[people] は絞り込んでいる人で、null なら全員のフィード。変わらなければ同じ値を返す。
     * 時計のずれた未来の投稿で、ほかの人のこれからの投稿まで見たことにしないよう、[now] までに抑える。
     */
    fun withSeen(events: List<NostrEvent>, people: Set<String>?, now: Long, limit: Int = MAX_PEOPLE): FeedUserSeen {
        val seenUntil = minOf(events.maxOfOrNull { it.createdAt } ?: return this, now)
        val nextSince = if (people == null) maxOf(since, seenUntil) else since
        // 投稿した本人の分は、未来の時刻でもそのまま覚える。そうしないと印がいつまでも消えない。
        var nextSeenAt = mergeLatestPostAt(seenAt, events.filter { it.createdAt > nextSince })
        people?.forEach { person ->
            if (seenUntil > maxOf(nextSince, nextSeenAt[person] ?: 0L)) nextSeenAt = nextSeenAt + (person to seenUntil)
        }
        if (nextSince == since && nextSeenAt == seenAt) return this
        val kept = nextSeenAt.entries.filter { it.value > nextSince }.sortedByDescending { it.value }.take(limit)
        return FeedUserSeen(nextSince, kept.associate { it.key to it.value })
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
    private val seenBeforeLoad = mutableListOf<Pair<List<NostrEvent>, Set<String>?>>()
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
                _seen.value = seenBeforeLoad.fold(stored ?: FeedUserSeen(since = now())) { value, (events, people) ->
                    value.withSeen(events, people, now())
                }
                seenBeforeLoad.clear()
            }
            flush()
        }
    }

    /** [people] は絞り込んでいる人。全員のフィードなら null。 */
    fun markSeen(events: List<NostrEvent>, people: Set<String>?) {
        if (events.isEmpty()) return
        stateLock.withStateLock {
            val current = _seen.value
            if (current == null) {
                seenBeforeLoad += events to people
                return
            }
            val next = current.withSeen(events, people, now())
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
