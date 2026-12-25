package com.nostr.torinos.bookmark

import com.nostr.torinos.account.AccountSigner
import com.nostr.torinos.account.SignerCapability
import com.nostr.torinos.account.decodeUnlessSignerFails
import com.nostr.torinos.emoji.isNewerThan
import com.nostr.torinos.emoji.newestOrNull
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.network.LocalSettingsStorage
import com.nostr.torinos.network.NostrRepository
import com.nostr.torinos.network.SubscriptionBehavior
import com.nostr.torinos.network.SubscriptionSession
import com.nostr.torinos.network.SubscriptionSpec
import com.nostr.torinos.util.SynchronousLock
import com.nostr.torinos.util.appLog
import com.nostr.torinos.util.TraceStopwatch
import com.nostr.torinos.util.bookmarkTraceLog
import com.nostr.torinos.util.withLock as withStateLock
import kotlin.random.Random
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** リレーから取ったブックマークのリスト。[answered] はどれかのリレーが答えたか。 */
internal data class BookmarkFetch(val events: List<NostrEvent>, val answered: Boolean)

/** kind 10003 / 30003 の取得と送信。テストでは差し替える。 */
internal interface BookmarkTransport {
    suspend fun awaitRelaysLoaded()

    /** [pubkey] の kind 10003 と kind 30003 を全部。 */
    suspend fun fetchAll(pubkey: String): BookmarkFetch

    /** 1つのリスト。 */
    suspend fun fetchList(pubkey: String, key: BookmarkListKey): BookmarkFetch
    fun writableRelays(): List<String>

    /** 受け付けたリレーの URL を返す。 */
    suspend fun publish(event: NostrEvent, relayUrls: Collection<String>): Set<String>
}

/** 端末に保存する1つのリスト。非公開の項目は復号したものを持つ（起動のたびに署名器へ頼まないため）。 */
@Serializable
internal data class StoredBookmarkList(
    val event: NostrEvent,
    val privatePlaintext: String? = null,
    val privateUnreadable: Boolean = false,
)

@Serializable
internal data class StoredBookmarks(
    val lists: List<StoredBookmarkList> = emptyList(),
    /** 項目が無くて公開か非公開か見分けられないリストのうち、非公開にしたもの（B4）。トップは空文字。 */
    val privateEmptyLists: List<String> = emptyList(),
)

internal interface BookmarkStorage {
    suspend fun load(pubkey: String): StoredBookmarks?
    suspend fun save(pubkey: String, value: StoredBookmarks)
}

enum class BookmarkOutcome { Updated, Unchanged, Failed }

/** フォルダの名前の変更・削除の結果。[total] 件のうち [succeeded] 件を書き換えた。 */
data class BookmarkBulkOutcome(val total: Int, val succeeded: Int) {
    val allSucceeded: Boolean get() = succeeded == total
}

/** ブックマークの操作の知らせ。アプリ全体のスナックバーで出す。[undo] があれば「元に戻す」を付ける。 */
data class BookmarkNotice(val accountPubkey: String, val message: String, val undo: (() -> Unit)? = null)

object BookmarkNotices {
    private val notices = MutableSharedFlow<BookmarkNotice>(extraBufferCapacity = 16)
    val results: SharedFlow<BookmarkNotice> = notices.asSharedFlow()

    fun report(notice: BookmarkNotice) {
        notices.tryEmit(notice)
    }
}

/**
 * 自分のブックマーク（NIP-51 kind 10003・30003）。docs/bookmark-design.md。
 *
 * - 書き換えは毎回そのリストの最新版をリレーから取り直して当てる。どのリレーも答えない・非公開の部分が読めないときは送らない（B7）。
 * - 表示（[lists]）は押した時点で切り替え、失敗したら戻す。取り直しから送信までは1つずつ行う。
 */
