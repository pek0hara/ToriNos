package com.nostr.torinos.ui.profile

import com.nostr.torinos.util.SynchronousLock
import com.nostr.torinos.util.withLock
import kotlin.time.Clock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class FollowerCollectionState(
    /** フォロワー → その人の kind 3 の時刻（フォローした日時の代わり）。 */
    val followers: Map<String, Long> = emptyMap(),
    val isLoading: Boolean = false,
    /** 最初の1回を取り終えた。どのリレーも答えなかったときは false のまま。 */
    val isLoaded: Boolean = false,
    val hasMore: Boolean = false,
    /** 続きが同じリレーにある（人数が「+」になる）。false で [hasMore] なら、まだ聞いていないリレーがある。 */
    val isTruncated: Boolean = false,
)

/** 1人分のフォロワー。人数の表示と一覧で共有し、同じものを2回取らない。取り終えるたびに人数を [store] に残す。 */
internal class FollowerCollection(
    private val pubkey: String,
    private val pager: FollowerPager = FollowerPager(pubkey),
    private val store: FollowerCountStore = FollowerCountStore.shared,
) {
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow(FollowerCollectionState())
    val state: StateFlow<FollowerCollectionState> = mutableState.asStateFlow()

    /** まだ取っていなければ、最初の1回を取る。ほかで取得中なら終わるのを待つ。 */
    suspend fun loadFirst() = mutex.withLock { if (!mutableState.value.isLoaded) load() }

    suspend fun loadMore() = mutex.withLock { if (pager.hasMore) load() }

    private suspend fun load() {
        val followers = mutableState.value.followers.toMutableMap()
        var unpublished = 0
        mutableState.update { it.copy(isLoading = true) }
        try {
            val answered = pager.loadNext { event ->
                followers[event.pubkey] = maxOf(followers[event.pubkey] ?: Long.MIN_VALUE, event.createdAt)
                if (++unpublished >= PUBLISH_EVERY) {
                    unpublished = 0
                    mutableState.update { it.copy(followers = followers.toMap()) }
                }
            }
            mutableState.update { it.copy(followers = followers.toMap(), isLoaded = it.isLoaded || answered) }
            // 画面を閉じて中断したときはここに来ない。
            if (shouldRecordFollowerCount(cancelled = false, count = followers.size)) {
                store.record(
                    pubkey, followers.size, limited = pager.isTruncated, followers = followers.keys.toSet(), keepLarger = true,
                )
            }
        } finally {
            mutableState.update { it.copy(isLoading = false, hasMore = pager.hasMore, isTruncated = pager.isTruncated) }
        }
    }

    companion object {
        private const val PUBLISH_EVERY = 20
        val shared: FollowerCollections by lazy { FollowerCollections() }
    }
}

/** 最近取ったフォロワーを、しばらくメモリーに持つ。 */
internal class FollowerCollections(
    private val create: (String) -> FollowerCollection = { FollowerCollection(it) },
    private val createForCounting: (String) -> FollowerCollection = {
        FollowerCollection(it, FollowerPager(it, firstPageSize = FollowerPager.COUNTING_PAGE_SIZE))
    },
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private class Entry(val collection: FollowerCollection, val createdAt: Long)

    private val lock = SynchronousLock()
    private val entries = linkedMapOf<String, Entry>()

    /** 期限内のものがあれば使い回す。 */
    fun recent(pubkey: String): FollowerCollection = lock.withLock {
        entries[pubkey]?.takeIf { now() - it.createdAt < MAX_AGE_MS }?.collection ?: putLocked(pubkey, create(pubkey))
    }

    /** 取って数え直す。前のものは使わない。 */
    fun renew(pubkey: String): FollowerCollection = lock.withLock { putLocked(pubkey, createForCounting(pubkey)) }

    private fun putLocked(pubkey: String, collection: FollowerCollection): FollowerCollection {
        entries.remove(pubkey)
        while (entries.size >= MAX_ENTRIES) entries.remove(entries.keys.first())
        entries[pubkey] = Entry(collection, now())
        return collection
    }

    private companion object {
        const val MAX_AGE_MS = 10 * 60 * 1_000L
        const val MAX_ENTRIES = 5
    }
}
