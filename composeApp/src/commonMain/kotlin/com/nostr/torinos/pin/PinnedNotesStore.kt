package com.nostr.torinos.pin

import com.nostr.torinos.account.AccountSigner
import com.nostr.torinos.emoji.fetchEventsFromRelays
import com.nostr.torinos.emoji.isNewerThan
import com.nostr.torinos.emoji.newestOrNull
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.network.LocalSettingsStorage
import com.nostr.torinos.network.NostrRepository
import com.nostr.torinos.network.SubscriptionBehavior
import com.nostr.torinos.network.SubscriptionSession
import com.nostr.torinos.network.SubscriptionSignal
import com.nostr.torinos.network.SubscriptionSpec
import com.nostr.torinos.util.SynchronousLock
import com.nostr.torinos.util.appLog
import com.nostr.torinos.util.withLock as withStateLock
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

/** 自分の kind 10001 を取り直した結果。[answered] はどれかのリレーが答えたか。 */
internal data class PinListFetch(val event: NostrEvent?, val answered: Boolean)

/** kind 10001 の取得と送信。テストでは差し替える。 */
internal interface PinnedNotesTransport {
    suspend fun awaitRelaysLoaded()
    suspend fun fetchLatest(pubkey: String): PinListFetch
    fun writableRelays(): List<String>

    /** 受け付けたリレーの URL を返す。 */
    suspend fun publish(event: NostrEvent, relayUrls: Collection<String>): Set<String>
}

/** 最後に取れた（または送った）kind 10001 の端末での保存（P9）。 */
internal interface PinnedNotesStorage {
    suspend fun load(pubkey: String): NostrEvent?
    suspend fun save(pubkey: String, event: NostrEvent)
}

enum class PinChangeOutcome { Updated, Unchanged, LimitReached, Failed }

/** 固定・解除の結果の知らせ。アプリ全体のスナックバーで出す。 */
data class PinNotice(val authorPubkey: String, val pinned: Boolean, val outcome: PinChangeOutcome) {
    val message: String? get() = when (outcome) {
        PinChangeOutcome.Updated -> if (pinned) "プロフィールに固定しました" else "固定を解除しました"
        PinChangeOutcome.Unchanged -> null
        PinChangeOutcome.LimitReached -> "固定できるのは${MAX_PINNED_NOTES}件までです"
        PinChangeOutcome.Failed -> "固定を保存できませんでした"
    }
}

object PinNotices {
    private val notices = MutableSharedFlow<PinNotice>(extraBufferCapacity = 16)
    val results: SharedFlow<PinNotice> = notices.asSharedFlow()

    fun report(notice: PinNotice) {
        notices.tryEmit(notice)
    }
}

/**
 * 自分の固定した投稿（NIP-51 kind 10001）。docs/pinned-notes-design.md。
 *
 * - 書き換えは毎回リレーから最新版を取り直して当てる。どのリレーも答えなければ送らない（P5）。
 * - 表示（[pinnedIds]）は押した時点で切り替え、失敗したら戻す。取り直しから送信までは1つずつ行う。
 * - 固定している投稿が削除されたら外す（P6）。
 */
