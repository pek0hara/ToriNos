package com.nostr.torinos.ui.feed

import com.nostr.torinos.account.AccountSigner
import com.nostr.torinos.account.SignerCapability
import com.nostr.torinos.account.decodeUnlessSignerFails
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.network.LocalSettingsStorage
import com.nostr.torinos.util.SynchronousLock
import com.nostr.torinos.util.appLog
import com.nostr.torinos.util.withLock as withStateLock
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
import kotlin.time.Clock

/** 名前を付けたユーザーの集まり。後からリストを増やせるよう、お気に入りも1つのリストとして保存する。 */
@Serializable
internal data class FeedUserList(val id: String, val name: String, val pubkeys: List<String> = emptyList())

/** フォローフィードのユーザーの列の設定（docs/feed-user-bar-design.md「保存」）。 */
@Serializable
internal data class FeedUserLists(
    val lists: List<FeedUserList> = emptyList(),
    /** 列に固定した人。並びは表示の順。 */
    val pinned: List<String> = emptyList(),
) {
    val favorites: List<String> get() = lists.firstOrNull { it.id == FAVORITES_LIST_ID }?.pubkeys.orEmpty()

    fun withFavorite(pubkey: String, favorite: Boolean): FeedUserLists {
        val current = favorites
        if ((pubkey in current) == favorite) return this
        return withFavorites(if (favorite) current + pubkey else current - pubkey)
    }

    fun withFavorites(pubkeys: List<String>): FeedUserLists = when {
        pubkeys == favorites -> this
        else -> copy(
            lists = lists.filterNot { it.id == FAVORITES_LIST_ID } +
                FeedUserList(FAVORITES_LIST_ID, "お気に入り", pubkeys),
        )
    }

    fun withPinned(pubkey: String, pin: Boolean): FeedUserLists = when {
        (pubkey in pinned) == pin -> this
        pin -> copy(pinned = pinned + pubkey)
        else -> copy(pinned = pinned - pubkey)
    }

    fun withFavoritesReordered(visible: List<String>): FeedUserLists = withFavorites(reorderVisible(favorites, visible))
    fun withPinnedReordered(visible: List<String>): FeedUserLists = copy(pinned = reorderVisible(pinned, visible))
}

/**
 * [all] のうち [visible]（画面に出している人）だけを、[visible] の順に並べ替える。
 * 出していない人（フォローを外した人など）は、いまの場所に残す。
 */
internal fun reorderVisible(all: List<String>, visible: List<String>): List<String> {
    val known = all.toSet()
    val moving = visible.filter { it in known }.distinct()
    val movingSet = moving.toSet()
    val next = moving.iterator()
    return all.map { if (it in movingSet) next.next() else it }
}

internal const val FAVORITES_LIST_ID = "favorites"

/** 最後にリレーとそろえた内容と、そのイベント。ここからの差が、まだ送っていない変更になる。 */
@Serializable
internal data class SyncedFeedUserLists(val lists: FeedUserLists, val eventId: String, val createdAt: Long)

internal data class FeedUserListRecord(val current: FeedUserLists, val synced: SyncedFeedUserLists? = null)

internal interface FeedUserListStorage {
    suspend fun load(ownPubkey: String): FeedUserListRecord?
    suspend fun save(ownPubkey: String, record: FeedUserListRecord)

    object Local : FeedUserListStorage {
        private val json = Json { ignoreUnknownKeys = true }

        override suspend fun load(ownPubkey: String): FeedUserListRecord? =
            LocalSettingsStorage.getString(key(ownPubkey))?.let(::decode)

        override suspend fun save(ownPubkey: String, record: FeedUserListRecord) =
            LocalSettingsStorage.putString(key(ownPubkey), encode(record))

        internal fun encode(record: FeedUserListRecord): String = json.encodeToString(
            Saved.serializer(), Saved(record.current.lists, record.current.pinned, record.synced),
        )

        internal fun decode(saved: String): FeedUserListRecord? =
            runCatching { json.decodeFromString(Saved.serializer(), saved) }.getOrNull()
                ?.let { FeedUserListRecord(FeedUserLists(it.lists, it.pinned), it.synced) }

