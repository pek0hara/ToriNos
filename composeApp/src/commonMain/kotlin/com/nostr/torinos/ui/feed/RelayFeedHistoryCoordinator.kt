package com.nostr.torinos.ui.feed

import com.nostr.torinos.network.collectRecovering

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.model.matches
import com.nostr.torinos.network.RelayFetchVerdict
import com.nostr.torinos.network.RelayLimits
import com.nostr.torinos.network.RelayRetryPolicy
import com.nostr.torinos.network.RelayTarget
import com.nostr.torinos.network.RetryDisposition
import com.nostr.torinos.network.SubscriptionBehavior
import com.nostr.torinos.network.SubscriptionSession
import com.nostr.torinos.network.SubscriptionSignal
import com.nostr.torinos.network.SubscriptionSpec
import com.nostr.torinos.network.verdict
import com.nostr.torinos.util.feedTraceLog
import com.nostr.torinos.util.isFeedTraceEnabled
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/**
 * フィード履歴をリレー単位で取得する。
 *
 * 遅い、または停止したリレーの有限取得を別セッションに隔離し、応答したリレーの
 * カーソルを独立して進める。フィルターごとにもカーソルを持つため、投稿とコメントの
 * 件数差で片方を早く打ち切らない。
 *
 * 表示境界は、続きのあるリレーのうち最も浅いカーソルに合わせる。投稿のまばらな
 * リレーが深く遡っても、密なリレーが未取得の区間を表示範囲に含めないためである。
 * 猶予を過ぎても応答しないリレー、他のリレーが応答した時点で接続に失敗しているリレー、
 * 再試行待ちのリレーは境界の決定から外し、応答後に表示済みの範囲まで自動で追いつかせる。
 *
 * [revealsHistory] が false のときは表示境界を扱わず、[autoContinue] が true なら
 * 各リレーを続きがなくなるまで自動で取得する。復帰時の差分取得に使う。
 */
