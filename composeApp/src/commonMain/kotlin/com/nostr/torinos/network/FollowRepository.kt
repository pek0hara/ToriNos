package com.nostr.torinos.network

import com.nostr.torinos.account.AccountSession
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.util.StartupTrace
import com.nostr.torinos.util.logException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.time.Clock

/**
 * 自分のフォローリスト（kind:3）を管理するリポジトリ。
 * AccountSession ごとに生成され、セッション終了時に購読と処理を破棄する。
 */
class FollowRepository internal constructor(
    private val accountSession: AccountSession,
    private val scope: CoroutineScope,
) {

    private val _followedPubkeys = MutableStateFlow<Set<String>>(emptySet())
    val followedPubkeys: StateFlow<Set<String>> = _followedPubkeys.asStateFlow()

    /** ロード完了したか（null=未ロード、false=ロード中、true=完了） */
    private val _loaded = MutableStateFlow(false)
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()

    private var ownPubkey: String? = null
    private var latestFollowEvent: NostrEvent? = null

    /** 全リレーが EOSE を返し、kind:3 がまだ無いと確かめられた（初めてのフォローで空から作ってよい） */
    private var followListAbsenceConfirmed = false
    private var loadGeneration = 0L
    private var loadJob: Job? = null
    private var started = false
    private val updateMutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    internal fun start() {
        if (started) return
        started = true
        restartLoad(reset = true)
    }

    /** アカウント切り替え時に呼ぶ。フォローリストをリセットして新アカウントのリストを再取得する。 */
    fun reload() {
        if (!started) return
        restartLoad(reset = true)
    }

    /** 手動更新時に呼ぶ。既存のフォローリスト表示は残したままバックグラウンドで再取得する。 */
    fun refresh() {
        if (!started) return
        restartLoad(reset = false)
    }

    private fun restartLoad(reset: Boolean) {
        val previousSubId = subscriptionId(loadGeneration)
        loadGeneration++
        if (reset) {
            _loaded.value = false
            ownPubkey = accountSession.pubkey
            latestFollowEvent = null
            followListAbsenceConfirmed = false
            _followedPubkeys.value = emptySet()
        }
        loadJob?.cancel()
        NostrRepository.close(previousSubId)
        loadJob = startLoadJob()
    }

    private fun startLoadJob(): Job {
        val generation = loadGeneration
        val session = accountSession
        return scope.launch {
            try {
                load(generation, session)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logException("FollowRepository", e, "reload() failed")
            }
        }
    }

    private fun subscriptionId(generation: Long): String =
        "follow-list-${accountSession.sessionId.takeLast(16)}-$generation"

    private suspend fun load(generation: Long, session: AccountSession) {
        val pk = session.pubkey
        if (generation != loadGeneration) return
        ownPubkey = pk
        val subId = subscriptionId(generation)

        // EOSE を待ってから最新の kind:3 を採用する
        val cached = loadFollowCache(pk)
        var latestEvent = cached?.event?.takeIf { it.kind == 3 && it.pubkey == pk }
        var latestCreatedAt = latestEvent?.createdAt ?: cached?.createdAt ?: 0L
        var latestFollows = latestEvent?.followedPubkeys() ?: cached?.pubkeys?.toSet() ?: emptySet()
        var receivedFollowEvent = false

        if (cached != null && generation == loadGeneration) {
            latestFollowEvent = latestEvent
            StartupTrace.mark("follow.cache") { "follows=${latestFollows.size}" }
            _followedPubkeys.value = latestFollows
            _loaded.value = true
        }

        val query = queryFollowList(pk, subId) { event ->
            if (event.isNewerThan(latestEvent, latestCreatedAt)) {
                latestEvent = event
                latestCreatedAt = event.createdAt
                latestFollows = event.followedPubkeys()
                receivedFollowEvent = true
                StartupTrace.mark("follow.relayEvent") { "follows=${latestFollows.size}" }
                publishLoadedFollows(
                    follows = latestFollows,
                    event = event,
                    generation = generation,
                    persist = true,
                )
            }
        }
        StartupTrace.mark("follow.settled") {
            "eose=${query.endedRelayUrls.size}/${query.targetRelayUrls.size} follows=${latestFollows.size}"
        }
        if (generation == loadGeneration) {
            followListAbsenceConfirmed = resolveFollowListBase(
                accountPubkey = pk,
                loadedEvent = latestEvent,
                knownFollows = latestFollows,
                targetRelayUrls = query.targetRelayUrls,
                storedEndRelayUrls = query.storedEndRelayUrls,
            ) == FollowListBase.ConfirmedEmpty
        }
        // タイムアウトを含め、初回取得の試行が終わったら表示上のロードは完了させる。
        // 表示用の空状態だけでは latestFollowEvent が設定されないため、
        // kind:3 未取得のまま（全リレーで無いと確かめられた場合を除き）フォロー更新を公開することはない。
        publishLoadedFollows(
            follows = latestFollows,
            event = latestEvent,
            generation = generation,
            persist = receivedFollowEvent,
        )
    }

    private class FollowListQuery(
        val targetRelayUrls: Set<String>,
        /** EOSE または CLOSED を返したリレー */
        val endedRelayUrls: Set<String>,
        /** EOSE を返したリレー（保存済みイベントを返し終えた） */
        val storedEndRelayUrls: Set<String>,
    )

    /**
     * 自分の kind:3 を購読し、全リレーの応答か時間切れまで待つ。
     * 受け取った kind:3 は [onEvent] に渡す。
     */
    private suspend fun queryFollowList(
        pk: String,
        subId: String,
        onEvent: suspend (NostrEvent) -> Unit,
    ): FollowListQuery = coroutineScope {
        val target = ownFollowListRelayTarget()
        val targetRelayUrls = NostrRepository.targetRelayUrls(target)
        val endedRelayUrls = mutableSetOf<String>()
        val storedEndRelayUrls = mutableSetOf<String>()
        val allEnded = CompletableDeferred<Unit>()
        // coroutineScope の子として動かし、呼び出し元のキャンセルに連動させる。
        val eventJob = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                NostrRepository.events(subId).collect { event ->
                    if (event.kind == 3 && event.pubkey == pk) onEvent(event)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logException("FollowRepository", e, "events collector failed")
            }
        }
        val storedEndJob = launch(start = CoroutineStart.UNDISPATCHED) {
            NostrRepository.endOfStoredEventsRelays(subId).collect { storedEndRelayUrls.add(it) }
        }
        val endJob = launch(start = CoroutineStart.UNDISPATCHED) {
            NostrRepository.eoseRelays(subId).collect { relayUrl ->
                endedRelayUrls.add(relayUrl)
                if (targetRelayUrls.isEmpty() || endedRelayUrls.containsAll(targetRelayUrls)) {
                    allEnded.complete(Unit)
                }
            }
        }
        try {
            NostrRepository.subscribe(
                subId,
                NostrFilter(kinds = listOf(3), authors = listOf(pk), limit = 1),
                target,
            )
            withTimeoutOrNull(FOLLOW_LIST_EOSE_TIMEOUT_MS) { allEnded.await() }
        } finally {
            endJob.cancel()
            storedEndJob.cancel()
            eventJob.cancel()
            NostrRepository.close(subId)
        }
        FollowListQuery(
            targetRelayUrls = targetRelayUrls,
            endedRelayUrls = endedRelayUrls.toSet(),
            storedEndRelayUrls = storedEndRelayUrls.toSet(),
        )
    }

    /**
     * 読み込み済みの kind:3 が無いとき、操作時に一度だけ読み直して更新の元を決める。
     * 起動直後の取得が時間切れだった場合などに、ここで見つかれば既存のリストを使う。
     */
    private suspend fun recheckFollowListBase(generation: Long, accountPubkey: String): FollowListBase {
        var found: NostrEvent? = null
        val query = queryFollowList(accountPubkey, "follow-recheck-${accountSession.sessionId.takeLast(16)}-$generation") { event ->
            if (event.isNewerThan(found)) found = event
        }
        val base = resolveFollowListBase(
            accountPubkey = accountPubkey,
            loadedEvent = found,
            knownFollows = _followedPubkeys.value,
            targetRelayUrls = query.targetRelayUrls,
            storedEndRelayUrls = query.storedEndRelayUrls,
        )
        if (generation == loadGeneration) {
            when (base) {
                is FollowListBase.Existing -> {
                    latestFollowEvent = base.event
                    _followedPubkeys.value = base.event.followedPubkeys()
                    saveFollowCache(accountPubkey, base.event)
                }
                FollowListBase.ConfirmedEmpty -> followListAbsenceConfirmed = true
                FollowListBase.Unknown -> Unit
            }
        }
        return base
    }

    fun isFollowing(pubkey: String): Boolean = _followedPubkeys.value.contains(pubkey)

    /** 読み込み済み（または自分で送った）kind:3。フォロー更新の元になる。 */
    internal val loadedFollowListEvent: NostrEvent? get() = latestFollowEvent

    internal suspend fun latestFollowListEvent(): NostrEvent? {
        latestFollowEvent?.let { return it }
        val pubkey = ownPubkey ?: return null
        return loadFollowCache(pubkey)?.event
            ?.takeIf { it.kind == 3 && it.pubkey == pubkey }
            ?.also { latestFollowEvent = it }
    }

    /** Damus と同様に、新規アカウント作成時だけ空の kind:3 を初期化する。 */
    suspend fun initializeNewAccountFollowList(): Result<Unit> {
        val signer = accountSession.signer
        val event = signer.sign(
            content = "",
            kind = 3,
            tags = emptyList(),
        )

        // 通信に失敗しても、新規生成した鍵の正当な初期イベントは端末に残す。
        saveFollowCache(event.pubkey, event)
        // 起動時の読み込みはこれより先に「kind:3 無し」で終わっていることが多い。
        // 手元の状態にも反映し、再起動を待たずに最初のフォローの元として使えるようにする。
        updateMutex.withLock {
            if (event.pubkey == accountSession.pubkey && event.isNewerThan(latestFollowEvent)) {
                latestFollowEvent = event
                _followedPubkeys.value = event.followedPubkeys()
            }
        }
        return runCatching {
            NostrRepository.publishUntilFirstSuccess(event)
        }
    }

    /**
     * @param allowStartingNewList 既存の一覧を確かめられないとき、空から作ってよいとユーザーが答えた。
     *   確かめられない場合は [FollowListNotFoundException] で失敗する。
     */
    suspend fun follow(pubkey: String, allowStartingNewList: Boolean = false): Result<Unit> =
        updateFollowList(allowStartingNewList) { event ->
            editFollowEvent(event, pubkey, shouldFollow = true)
        }

    suspend fun unfollow(pubkey: String): Result<Unit> = updateFollowList(allowStartingNewList = false) { event ->
        editFollowEvent(event, pubkey, shouldFollow = false)
    }

    private suspend fun updateFollowList(
        allowStartingNewList: Boolean,
        transform: (NostrEvent) -> FollowEventEdit?,
    ): Result<Unit> {
        // プロフィール画面が閉じられても更新を完了させる。
        val completion = CompletableDeferred<Result<Unit>>()
        scope.launch {
            completion.complete(performFollowListUpdate(allowStartingNewList, transform))
        }
        return completion.await()
    }

    private suspend fun performFollowListUpdate(
        allowStartingNewList: Boolean,
        transform: (NostrEvent) -> FollowEventEdit?,
    ): Result<Unit> = updateMutex.withLock {
        val generation = loadGeneration
        val session = accountSession
        val accountPubkey = ownPubkey
        if (!_loaded.value || accountPubkey == null) {
            return@withLock Result.failure(Exception("フォロー一覧の読み込みが完了していません"))
        }

        runCatching {
            // Damus と同様に、操作時は読み込み済みの kind:3 を直接編集する。
            // 操作ごとの EOSE 待ちは行わない。
            val targetRelayUrls = NostrRepository.targetRelayUrls(RelayTarget.AllEnabled)
            check(targetRelayUrls.isNotEmpty()) { "有効なリレーがありません" }
            val loaded = latestFollowEvent?.takeIf { it.kind == 3 && it.pubkey == accountPubkey }
            val base = when {
                loaded != null -> FollowListBase.Existing(loaded)
                followListAbsenceConfirmed && _followedPubkeys.value.isEmpty() -> FollowListBase.ConfirmedEmpty
                else -> recheckFollowListBase(generation, accountPubkey)
            }
            // 既存の kind:3 を見ずに空から作ると、他のクライアントで作ったフォローを消してしまう。
            val existingEvent = followEditBaseEvent(
                accountPubkey = accountPubkey,
                base = base,
                allowStartingNewList = allowStartingNewList,
                knownFollows = _followedPubkeys.value,
            )

            val edit = transform(existingEvent) ?: return@runCatching
            val newSet = edit.tags.followedPubkeys()
            val createdAt = Clock.System.now().epochSeconds.coerceAtLeast(existingEvent.createdAt + 1L)
            val event = session.signer.sign(
                content = edit.content,
                kind = 3,
                tags = edit.tags,
                createdAt = createdAt,
            )

            check(
                generation == loadGeneration &&
                    _loaded.value &&
                    accountSession.sessionId == session.sessionId &&
                    event.pubkey == accountPubkey
            ) { "アカウントが切り替わったためフォロー更新を中止しました" }

            // 1リレーに送信できた時点で操作を完了し、残りはバックグラウンドで継続する。
            val publishResult = NostrRepository.publishToRelaysUntilFirstSuccess(event, targetRelayUrls)
            check(publishResult.succeededRelays.isNotEmpty()) {
                "フォロー更新の送信に失敗しました"
            }
            if (generation == loadGeneration) {
                latestFollowEvent = event
                _followedPubkeys.value = newSet
                saveFollowCache(accountPubkey, event)
            }
        }
    }

    private suspend fun publishLoadedFollows(
        follows: Set<String>,
        event: NostrEvent?,
        generation: Long,
        persist: Boolean,
    ) {
        if (generation != loadGeneration) return
        if (event != null) latestFollowEvent = event
        _followedPubkeys.value = follows
        _loaded.value = true
        if (persist && event != null) {
            ownPubkey?.let { saveFollowCache(it, event) }
        }
    }

    private suspend fun loadFollowCache(pubkey: String): FollowCache? =
        runCatching {
            LocalSettingsStorage.getString(cacheKey(pubkey))
                ?.let { json.decodeFromString<FollowCache>(it) }
        }.getOrNull()

    private suspend fun saveFollowCache(pubkey: String, event: NostrEvent) {
        runCatching {
            val cache = FollowCache(
                createdAt = event.createdAt.takeIf { it > 0 } ?: Clock.System.now().epochSeconds,
                pubkeys = event.followedPubkeys().sorted(),
                event = event,
            )
            LocalSettingsStorage.putString(cacheKey(pubkey), json.encodeToString(cache))
        }.onFailure { e ->
            logException("FollowRepository", e, "saveFollowCache() failed")
        }
    }

    private fun cacheKey(pubkey: String): String = "$FOLLOW_CACHE_KEY_PREFIX$pubkey"

    internal fun close() {
        started = false
        loadGeneration++
        loadJob?.cancel()
        NostrRepository.close(subscriptionId(loadGeneration - 1))
        loadJob = null
    }

    @Serializable
    private data class FollowCache(
        val createdAt: Long = 0L,
        val pubkeys: List<String> = emptyList(),
        val event: NostrEvent? = null,
    )

    private val FOLLOW_CACHE_KEY_PREFIX = "follow_list_cache_"
    private val FOLLOW_LIST_EOSE_TIMEOUT_MS = 10_000L
}