        private fun key(ownPubkey: String) = "feed_user_lists_v1_$ownPubkey"

        /** 同期を入れる前の保存値（[synced] なし）もそのまま読める形にする。 */
        @Serializable
        private data class Saved(
            val lists: List<FeedUserList> = emptyList(),
            val pinned: List<String> = emptyList(),
            val synced: SyncedFeedUserLists? = null,
        )
    }
}

/**
 * お気に入りユーザーと列への固定。アカウントごとに端末へ保存し、NIP-51 kind 30000 でほかの端末とそろえる（U18）。
 *
 * - 変更はすぐ [lists] に反映し、保存と送信は裏で行う。送れなかった変更は、次の起動・復帰・変更のときに送る。
 * - 送る前に必ずリレーの最新版を取り、両方の変更を合わせる（[mergeFeedUserLists]）。答えがなければ送らない。
 * - 読み込み前の変更は、読み込んだ値に当て直す。
 */
internal class FeedUserListStore(
    private val pubkey: String,
    private val scope: CoroutineScope,
    private val storage: FeedUserListStorage = FeedUserListStorage.Local,
    private val signer: AccountSigner? = null,
    private val transport: FeedUserListTransport? = null,
    private val ensureActive: () -> Unit = {},
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private val stateLock = SynchronousLock()
    private val saveMutex = Mutex()
    private val syncMutex = Mutex()
    private val editsBeforeLoad = mutableListOf<(FeedUserLists) -> FeedUserLists>()
    private var loaded = false
    private var started = false
    private var synced: SyncedFeedUserLists? = null
    private var saved = FeedUserListRecord(FeedUserLists())
    private var editSyncJob: Job? = null
    private var lastSyncAtMillis: Long? = null

    private val _lists = MutableStateFlow(FeedUserLists())
    val lists: StateFlow<FeedUserLists> = _lists.asStateFlow()

    private val _syncFailed = MutableStateFlow(false)

    /** 最後の同期が失敗したか。編集画面で知らせる。 */
    val syncFailed: StateFlow<Boolean> = _syncFailed.asStateFlow()

    fun start() {
        if (started) return
        started = true
        scope.launch {
            val stored = try {
                storage.load(pubkey) ?: FeedUserListRecord(FeedUserLists())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                // 読めなかったときは保存も送信もしない。空の値で上書きして消さないようにする。
                appLog("[FeedUserListStore] load failed: ${error.message}")
                return@launch
            }
            stateLock.withStateLock {
                saved = stored
                synced = stored.synced
                _lists.value = editsBeforeLoad.fold(stored.current) { value, edit -> edit(value) }
                editsBeforeLoad.clear()
                loaded = true
            }
            flush()
            sync()
        }
    }

    /** アプリが前面に戻ったとき。前回から一定時間たっていれば取り直す。 */
    fun onAppForeground() {
        val last = lastSyncAtMillis ?: return
        if (now() - last >= FOREGROUND_SYNC_INTERVAL_MS) requestSync()
    }

    /** 署名器が使えるようになったときなど、いま同期し直す。 */
    fun requestSync() {
        if (started) scope.launch { sync() }
    }

    fun setFavorite(pubkey: String, favorite: Boolean) = edit { it.withFavorite(pubkey, favorite) }
    fun setPinned(pubkey: String, pinned: Boolean) = edit { it.withPinned(pubkey, pinned) }
    fun reorderFavorites(visible: List<String>) = edit { it.withFavoritesReordered(visible) }
    fun reorderPinned(visible: List<String>) = edit { it.withPinnedReordered(visible) }

    private fun edit(transform: (FeedUserLists) -> FeedUserLists) {
        stateLock.withStateLock {
            if (!loaded) editsBeforeLoad += transform
            _lists.value = transform(_lists.value)
            // 続けて選んでいる間は送らず、落ち着いてから1回で送る。
            editSyncJob?.cancel()
            editSyncJob = scope.launch {
                delay(EDIT_SYNC_DELAY_MS)
                // 送信の途中で次の変更に取り消されないよう、別のジョブで送る。
                scope.launch { sync() }
            }
        }
        scope.launch { flush() }
    }

    /** まだ保存していない変更を書く。並行して呼ばれても、その時点の最新を1つずつ書く。 */
    suspend fun flush() = saveMutex.withLock {
        val target = stateLock.withStateLock {
            FeedUserListRecord(_lists.value, synced).takeIf { loaded && it != saved }
        } ?: return@withLock
        try {
            storage.save(pubkey, target)
            stateLock.withStateLock { saved = target }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            appLog("[FeedUserListStore] save failed: ${error.message}")
        }
    }

    internal suspend fun sync() = syncMutex.withLock {
        val signer = signer ?: return@withLock
        val transport = transport ?: return@withLock
        if (SignerCapability.Nip44 !in signer.capabilities) return@withLock
        if (!stateLock.withStateLock { loaded }) return@withLock
        try {
            transport.awaitRelaysLoaded()
            ensureActive()
            lastSyncAtMillis = now()
            pull(signer, transport)
            push(signer, transport)
            _syncFailed.value = false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            appLog("[FeedUserListStore] sync failed: ${error.message}")
            _syncFailed.value = true
        }
    }

    private suspend fun pull(signer: AccountSigner, transport: FeedUserListTransport) {
        var fetched = transport.fetchLatest(pubkey)
        val known = stateLock.withStateLock { synced }
        // この端末で初めてそろえるときに見落とすと、ほかの端末のリストを消してしまう。答えがそろわなければ確かめ直す。
        if (known == null && fetched.event == null && !fetched.complete) fetched = transport.fetchLatest(pubkey)
        check(fetched.answered) { "リレーから応答がありません" }
        ensureActive()
        val event = fetched.event ?: return
        if (known != null && !event.isNewerThan(known)) return
        val remote = decode(event, signer) ?: error("リレーのリストを読めませんでした")
        ensureActive()
        stateLock.withStateLock {
            _lists.value = mergeFeedUserLists(base = synced?.lists ?: FeedUserLists(), local = _lists.value, remote = remote)
            synced = SyncedFeedUserLists(remote, event.id, event.createdAt)
        }
        flush()
    }

    private suspend fun push(signer: AccountSigner, transport: FeedUserListTransport) {
        while (true) {
            val (target, base) = stateLock.withStateLock { _lists.value to synced }
            if (target.sameContentAs(base?.lists ?: FeedUserLists())) return
            val plaintext = encodeFeedUserTags(target)
            check(plaintext.encodeToByteArray().size <= MAX_NIP44_PLAINTEXT_BYTES) { "リストが大きすぎます" }
            val event = signer.sign(
                content = signer.encryptToSelf(plaintext),
                kind = FEED_USER_LIST_KIND,
                tags = listOf(listOf("d", FEED_USER_LIST_D_TAG)),
                createdAt = maxOf(now() / 1_000L, (base?.createdAt ?: -1L) + 1L),
            )
            ensureActive()
            val relays = transport.writableRelays()
            check(relays.isNotEmpty()) { "書き込めるリレーがありません" }
            check(transport.publish(event, relays).isNotEmpty()) { "リレーへ送信できませんでした" }
            stateLock.withStateLock { synced = SyncedFeedUserLists(target, event.id, event.createdAt) }
            flush()
        }
    }

    private suspend fun decode(event: NostrEvent, signer: AccountSigner): FeedUserLists? {
        if (event.content.isBlank()) return FeedUserLists()
        val plaintext = decodeUnlessSignerFails { signer.decrypt(event.content, event.pubkey) } ?: return null
        return parseFeedUserTags(plaintext)
    }

    private fun NostrEvent.isNewerThan(known: SyncedFeedUserLists): Boolean =
        createdAt > known.createdAt || (createdAt == known.createdAt && id < known.eventId)

    internal companion object {
        const val EDIT_SYNC_DELAY_MS = 2_000L
        const val FOREGROUND_SYNC_INTERVAL_MS = 60_000L
        const val MAX_NIP44_PLAINTEXT_BYTES = 65_535
    }
}