class BookmarkStore internal constructor(
    private val pubkey: String,
    private val signer: AccountSigner,
    private val scope: CoroutineScope,
    private val transport: BookmarkTransport,
    private val storage: BookmarkStorage,
    private val ensureActive: () -> Unit,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val newFolderId: () -> String = { randomFolderId() },
) {
    private val mutex = Mutex()

    /** [entries]・[pendingOps] を守る。 */
    private val stateLock = SynchronousLock()
    private val entries = linkedMapOf<BookmarkListKey, StoredBookmarkList>()
    /** 非公開にした空のリスト。表示の計算（ロックの中）からも読むので StateFlow で持つ。 */
    private val privateEmptyLists = MutableStateFlow<Set<String>>(emptySet())
    private val pendingOps = mutableListOf<PendingOp>()
    private var loaded = false
    private var lastRefreshAtMillis: Long? = null
    private var started = false

    /** 書き換え中の表示。[apply] でリストの一覧を変える。[itemKeys] は押せなくする項目。 */
    private class PendingOp(val itemKeys: Set<String>, val apply: (Map<BookmarkListKey, BookmarkList>) -> Map<BookmarkListKey, BookmarkList>) {
        /** 失敗の理由（署名器の失敗なら画面に出す）。 */
        var error: Throwable? = null
    }

    private val _lists = MutableStateFlow<List<BookmarkList>?>(null)

    /** トップとフォルダ。読み込み前は null。削除したフォルダは除く。 */
    val lists: StateFlow<List<BookmarkList>?> = _lists.asStateFlow()

    private val _membership = MutableStateFlow<Map<String, Set<BookmarkListKey>>>(emptyMap())

    /** 項目の key → 入っているリスト。ボタンの表示（B6）とタップの判定（B5）に使う。 */
    val membership: StateFlow<Map<String, Set<BookmarkListKey>>> = _membership.asStateFlow()

    private val _pendingItemKeys = MutableStateFlow<Set<String>>(emptySet())

    /** 書き換え中の項目。ボタンを押せなくする。 */
    val pendingItemKeys: StateFlow<Set<String>> = _pendingItemKeys.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    internal fun start() {
        if (started) return
        started = true
        scope.launch {
            logFailure("load") {
                val watch = TraceStopwatch()
                val stored = storage.load(pubkey)
                bookmarkTraceLog { "store.load ms=${watch.ms} lists=${stored?.lists?.size ?: "none"}" }
                stored?.let { stored ->
                    stateLock.withStateLock {
                        stored.lists.filter { it.event.pubkey == pubkey }.forEach { entries[keyOf(it.event)] = it }
                        privateEmptyLists.value = stored.privateEmptyLists.toSet()
                        loaded = true
                    }
                    publishView()
                }
            }
            val relayWait = TraceStopwatch()
            transport.awaitRelaysLoaded()
            bookmarkTraceLog { "store.relaysLoaded wait=${relayWait.ms}ms" }
            logFailure("initial fetch") { refresh() }
        }
    }

    internal fun onAppForeground() {
        val last = lastRefreshAtMillis ?: return
        if (now() - last < REFRESH_MIN_INTERVAL_MS) return
        lastRefreshAtMillis = now()
        scope.launch { logFailure("foreground fetch") { refresh() } }
    }

    /** 引っ張って更新から。 */
    fun requestRefresh() {
        scope.launch { logFailure("manual fetch") { refresh() } }
    }

    suspend fun refresh() {
        _isRefreshing.value = true
        try {
            val total = TraceStopwatch()
            mutex.withLock {
                ensureActive()
                lastRefreshAtMillis = now()
                val fetchWatch = TraceStopwatch()
                val fetched = transport.fetchAll(pubkey)
                val fetchMs = fetchWatch.ms
                ensureActive()
                var changed = false
                val acceptWatch = TraceStopwatch()
                newestPerList(fetched.events).forEach { if (accept(it)) changed = true }
                val acceptMs = acceptWatch.ms
                if (fetched.answered) stateLock.withStateLock { loaded = true }
                // 読めなかった非公開の部分は、署名器が使えるようになっていれば読み直す。
                retryUnreadable()
                publishView()
                if (changed) save()
                bookmarkTraceLog {
                    "store.refresh fetch=${fetchMs}ms events=${fetched.events.size} answered=${fetched.answered} " +
                        "accept(decrypt)=${acceptMs}ms changed=$changed total=${total.ms}ms"
                }
            }
        } finally {
            _isRefreshing.value = false
        }
    }

    /**
     * ボタンのタップ（B5、2026-12-03 改訂：リアクションに合わせる）。
     * ブックマークしていなければトップへ入れ、入っていれば（フォルダも含めて）全部から外す。
     * 押した時点で表示を切り替え、送信中にもう一度押しても無視する（`null` を返す。触覚も鳴らさない）。
     * 成功しても知らせは出さず、失敗したら表示を戻して「ブックマークの保存（解除）に失敗しました」を出す。
     * 署名器の失敗はその理由を出す。
     */
    fun tap(ref: BookmarkRef): BookmarkTapAction? {
        val action = bookmarkTapAction(_membership.value[ref.key].orEmpty())
        // 送信中の操作があれば受け付けない（リアクションの begin と同じ）。
        if (ref.key in _pendingItemKeys.value) return null
        when (action) {
            BookmarkTapAction.Add -> setMembership(ref, BookmarkListKey.Default, member = true)
            BookmarkTapAction.Remove -> removeEverywhere(ref)
        }
        return action
    }

    /** シートのチェックから。失敗したら表示を戻して知らせる。 */
    fun setMembership(ref: BookmarkRef, key: BookmarkListKey, member: Boolean) {
        val change = if (member) BookmarkChange.Add(ref) else BookmarkChange.Remove(ref.key)
        val op = itemOp(key, listOf(change))
        val total = TraceStopwatch()
        beginPending(op)
        bookmarkTraceLog { "write.begin ${if (member) "add" else "remove"} ${key.label} item=${ref.key.takeLast(8)} viewUpdated=${total.ms}ms" }
        scope.launch {
            val outcome = runPending(op) { rewriteItems(key, listOf(change)) }
            bookmarkTraceLog { "write.done ${if (member) "add" else "remove"} ${key.label} outcome=$outcome total=${total.ms}ms" }
            if (outcome == BookmarkOutcome.Failed) reportFailure(op.error, if (member) SAVE_FAILED else REMOVE_FAILED)
        }
    }

    /** [ref] をすべてのリストから外す。 */
    fun removeEverywhere(ref: BookmarkRef) {
        val keys = _membership.value[ref.key].orEmpty()
        if (keys.isEmpty()) return
        val change = BookmarkChange.Remove(ref.key)
        val ops = keys.map { it to itemOp(it, listOf(change)) }
        val total = TraceStopwatch()
        // 全部のリストから同時に消えて見えるよう、送る前にまとめて表示を変える。
        ops.forEach { beginPending(it.second) }
        bookmarkTraceLog { "write.begin remove lists=${keys.size} item=${ref.key.takeLast(8)} viewUpdated=${total.ms}ms" }
        scope.launch {
            var error: Throwable? = null
            var failed = false
            ops.forEach { (key, op) ->
                if (runPending(op) { rewriteItems(key, listOf(change)) } == BookmarkOutcome.Failed) {
                    failed = true
                    error = error ?: op.error
                }
            }
            bookmarkTraceLog { "write.done remove lists=${keys.size} failed=$failed total=${total.ms}ms" }
            if (failed) reportFailure(error, REMOVE_FAILED)
        }
    }

    suspend fun change(key: BookmarkListKey, change: BookmarkChange): BookmarkOutcome =
        changeAll(key, listOf(change))

    /** [key] のリストに [changes] をまとめて当て、1回で送る。 */
    internal suspend fun changeAll(key: BookmarkListKey, changes: List<BookmarkChange>): BookmarkOutcome {
        val op = itemOp(key, changes)
        beginPending(op)
        return runPending(op) { rewriteItems(key, changes) }
    }

    private fun itemOp(key: BookmarkListKey, changes: List<BookmarkChange>): PendingOp {
        val itemKeys = changes.map { change ->
            when (change) {
                is BookmarkChange.Add -> change.ref.key
                is BookmarkChange.Remove -> change.key
            }
        }.toSet()
        return PendingOp(itemKeys) { lists -> lists.updated(key, pubkey) { it?.applyAll(changes, toPrivate = isPrivateTarget(it)) } }
    }

    private suspend fun rewriteItems(key: BookmarkListKey, changes: List<BookmarkChange>): BookmarkOutcome =
        rewrite(key) { base -> base.applyAll(changes, toPrivate = isPrivateTarget(base)) }

    /**
     * 新しいフォルダを作る。[initial] があればその場で入れる（シートの「新しいフォルダ」）。
     * 作れたフォルダの key を返す。名前が使えない・深すぎる・送れなかったときは null。
     */
    suspend fun createFolder(path: List<String>, initial: BookmarkRef? = null): BookmarkListKey? {
        if (path.isEmpty() || path.size > MAX_FOLDER_DEPTH || !path.all(::isValidFolderName)) return null
        val key = BookmarkListKey.folder(newFolderId())
        val list = emptyBookmarkList(pubkey, key, path.map { it.trim() }).let { empty ->
            initial?.let { empty.copy(publicItems = listOf(it)) } ?: empty
        }
        val outcome = withPending(PendingOp(setOfNotNull(initial?.key)) { lists -> lists + (key to list) }) {
            mutex.withLock {
                ensureActive()
                if (publishList(list, previous = null)) BookmarkOutcome.Updated else BookmarkOutcome.Failed
            }
        }
        if (outcome == BookmarkOutcome.Failed) report("フォルダを作れませんでした")
        return key.takeIf { outcome == BookmarkOutcome.Updated }
    }

    /**
     * フォルダ [path] の名前・場所を [newPath] に変える。子孫のフォルダも書き換える（案 A）。
     * 変えた後の深さが上限を超えるとき、名前が使えないときは何もせず null。
     */
    suspend fun renameFolder(path: List<String>, newPath: List<String>): BookmarkBulkOutcome? {
        if (newPath.isEmpty() || !newPath.all(::isValidFolderName) || path == newPath) return null
        val node = bookmarkFolderTree(_lists.value.orEmpty()).find(path) ?: return null
        val targets = node.allLists
        if (targets.any { newPath.size + it.path.size - path.size > MAX_FOLDER_DEPTH }) return null
        // 自分の子孫へは移せない。
        if (newPath.size > path.size && newPath.take(path.size) == path) return null
        var succeeded = 0
        targets.forEach { list ->
            val moved = newPath + list.path.drop(path.size)
            val outcome = withPending(PendingOp(emptySet()) { lists -> lists.updated(list.key, pubkey) { it?.copy(path = moved) } }) {
                rewrite(list.key) { base -> base.copy(path = moved).takeIf { base.path != moved } }
            }
            if (outcome != BookmarkOutcome.Failed) succeeded++
        }
        return BookmarkBulkOutcome(targets.size, succeeded)
    }

    /**
     * フォルダ [path] と子孫を削除する。[moveItemsTo] があれば、先に中身をそこへ移す。
     * 移せなかったときは削除しない（中身を失わないため）。
     */
    suspend fun deleteFolder(path: List<String>, moveItemsTo: BookmarkListKey?): BookmarkBulkOutcome? {
        val node = bookmarkFolderTree(_lists.value.orEmpty()).find(path) ?: return null
        val targets = node.allLists
        if (moveItemsTo != null) {
            if (targets.any { it.key == moveItemsTo }) return null
            val items = targets.flatMap { it.publicItems + it.privateItems }.distinctBy { it.key }
            if (items.isNotEmpty() && changeAll(moveItemsTo, items.map { BookmarkChange.Add(it) }) == BookmarkOutcome.Failed) {
                return BookmarkBulkOutcome(targets.size, 0)
            }
        }
        var succeeded = 0
        targets.forEach { list ->
            val outcome = withPending(PendingOp(emptySet()) { lists -> lists - list.key }) {
                mutex.withLock { deleteList(list) }
            }
            if (outcome != BookmarkOutcome.Failed) succeeded++
        }
        return BookmarkBulkOutcome(targets.size, succeeded)
    }

    /** [key] の項目を、まとめて公開か非公開へ移す（B4）。 */
    suspend fun setPrivate(key: BookmarkListKey, private: Boolean): BookmarkOutcome {
        if (private && SignerCapability.Nip44 !in signer.capabilities) return BookmarkOutcome.Failed
        val outcome = withPending(PendingOp(emptySet()) { lists -> lists.updated(key, pubkey) { it?.movedTo(private) } }) {
            rewrite(key) { base -> base.movedTo(private).takeIf { it != base } }
        }
        if (outcome != BookmarkOutcome.Failed) {
            privateEmptyLists.value = if (private) privateEmptyLists.value + key.storageId else privateEmptyLists.value - key.storageId
            publishView()
            save()
        }
        return outcome
    }

    /** 公開・非公開の表示（空のリストは端末の設定で決める）。 */
    fun isPrivate(list: BookmarkList): Boolean = isPrivateTarget(list)

    private fun isPrivateTarget(list: BookmarkList): Boolean = when {
        list.publicItems.isNotEmpty() -> false
        list.privateItems.isNotEmpty() -> true
        else -> list.key.storageId in privateEmptyLists.value
    }

    // ---- 書き換えの共通部分 ----

    private suspend fun withPending(op: PendingOp, block: suspend () -> BookmarkOutcome): BookmarkOutcome {
        beginPending(op)
        return runPending(op, block)
    }

    /** 表示を先に切り替える（楽観的な更新）。 */
    private fun beginPending(op: PendingOp) {
        stateLock.withStateLock { pendingOps += op }
        publishView()
    }

    /** [beginPending] した操作を実行し、終わったら表示の上書きを外す（失敗なら元の表示に戻る）。 */
    private suspend fun runPending(op: PendingOp, block: suspend () -> BookmarkOutcome): BookmarkOutcome {
        try {
            return block()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            appLog("[BookmarkStore] change failed: ${error.message}")
            op.error = error
            return BookmarkOutcome.Failed
        } finally {
            stateLock.withStateLock { pendingOps -= op }
            publishView()
        }
    }

    /** 最新版を取り直して [transform] を当て、送る。[transform] が null を返せば変わらない。 */
    private suspend fun rewrite(key: BookmarkListKey, transform: (BookmarkList) -> BookmarkList?): BookmarkOutcome {
        val queued = TraceStopwatch()
        return mutex.withLock {
            bookmarkTraceLog { "write.lock ${key.label} wait=${queued.ms}ms" }
            rewriteLocked(key, transform)
        }
    }

    private suspend fun rewriteLocked(key: BookmarkListKey, transform: (BookmarkList) -> BookmarkList?): BookmarkOutcome {
        ensureActive()
        val fetchWatch = TraceStopwatch()
        val fetched = transport.fetchList(pubkey, key)
        bookmarkTraceLog { "write.fetchLatest ${key.label} ms=${fetchWatch.ms} answered=${fetched.answered} events=${fetched.events.size}" }
        if (!fetched.answered) return BookmarkOutcome.Failed
        fetched.events.filter { keyOf(it) == key }.newestOrNull()?.let { accept(it) }
        val previous = stateLock.withStateLock { entries[key] }
        val base = previous?.let(::parse) ?: when {
            key == BookmarkListKey.Default -> emptyBookmarkList(pubkey, key)
            else -> return BookmarkOutcome.Failed // どこにも無いフォルダ（ほかの端末で削除された）
        }
        if (base.privateUnreadable) return BookmarkOutcome.Failed
        if (!base.isDefault && base.isDeletedFolder) return BookmarkOutcome.Failed
        val updated = transform(base) ?: return BookmarkOutcome.Unchanged
        return if (publishList(updated, previous)) BookmarkOutcome.Updated else BookmarkOutcome.Failed
    }

    /** 署名して送り、受け付けられたら手元に入れて保存する。mutex の中で呼ぶ。 */
    private suspend fun publishList(list: BookmarkList, previous: StoredBookmarkList?): Boolean {
        val privateTags = bookmarkPrivateTags(list)
        val previousPrivate = previous?.let { bookmarkPrivateTags(parse(it)) }
        val plaintext = privateTags.takeIf { it.isNotEmpty() }?.let(::encodePrivateTags)
        val encryptWatch = TraceStopwatch()
        val reused = previous != null && previousPrivate == privateTags
        val content = when {
            reused -> previous!!.event.content
            plaintext == null -> ""
            else -> signer.encryptToSelf(plaintext)
        }
        val encryptMs = encryptWatch.ms
        val signWatch = TraceStopwatch()
        val event = signer.sign(
            content = content,
            kind = list.key.kind,
            tags = bookmarkPublicTags(list),
            createdAt = maxOf(now() / 1_000L, (previous?.event?.createdAt ?: -1L) + 1L),
        )
        val signMs = signWatch.ms
        val sendWatch = TraceStopwatch()
        val sent = send(event)
        val sendMs = sendWatch.ms
        val saveWatch = TraceStopwatch()
        if (sent) {
            stateLock.withStateLock { entries[list.key] = StoredBookmarkList(event, plaintext) }
            save()
        }
        bookmarkTraceLog {
            "write.publish ${list.key.label} items=${list.publicItems.size}+${list.privateItems.size} " +
                "encrypt=${if (reused) "reused" else "${encryptMs}ms"} sign=${signMs}ms send=${sendMs}ms(ok=$sent) save=${saveWatch.ms}ms tags=${event.tags.size}"
        }
        return sent
    }

    /** 中身を空にしたフォルダと kind 5 を送る（B: フォルダの削除）。 */
    private suspend fun deleteList(list: BookmarkList): BookmarkOutcome {
        ensureActive()
        val previous = stateLock.withStateLock { entries[list.key] }
        val d = list.key.d ?: return BookmarkOutcome.Failed
        val emptied = signer.sign(
            content = "",
            kind = KIND_BOOKMARK_SETS,
            tags = listOf(listOf("d", d)),
            createdAt = maxOf(now() / 1_000L, (previous?.event?.createdAt ?: -1L) + 1L),
        )
        if (!send(emptied)) return BookmarkOutcome.Failed
        stateLock.withStateLock { entries[list.key] = StoredBookmarkList(emptied) }
        save()
        val deletion = signer.sign(
            content = "",
            kind = 5,
            tags = listOf(listOf("a", "$KIND_BOOKMARK_SETS:$pubkey:$d"), listOf("k", KIND_BOOKMARK_SETS.toString())),
        )
        // kind 5 は届かなくても、空のリストで消えて見えるので失敗にしない。
        runCatching { send(deletion) }
        return BookmarkOutcome.Updated
    }

    private suspend fun send(event: NostrEvent): Boolean {
        val targets = transport.writableRelays()
        if (targets.isEmpty()) return false
        val succeeded = transport.publish(event, targets)
        bookmarkTraceLog { "write.send kind=${event.kind} accepted=${succeeded.size}/${targets.size}" }
        ensureActive()
        return succeeded.isNotEmpty()
    }

    /** 手元より新しければ受け入れる（非公開の部分を復号する）。 */
    private suspend fun accept(event: NostrEvent): Boolean {
        if (event.pubkey != pubkey) return false
        val key = keyOf(event)
        val current = stateLock.withStateLock { entries[key] }
        if (current != null && (current.event.id == event.id || !event.isNewerThan(current.event))) return false
        val stored = decrypt(event)
        return stateLock.withStateLock {
            val latest = entries[key]
            if (latest != null && (latest.event.id == event.id || !event.isNewerThan(latest.event))) {
                false
            } else {
                entries[key] = stored
                true
            }
        }
    }

    private suspend fun retryUnreadable() {
        val unreadable = stateLock.withStateLock { entries.values.filter { it.privateUnreadable } }
        unreadable.forEach { entry ->
            val retried = decrypt(entry.event)
            if (!retried.privateUnreadable) {
                stateLock.withStateLock { if (entries[keyOf(entry.event)]?.event?.id == entry.event.id) entries[keyOf(entry.event)] = retried }
            }
        }
    }

    private suspend fun decrypt(event: NostrEvent): StoredBookmarkList {
        if (event.content.isBlank()) return StoredBookmarkList(event)
        val plaintext = try {
            decodeUnlessSignerFails {
                // 古いクライアントは NIP-04 で暗号化している。
                if ("?iv=" in event.content) signer.nip04Decrypt(event.content, pubkey) else signer.decrypt(event.content, pubkey)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            appLog("[BookmarkStore] decrypt deferred: ${error.message}")
            null
        }
        return StoredBookmarkList(event, plaintext, privateUnreadable = plaintext == null || decodePrivateTags(plaintext) == null)
    }

    private fun parse(stored: StoredBookmarkList): BookmarkList =
        parseBookmarkList(stored.event, stored.privatePlaintext, stored.privateUnreadable)

    private fun publishView() {
        val view = stateLock.withStateLock {
            if (!loaded && entries.isEmpty() && pendingOps.isEmpty()) return
            val base: Map<BookmarkListKey, BookmarkList> = entries.mapValues { parse(it.value) }
            val applied = pendingOps.fold(base) { lists, op -> op.apply(lists) }
            _pendingItemKeys.value = pendingOps.flatMap { it.itemKeys }.toSet()
            applied.values.filterNot { it.isDeletedFolder }
        }
        _lists.value = view
        _membership.value = buildMap<String, MutableSet<BookmarkListKey>> {
            view.forEach { list -> list.itemsNewestFirst.forEach { getOrPut(it.key) { mutableSetOf() } += list.key } }
        }
    }

    private suspend fun save() {
        val snapshot = stateLock.withStateLock { StoredBookmarks(entries.values.toList(), privateEmptyLists.value.toList()) }
        logFailure("save") { storage.save(pubkey, snapshot) }
    }

    /** 画面から、ブックマークの操作の結果を知らせる。 */
    fun notify(message: String) = report(message)

    /** 失敗の知らせ。署名器の失敗（拒否・応答なしなど）はその理由をそのまま出す（リアクションと同じ）。 */
    private fun reportFailure(error: Throwable?, fallback: String) {
        report((error as? com.nostr.torinos.account.SignerException)?.message ?: fallback)
    }

    private fun report(message: String, undo: (() -> Unit)? = null) {
        BookmarkNotices.report(BookmarkNotice(pubkey, message, undo))
    }

    private suspend fun logFailure(label: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            appLog("[BookmarkStore] $label failed: ${error.message}")
        }
    }

    internal companion object {
        const val FETCH_TIMEOUT_MS = 8_000L
        const val REFRESH_MIN_INTERVAL_MS = 60_000L
        const val SAVE_FAILED = "ブックマークの保存に失敗しました"
        const val REMOVE_FAILED = "ブックマークの解除に失敗しました"
    }
}

