package com.nostr.torinos.ui.notification

import com.nostr.torinos.util.refactorTraceLog
import com.nostr.torinos.network.collectRecovering

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.network.FiniteFetchResult
import com.nostr.torinos.network.NostrRepository
import com.nostr.torinos.network.RelayTarget
import com.nostr.torinos.network.SubscriptionBehavior
import com.nostr.torinos.network.SubscriptionSession
import com.nostr.torinos.network.SubscriptionSignal
import com.nostr.torinos.network.SubscriptionSpec
import com.nostr.torinos.network.fetchFiniteEvents
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class NotificationSyncResult(
    val activity: FiniteFetchResult,
    val follows: FiniteFetchResult,
) {
    /**
     * 応答したリレーが1つでもあれば、取れた分でフォロワー基準と同期位置を進める。
     * 落ちたリレーや上限で取りきれなかった分は取りこぼしとして受け入れる（全部が失敗したときだけ進めない）。
     */
    val canCommitFollowerBaseline: Boolean get() = follows.anyAnswered
}

/** 初回Fetchと画面Liveの所有者を分ける。どちらかの終了で他方を閉じない。 */
internal class NotificationSyncCoordinator(
    private val scope: CoroutineScope,
    private val idPrefix: String,
    private val onActivity: suspend (NostrEvent) -> Unit,
    private val onFollow: suspend (NostrEvent) -> Unit,
    private val open: suspend (SubscriptionSpec) -> SubscriptionSession = NostrRepository::openSubscription,
) {
    private val mutex = Mutex()
    private val sessions = mutableListOf<SubscriptionSession>()
    private val jobs = mutableListOf<Job>()
    private var initialActive = false
    private var visible = false
    private var closed = false
    private var sequence = 0L
    // 開いている Live の since。フィルタを差し替えるときも同じ範囲を保つ。
    private var liveSince: Long? = null

    suspend fun sync(
        activityFilters: List<NostrFilter>,
        followsFilter: NostrFilter,
        until: Long,
    ): NotificationSyncResult {
        mutex.withLock {
            check(!closed)
            // 同期開始時刻より前は下の Fetch が受け持つ。Live は時計ずれの分だけ前から開く。
            ensureLive(activityFilters, followsFilter.copy(since = (until - FOLLOW_LIVE_SKEW_SECONDS).coerceAtLeast(0)), until)
            initialActive = true
            refactorTraceLog("Notification") { "sync-start initial=$initialActive visible=$visible live=${sessions.size}" }
        }
        try {
            return coroutineScope {
                val activity = async {
                    fetchFiniteEvents(
                        spec("activity-fetch", activityFilters.map { it.copy(until = until) }),
                        open = open, onEvent = { _, event -> onActivity(event) },
                    )
                }
                val follows = async {
                    // kind 3 は1件が大きいので、ページ送りせず limit を1リレーあたりの上限にする。
                    // 打ち切ってもリレーは送り続けて受信量は変わらないので、EOSE まで長めに待って同期位置を進める。
                    fetchFiniteEvents(
                        spec("follows-fetch", listOf(followsFilter.copy(until = until)), FOLLOWS_FETCH_TIMEOUT_MS),
                        open = open, onEvent = { _, event -> onFollow(event) },
                    )
                }
                NotificationSyncResult(activity.await(), follows.await()).also { result ->
                    refactorTraceLog("Notification") { "sync-result activityAnswered=${result.activity.allAnswered} followsComplete=${result.follows.rangeComplete} commitBaseline=${result.canCommitFollowerBaseline}" }
                }
            }
        } finally {
            withContext(NonCancellable) {
                mutex.withLock {
                    initialActive = false
                    closeIfUnused()
                    refactorTraceLog("Notification") { "sync-end initial=$initialActive visible=$visible live=${sessions.size}" }
                }
            }
        }
    }

    suspend fun setVisible(
        value: Boolean,
        activityFilters: List<NostrFilter>,
        followsFilter: NostrFilter,
        now: Long,
    ) = mutex.withLock {
        if (closed) return@withLock
        visible = value
        refactorTraceLog("Notification") { "visibility=$value initial=$initialActive live=${sessions.size}" }
        if (value) ensureLive(activityFilters, followsFilter, now) else closeIfUnused()
    }

    /** [follows] の since は呼び出し元が決める（過去の範囲を Live で取り直さない）。 */
    private suspend fun ensureLive(activity: List<NostrFilter>, follows: NostrFilter, now: Long) {
        if (sessions.isNotEmpty()) return
        try {
            val since = (now - ACTIVITY_LIVE_OVERLAP_SECONDS).coerceAtLeast(0)
            liveSince = since
            val followsLive = follows.copy(since = follows.since ?: since, until = null)
            listOf(liveFilters(activity, since) to onActivity, listOf(followsLive) to onFollow).forEachIndexed { index, (filters, callback) ->
                val session = open(spec("live-$index", filters)
                    .copy(behavior = SubscriptionBehavior.Live))
                sessions += session
                refactorTraceLog("Notification") { "live-open index=$index owned=${sessions.size}" }
                jobs += scope.launch {
                    session.collectRecovering { if (it is SubscriptionSignal.Event) callback(it.event) }
                }
            }
        } catch (error: Throwable) {
            refactorTraceLog("Notification") { "live-start-failed type=${error::class.simpleName}" }
            withContext(NonCancellable) { closeLive() }
            throw error
        }
    }

    private fun liveFilters(filters: List<NostrFilter>, since: Long) =
        filters.map { it.copy(since = minOf(it.since ?: since, since), until = null) }

    /** 開いている活動の Live だけフィルタを差し替える（引用を探す自分の投稿が増えたときなど）。 */
    suspend fun updateActivityFilters(activityFilters: List<NostrFilter>) = mutex.withLock {
        if (closed) return@withLock
        val session = sessions.firstOrNull() ?: return@withLock
        val since = liveSince ?: return@withLock
        session.update(liveFilters(activityFilters, since), RelayTarget.AllEnabled)
    }

    /** 活動を追加で一度だけ取る。Live とは別に持ち、終われば閉じる。 */
    suspend fun fetchActivity(activityFilters: List<NostrFilter>, until: Long): FiniteFetchResult {
        mutex.withLock { check(!closed) }
        return fetchFiniteEvents(
            spec("activity-extra", activityFilters.map { it.copy(until = until) }),
            open = open, onEvent = { _, event -> onActivity(event) },
        )
    }

    private fun spec(name: String, filters: List<NostrFilter>, timeoutMillis: Long = 10_000) = SubscriptionSpec(
        id = "$idPrefix-$name-${sequence++}", filters = filters,
        behavior = SubscriptionBehavior.Fetch(timeoutMillis),
    )

    private suspend fun closeIfUnused() {
        if (!initialActive && !visible) closeLive()
    }

    private suspend fun closeLive() {
        jobs.forEach { it.cancel() }
        jobs.clear()
        val owned = sessions.toList()
        sessions.clear()
        owned.forEach { it.close() }
        refactorTraceLog("Notification") { "live-close count=${owned.size} remaining=${sessions.size}" }
    }

    suspend fun close() = withContext(NonCancellable) {
        mutex.withLock {
            closed = true
            closeLive()
        }
    }
}

/** フォロー(kind 3)の取得を待つ時間。 */
internal const val FOLLOWS_FETCH_TIMEOUT_MS = 30_000L

/**
 * 活動の Live を遡る幅。Live を閉じていた間の返信・リアクションを拾うため、フォローの重ね取りより長く取る
 * (活動は1件が小さい)。
 */
internal const val ACTIVITY_LIVE_OVERLAP_SECONDS = 24 * 60 * 60L