internal class RelayFeedHistoryCoordinator(
    private val scope: CoroutineScope,
    private val subscriptions: FeedSubscriptionGateway,
    private val idPrefix: String,
    private val baseFilters: List<NostrFilter>,
    private val historyFloor: Long,
    private val fetchTimeoutMillis: Long,
    private val pageSize: Int,
    private val maxPageSize: Int,
    private val settleDelayMillis: Long,
    private val revealsHistory: Boolean = true,
    private val autoContinue: Boolean = false,
    private val onEvent: (NostrEvent) -> Unit,
    private val onPageCommit: (String, Map<Int, List<NostrEvent>>) -> FeedPageCommitResult,
    private val arbiter: RelayFetchArbiter = RelayFetchArbiter(),
    private val canRequest: () -> Boolean = { true },
    private val maxFailures: Int = Int.MAX_VALUE,
    /**
     * 初回の状態（空・失敗）を決めるとき、これだけ続けて失敗したリレーは待たない。取得の再試行は続ける。
     * 応答しないリレーが1つあるだけで、空のフィードが読み込み中のままになるのを防ぐ。
     */
    private val settleAfterFailures: Int = INITIAL_SETTLE_FAILURES,
    /** リレーが1つのフィルターで返す最大件数（NIP-11 の max_limit）。分からなければ null。 */
    private val relayMaxLimit: (String) -> Int? = RelayLimits::maxLimit,
    /** この時刻以降を表示してよい。値は単調に古くなり、変わったときだけ通知する。 */
    private val onReveal: (Long) -> Unit = {},
    /** 境界は変わらないが、ページ完了で受信済みイベントを画面へ確定させる。 */
    private val onFlush: () -> Unit,
    private val onState: (RelayHistoryUiState) -> Unit,
    /**
     * 最初のページを全員分で取ったレーン（[FeedRelayLane.initialAuthors]）が、そのページを取り終えた。
     * 届いた投稿と、そのページで欠けなく遡った時刻を渡す（docs/feed-outbox-assignment-design.md 6章）。
     */
    private val onInitialPage: (relayUrl: String, sample: InitialPageSample) -> Unit = { _, _ -> },
) {
    private val relays = linkedMapOf<String, RelayState>()
    private val collectors = mutableMapOf<String, Job>()
    private var settleJob: Job? = null
    private var active = true
    private var requestSequence = 0L
    private var generation = 0
    private var foregroundLoading = false
    private var started = false
    private var paused = false
    private var revealedThrough: Long? = null
    /** 問い合わせ先がなかった「もっと読む」を、応答待ちのリレーが返ったら続ける。 */
    private var loadMoreDeferred = false
    private var deferredWindow: HistoryWindow? = null
    private var storageFailure = false
    private var requiresExplicitLoadMore = false
    private var emptyVisiblePages = 0

    fun updateRelays(urls: Set<String>) = updateLanes(urls.associateWith { FeedRelayLane(it) })

    /**
     * 取得の単位（レーン）を差し替える。キーはレーンの識別子で、割り当てがなければリレー URL そのもの。
     * 同じキーで中身の変わったレーンは、閉じて最初から取り直す（担当者を変えると遡った範囲に欠けが出るため）。
     */
    fun updateLanes(lanes: Map<String, FeedRelayLane>) {
        if (!active) return
        val removed = relays.filter { (key, relay) -> lanes[key] != relay.lane }.keys
        removed.forEach { key ->
            collectors.remove(key)?.cancel()
            relays[key]?.openJob?.cancel()
            relays.remove(key)?.let { relay ->
                relay.retryJob?.cancel()
                relay.graceJob?.cancel()
                relay.session?.let { session -> scope.launch { session.close() } }
            }
        }
        val added = lanes.keys - relays.keys
        added.forEach { key ->
            val lane = lanes.getValue(key)
            relays[key] = RelayState(
                lane = lane,
                cursors = baseFilters.map {
                    // 担当者のいないレーンは、最初のページを全員分で取るとき以外は問い合わせない。
                    FilterCursor(until = historyFloor, limit = pageSize, exhausted = lane.hasNoAuthorsToFetch(initial = true))
                }.toMutableList(),
            )
        }
        if (relays.values.none { it.session != null || it.opening }) foregroundLoading = false
        if (started) {
            added.forEach { requestRelay(it, "relay-added") }
            if (!paused && removed.isNotEmpty()) publishReveal()
        }
        publishState()
    }

    fun start() {
        started = true
        loadMore()
    }

    /**
     * 応答待ちのリレーはそのまま残し、表示境界に届いているリレーだけ次ページへ進める。
     * 境界より深く遡ったリレーは、既に表示範囲外の投稿を持っているので問い合わせない。
     *
     * [window] を渡すと、その時刻まで届いていないリレーすべてに、大きなページで一度に問い合わせる。
     */
    fun loadMore(window: HistoryWindow? = null) {
        if (!active || paused || storageFailure || !canRequest()) return
        requiresExplicitLoadMore = false
        emptyVisiblePages = 0
        val floor = revealedThrough
        val candidates = relays.filterValues { relay ->
            !relay.opening && relay.session == null && relay.retryJob == null && relay.failureCount < maxFailures &&
                relay.hasMore() && when {
                    window != null -> relay.coverage() > window.through
                    else -> floor == null || relay.coverage() >= floor
                }
        }.keys
        if (candidates.isEmpty()) {
            feedTraceLog { "$idPrefix loadMore 問い合わせ先なし floor=$floor ${describeRelays()}" }
            val fetching = relays.values.filter { relay ->
                relay.hasMore() && (relay.session != null || relay.opening)
            }
            // 応答待ちや再試行待ちのリレーが返ったら続ける。
            if (fetching.isNotEmpty() || relays.values.any { it.hasMore() && it.retryJob != null }) {
                loadMoreDeferred = true
                deferredWindow = window
            }
            if (fetching.isNotEmpty()) {
                // 取得中の間だけ読み込み中にする。再試行待ちだけで表示し続けると、止まらなくなる。
                foregroundLoading = true
                // 境界を決めているリレーが応答待ちなら、猶予後に遅延扱いにして表示を進める。
                if (fetching.any { !it.lagging }) scheduleSettle()
            }
            publishReveal()
            publishState()
            return
        }
        candidates.forEach { url -> relays[url]?.catchUpPages = 0 }
        feedTraceLog { "$idPrefix loadMore floor=$floor 対象${candidates.size}/${relays.size}リレー" }
        generation++
        foregroundLoading = true
        publishState()
        // 前のページで猶予を過ぎたリレーは、最初から境界の決定に入れず待たない。
        // 全リレーが遅れたことがあるなら外さない。外すと深く遡ったリレーだけで表示が進むため。
        val waitForLate = candidates.all { relays[it]?.late == true }
        candidates.forEach { url ->
            requestRelay(url, "loadMore", window)
            val relay = relays[url] ?: return@forEach
            if (relay.opening || relay.session != null) relay.graceJob = scope.launch { delay(settleDelayMillis) }
            if (relay.late && !waitForLate && (relay.opening || relay.session != null)) {
                relay.lagging = true
                feedTraceLog { "$idPrefix ${url.shortRelay()} は前のページで遅れたため待たない" }
            }
        }
    }

    /**
     * [through] の時刻まで届いたかを、リレーごとに数える。つながらない・失敗が続くリレーは数えない。
     * 表示境界は遅いリレーを待たずに進むので、「そろったか」の判断には使えない。
     */
    fun windowProgress(through: Long): WindowProgress {
        if (!active || paused || !started) return WindowProgress()
        var idle = 0
        var fetching = 0
        var reached = 0
        relays.values.forEach { relay ->
            val isFetching = relay.session != null || relay.opening
            when {
                relay.hasCompletedInitialPage && (!relay.hasMore() || relay.coverage() <= through) -> reached++
                relay.suppressed || relay.retryJob != null || relay.failureCount > 0 ||
                    subscriptions.isRelayConnectionFailing(relay.lane.relayUrl) -> Unit
                isFetching -> fetching++
                relay.hasMore() -> idle++
            }
        }
        return WindowProgress(idle, fetching, reached)
    }

    /**
     * タブを離れる間は通信だけ止め、リレーごとのカーソルは保持する。
     * 取得途中だったページは破棄し、[resume] で同じカーソルから取り直す。
     */
    fun pause() {
        if (!active || paused) return
        paused = true
        settleJob?.cancel()
        settleJob = null
        foregroundLoading = false
        loadMoreDeferred = false
        val states = relays.values.toList()
        stopOpeningAndCollectors(states)
        states.forEach { relay ->
            if (relay.session != null || relay.opening || relay.retryJob != null) relay.needsResume = true
            relay.resumeWithBackoff = relay.retryJob != null
            relay.retryJob?.cancel()
            relay.retryJob = null
            relay.session?.let { session -> scope.launch { session.close() } }
            relay.session = null
            relay.opening = false
            relay.page = null
            relay.lagging = false
            relay.graceJob?.cancel()
        }
        publishState()
    }

    /**
     * 開きかけの取得と、受け取り中の取得を止める。
     *
     * 画面のスコープ（Main.immediate）では、取得を止めるとその場で後片付けが走る。同じリレーの取得は1つずつなので
     * （[RelayFetchArbiter]）、閉じた取得が順番を空けると、待っていた別レーンの取得がその場で開き、[collectors] に足す。
     * そこで、先に要求の番号を進めて開きかけの取得を止め（開いてしまっても自分で閉じる）、表は写してから空にして止める。
     */
    private fun stopOpeningAndCollectors(states: List<RelayState>) {
        states.forEach { it.requestToken++ }
        states.forEach { it.openJob?.cancel() }
        val stopping = collectors.values.toList()
        collectors.clear()
        stopping.forEach { it.cancel() }
    }

    fun resume() {
        if (!active || !paused) return
        paused = false
        val interrupted = relays.filterValues { it.needsResume }
        interrupted.forEach { (url, relay) ->
            relay.needsResume = false
            // 再試行待ちだったリレーは、タブ切り替えで待ち時間を飛ばさない。
            if (relay.resumeWithBackoff) startRetryTimer(url, relay) else requestRelay(url, "resume")
            relay.resumeWithBackoff = false
        }
        // 一時停止中に外れたリレーなどで、境界が進められる場合がある。
        publishReveal(flushIfUnchanged = false)
        publishState()
    }

    /** 手動操作で一時失敗・保存失敗を再試行する。認証待ちと構造的拒否は解除しない。 */
    fun retryStalledRelays() {
        if (!active || paused) return
        val wasStorageFailure = storageFailure
        storageFailure = false
        emptyVisiblePages = 0
        requiresExplicitLoadMore = false
        relays.forEach { (url, relay) ->
            val stalled = relay.failureCount > 0 || relay.retryJob != null || wasStorageFailure
            if (relay.closedDisposition.verdict() == RelayFetchVerdict.Stop) return@forEach
            if (!stalled) return@forEach
            relay.suppressed = false
            relay.closedDisposition = null
            relay.failureCount = 0
            relay.retryJob?.cancel()
            relay.retryJob = null
            if (relay.hasMore()) requestRelay(url, "retry-manual")
        }
        publishState()
    }

    fun close() {
        if (!active) return
        active = false
        settleJob?.cancel()
        settleJob = null
        val states = relays.values.toList()
        stopOpeningAndCollectors(states)
        states.forEach { relay ->
            relay.retryJob?.cancel()
            relay.graceJob?.cancel()
            relay.session?.let { session -> scope.launch { session.close() } }
        }
        relays.clear()
    }

    private fun requestRelay(url: String, reason: String, window: HistoryWindow? = null) {
        val relay = relays[url] ?: return
        if (!active || storageFailure || !canRequest() || relay.failureCount >= maxFailures) {
            publishState()
            return
        }
        if (paused) {
            relay.needsResume = true
            return
        }
        if (relay.opening || relay.session != null) return
        val floor = revealedThrough
        val available = relay.cursors.mapIndexedNotNull { index, cursor ->
            // 表示境界より深く遡ったフィルターは、まだ表示しない投稿を取りに行かない。
            val beyondFloor = if (window != null) {
                (cursor.until ?: Long.MAX_VALUE) <= window.through
            } else {
                floor != null && (cursor.until ?: Long.MAX_VALUE) < floor
            }
            if (cursor.exhausted || cursor.suppressed || beyondFloor) null
            else RequestedFilter(index, cursor.until, maxOf(cursor.limit, window?.pageSize ?: 0))
        }
        // 全員分で取るのは最初の1回だけ。失敗した後の取り直しは担当者だけにする（時間切れが続くと全員分を何度も取るため）。
        val initial = !relay.hasCompletedInitialPage && relay.lane.initialAuthors != null && relay.failureCount == 0
        val authors = if (initial) relay.lane.initialAuthors else relay.lane.authors
        if (authors != null && authors.isEmpty()) {
            relay.cursors.forEach { it.exhausted = true }
            publishState()
            return
        }
        val requested = if (relay.isolateFilters && available.size > 1) {
            val selected = available.firstOrNull { it.index >= relay.nextFilterIndex } ?: available.first()
            relay.nextFilterIndex = (selected.index + 1) % relay.cursors.size
            listOf(selected)
        } else {
            available
        }
        if (requested.isEmpty()) {
            feedTraceLog { "$idPrefix skip ${url.shortRelay()} ($reason) 取得できるフィルターなし" }
            publishState()
            return
        }
        relay.retryJob = null
        relay.opening = true
        relay.page = Page(requested, initial = initial, windowed = window != null)
        relay.graceJob?.cancel()
        relay.graceJob = null
        val token = relay.requestToken
        val requestId = ++requestSequence
        val filters = requested.map { requestedFilter ->
            val base = baseFilters[requestedFilter.index]
            base.copy(
                // 投稿者を指定するフィルターだけ、レーンの担当者に絞る。
                authors = if (base.authors != null && authors != null) authors else base.authors,
                until = requestedFilter.until,
                limit = requestedFilter.limit,
            )
        }
        val relayUrl = relay.lane.relayUrl
        feedTraceLog {
            val cursors = requested.joinToString(" ") { "f${it.index}(until=${it.until} limit=${it.limit})" }
            "$idPrefix page→ ${url.shortRelay()} ($reason) sub=$idPrefix-history-$requestId floor=$floor $cursors" +
                (authors?.let { " authors=${it.size}${if (initial) "(initial)" else ""}" } ?: "")
        }
        relay.openJob = scope.launch {
            val session = try {
                arbiter.open(relayUrl, subscriptions,
                    SubscriptionSpec(
                        id = "$idPrefix-history-$requestId",
                        filters = filters,
                        target = RelayTarget.Single(relayUrl),
                        behavior = SubscriptionBehavior.Fetch(fetchTimeoutMillis),
                        deduplicateEvents = false,
                    ),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                if (relay.requestToken != token) return@launch
                relay.opening = false
                relay.page = null
                relay.lagging = false
                if (active && relays[url] === relay) {
                    scheduleRetry(url, relay, page = null)
                    publishReveal()
                }
                if (relays.values.none { it.session != null || it.opening }) foregroundLoading = false
                publishState()
                return@launch
            }
            if (!active || relays[url] !== relay || relay.requestToken != token) {
                session.close()
                return@launch
            }
            relay.opening = false
            relay.session = session
            collectors[url]?.cancel()
            collectors[url] = scope.launch { collect(url, relay, session) }
            publishState()
        }
    }

    private suspend fun collect(url: String, relay: RelayState, session: SubscriptionSession) {
        session.collectRecovering { signal ->
            if (!active || relays[url] !== relay || relay.session !== session) return@collectRecovering
            when (signal) {
                is SubscriptionSignal.Event -> handleEvent(url, relay, signal)
                is SubscriptionSignal.Eose -> if (signal.relayUrl == relay.lane.relayUrl) {
                    // 遅れたかどうかは、表示が待っている「もっと読む」のページで判定する。追いつき取得は誰も待っていない。
                    relay.graceJob?.let { grace ->
                        relay.late = !grace.isActive
                        grace.cancel()
                        relay.graceJob = null
                    }
                    if (commitPage(url, relay) is FeedPageCommitResult.Committed) {
                        relay.page?.let { advancePage(url, relay, it) }
                    }
                    scheduleSettle()
                    stopWaitingForFailedRelays()
                    publishReveal()
                    publishState()
                }
                is SubscriptionSignal.Closed -> if (signal.relayUrl == relay.lane.relayUrl) {
                    relay.closedDisposition = signal.retry
                }
                is SubscriptionSignal.FetchCompleted -> finishPage(url, relay, session, signal)
                else -> Unit
            }
        }
    }

    private fun handleEvent(url: String, relay: RelayState, signal: SubscriptionSignal.Event) {
        if (signal.relayUrl != relay.lane.relayUrl) return
        val page = relay.page ?: return
        if (page.commit != null) return
        // 要求条件に一意に一致する実リレーの応答だけを保存・カーソル計算へ使う。
        val requested = page.requested.filter {
            baseFilters[it.index].copy(until = it.until).matches(signal.event)
        }.singleOrNull() ?: return
        relay.oldestReceived = minOf(relay.oldestReceived ?: Long.MAX_VALUE, signal.event.createdAt)
        val events = page.events.getOrPut(requested.index) { linkedMapOf() }
        if (events.size >= maxPageSize && signal.event.id !in events) {
            page.overflowed = true
            return
        }
        events[signal.event.id] = signal.event
        onEvent(signal.event)
    }

    private fun commitPage(url: String, relay: RelayState): FeedPageCommitResult {
        val page = relay.page ?: return FeedPageCommitResult.Failed
        page.commit?.let { return it }
        // 上限を超えて返すリレーの応答は保存せず、そのリレーの失敗として再試行する。保存失敗とは区別する。
        if (page.overflowed) {
            page.commit = FeedPageCommitResult.Failed
            return FeedPageCommitResult.Failed
        }
        val result = try { onPageCommit(relay.lane.relayUrl, page.events.mapValues { it.value.values.toList() }) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Throwable) { FeedPageCommitResult.Failed }
        page.commit = result
        page.visibleAdded = (result as? FeedPageCommitResult.Committed)?.visibleAdded ?: 0
        page.newlyStored = (result as? FeedPageCommitResult.Committed)?.newlyStored ?: 0
        if (result == FeedPageCommitResult.Failed) storageFailure = true
        return result
    }

    private fun advancePage(url: String, relay: RelayState, page: Page) {
        if (page.advanced) return
        page.advanced = true
        relay.hasCompletedInitialPage = true
        val knownMaxLimit = relayMaxLimit(relay.lane.relayUrl)
        page.requested.forEach { requested ->
            val cursor = relay.cursors[requested.index]
            advanceCursor(cursor, requested,
                page.events[requested.index].orEmpty().values.map { it.createdAt }, knownMaxLimit)
            // 次の until が since より前なら、範囲は取りきっている。必ず空になる REQ を送らない。
            val since = baseFilters[requested.index].since
            if (since != null && !cursor.exhausted && (cursor.until ?: Long.MAX_VALUE) < since) cursor.exhausted = true
        }
        // 最初のページだけ全員分で取ったレーンは、担当者がいなければここで終わる。
        if (relay.lane.hasNoAuthorsToFetch(initial = false)) relay.cursors.forEach { it.exhausted = true }
    }

    private fun finishPage(
        url: String,
        relay: RelayState,
        session: SubscriptionSession,
        completed: SubscriptionSignal.FetchCompleted,
    ) {
        if (relay.session !== session) return
        collectors.remove(url)
        relay.session = null
        relay.lagging = false
        relay.graceJob?.cancel()
        val page = relay.page
        val commit = commitPage(url, relay)
        relay.page = null
        val succeeded = completed.outcomes[relay.lane.relayUrl].verdict() == RelayFetchVerdict.Succeeded &&
            commit is FeedPageCommitResult.Committed
        if (isFeedTraceEnabled) {
            val received = page?.events?.values?.sumOf { it.size } ?: 0
            val added = (commit as? FeedPageCommitResult.Committed)?.added
            feedTraceLog {
                "$idPrefix page← ${url.shortRelay()} outcome=${completed.outcomes[relay.lane.relayUrl]?.let { it::class.simpleName }} " +
                    "commit=${commit::class.simpleName} received=$received added=${added ?: "-"} " +
                    "notAdded=${added?.let { received - it } ?: "-"} visible=${page?.visibleAdded ?: 0}"
            }
        }
        scope.launch { session.close() }
        if (commit == FeedPageCommitResult.RejectedStaleScope) return
        if (succeeded && page != null) {
            relay.failureCount = 0
            relay.closedDisposition = null
            advancePage(url, relay, page)
            if (page.initial) {
                onInitialPage(
                    relay.lane.relayUrl,
                    InitialPageSample(
                        events = page.events.values.flatMap { it.values },
                        // フィルターごとの最古の時刻（空なら取りきっている）のうち、最も浅いもの。
                        coveredSince = page.requested.maxOf { requested ->
                            page.events[requested.index].orEmpty().values.minOfOrNull { it.createdAt } ?: Long.MIN_VALUE
                        },
                    ),
                )
            }
        } else if (!storageFailure) {
            relay.late = true
            scheduleRetry(url, relay, page)
        }
        if (relays.values.none { it.session != null || it.opening }) {
            settleJob?.cancel()
            settleJob = null
            foregroundLoading = false
        }
        stopWaitingForFailedRelays()
        publishReveal()
        // 差分取得は最後まで、遅れて応答したリレーは既に表示した範囲を埋め終わるまで続けて取得する。
        val floor = revealedThrough
        // 追いつきは数ページまでにし、残りは「もっと読む」に合わせて進める。
        // 時刻を決めて読むページの続きは、頼んだ側が大きなページで頼み直す。
        val behindRevealed = page?.windowed != true && floor != null && relay.coverage() > floor &&
            relay.catchUpPages < MAX_CATCH_UP_PAGES
        // 時刻を決めて読むページは、続きを頼んだ側が決める。
        val nothingVisible = succeeded && page?.windowed != true && revealsHistory && page?.visibleAdded == 0 && relay.hasMore()
        // 受信済みの投稿だけのページ（境界秒の取り直しや、他のリレーと同じ範囲）は「隠れた投稿だけのページ」
        // ではない。自動継続の上限には数えない。
        val duplicateOnly = nothingVisible && page.newlyStored == 0 && page.events.values.any { it.isNotEmpty() }
        val skipInvisible = nothingVisible && !duplicateOnly
        // 要求数に満たない重複ページ（境界秒の取り直し）は、その先に新しい投稿がありうるので続きを取る。
        // 満杯の重複ページは他のリレーと同じ範囲を返しただけなので、先読みせず「もっと読む」に任せる。
        val skipDuplicate = duplicateOnly && relay.catchUpPages < MAX_CATCH_UP_PAGES &&
            page.requested.any { requested -> page.events[requested.index].orEmpty().size < requested.limit }
        if (skipInvisible) emptyVisiblePages++ else if (page?.visibleAdded != 0) emptyVisiblePages = 0
        if (skipInvisible && emptyVisiblePages >= MAX_EMPTY_VISIBLE_PAGES) requiresExplicitLoadMore = true
        if (succeeded && relay.hasMore() && (autoContinue || behindRevealed || skipDuplicate ||
                (skipInvisible && !requiresExplicitLoadMore))) {
            if (!autoContinue) relay.catchUpPages++
            val reason = when {
                autoContinue -> "autoContinue"
                behindRevealed -> "catchUp#${relay.catchUpPages}"
                skipDuplicate -> "skipDuplicate#${relay.catchUpPages}"
                else -> "skipInvisible#$emptyVisiblePages"
            }
            requestRelay(url, reason)
        }
        if (loadMoreDeferred && relay.session == null && !relay.opening) {
            loadMoreDeferred = false
            loadMore(deferredWindow)
        }
        publishState()
    }

    private fun advanceCursor(
        cursor: FilterCursor,
        requested: RequestedFilter,
        timestamps: Collection<Long>,
        knownMaxLimit: Int?,
    ) {
        if (timestamps.isEmpty()) {
            cursor.exhausted = true
            return
        }
        val oldest = timestamps.minOrNull() ?: return
        // リレーの返却上限の見積もり。NIP-11 の値がなければ、今回より前に観測した最大件数を使う。
        // 1件しか持たないリレーの1件を上限と見誤らないよう、観測値には下限を設ける。
        val relayCap = knownMaxLimit ?: maxOf(cursor.largestPage, MIN_ASSUMED_RELAY_CAP)
        cursor.largestPage = maxOf(cursor.largestPage, timestamps.size)
        if (requested.until != null && oldest == requested.until) {
            when {
                // until はその秒以前のすべてを指す。返却上限より少ないなら、リレーは持っている分を
                // すべて返しているので、境界秒は取りきっている。履歴の末尾で既知の境界秒だけが返る場合も、
                // ここで前の秒へ進む。
                timestamps.size < requested.limit && timestamps.size < relayCap -> {
                    if (oldest == 0L) {
                        cursor.exhausted = true
                        return
                    }
                    cursor.until = oldest - 1
                    cursor.limit = pageSize
                }
                // 要求数ちょうどなら拡張する。応答件数がリレーの上限に見える場合は、拡張しても進めない。
                timestamps.size >= requested.limit && requested.limit < maxPageSize -> {
                    cursor.until = requested.until
                    cursor.limit = (requested.limit * 2).coerceAtMost(maxPageSize)
                }
                else -> {
                    // 同一秒を取りきれない場合も停止せず、未解決として記録して前の秒へ進む。
                    if (cursor.coverageGaps.size >= MAX_COVERAGE_GAPS && oldest !in cursor.coverageGaps) {
                        cursor.suppressed = true
                        return
                    }
                    cursor.coverageGaps += oldest
                    if (oldest == 0L) cursor.suppressed = true
                    cursor.until = (oldest - 1).coerceAtLeast(0L)
                    cursor.limit = pageSize
                }
            }
        } else {
            // until は包含境界。境界秒を再取得し、event id の重複排除で安全にマージする。
            cursor.until = oldest
            cursor.limit = pageSize
        }
    }

    private fun scheduleRetry(url: String, relay: RelayState, page: Page?) {
        when (relay.closedDisposition.verdict()) {
            RelayFetchVerdict.IsolateFilters -> {
                val requested = page?.requested.orEmpty()
                if (requested.size > 1) {
                    // 複合REQの拒否は、次回からフィルターを1件ずつ送り原因を隔離する。
                    relay.isolateFilters = true
                } else {
                    requested.singleOrNull()?.let { relay.cursors[it.index].suppressed = true }
                    relay.closedDisposition = null
                    if (relay.cursors.any { !it.exhausted && !it.suppressed }) {
                        scope.launch { requestRelay(url, "isolate-filter") }
                    }
                    return
                }
            }
            RelayFetchVerdict.Stop -> {
                relay.suppressed = true
                return
            }
            RelayFetchVerdict.RetryWithBackoff, RelayFetchVerdict.Succeeded -> Unit
        }
        relay.failureCount++
        if (relay.failureCount < maxFailures) startRetryTimer(url, relay)
    }

    private fun startRetryTimer(url: String, relay: RelayState) {
        val delayMillis = RETRY_POLICY.delayAfter(relay.failureCount) ?: return
        relay.retryJob = scope.launch {
            delay(delayMillis)
            relay.retryJob = null
            if (active && relays[url] === relay) requestRelay(url, "retry-backoff#${relay.failureCount}")
        }
    }

    private fun scheduleSettle() {
        if (settleJob != null) return
        settleJob = scope.launch {
            delay(settleDelayMillis)
            settleJob = null
            foregroundLoading = false
            // 通信は継続したまま、応答の遅いリレーを境界の決定から外して表示を進める。
            relays.values.forEach { relay ->
                if (relay.session != null || relay.opening) relay.lagging = true
            }
            publishReveal()
            publishState()
        }
    }

    /**
     * 他のリレーが応答した時点で接続に失敗しているリレーは、猶予を待たずに境界の決定から外す。
     * 失敗したリレーは取得の期限まで応答しないので、待っても表示が遅れるだけになる。
     * 接続の途中のリレーは外さない（猶予の間は待つ）。
     */
    private fun stopWaitingForFailedRelays() {
        relays.forEach { (url, relay) ->
            if (relay.lagging || (relay.session == null && !relay.opening)) return@forEach
            if (!subscriptions.isRelayConnectionFailing(relay.lane.relayUrl)) return@forEach
            relay.lagging = true
            feedTraceLog { "$idPrefix ${url.shortRelay()} は接続に失敗しているため境界の決定から外す" }
        }
    }

    /**
     * 境界を決めるリレーのうち最も浅いカーソルまでを表示する。
     * 該当するリレーがない（全リレーが遅延・再試行中）ときは、受信済みの分をすべて表示する。
     */
    private fun publishReveal(flushIfUnchanged: Boolean = true) {
        if (!active || paused || !started) return
        if (!revealsHistory) {
            if (flushIfUnchanged) onFlush()
            return
        }
        val current = revealedThrough
        val blocking = relays.values.filter { relay ->
            !relay.suppressed && relay.retryJob == null && relay.failureCount < maxFailures && !relay.lagging &&
                // 表示済みの範囲より遅れているリレーは追いつき中なので、境界を止めない。
                (current == null || relay.coverage() <= current)
        }
        val floor = if (blocking.isNotEmpty()) {
            blocking.maxOf { it.coverage() }
        } else {
            relays.values.mapNotNull { it.oldestReceived }.minOrNull() ?: return
        }
        if (current != null && floor >= current) {
            if (flushIfUnchanged) onFlush()
            return
        }
        revealedThrough = floor
        onReveal(floor)
    }

    private fun describeRelays(): String = relays.entries.joinToString(" ") { (url, relay) ->
        val status = when {
            relay.suppressed -> "suppressed"
            relay.session != null || relay.opening -> "fetching"
            relay.retryJob != null -> "retryWait"
            relay.failureCount >= maxFailures -> "gaveUp"
            !relay.hasMore() -> "exhausted"
            else -> "beyondFloor(cov=${relay.coverage()})"
        }
        "${url.shortRelay()}=$status"
    }

    /** このリレーから欠けなく受信済みの最古時刻。続きのないリレーは全期間を網羅している。 */
    private fun RelayState.coverage(): Long =
        cursors.filter { !it.exhausted && !it.suppressed }
            .maxOfOrNull { it.until ?: Long.MAX_VALUE }
            ?: Long.MIN_VALUE

    private fun RelayState.hasMore(): Boolean =
        !suppressed && cursors.any { !it.exhausted && !it.suppressed }

    private fun publishState() {
        if (!active) return
        val canLoadMore = !storageFailure && canRequest() && relays.values.any { it.hasMore() }
        onState(
            RelayHistoryUiState(
                isLoading = foregroundLoading,
                canLoadMore = canLoadMore,
                generation = generation,
                relayCount = relays.size,
                successfulInitialRelayCount = relays.values.count { it.hasCompletedInitialPage },
                isInitialFetchSettled = relays.isNotEmpty() && relays.values.all { relay ->
                    relay.hasCompletedInitialPage || relay.suppressed || storageFailure || !relay.hasMore() ||
                        relay.failureCount >= minOf(maxFailures, settleAfterFailures)
                },
                stalledRelayCount = relays.values.count { it.retryJob != null || it.suppressed || it.failureCount > 0 },
                awaitingAuthRelayCount = relays.values.count { it.closedDisposition == RetryDisposition.RetryAfterAuth },
                unfinishedFilterCount = relays.values.sumOf { relay -> relay.cursors.count { !it.exhausted } },
                storageFailure = storageFailure,
                requiresExplicitLoadMore = requiresExplicitLoadMore,
                pendingRelayCount = relays.values.count { it.hasMore() && it.failureCount < GIVE_UP_FAILURES },
                coverageGapCount = relays.values.sumOf { relay ->
                    relay.cursors.sumOf { it.coverageGaps.size }
                },
                // 時間切れだけでは数えない。起動直後などは、つながっているリレーでも時間切れが続くことがある。
                failedRelayUrls = relays.values.filter { relay ->
                    relay.suppressed || (
                        relay.failureCount >= minOf(maxFailures, settleAfterFailures) &&
                            subscriptions.isRelayConnectionFailing(relay.lane.relayUrl)
                        )
                }.mapTo(linkedSetOf()) { it.lane.relayUrl },
            ),
        )
    }

    private data class RelayState(
        val lane: FeedRelayLane,
        val cursors: MutableList<FilterCursor>,
        var session: SubscriptionSession? = null,
        var opening: Boolean = false,
        var openJob: Job? = null,
        var page: Page? = null,
        var retryJob: Job? = null,
        var hasCompletedInitialPage: Boolean = false,
        var failureCount: Int = 0,
        var closedDisposition: RetryDisposition? = null,
        var suppressed: Boolean = false,
        var isolateFilters: Boolean = false,
        var nextFilterIndex: Int = 0,
        /** 猶予を過ぎても応答がなく、表示境界の決定から外している。 */
        var lagging: Boolean = false,
        /** 直前の取得で猶予内に応答しなかった。次のページでは待たない。 */
        var late: Boolean = false,
        /** 「もっと読む」の取得開始から猶予の間だけ動く。応答時に動いていれば猶予内に応答した。 */
        var graceJob: Job? = null,
        /** 一時停止で中断した取得を、再開時に取り直す。 */
        var needsResume: Boolean = false,
        var resumeWithBackoff: Boolean = false,
        /** 「もっと読む」なしで続けた追いつき取得のページ数。 */
        var catchUpPages: Int = 0,
        /** 一時停止をまたいだ古い取得の結果を捨てるための世代。 */
        var requestToken: Int = 0,
        var oldestReceived: Long? = null,
    )

    private data class FilterCursor(
        var until: Long? = null,
        var limit: Int = DEFAULT_PAGE_SIZE,
        var exhausted: Boolean = false,
        var suppressed: Boolean = false,
        val coverageGaps: MutableSet<Long> = linkedSetOf(),
        /** このフィルターで1ページに受信した最大件数。短いページがリレーの上限によるものかの判定に使う。 */
        var largestPage: Int = 0,
    )

    private data class RequestedFilter(val index: Int, val until: Long?, val limit: Int)

    private data class Page(
        val requested: List<RequestedFilter>,
        /** レーンの最初のページを全員分で取っている。 */
        val initial: Boolean = false,
        /** [HistoryWindow] を渡して取っている。 */
        val windowed: Boolean = false,
        val events: MutableMap<Int, LinkedHashMap<String, NostrEvent>> = mutableMapOf(),
        var visibleAdded: Int = 0,
        /** このページで初めて保存した件数。0 なら重複だけ（または空）のページ。 */
        var newlyStored: Int = 0,
        var overflowed: Boolean = false,
        var commit: FeedPageCommitResult? = null,
        var advanced: Boolean = false,
    )

    private companion object {
        const val DEFAULT_PAGE_SIZE = 30
        const val MAX_EMPTY_VISIBLE_PAGES = 5
        const val MAX_COVERAGE_GAPS = 64
        /** 返却上限をこれより小さくしているリレーはないものとして扱う。 */
        const val MIN_ASSUMED_RELAY_CAP = 10
        const val INITIAL_SETTLE_FAILURES = 2
        /** 諦める回数は[maxFailures]で決めるため、待ち時間だけを使う。 */
        val RETRY_POLICY = RelayRetryPolicy.history()
        const val MAX_CATCH_UP_PAGES = 3
        /** 差分取得で、これだけ続けて失敗したリレーは取りきれないものとして扱う。 */
        const val GIVE_UP_FAILURES = 3
    }
}

private fun String.shortRelay(): String = removePrefix("wss://").removePrefix("ws://").trimEnd('/')

/** [through] の時刻まで、1回 [pageSize] 件で読む。 */
internal data class HistoryWindow(val through: Long, val pageSize: Int)

/** ある時刻までの取得の進み。まだ届いていないリレーを、続きを頼める [idle] と応答待ちの [fetching] に分ける。 */
internal data class WindowProgress(val idle: Int = 0, val fetching: Int = 0, val reached: Int = 0) {
    val isLoaded: Boolean get() = reached > 0 && idle == 0 && fetching == 0
}

internal data class RelayHistoryUiState(
    val isLoading: Boolean,
    val canLoadMore: Boolean,
    val generation: Int,
    val relayCount: Int,
    val successfulInitialRelayCount: Int,
    val isInitialFetchSettled: Boolean,
    val stalledRelayCount: Int,
    val awaitingAuthRelayCount: Int,
    val unfinishedFilterCount: Int,
    val storageFailure: Boolean,
    val requiresExplicitLoadMore: Boolean,
    /** 続きがあり、失敗が続いていないリレーの数。差分取得の完了判定に使う。 */
    val pendingRelayCount: Int,
    val coverageGapCount: Int,
    /** 取得を止めたか、失敗が続いて接続もできないリレー。投稿者の割り当て直しに使う。 */
    val failedRelayUrls: Set<String> = emptySet(),
)

/** このレーンからは何も取らない。[initial] は、まだ最初のページを取っていないか。 */
private fun FeedRelayLane.hasNoAuthorsToFetch(initial: Boolean): Boolean {
    val authors = if (initial && initialAuthors != null) initialAuthors else authors
    return authors != null && authors.isEmpty()
}
