package com.nostr.torinos.emoji

import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.network.RelayTarget
import kotlin.time.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** リレーで公開されている kind 30030 絵文字セット。 */
data class PublishedEmojiSet(
    val address: EmojiSetAddress,
    val sourceEventId: String,
    val name: String,
    val createdAt: Long,
    val emojis: List<CustomEmoji>,
) {
    val authorPubkey: String get() = address.author
}

data class EmojiSetDiscoveryState(
    val publishedSets: List<PublishedEmojiSet> = emptyList(),
    val isLoading: Boolean = false,
    /** 一覧取得が（成功・失敗を問わず）一度終わった。それまでは空でも「見つからない」と言わない。 */
    val listLoaded: Boolean = false,
    val isLoadingReferences: Boolean = false,
    val failed: Boolean = false,
    val failedReferences: Set<EmojiSetAddress> = emptySet(),
)

/** 公開カタログは有効な全リレーから取得（docs/relay-selection-outbox-design.md 5.5）。自分の登録同期とは独立する。 */
internal object EmojiSetDiscovery : EmojiSetCatalog()

internal open class EmojiSetCatalog(
    private val transport: EmojiDiscoveryTransport = EmojiDiscoveryTransport(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main),
    private val target: RelayTarget = RelayTarget.AllEnabled,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private val _state = MutableStateFlow(EmojiSetDiscoveryState())
    val state: StateFlow<EmojiSetDiscoveryState> = _state.asStateFlow()
    /** 一覧を最後に最後まで取れた時刻。 */
    private var listFetchedAt: Long? = null
    private var users = 0
    private var generation = 0L
    private var requestId = 0L
    private var listJob: Job? = null

    /** 画面・ピッカーの共通取得。最後の利用者が離れたら取得を止める。 */
    fun acquire(): () -> Unit {
        users++
        ensureLoaded()
        var released = false
        return release@{
            if (released) return@release
            released = true
            users = (users - 1).coerceAtLeast(0)
            if (users == 0) {
                listJob?.cancel()
                ++generation
                _state.update { it.copy(isLoading = false, isLoadingReferences = false) }
            }
        }
    }

    fun ensureLoaded() {
        if (listJob?.isActive == true) return
        val fetchedAt = listFetchedAt
        if (fetchedAt != null && !_state.value.failed && now() - fetchedAt < STALE_AFTER_MS) return
        refresh()
    }

    fun refresh() {
        if (listJob?.isActive == true) return
        val token = ++generation
        // 取り直すときは、見つからなかった参照ももう一度探す。
        _state.update { it.copy(isLoading = true, isLoadingReferences = false, failed = false,
            failedReferences = emptySet()) }
        listJob = scope.launch {
            val result = transport.fetch(nextSubId(), target,
                listOf(NostrFilter(kinds = listOf(EmojiSetAddress.KIND_EMOJI_SET), limit = 100)))
            if (token != generation) return@launch
            _state.update { current -> current.copy(
                publishedSets = deduplicatePublishedEmojiSets(
                    current.publishedSets + result.events.mapNotNull { it.toPublishedEmojiSet() }).take(3_000),
                isLoading = false,
                listLoaded = true,
                failed = !result.complete,
            ) }
            if (result.complete) listFetchedAt = now()
        }
    }

    /**
     * アドレスの正確な組み合わせで追加取得する。
     * 答えがそろったうえで見つからなかったセットは、[refresh] まで取りに行かない。
     */
    suspend fun fetchReferences(addresses: List<EmojiSetAddress>) {
        val token = generation
        val known = _state.value.publishedSets.mapTo(HashSet()) { it.address } + _state.value.failedReferences
        val missing = addresses.distinct().filter { it !in known }
        if (missing.isEmpty()) return
        _state.update { it.copy(isLoadingReferences = true) }
        try {
            // 20件ずつのバッチを同時に[REFERENCE_CONCURRENCY]本まで流す。反映はバッチごと。
            val gate = Semaphore(REFERENCE_CONCURRENCY)
            coroutineScope {
                missing.chunked(REFERENCE_BATCH_SIZE).forEach { batch ->
                    launch {
                        gate.withPermit {
                            if (token != generation) return@withPermit
                            val result = transport.fetch(nextSubId(), target, batch.map { it.toFilter() })
                            if (token != generation) return@withPermit
                            val sets = result.events.mapNotNull { it.toPublishedEmojiSet() }.filter { it.address in batch }
                            val found = sets.mapTo(HashSet()) { it.address }
                            // 途中で切れた応答では「無い」と言い切れないので、次の機会に取り直す。
                            val notFound = if (result.complete) batch.toSet() - found else emptySet()
                            _state.update { current -> current.copy(
                                publishedSets = deduplicatePublishedEmojiSets(current.publishedSets + sets).take(3_000),
                                failedReferences = current.failedReferences - found + notFound,
                            ) }
                        }
                    }
                }
            }
        } finally {
            if (token == generation) _state.update { it.copy(isLoadingReferences = false) }
        }
    }

    suspend fun fetch(address: EmojiSetAddress): PublishedEmojiSet? {
        ensureLoaded()
        _state.value.publishedSets.firstOrNull { it.address == address }?.let { return it }
        val result = transport.fetch(nextSubId(), target, listOf(address.toFilter()))
        return result.events.mapNotNull { it.toPublishedEmojiSet() }.firstOrNull { it.address == address }
    }

    private fun nextSubId() = "emoji-catalog-${++requestId}"

    private companion object {
        const val STALE_AFTER_MS = 5 * 60 * 1_000L
        const val REFERENCE_BATCH_SIZE = 20
        const val REFERENCE_CONCURRENCY = 3
    }
}

/**
 * アドレスごとに最新の1件にまとめる。同名でも別アドレスなら別セットとして保持する。
 */
internal fun deduplicatePublishedEmojiSets(
    sets: Collection<PublishedEmojiSet>,
): List<PublishedEmojiSet> = sets
    .sortedWith(
        compareByDescending<PublishedEmojiSet> { it.createdAt }
            .thenBy { it.sourceEventId },
    )
    .distinctBy { it.address }
    .sortedWith(
        compareByDescending<PublishedEmojiSet> { it.createdAt }
            .thenBy { it.name.lowercase() }
            .thenBy { it.sourceEventId },
    )