class PinnedNotesStore internal constructor(
    private val pubkey: String,
    private val signer: AccountSigner,
    private val scope: CoroutineScope,
    private val transport: PinnedNotesTransport,
    private val storage: PinnedNotesStorage,
    private val deletedEventIds: Flow<String>,
    private val ensureActive: () -> Unit,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    /** 取り直しから送信までを1つずつにする。 */
    private val mutex = Mutex()

    /** [latestEvent] と [pendingChanges] を守る（複数スレッドから触る）。 */
    private val stateLock = SynchronousLock()
    private var latestEvent: NostrEvent? = null
    private val pendingChanges = mutableListOf<PendingChange>()
    private var lastRefreshAtMillis: Long? = null
    private var started = false

    private val _pinnedIds = MutableStateFlow<List<String>>(emptyList())

    /** 固定している id（古い順）。書き換え中の変更も当てた表示用の値。 */
    val pinnedIds: StateFlow<List<String>> = _pinnedIds.asStateFlow()

    private val _pendingIds = MutableStateFlow<Set<String>>(emptySet())

    /** 書き換え中の id。メニューを押せないようにする。 */
    val pendingIds: StateFlow<Set<String>> = _pendingIds.asStateFlow()

    private class PendingChange(val change: PinChange)

    internal fun start() {
        if (started) return
        started = true
        scope.launch {
            logFailure("load") { storage.load(pubkey)?.takeIf { it.pubkey == pubkey }?.let(::acceptLatest) }
            transport.awaitRelaysLoaded()
            logFailure("initial fetch") { refresh() }
        }
        scope.launch {
            deletedEventIds.collect { id ->
                if (id in _pinnedIds.value) change(PinChange.Unpin(setOf(id)))
            }
        }
    }

    /** アプリが前面に戻ったとき。初回取得が済み、前回から一定時間たっていれば取り直す。 */
    internal fun onAppForeground() {
        val last = lastRefreshAtMillis ?: return
        if (now() - last < REFRESH_MIN_INTERVAL_MS) return
        lastRefreshAtMillis = now()
        scope.launch { logFailure("foreground fetch") { refresh() } }
    }

    internal suspend fun refresh() = mutex.withLock {
        ensureActive()
        lastRefreshAtMillis = now()
        val fetched = transport.fetchLatest(pubkey)
        ensureActive()
        fetched.event?.let { event ->
            if (acceptLatest(event)) storage.save(pubkey, event)
        }
    }

    /** メニューから。結果は [PinNotices] で知らせる。 */
    fun toggle(eventId: String) {
        val pin = eventId !in _pinnedIds.value
        val change = if (pin) PinChange.Pin(eventId) else PinChange.Unpin(setOf(eventId))
        scope.launch {
            val outcome = change(change)
            PinNotices.report(PinNotice(pubkey, pin, outcome))
        }
    }

    internal suspend fun change(change: PinChange): PinChangeOutcome {
        val pending = PendingChange(change)
        stateLock.withStateLock { pendingChanges += pending }
        publishView()
        try {
            return mutex.withLock { applyToRelays(change) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            appLog("[PinnedNotesStore] change failed: ${error.message}")
            return PinChangeOutcome.Failed
        } finally {
            stateLock.withStateLock { pendingChanges -= pending }
            publishView()
        }
    }

    private suspend fun applyToRelays(change: PinChange): PinChangeOutcome {
        ensureActive()
        val fetched = transport.fetchLatest(pubkey)
        if (!fetched.answered) return PinChangeOutcome.Failed
        fetched.event?.let(::acceptLatest)
        val base = stateLock.withStateLock { latestEvent }
        val updatedIds = when (val result = parsePinnedNoteIds(base?.tags.orEmpty()).applyPinChange(change)) {
            PinChangeResult.Unchanged -> return PinChangeOutcome.Unchanged
            PinChangeResult.LimitReached -> return PinChangeOutcome.LimitReached
            is PinChangeResult.Updated -> result.ids
        }
        val event = signer.sign(
            content = base?.content.orEmpty(),
            kind = KIND_PINNED_NOTES,
            tags = buildPinnedNoteTags(base?.tags.orEmpty(), updatedIds),
            createdAt = maxOf(now() / 1_000L, (base?.createdAt ?: -1L) + 1L),
        )
        val targets = transport.writableRelays()
        if (targets.isEmpty()) return PinChangeOutcome.Failed
        val succeeded = transport.publish(event, targets)
        if (succeeded.isEmpty()) return PinChangeOutcome.Failed
        ensureActive()
        acceptLatest(event)
        storage.save(pubkey, event)
        return PinChangeOutcome.Updated
    }

    /** 今より新しければ最新版として受け入れ、表示を更新する。 */
    private fun acceptLatest(event: NostrEvent): Boolean {
        val accepted = stateLock.withStateLock {
            val current = latestEvent
            if (current != null && listOf(current, event).newestOrNull() !== event) {
                false
            } else {
                latestEvent = event
                true
            }
        }
        if (accepted) publishView()
        return accepted
    }

    private fun publishView() = stateLock.withStateLock {
        val base = parsePinnedNoteIds(latestEvent?.tags.orEmpty())
        // 表示は上限で止めない（他のクライアントで増えた分も解除できるよう、そのまま出す）。
        _pinnedIds.value = pendingChanges.fold(base) { ids, pending ->
            (ids.applyPinChange(pending.change, limit = Int.MAX_VALUE) as? PinChangeResult.Updated)?.ids ?: ids
        }
        _pendingIds.value = pendingChanges.flatMap { pending ->
            when (val change = pending.change) {
                is PinChange.Pin -> listOf(change.id)
                is PinChange.Unpin -> change.ids.toList()
            }
        }.toSet()
    }

    private suspend fun logFailure(label: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            appLog("[PinnedNotesStore] $label failed: ${error.message}")
        }
    }

    internal companion object {
        const val FETCH_TIMEOUT_MS = 8_000L
        const val REFRESH_MIN_INTERVAL_MS = 60_000L
    }
}

