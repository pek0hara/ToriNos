package com.nostr.torinos.ui.profile

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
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
 * プロフィールのフォロワー数を数える。押されたときだけ動き、数え終わると [FollowerCollection] が人数を残す。
 * 自分・他人のプロフィールで共通。[launch] には ViewModel の launch を渡す。
 */
internal class FollowerCountLoader(
    private val launch: (suspend CoroutineScope.() -> Unit) -> Job,
    private val newCollection: () -> FollowerCollection,
    private val store: FollowerCountStore = FollowerCountStore.shared,
    private val now: () -> Long = { Clock.System.now().epochSeconds },
) {
    private val mutableState = MutableStateFlow(FollowerCountLoadState())
    val state: StateFlow<FollowerCountLoadState> = mutableState.asStateFlow()
    private var job: Job? = null

    init {
        launch { store.ensureLoaded() }
    }

    fun start() {
        if (job?.isActive == true) return
        mutableState.value = FollowerCountLoadState(liveCount = 0, isLoading = true)
        job = launch {
            val collection = newCollection()
            val progress = launch {
                collection.state.collect { current -> mutableState.update { it.copy(liveCount = current.followers.size) } }
            }
            try {
                collection.loadFirst()
                val count = collection.state.value.followers.size
                mutableState.update { it.copy(liveCount = count, unsavedResult = unsavedFollowerCountResult(count, now())) }
            } finally {
                progress.cancel()
                mutableState.update { it.copy(isLoading = false) }
            }
        }
    }

    fun close() {
        job?.cancel()
    }
}

/** 数え終わったのに保存しなかったときに、その場で出す結果。保存する数（1件以上）なら null。 */
internal fun unsavedFollowerCountResult(count: Int, countedAt: Long): FollowerCountSnapshot? =
    if (shouldRecordFollowerCount(cancelled = false, count = count)) null
    else FollowerCountSnapshot(count = count, limited = false, countedAt = countedAt)
