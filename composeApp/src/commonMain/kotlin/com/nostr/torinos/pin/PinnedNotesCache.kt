package com.nostr.torinos.pin

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.network.LocalSettingsStorage
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** 文字列のキーと値の保存先。テストでは差し替える。 */
internal interface PinKeyValueStore {
    suspend fun get(key: String): String?
    suspend fun put(key: String, value: String?)
}

internal object LocalPinKeyValueStore : PinKeyValueStore {
    override suspend fun get(key: String): String? = LocalSettingsStorage.getString(key)
    override suspend fun put(key: String, value: String?) = LocalSettingsStorage.putString(key, value)
}

/** プロフィールの人の固定リスト（古い順の id）と、取れた投稿本体。 */
@Serializable
internal data class CachedPinnedNotes(
    val ids: List<String>,
    val events: List<NostrEvent>,
)

/** [ids] に入っていて作者が [author] の投稿だけを残したキャッシュの中身。 */
internal fun cachedPinnedNotesOf(ids: List<String>, found: Map<String, NostrEvent>, author: String): CachedPinnedNotes =
    CachedPinnedNotes(ids = ids, events = ids.mapNotNull { id -> found[id]?.takeIf { it.pubkey == author } })

/**
 * 固定した投稿のキャッシュ。プロフィールを開いた瞬間に出し、リレーから取れたら差し替える。
 *
 * 人ごとに別のキーへ保存し、最近保存した [maxPeople] 人を超えたら古い人から捨てる。
 * [save] で `keep = true` にした人（ログイン中のアカウント）は数えず、捨てない。
 * 返信数・リアクションは持たない（開いたあとで取る）。
 */
internal class PinnedNotesCache(
    private val store: PinKeyValueStore = LocalPinKeyValueStore,
    private val maxPeople: Int = MAX_CACHED_PEOPLE,
) {
    private val mutex = Mutex()

    suspend fun load(pubkey: String): CachedPinnedNotes? =
        store.get(key(pubkey))?.let { saved ->
            runCatching { json.decodeFromString(CachedPinnedNotes.serializer(), saved) }.getOrNull()
        }

    suspend fun save(pubkey: String, entry: CachedPinnedNotes, keep: Boolean = false) = mutex.withLock {
        store.put(key(pubkey), json.encodeToString(CachedPinnedNotes.serializer(), entry))
        val index = loadIndex()
        val wasKept = index.firstOrNull { it.pubkey == pubkey }?.keep == true
        val updated = listOf(IndexEntry(pubkey, keep || wasKept)) + index.filterNot { it.pubkey == pubkey }
        val evicted = updated.filterNot { it.keep }.drop(maxPeople).map { it.pubkey }.toSet()
        evicted.forEach { store.put(key(it), null) }
        store.put(INDEX_KEY, json.encodeToString(ListSerializer(IndexEntry.serializer()), updated.filterNot { it.pubkey in evicted }))
    }

    private suspend fun loadIndex(): List<IndexEntry> =
        store.get(INDEX_KEY)?.let { saved ->
            runCatching { json.decodeFromString(ListSerializer(IndexEntry.serializer()), saved) }.getOrNull()
        }.orEmpty()

    @Serializable
    private data class IndexEntry(val pubkey: String, val keep: Boolean = false)

    private fun key(pubkey: String) = "pinned_notes_cache_v1_$pubkey"

    companion object {
        const val MAX_CACHED_PEOPLE = 30
        private const val INDEX_KEY = "pinned_notes_cache_v1_index"
        private val json = Json { ignoreUnknownKeys = true }

        /** アプリ全体で1つ。索引の書き換えを1つずつにする。 */
        val shared by lazy { PinnedNotesCache() }
    }
}