private val BookmarkListKey.storageId: String get() = d.orEmpty()

internal fun keyOf(event: NostrEvent): BookmarkListKey =
    if (event.kind == KIND_BOOKMARK_SETS) {
        BookmarkListKey.folder(event.tags.firstOrNull { it.firstOrNull() == "d" }?.getOrNull(1).orEmpty())
    } else {
        BookmarkListKey(event.kind, null)
    }

/** リストごとに最も新しいものだけ。 */
internal fun newestPerList(events: List<NostrEvent>): List<NostrEvent> =
    events.groupBy(::keyOf).values.mapNotNull { it.newestOrNull() }

private fun Map<BookmarkListKey, BookmarkList>.updated(
    key: BookmarkListKey,
    pubkey: String,
    transform: (BookmarkList?) -> BookmarkList?,
): Map<BookmarkListKey, BookmarkList> {
    val current = this[key] ?: if (key == BookmarkListKey.Default) emptyBookmarkList(pubkey, key) else null
    val next = transform(current) ?: return this
    return this + (key to next)
}

private fun BookmarkList.applyAll(changes: List<BookmarkChange>, toPrivate: Boolean): BookmarkList? {
    var changed = false
    val result = changes.fold(this) { list, change ->
        list.applyChange(change, toPrivate)?.also { changed = true } ?: list
    }
    return result.takeIf { changed }
}