/** NostrRepository を使う実装。 */
internal class NostrPinnedNotesTransport(
    private val sessionId: String,
    private val relaysLoaded: suspend () -> Unit,
    private val writableRelayUrls: () -> List<String>,
    private val open: suspend (SubscriptionSpec) -> SubscriptionSession = { NostrRepository.openSubscription(it) },
) : PinnedNotesTransport {
    private var generation = 0L

    override suspend fun awaitRelaysLoaded() = relaysLoaded()

    override suspend fun fetchLatest(pubkey: String): PinListFetch {
        val result = fetchEventsFromRelays(
            SubscriptionSpec(
                id = "pinned-notes-${sessionId.takeLast(12)}-${generation++}",
                filters = listOf(NostrFilter(kinds = listOf(KIND_PINNED_NOTES), authors = listOf(pubkey), limit = 1)),
                behavior = SubscriptionBehavior.Fetch(PinnedNotesStore.FETCH_TIMEOUT_MS),
            ),
            open,
        ) { it.kind == KIND_PINNED_NOTES && it.pubkey == pubkey }
        return PinListFetch(result.events.newestOrNull(), result.answered)
    }

    override fun writableRelays(): List<String> = writableRelayUrls()

    override suspend fun publish(event: NostrEvent, relayUrls: Collection<String>): Set<String> =
        NostrRepository.publishToRelaysWithResult(event, relayUrls).succeededRelays.toSet()
}

/** 端末の設定に JSON で保存する実装。 */
internal object LocalPinnedNotesStorage : PinnedNotesStorage {
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun load(pubkey: String): NostrEvent? =
        LocalSettingsStorage.getString(key(pubkey))?.let { saved ->
            runCatching { json.decodeFromString(NostrEvent.serializer(), saved) }.getOrNull()
        }

    override suspend fun save(pubkey: String, event: NostrEvent) {
        LocalSettingsStorage.putString(key(pubkey), json.encodeToString(NostrEvent.serializer(), event))
    }

    private fun key(pubkey: String) = "pinned_notes_v1_$pubkey"
}

/**
 * [pubkey] の kind 10001 を、届いた版から順に流す（それまでより新しい版だけ）。全リレーの応答か時間切れで終わる。
 * ほかの人のプロフィールで、遅いリレーを待たずに固定した投稿を出し始めるために使う。
 */
internal fun streamNewestPinList(
    pubkey: String,
    subscriptionId: String,
    open: suspend (SubscriptionSpec) -> SubscriptionSession = { NostrRepository.openSubscription(it) },
): Flow<NostrEvent> = flow {
    val spec = SubscriptionSpec(
        id = subscriptionId,
        filters = listOf(NostrFilter(kinds = listOf(KIND_PINNED_NOTES), authors = listOf(pubkey), limit = 1)),
        behavior = SubscriptionBehavior.Fetch(PinnedNotesStore.FETCH_TIMEOUT_MS),
    )
    val session = open(spec)
    try {
        var newest: NostrEvent? = null
        // FetchCompleted が来ない異常時にも止まるよう、購読のタイムアウトより少し長く待つ。
        withTimeoutOrNull(PinnedNotesStore.FETCH_TIMEOUT_MS + 1_000) {
            session.signals.takeWhile { it !is SubscriptionSignal.FetchCompleted }.collect { signal ->
                val event = (signal as? SubscriptionSignal.Event)?.event ?: return@collect
                if (event.kind != KIND_PINNED_NOTES || event.pubkey != pubkey) return@collect
                val current = newest
                if (current == null || event.isNewerThan(current)) {
                    newest = event
                    emit(event)
                }
            }
        }
    } finally {
        withContext(NonCancellable) { session.close() }
    }
}
