package com.nostr.torinos.network

import com.nostr.torinos.model.NostrEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

/**
 * リレーごとに異なる版が返る kind:10002 を、画面の再生成をまたいで最新版に固定する。
 */
object RelayListEventCache {
    private val events = MutableStateFlow<Map<String, NostrEvent>>(emptyMap())
    private val persistenceMutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    fun get(pubkey: String): NostrEvent? = events.value[pubkey]

    /** [pubkey]の最新の kind:10002。プロフィール画面などが取得して[putEvent]したら流れる。 */
    fun observe(pubkey: String): Flow<NostrEvent?> = events.map { it[pubkey] }.distinctUntilChanged()

    suspend fun getOrLoad(pubkey: String): NostrEvent? {
        get(pubkey)?.let { return it }
        return persistenceMutex.withLock {
            get(pubkey)?.let { return@withLock it }
            val stored = runCatching {
                LocalSettingsStorage.getString(cacheKey(pubkey))
                    ?.let { json.decodeFromString<NostrEvent>(it) }
                    ?.takeIf { it.kind == RELAY_LIST_KIND && it.pubkey == pubkey }
            }.getOrNull() ?: return@withLock null
            putEvent(stored)
        }
    }

    /** 候補を保存し、現在判明している最新イベントを返す。 */
    fun putEvent(event: NostrEvent): NostrEvent {
        require(event.kind == RELAY_LIST_KIND) { "kind:10002 以外は保存できません" }
        events.update { current ->
            val cached = current[event.pubkey]
            if (cached == null || event.isNewerThan(cached)) {
                (current + (event.pubkey to event)).trimToNewestEvents(
                    maximumSize = MaximumMemoryEntries,
                    protectedKey = event.pubkey,
                )
            } else {
                current
            }
        }
        return events.value.getValue(event.pubkey)
    }

    suspend fun putEventAndPersist(event: NostrEvent): NostrEvent {
        val latest = putEvent(event)
        persistenceMutex.withLock {
            runCatching {
                LocalSettingsStorage.putString(cacheKey(event.pubkey), json.encodeToString(latest))
            }
        }
        return latest
    }

    private fun NostrEvent.isNewerThan(other: NostrEvent): Boolean =
        createdAt > other.createdAt || (createdAt == other.createdAt && id < other.id)

    private fun cacheKey(pubkey: String): String = "$CACHE_KEY_PREFIX$pubkey"

    private const val RELAY_LIST_KIND = 10002
    private const val CACHE_KEY_PREFIX = "relay_list_event_cache_"
    private const val MaximumMemoryEntries = 500
}

private fun Map<String, NostrEvent>.trimToNewestEvents(
    maximumSize: Int,
    protectedKey: String,
): Map<String, NostrEvent> {
    if (size <= maximumSize) return this
    val keysToRemove = entries
        .filter { it.key != protectedKey }
        .sortedWith(compareBy({ it.value.createdAt }, { it.key }))
        .take(size - maximumSize)
        .mapTo(hashSetOf()) { it.key }
    return filterKeys { it !in keysToRemove }
}

/**
 * kind:10002 の `r` タグのリレー。タグの順のまま、重複は除く。
 * 接続状態や接続プールは正規化した URL で引くため、ここでもそろえる（末尾の / などで別物扱いにしない）。
 */
internal fun NostrEvent.relayListUrls(): List<String> =
    tags.mapNotNull { tag ->
        tag.takeIf { it.size >= 2 && it[0] == "r" }
            ?.get(1)
            ?.let(::normalizeRelayUrl)
    }.distinct()

/** kind:10002 で、その人あてのもの（返信・リアクションなど）が届くリレー（印なしか `read`）。タグの順。 */
internal fun NostrEvent.relayListReadUrls(): List<String> =
    tags.mapNotNull { tag ->
        tag.takeIf { it.size >= 2 && it[0] == "r" && it.getOrNull(2) != "write" }
            ?.get(1)
            ?.let(::normalizeRelayUrl)
    }.distinct()

/**
 * kind:10002 で受信用（`read` の印）だけのリレー。その人への返信などを受けるところで、本人の投稿は無いのが普通。
 * 同じリレーが印なしや `write` でも載っていれば含めない。
 */
internal fun NostrEvent.relayListReadOnlyUrls(): Set<String> {
    val markers = mutableMapOf<String, MutableSet<String>>()
    tags.forEach { tag ->
        if (tag.size < 2 || tag[0] != "r") return@forEach
        val url = normalizeRelayUrl(tag[1]) ?: return@forEach
        markers.getOrPut(url) { mutableSetOf() } += tag.getOrNull(2).orEmpty()
    }
    return markers.filterValues { it == setOf("read") }.keys
}