private fun BookmarkList.movedTo(private: Boolean): BookmarkList {
    val all = (publicItems + privateItems).distinctBy { it.key }
    return if (private) copy(publicItems = emptyList(), privateItems = all) else copy(publicItems = all, privateItems = emptyList())
}

private fun randomFolderId(): String = Random.nextBytes(8).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

/** NostrRepository を使う実装。 */
internal class NostrBookmarkTransport(
    private val sessionId: String,
    private val relaysLoaded: suspend () -> Unit,
    private val writableRelayUrls: () -> List<String>,
    private val open: suspend (SubscriptionSpec) -> SubscriptionSession = { NostrRepository.openSubscription(it) },
) : BookmarkTransport {
    private var generation = 0L

    override suspend fun awaitRelaysLoaded() = relaysLoaded()

    override suspend fun fetchAll(pubkey: String): BookmarkFetch =
        fetch(NostrFilter(kinds = listOf(KIND_BOOKMARKS, KIND_BOOKMARK_SETS), authors = listOf(pubkey)), pubkey)

    override suspend fun fetchList(pubkey: String, key: BookmarkListKey): BookmarkFetch =
        fetch(
            NostrFilter(
                kinds = listOf(key.kind),
                authors = listOf(pubkey),
                dTags = key.d?.let(::listOf),
                limit = 1,
            ),
            pubkey,
        )

    /**
     * 応答しないリレーを待たない（2026-12-03、実機で取り直しが毎回 8 秒の時間切れまで待っていた）。
     * 答えたリレーの最後の EOSE から [SETTLE_AFTER_EOSE_MS] 待って打ち切る。遅いリレーにだけある新しい版は
     * 取りこぼしうるが、手元の版より古いものは受け入れない（[BookmarkStore.accept]）ので、手元の内容は戻らない。
     */
    private suspend fun fetch(filter: NostrFilter, pubkey: String): BookmarkFetch {
        val result = com.nostr.torinos.network.fetchFiniteEvents(
            spec = SubscriptionSpec(
                id = "bookmarks-${sessionId.takeLast(12)}-${generation++}",
                filters = listOf(filter),
                behavior = SubscriptionBehavior.Fetch(BookmarkStore.FETCH_TIMEOUT_MS),
            ),
            open = open,
            settleAfterEoseMillis = SETTLE_AFTER_EOSE_MS,
        )
        val events = result.events.filter { it.pubkey == pubkey && (it.kind == KIND_BOOKMARKS || it.kind == KIND_BOOKMARK_SETS) }
        val answered = events.isNotEmpty() ||
            result.relays.values.any { it.outcome == com.nostr.torinos.network.RelayOutcome.Eose }
        return BookmarkFetch(events, answered)
    }

    override fun writableRelays(): List<String> = writableRelayUrls()

    /**
     * 最初の1リレーが受け付けた時点で戻る（リアクションの送信と同じ）。残りのリレーへは裏で送り続ける。
     * 全リレーを待つと、接続できないリレーの時間切れ（10 秒）まで完了しない。
     */
    override suspend fun publish(event: NostrEvent, relayUrls: Collection<String>): Set<String> =
        NostrRepository.publishToRelaysUntilFirstSuccess(
            event = event,
            relayUrls = relayUrls,
            onAllCompleted = { all ->
                com.nostr.torinos.util.bookmarkTraceLog {
                    "write.send.allRelays kind=${event.kind} accepted=${all.succeededRelays.size}/${relayUrls.size} failed=${all.failedRelays.keys}"
                }
            },
        ).succeededRelays

    private companion object {
        const val SETTLE_AFTER_EOSE_MS = 1_000L
    }
}

/** 端末の設定に JSON で保存する実装。 */
internal object LocalBookmarkStorage : BookmarkStorage {
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun load(pubkey: String): StoredBookmarks? =
        LocalSettingsStorage.getString(key(pubkey))?.let { saved ->
            runCatching { json.decodeFromString(StoredBookmarks.serializer(), saved) }.getOrNull()
        }

    override suspend fun save(pubkey: String, value: StoredBookmarks) {
        LocalSettingsStorage.putString(key(pubkey), json.encodeToString(StoredBookmarks.serializer(), value))
    }

    private fun key(pubkey: String) = "bookmarks_v1_$pubkey"
}

/** ログ用の短い名前。 */
private val BookmarkListKey.label: String get() = d?.let { "folder:${it.take(8)}" } ?: "top"
