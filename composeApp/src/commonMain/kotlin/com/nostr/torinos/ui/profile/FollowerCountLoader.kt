package com.nostr.torinos.ui.profile

import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.network.EventCounter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.time.Clock

internal data class FollowerCountLoadState(
    val liveCount: Int = 0,
    val isLoading: Boolean = false,
    /**
     * 数え終わったが保存しなかった結果（0件）。この画面を開いている間だけ出す。
     * 出さないと数える前の ↻ に戻り、押しても何も起きなかったように見える。
     */
    val unsavedResult: FollowerCountSnapshot? = null,
)

/**
 * プロフィールのフォロワー数を数え、終わったら [FollowerCountStore] に残す。
 * まず人数だけをリレーに聞き（NIP-45）、いちばん多い数を使う。リレーごとに持っている量が違うため。
 * 画面を開いたとき（[countOnOpen]）はここまで。押されたとき（[start]）は、どのリレーも答えないか0人なら、
 * フォロワーそのものを取って数える（1回で20MBほどになることがある）。
 * 自分・他人のプロフィールで共通。[launch] には ViewModel の launch を渡す。
 */
internal class FollowerCountLoader(
    private val launch: (suspend CoroutineScope.() -> Unit) -> Job,
    private val pubkey: String,
    private val newCollection: () -> FollowerCollection = { FollowerCollection.shared.renew(pubkey) },
    private val counter: EventCounter = EventCounter(),
    private val store: FollowerCountStore = FollowerCountStore.shared,
    private val now: () -> Long = { Clock.System.now().epochSeconds },
) {
    private val mutableState = MutableStateFlow(FollowerCountLoadState())
    val state: StateFlow<FollowerCountLoadState> = mutableState.asStateFlow()
    private var job: Job? = null

    init {
        launch { store.ensureLoaded() }
    }

    /** 画面を開いたときに人数だけを聞く。取れなければ何も変えず、押されるのを待つ。数えたばかりなら聞き直さない。 */
    fun countOnOpen() {
        if (job?.isActive == true) return
        job = launch {
            store.ensureLoaded()
            val countedAt = store.counts.value[pubkey]?.countedAt
            if (countedAt != null && now() - countedAt < RECOUNT_ON_OPEN_SECONDS) return@launch
            mutableState.update { it.copy(liveCount = 0, isLoading = true) }
            try {
                countOnRelays()
            } finally {
                mutableState.update { it.copy(isLoading = false) }
            }
        }
    }

    fun start() {
        if (job?.isActive == true) return
        mutableState.value = FollowerCountLoadState(liveCount = 0, isLoading = true)
        job = launch {
            try {
                if (!countOnRelays()) countByFetching()
            } finally {
                mutableState.update { it.copy(isLoading = false) }
            }
        }
    }

    private suspend fun countOnRelays(): Boolean {
        val filter = NostrFilter(kinds = listOf(3), pTags = listOf(pubkey))
        val counts = counter.count(filter) { count ->
            mutableState.update { it.copy(liveCount = maxOf(it.liveCount, count.toFollowerCount())) }
        }
        val count = counts.values.maxOrNull()?.toFollowerCount() ?: 0
        if (count == 0) return false
        store.record(pubkey, count, limited = false)
        return true
    }

    private suspend fun countByFetching() = coroutineScope {
        val collection = newCollection()
        val progress = launch {
            collection.state.collect { current -> mutableState.update { it.copy(liveCount = current.followers.size) } }
        }
        try {
            collection.loadFirst()
        } finally {
            progress.cancel()
        }
        val result = collection.state.value
        val count = result.followers.size
        // 数え直しなので、前より少なくても書く。
        if (shouldRecordFollowerCount(cancelled = false, count = count)) store.record(pubkey, count, limited = result.isTruncated)
        mutableState.update { it.copy(liveCount = count, unsavedResult = unsavedFollowerCountResult(count, now())) }
    }

    private fun Long.toFollowerCount(): Int = coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    fun close() {
        job?.cancel()
    }

    private companion object {
        const val RECOUNT_ON_OPEN_SECONDS = 10 * 60L
    }
}

/** 数え終わったのに保存しなかったときに、その場で出す結果。保存する数（1件以上）なら null。 */
internal fun unsavedFollowerCountResult(count: Int, countedAt: Long): FollowerCountSnapshot? =
    if (shouldRecordFollowerCount(cancelled = false, count = count)) null
    else FollowerCountSnapshot(count = count, limited = false, countedAt = countedAt)
