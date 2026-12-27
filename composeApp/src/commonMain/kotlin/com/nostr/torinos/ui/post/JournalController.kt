package com.nostr.torinos.ui.post

import com.nostr.torinos.account.AccountSession
import com.nostr.torinos.engagement.EngagementOperationId
import com.nostr.torinos.engagement.EngagementRequest
import com.nostr.torinos.engagement.NoteEngagementCommand
import com.nostr.torinos.engagement.NoteEngagementState
import com.nostr.torinos.engagement.NoteTarget
import com.nostr.torinos.journal.embeddedRepostTarget
import com.nostr.torinos.journal.JournalActivity
import com.nostr.torinos.journal.JournalActivityClassifier
import com.nostr.torinos.journal.JournalActivityKind
import com.nostr.torinos.journal.ReceivedJournalKinds
import com.nostr.torinos.journal.JournalCatchUpPlan
import com.nostr.torinos.journal.JournalCatchUpPlanner
import com.nostr.torinos.journal.JournalSyncPoint
import com.nostr.torinos.journal.JournalClock
import com.nostr.torinos.journal.JournalCoverage
import com.nostr.torinos.journal.JournalDateNavigator
import com.nostr.torinos.journal.JournalEngagementAggregator
import com.nostr.torinos.journal.JournalEngagementSource
import com.nostr.torinos.journal.JournalEventSource
import com.nostr.torinos.journal.JournalFetchPlanner
import com.nostr.torinos.journal.JournalFetchRequest
import com.nostr.torinos.journal.JournalFetchResult
import com.nostr.torinos.journal.JournalMemberStorage
import com.nostr.torinos.journal.JournalMembers
import com.nostr.torinos.journal.JournalNoteEngagement
import com.nostr.torinos.journal.JournalRangePager
import com.nostr.torinos.journal.JournalReferenceSource
import com.nostr.torinos.journal.JournalRelayRetries
import com.nostr.torinos.journal.JournalTimeline
import com.nostr.torinos.journal.NostrJournalEngagementSource
import com.nostr.torinos.journal.NostrJournalEventSource
import com.nostr.torinos.journal.journalAuthorRoute
import com.nostr.torinos.network.RelayTarget
import com.nostr.torinos.journal.NostrJournalReferenceSource
import com.nostr.torinos.journal.daysOfMonthUntil
import com.nostr.torinos.journal.effectiveJournalKinds
import com.nostr.torinos.journal.isSameMonth
import com.nostr.torinos.journal.journalReferencedEventIds
import com.nostr.torinos.journal.mergeProgressive
import com.nostr.torinos.journal.monthStart
import com.nostr.torinos.journal.nextMonth
import com.nostr.torinos.journal.previousMonth
import com.nostr.torinos.journal.replaceCompleted
import com.nostr.torinos.model.COMMENT_EVENT_KIND
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.interaction.InteractionStatsStore
import com.nostr.torinos.network.ReactionEventStore
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import com.nostr.torinos.model.NostrProfile
import com.nostr.torinos.model.ReactionOption
import com.nostr.torinos.network.ProfileFetchPolicy
import com.nostr.torinos.network.ProfileRepository
import com.nostr.torinos.journal.journalRelayTarget
import com.nostr.torinos.network.RelayStore
import com.nostr.torinos.network.OwnPublishedEvents
import com.nostr.torinos.network.PublishedEvent
import com.nostr.torinos.ui.SafeCoroutineLauncher
import com.nostr.torinos.ui.timeline.NoteDeletionResult
import com.nostr.torinos.ui.timeline.NoteDeletionService
import com.nostr.torinos.ui.timeline.NoteEngagementCoordinator
import com.nostr.torinos.ui.timeline.StateStore
import com.nostr.torinos.util.journalTraceLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.LocalDate

/** プロフィールの取得と監視。テストではネットワークを使わない実装に差し替える。 */
internal interface JournalProfileSource {
    fun cached(pubkeys: Set<String>): Map<String, NostrProfile>
    fun observe(pubkeys: Set<String>): Flow<Map<String, NostrProfile>>
    suspend fun ensure(pubkeys: Set<String>, relayHint: String?)

    object Repository : JournalProfileSource {
        override fun cached(pubkeys: Set<String>) = ProfileRepository.getCached(pubkeys)
        override fun observe(pubkeys: Set<String>) = ProfileRepository.observe(pubkeys)
        // 名前は自分のリレー設定にあるリレーからだけ取れる。設定に無いリレー（プロフィールの人のリレー）なら全リレーに聞く。
        override suspend fun ensure(pubkeys: Set<String>, relayHint: String?) =
            ProfileRepository.ensureProfiles(
                pubkeys,
                ProfileFetchPolicy.CacheFirst(PROFILE_MAX_AGE_MS),
                relayHint?.takeIf { it in RelayStore.enabledRelayUrlsSnapshot() },
            )
    }
}

/**
 * ジャーナル画面の取得と状態遷移。
 * 種類の判定・取得計画・取得済み範囲・日付索引・日付移動・エンゲージメント集計は`journal`パッケージの純粋処理に任せ、
 * ここではジョブの取り消し、世代の確認、状態の更新だけを行う。
 */
internal class JournalController(
    targetPubkey: String? = null,
    accountSession: AccountSession? = null,
    scope: CoroutineScope,
    private val clock: JournalClock = JournalClock(),
    private val eventSource: JournalEventSource = NostrJournalEventSource(route = journalAuthorRoute(accountSession)),
    private val engagementSource: JournalEngagementSource = NostrJournalEngagementSource(),
    private val referenceSource: JournalReferenceSource = NostrJournalReferenceSource(),
    private val profileSource: JournalProfileSource = JournalProfileSource.Repository,
    private val memberStorage: JournalMemberStorage = JournalMemberStorage.Local,
    private val interactionStore: InteractionStatsStore = InteractionStatsStore.shared,
    initialDateSelected: Boolean = false,
    /**
     * 開いた月（今月）を取り終えて空だったら、一度だけ、最後に書いた月へ移る（プロフィール用）。
     * 月初に開くたびに空の月が出ないようにする。取り終えなかったときは空と決めつけず、移らない。
     */
    private val openLatestActiveMonthWhenEmpty: Boolean = false,
    /** このアプリから送ったイベント。表示に当たるものは取り直さずに足す。 */
    private val localEvents: Flow<PublishedEvent> = OwnPublishedEvents.events,
) {
    private val isSelf = targetPubkey == null
    private val ownPubkey = accountSession?.signer?.pubkey
    /** 自分のジャーナルなら自分、他人のジャーナルならその人。メンバーの先頭で、外せない。 */
    private val primaryPubkey: String? = targetPubkey ?: ownPubkey

    private val launcher = SafeCoroutineLauncher(scope, "JournalController")
    private val store = StateStore(JournalState.initial(isSelf, listOfNotNull(primaryPubkey), clock, initialDateSelected).withDerived())
    val state: StateFlow<JournalState> = store.state

    private val engagementCoordinator = NoteEngagementCoordinator(accountSession?.signer)
    private val noteDeletionService = NoteDeletionService(accountSession?.signer, accountSession?.sessionId)

    private var loadJob: Job? = null
    private var backfillJob: Job? = null
    private var engagementJob: Job? = null
    /** 取り終えなかったリレーだけを取り直す。月の移動・リレーの切り替え・手動の更新でやめる。 */
    private val relayRetries = JournalRelayRetries(
        launch = { block -> launcher.launch { block() } },
        log = { message -> log(message) },
    )
    private var profileObserverJob: Job? = null
    private var relayUrl: String? = null
    /**
     * プロフィールのジャーナルで一緒に読むリレー（docs/relay-selection-outbox-design.md 5.2）。
     * null なら [relayUrl] のとおり（null なら有効な全リレーからメンバーごとに振り分ける）。
     * 参照先はまずこの組に聞き、なかった分だけ裏でほかの有効なリレーに聞く。件数は有効な全リレーから取る。
     */
    private var readRelays: Set<String>? = null
    /**
     * もらった種類だけ足して読む、その人の受信用リレー（[readRelays]にないもの）。
     * 一覧は待たせず、届いた分を後から足す（docs/relay-selection-outbox-design.md 5.2）。
     */
    private var inboxRelays: Set<String> = emptySet()
    private val inboxJobs = mutableListOf<Job>()
    private var hasConfiguredRelayUrl = false
    /** 保存したメンバーを読み終えたか。読み終えるまでは、後で取り直さないよう取得を始めない。 */
    private var hasLoadedMembers = !isSelf || ownPubkey == null
    private var candidatesJob: Job? = null
    private var saveJob: Job? = null
    private var monthGeneration = 0L
    private var lastCalendarToggleRequest = 0
    /** TODO(調査用・一時): 月を開いてから一覧を出すまでの取得の回数・件数・時間。 */
    private var loadStats = JournalLoadStats()
    private var visibleNoteIds: Set<String> = emptySet()
    private val loadedEngagementNoteIds = mutableSetOf<String>()
    private val watchedPubkeys = mutableSetOf<String>()
    /** ほかのリレーへ問い合わせ中の参照先。同じものを重ねて聞かない。 */
    private val referencesFetchingElsewhere = mutableSetOf<String>()
    private var nextEngagementOperationId = 0L
    private var catchUpJob: Job? = null
    /** 前回の取り直しを始めた時刻（ミリ秒）。続けて呼ばれても[CATCH_UP_MIN_INTERVAL_MS]は取り直さない。 */
    private var lastCatchUpAtMillis: Long? = null

    private data class LoadToken(val generation: Long, val month: LocalDate)

    /** ログの先頭に付ける識別子。自分のジャーナルと他人のジャーナルを見分ける。 */
    private val logTag = if (isSelf) "self" else "user:${targetPubkey?.take(8)}"

    private fun log(message: () -> String) = journalTraceLog { "$logTag ${message()}" }

    init {
        if (openLatestActiveMonthWhenEmpty) launcher.launch { openLatestActiveMonthIfEmpty() }
        launcher.launch { localEvents.collect(::addPublished) }
        val own = ownPubkey
        if (!hasLoadedMembers && own != null) {
            launcher.launch {
                // 読めなくても自分だけで表示できるよう、失敗は空として扱う。
                val saved = try {
                    memberStorage.load(own)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    emptyList()
                }
                    .filter { it != own }
                    .distinct()
                    .take(JOURNAL_MAX_ADDED_MEMBERS)
                hasLoadedMembers = true
                log { "members loaded saved=${saved.size}" }
                // 開いた直後は何も選ばず自分だけを表示し、保存したメンバーはチップだけ出しておく。
                // 選んでいないメンバーは取得しないので、待たせていた取得は自分の分だけになる。
                applyMembers(listOf(own) + saved, selected = emptySet())
                loadMonth(store.value.selectedMonth)
            }
        }
    }

    fun consumeEngagementError() = update { it.copy(engagementError = null) }

    /** 手元検索。取得済みの行を絞るだけで、取得はしない。 */
    fun setSearchQuery(query: String) = update { it.copy(searchQuery = query) }

    private suspend fun openLatestActiveMonthIfEmpty() {
        val today = clock.today()
        val thisMonth = today.monthStart()
        // 今月の最初の読み込みが落ち着くのを待つ。その前に別の月へ移ったら何もしない。
        // 落ち着いた時点で取り終えていなければ移らない（後で取り直しが終わったときに急に飛ばない）。
        val opened = store.state.first { state ->
            state.selectedMonth != thisMonth || state.isDateSelected ||
                (hasConfiguredRelayUrl && !state.isLoading && !state.isBackfilling)
        }
        if (opened.selectedMonth != thisMonth || opened.isDateSelected || opened.visibleEntries.isNotEmpty()) return
        if (!opened.coverage.hasLoadedMonth(thisMonth, opened.kinds, today, opened.fetchMembers)) return
        val members = opened.fetchMembers
        val request = JournalFetchPlanner.latestBefore(
            kinds = opened.kinds,
            members = members,
            relayUrl = relayUrl,
            until = clock.startOfDay(thisMonth) - 1,
        ) ?: return
        val generation = monthGeneration
        val result = eventSource.fetch(request.forReadRelays())
        val classifyMembers = JournalMembers(members)
        val latest = result.events
            .filter { event ->
                JournalActivityClassifier.classify(event, classifyMembers).values.any { roles -> roles.any { it in opened.kinds } }
            }
            .maxByOrNull { it.createdAt }
            ?: return
        // 探している間に利用者が月や日を動かしたら、そちらを優先する。
        if (generation != monthGeneration || store.value.selectedMonth != thisMonth) return
        val date = clock.dateOf(latest.createdAt)
        log { "openLatestActiveMonth empty=$thisMonth -> $date" }
        loadMonth(date.monthStart(), selectedDate = date)
    }

    /** 画面で明示的に選んだ種類。空なら既定の種類を表示する。 */
    fun setKinds(selected: Set<JournalActivityKind>) {
        val effective = effectiveJournalKinds(selected)
        if (effective == store.value.kinds) return
        log { "setKinds selected=$selected effective=$effective" }
        update { it.copy(kinds = effective) }
        loadMonth(store.value.selectedMonth)
    }

    /**
     * メンバーを追加して選び、追加した人の分を取る。
     * 誰も選んでいなければ追加した人だけを、選んでいればその選択に足して表示する。
     * 保存したメンバーを読み終える前は、読み込みで上書きされるため受け付けない。
     */
    fun addMember(pubkey: String) {
        val current = store.value
        if (!hasLoadedMembers || !current.canAddMember || pubkey in current.members) return
        saveAndApplyMembers(current.members + pubkey, selected = current.selectedMembers + pubkey)
    }

    /** メンバーを外す。先頭（自分、または開いた人）は外せない。 */
    fun removeMember(pubkey: String) {
        val current = store.value
        if (!hasLoadedMembers || pubkey == primaryPubkey || pubkey !in current.members) return
        saveAndApplyMembers(current.members - pubkey)
    }

    /**
     * メンバーの選択を切り替える。誰も選んでいなければ先頭のメンバーだけを表示する。
     * 取得するのは表示中のメンバーだけなので、表示することになった人の分がこの月で足りなければ取る。
     * 外すときは取得済みの分を残し、また選べばすぐ出す。
     */
    fun toggleMemberSelection(pubkey: String) {
        update { state ->
            if (pubkey !in state.members) return@update state
            val selected = state.selectedMembers
            state.copy(selectedMembers = if (pubkey in selected) selected - pubkey else selected + pubkey)
        }
        val current = store.value
        if (!current.hasLoadedMonthFor(current.fetchMembers, clock.today())) {
            loadMonth(current.selectedMonth)
        }
    }

    /**
     * メンバー候補を、先頭のメンバー（自分、または開いた人）と直近のやりとりが多い順に集める。
     * 集計はやりとりの置き場（[InteractionStatsStore]）に任せる。置き場は保存した結果をすぐ出し、古ければ裏で取り直す。
     * 保存した結果がないときは、届いた分で並べた途中の結果も流れてくる。
     */
    fun loadMemberCandidates() {
        val subject = primaryPubkey ?: return
        interactionStore.request(subject)
        if (candidatesJob?.isActive == true) return
        candidatesJob = launcher.launch {
            combine(interactionStore.observe(subject), interactionStore.loading) { summary, loading ->
                // 置き場がまだ何も持っていないうちは、取得が始まる前でも読み込み中として扱う（「見つかりませんでした」を出さない）。
                summary to (subject in loading || summary == null)
            }.distinctUntilChanged().collect { (summary, isLoading) ->
                val ranked = summary?.ranked.orEmpty()
                    .take(CANDIDATE_LIMIT)
                    .map { (pubkey, stats) -> JournalMemberCandidate(pubkey, stats.total) }
                update {
                    it.copy(
                        memberCandidates = JournalMemberCandidates(
                            isLoading = isLoading,
                            candidates = ranked,
                            fetchedAtMillis = summary?.fetchedAtMillis?.takeIf { at -> at > 0 },
                        ),
                    )
                }
                watchProfiles(ranked.mapTo(mutableSetOf()) { it.pubkey })
            }
        }
    }

    /** 今日より先の日は記録がないため選ばせない。 */
    fun selectDate(date: LocalDate) {
        if (date > clock.today()) return
        update { JournalCalendarReducer.reduce(it, JournalCalendarAction.SelectDate(date)) }
        loadDate(date)
    }

    /** カレンダーの日を押したとき。選んでいる日をもう一度押したら選ぶのをやめ、月の一覧へ戻す。 */
    fun toggleDate(date: LocalDate) {
        val current = store.value
        if (current.isDateSelected && current.selectedDate == date) {
            setDateSelected(false)
        } else {
            selectDate(date)
        }
    }

    fun previousDate() {
        val current = store.value
        navigateDate(JournalDateNavigator.previous(current.selectedDate, current::datesWithEntries))
    }

    fun nextDate() {
        val current = store.value
        JournalDateNavigator.next(current.selectedDate, clock.today(), current::datesWithEntries)
            ?.let(::navigateDate)
    }

    fun goToToday() = navigateDate(clock.today())

    fun toggleDateSelection() = setDateSelected(!store.value.isDateSelected)

    // 画面へ戻ると LaunchedEffect が再起動するため、処理済みの要求は再実行しない。
    fun applyCalendarToggleRequest(request: Int) {
        if (request <= lastCalendarToggleRequest) return
        lastCalendarToggleRequest = request
        toggleDateSelection()
    }

    fun previousMonth() {
        val current = store.value
        val previous = current.selectedMonth.previousMonth()
        loadMonth(
            previous,
            selectedDate = JournalDateNavigator.lastInMonthOrEnd(previous, clock.today(), current::datesWithEntries),
        )
    }

    fun nextMonth() {
        val current = store.value
        val next = current.selectedMonth.nextMonth()
        val today = clock.today()
        if (next > today.monthStart()) return
        loadMonth(next, selectedDate = JournalDateNavigator.firstInMonthOrStart(next, today, current::datesWithEntries))
    }

    /**
     * 画面に出たとき・前面に戻ったときに、最後に取り終えた時刻からの分を取り直して足す
     * （docs/journal-catch-up-design.md 4.3）。読み込み中と、前回から[CATCH_UP_MIN_INTERVAL_MS]以内は何もしない。
     */
    fun catchUp() {
        val current = store.value
        if (!hasConfiguredRelayUrl || !hasLoadedMembers || currentMembers() == null) return
        if (current.isLoading || current.isBackfilling || catchUpJob?.isActive == true) return
        val nowMillis = clock.nowMillis()
        val last = lastCatchUpAtMillis
        if (last != null && nowMillis - last < CATCH_UP_MIN_INTERVAL_MS) return
        val plan = JournalCatchUpPlanner.plan(current.coverage, current.kinds, current.fetchMembers, relayUrl, clock)
        log { "catchUp plan=${plan.describe()}" }
        when (plan) {
            JournalCatchUpPlan.None -> Unit
            is JournalCatchUpPlan.Reload -> {
                lastCatchUpAtMillis = nowMillis
                loadedEngagementNoteIds.clear()
                update { state -> state.copy(coverage = plan.dates.fold(state.coverage) { coverage, date -> coverage.forgetDate(date) }) }
                if (plan.dates.any { it.isSameMonth(current.selectedMonth) }) loadMonth(current.selectedMonth)
            }
            is JournalCatchUpPlan.Fetch -> {
                lastCatchUpAtMillis = nowMillis
                runCatchUp(plan, startedAt = nowMillis / 1_000)
            }
        }
    }

    private fun runCatchUp(plan: JournalCatchUpPlan.Fetch, startedAt: Long) {
        val token = LoadToken(monthGeneration, store.value.selectedMonth)
        catchUpJob = launcher.launch {
            try {
                fetchFromInbox(plan.requests)
                val results = fetchAll(plan.requests)
                if (!isCurrent(token)) return@launch logStale("catchUp", token)
                val accepted = applyResults(results, replace = false, syncAt = startedAt, syncWithoutDates = true)
                scheduleRelayRetries(results)
                log { "catchUp done since=${plan.since} accepted=${accepted.size} ${store.value.summary()}" }
                // 離れていた間に付いたリアクションを出す。表示中の投稿は今取り、ほかはスクロールで表示に入ったときに取る。
                loadedEngagementNoteIds.clear()
                visibleNoteIds.takeIf { it.isNotEmpty() }?.let(::fetchEngagement)
                fetchReferences(accepted)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // 取り直しは裏の処理なので、失敗は表示せず次の機会に同じ起点から取る。
                log { "catchUp failed: ${e::class.simpleName}: ${e.message}" }
            }
        }
    }

    /** 自分が送ったイベントを、表示中のメンバーと種類に当たり、選んだリレーが受け取っていれば足す。 */
    private fun addPublished(published: PublishedEvent) {
        if (!hasConfiguredRelayUrl) return
        val relay = relayUrl
        if (relay != null && relay !in published.relays) return
        val members = currentMembers() ?: return
        val state = store.value
        val event = published.event
        if (state.timeline[event.id] != null) return
        val roles = JournalActivityClassifier.classify(event, members)
        val shownKinds = roles.filterKeys { it in state.fetchMembers }.values.flatten().filter { it in state.kinds }
        if (shownKinds.isEmpty()) return
        val reading = readRelays?.let { if (shownKinds.any { kind -> kind in ReceivedJournalKinds }) it + inboxRelays else it }
        if (reading?.none { it in published.relays } == true) return
        log { "published added id=${event.id.take(8)} kind=${event.kind}" }
        update { it.copy(timeline = it.timeline.upsert(listOf(JournalActivity(event, clock.dateOf(event.createdAt), roles)))) }
        launcher.launch { fetchReferences(listOf(event)) }
    }

    fun refresh() {
        val current = store.value
        if (current.isDateSelected) {
            loadDate(current.selectedDate, force = true)
        } else {
            loadMonth(current.selectedMonth, refresh = true)
        }
    }

    /** 一緒に読んでいるリレー（読む優先順）。画面を作り直したときに、同じ組を選び続けるために使う。 */
    val readRelayUrls: List<String> get() = readRelays.orEmpty().toList()

    /**
     * [urls] を一緒に読む。空なら有効な全リレー（振り分け）。同じ組なら読み直さない。
     * [inbox] はもらった種類のときだけ足して読む。変わっても読み直さず、増えた分だけを足す。
     */
    fun setReadRelays(urls: Set<String>, inbox: Set<String> = emptySet()) {
        val next = urls.takeIf { it.isNotEmpty() }
        val nextInbox = if (next == null) emptySet() else inbox - next
        val addedInbox = nextInbox - inboxRelays
        inboxRelays = nextInbox
        if (hasConfiguredRelayUrl && relayUrl == null && readRelays == next) {
            log { "setReadRelays unchanged urls=$next inbox=$nextInbox isLoading=${store.value.isLoading}" }
            if (store.value.isLoading) {
                loadMonth(store.value.selectedMonth)
            } else if (addedInbox.isNotEmpty()) {
                fetchMonthFromInbox(addedInbox)
            }
            return
        }
        log { "setReadRelays urls=$next inbox=$nextInbox (previous=$readRelays) -> reset" }
        hasConfiguredRelayUrl = true
        relayUrl = null
        readRelays = next
        loadMonth(store.value.selectedMonth, reset = true)
    }

    fun setRelayUrl(url: String?) {
        if (hasConfiguredRelayUrl && relayUrl == url && readRelays == null) {
            log { "setRelayUrl unchanged url=$url isLoading=${store.value.isLoading}" }
            if (store.value.isLoading) loadMonth(store.value.selectedMonth)
            return
        }
        log { "setRelayUrl url=$url (previous=$relayUrl) -> reset" }
        hasConfiguredRelayUrl = true
        relayUrl = url
        readRelays = null
        inboxRelays = emptySet()
        loadMonth(store.value.selectedMonth, reset = true)
    }

    fun setVisibleNoteIds(noteIds: Set<String>) {
        val timeline = store.value.timeline
        val available = noteIds.filterTo(mutableSetOf()) { id ->
            timeline[id]?.event?.kind.let { it == 1 || it == COMMENT_EVENT_KIND }
        }
        if (available == visibleNoteIds) return
        visibleNoteIds = available
        val missing = available - loadedEngagementNoteIds
        log { "visibleNotes requested=${noteIds.size} available=${available.size} needEngagement=${missing.size}" }
        if (missing.isNotEmpty()) fetchEngagement(missing)
    }

    fun react(eventId: String, eventPubkey: String) = runEngagementOperation(
        eventId,
        EngagementRequest.AddLike,
        NoteEngagementCommand.AddLike(NoteTarget(eventId, eventPubkey)),
        "リアクションの送信に失敗しました",
    )

    fun unreact(eventId: String) {
        val reactionEventId = store.value.engagementOf(eventId).summary.ownLikeEventId ?: return
        runEngagementOperation(
            eventId,
            EngagementRequest.RemoveLike,
            NoteEngagementCommand.RemoveReaction(reactionEventId),
            "リアクションの解除に失敗しました",
        )
    }

    fun reactWithEmoji(eventId: String, eventPubkey: String, option: ReactionOption) = runEngagementOperation(
        eventId,
        EngagementRequest.AddEmoji(option),
        NoteEngagementCommand.AddEmoji(NoteTarget(eventId, eventPubkey), option),
        "リアクションの送信に失敗しました",
    )

    fun unreactWithEmoji(eventId: String, option: ReactionOption) {
        val reactionEventId = store.value.engagementOf(eventId).summary.ownEmojiReactionEventIds[option.key] ?: return
        runEngagementOperation(
            eventId,
            EngagementRequest.RemoveEmoji(option),
            NoteEngagementCommand.RemoveReaction(reactionEventId),
            "リアクションの解除に失敗しました",
        )
    }

    fun repost(event: NostrEvent) = runEngagementOperation(
        event.id,
        EngagementRequest.AddRepost,
        NoteEngagementCommand.AddRepost(event),
        "リポストの送信に失敗しました",
    )

    fun unrepost(eventId: String) {
        val repostEventId = store.value.engagementOf(eventId).summary.ownRepostEventId ?: return
        runEngagementOperation(
            eventId,
            EngagementRequest.RemoveRepost,
            NoteEngagementCommand.RemoveRepost(repostEventId),
            "リポストの解除に失敗しました",
        )
    }

    fun showNoteDeleteDialog(event: NostrEvent) =
        update { it.copy(noteDeleteDialog = JournalNoteDeleteDialogState(event)) }

    fun dismissNoteDeleteDialog() =
        update { if (it.noteDeleteDialog?.isDeleting == true) it else it.copy(noteDeleteDialog = null) }

    fun deleteSelectedNote() {
        val dialog = store.value.noteDeleteDialog ?: return
        if (dialog.isDeleting) return
        update { it.copy(noteDeleteDialog = dialog.copy(isDeleting = true, error = null)) }
        launcher.launch {
            val result = noteDeletionService.delete(dialog.event)
            log { "deleteNote id=${dialog.event.id.take(8)} result=${result::class.simpleName}" }
            update { current ->
                when (result) {
                    NoteDeletionResult.Deleted -> current.copy(
                        timeline = current.timeline.remove(dialog.event.id),
                        noteDeleteDialog = null,
                    )
                    NoteDeletionResult.MissingSigner -> current.withDeleteError("秘密鍵が設定されていません")
                    NoteDeletionResult.NotOwner -> current.withDeleteError("自分の投稿だけ削除できます")
                    is NoteDeletionResult.Failed -> current.withDeleteError(
                        result.cause.message ?: "投稿の削除要求を送信できませんでした",
                    )
                }
            }
        }
    }

    fun close() {
        catchUpJob?.cancel()
        loadJob?.cancel()
        backfillJob?.cancel()
        engagementJob?.cancel()
        profileObserverJob?.cancel()
        candidatesJob?.cancel()
    }

    /** 自分のジャーナルだけ保存する。他人のジャーナルで足したメンバーは、その画面を開いている間だけ。 */
    private fun saveAndApplyMembers(members: List<String>, selected: Set<String>? = null) {
        applyMembers(members, selected)
        val own = ownPubkey ?: return
        if (!isSelf) return
        // 続けて操作しても古い一覧で上書きしないよう、前の保存を待ってから書く。
        val previous = saveJob
        saveJob = launcher.launch {
            previous?.join()
            memberStorage.save(own, members.filter { it != own })
        }
    }

    /**
     * メンバーを入れ替える。取得済みの行は捨てずに新しいメンバーで判定し直し、外した人の取得記録だけ消す。
     * 追加した人が表示中なら、その人の分だけを取る（ほかの人は取得済みなので取り直さない）。
     * [selected]を渡せば選択を置き換え、渡さなければ残ったメンバーの選択を保つ。
     */
    private fun applyMembers(members: List<String>, selected: Set<String>? = null) {
        val previous = store.value.members
        if (members == previous) return
        val added = members - previous.toSet()
        val removed = previous - members.toSet()
        log { "applyMembers count=${members.size} added=${added.size} removed=${removed.size}" }
        val classification = JournalMembers(members.toSet())
        update {
            it.copy(
                members = members,
                selectedMembers = (selected ?: it.selectedMembers) intersect members.toSet(),
                timeline = it.timeline.reclassify { event -> JournalActivityClassifier.classify(event, classification) },
                coverage = it.coverage.forgetMembers(removed),
            )
        }
        watchProfiles(members.toSet())
        // 選んでいた人を外して先頭のメンバーだけの表示に戻ったときは、その分が足りなければ取る。
        val current = store.value
        val needsFetch = added.any { it in current.fetchMembers } ||
            (removed.isNotEmpty() && !current.hasLoadedMonthFor(current.fetchMembers, clock.today()))
        if (needsFetch) loadMonth(current.selectedMonth)
    }

    /** 種類の判定に使う全メンバー。取得は[JournalState.fetchMembers]だけを対象にする。 */
    private fun currentMembers(): JournalMembers? =
        store.value.members.takeIf { it.isNotEmpty() }?.let { JournalMembers(it.toSet()) }

    private fun setDateSelected(selected: Boolean) {
        if (store.value.isDateSelected == selected) return
        update { JournalCalendarReducer.reduce(it, JournalCalendarAction.SetDateSelected(selected)) }
    }

    private fun navigateDate(date: LocalDate) {
        if (date.isSameMonth(store.value.selectedMonth)) {
            selectDate(date)
        } else {
            loadMonth(date.monthStart(), selectedDate = date)
        }
    }

    /**
     * 月を開く。選択日を先に取り、続けて月の残りの日を裏で取る。
     * [refresh]はその月を取り直す。取得が完了した日だけ結果で置き換え、失敗した日は既存を残す。
     * [reset]はリレー切り替えで、選んだリレーから取った状態を捨てる。ID で取った参照先は中身が変わらないため残す。
     */
    private fun loadMonth(
        month: LocalDate,
        selectedDate: LocalDate? = null,
        refresh: Boolean = false,
        reset: Boolean = false,
    ) {
        loadJob?.cancel()
        backfillJob?.cancel()
        engagementJob?.cancel()
        visibleNoteIds = emptySet()
        monthGeneration += 1
        val monthStart = month.monthStart()
        val token = LoadToken(monthGeneration, monthStart)
        loadStats = JournalLoadStats()
        val today = clock.today()
        val current = store.value
        // 種類やメンバーの切り替えでは、待っている取り直しを続ける（取得済みの記録はもう付いている）。
        if (reset || refresh || monthStart != current.selectedMonth) relayRetries.cancelAll()
        // 受信用リレーからの取得は、月を移っても最後まで続ける（取得済みの月へ戻ったときに取り直さないため）。
        if (reset || refresh) cancelInboxJobs()
        val nextSelectedDate = selectedDate?.takeIf { it.isSameMonth(monthStart) }
            ?: current.selectedDate.takeIf { it.isSameMonth(monthStart) }
            ?: monthStart

        log {
            "loadMonth month=$monthStart selected=$nextSelectedDate refresh=$refresh reset=$reset " +
                "generation=$monthGeneration kinds=${current.kinds}"
        }
        val members = currentMembers()
        if (members == null) {
            log { "loadMonth aborted: no signer" }
            update {
                it.copy(
                    selectedMonth = monthStart,
                    selectedDate = nextSelectedDate,
                    timeline = JournalTimeline.Empty,
                    coverage = JournalCoverage(),
                    isLoading = false,
                    error = "秘密鍵が設定されていません",
                )
            }
            return
        }
        if (reset) loadedEngagementNoteIds.clear()
        if (refresh) loadedEngagementNoteIds -= current.timeline.eventIdsOn(monthStart.daysOfMonthUntil(today))

        update { state ->
            var next = if (reset) {
                state.copy(
                    timeline = JournalTimeline.Empty,
                    coverage = JournalCoverage(),
                    engagement = emptyMap(),
                )
            } else {
                state
            }
            if (refresh) next = next.copy(coverage = next.coverage.forgetMonth(monthStart))
            next.copy(
                selectedMonth = monthStart,
                selectedDate = nextSelectedDate,
                error = null,
                // 前の月の取得を途中でやめた場合も、ここで戻す（取得するなら下でまた立てる）。
                isBackfilling = false,
            )
        }
        val kinds = store.value.kinds
        // 取得するのは表示中のメンバーだけ。種類の判定（[members]）は非表示のメンバーも含めて行う。
        val targets = store.value.fetchMembers
        if (!hasConfiguredRelayUrl || !hasLoadedMembers) {
            log { "loadMonth skipped: relay=$hasConfiguredRelayUrl members=$hasLoadedMembers" }
            // リレーとメンバーがそろったら読み込むので、それまでは読み込み中のままにする（「ありません」を出さない）。
            return
        }
        if (store.value.coverage.hasLoadedMonth(monthStart, kinds, today, targets)) {
            log { "loadMonth cached: $monthStart already loaded for $kinds ${store.value.summary()}" }
            update { it.copy(isLoading = false) }
            // 月の取得の最後にまとめて取る参照先は、取得中に月を離れると取れていないことがある。
            loadJob = launcher.launch { fetchReferences(store.value.monthEvents(monthStart, kinds)) }
            return
        }

        update { it.copy(isLoading = true, isBackfilling = true) }
        val initialJob = launcher.launch {
            try {
                val coverage = store.value.coverage
                val monthReceived =
                    JournalFetchPlanner.willFetchMonthReceived(monthStart, today, kinds, coverage, targets)
                // 月の一覧は月の取得がそろってから出すため、選択日だけを先に取っても早く出せない。
                // 月の範囲の取得に任せ、1日分の取得を挟まない（範囲の取得はその日も取り直すため二度手間になる）。
                val initialRequests = if (store.value.isDateSelected) {
                    val initialMissing = coverage.missingByMember(nextSelectedDate, kinds, targets).let { missing ->
                        if (monthReceived) missing.withoutReceived() else missing
                    }
                    JournalFetchPlanner.forDate(nextSelectedDate, initialMissing, relayUrl, clock)
                } else {
                    emptyList()
                }
                val startedAt = clock.nowMillis() / 1_000
                fetchFromInbox(initialRequests)
                val results = fetchAll(initialRequests)
                if (!isCurrent(token)) return@launch logStale("initial", token)
                val accepted = applyResults(results, replace = refresh, syncAt = startedAt)
                scheduleRelayRetries(results)
                update { it.copy(isLoading = false) }
                log { "initial done date=$nextSelectedDate ${store.value.summary()}" }
                fetchReferences(accepted)
                watchProfiles(targets)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                log { "initial failed: ${e::class.simpleName}: ${e.message}" }
                if (isCurrent(token)) {
                    update { it.copy(isLoading = false, error = e.message ?: "ジャーナルの読み込みに失敗しました") }
                }
            }
        }
        loadJob = initialJob
        backfillJob = launcher.launch {
            // 選択日の取得（または、その間に選び直した日の取得）と取り合わないよう、初回取得の後に始める。
            initialJob.join()
            try {
                backfillMonth(token, kinds, today, replace = refresh)
            } finally {
                if (isCurrent(token)) update { it.copy(isBackfilling = false) }
            }
        }
    }

    /**
     * 月の残りの日を、日ごとではなく範囲で取る。件数の上限に届いたら、取り切れた日だけを反映して続きを取る。
     * 対象は始めた時点の表示中のメンバー。
     */
    private suspend fun backfillMonth(
        token: LoadToken,
        kinds: Set<JournalActivityKind>,
        today: LocalDate,
        replace: Boolean,
    ) {
        log { "backfill start month=${token.month}" }
        try {
            val current = store.value
            val requests = JournalFetchPlanner.forRange(
                token.month.daysOfMonthUntil(today), current.coverage, kinds, current.fetchMembers, relayUrl, clock,
            )
            fetchFromInbox(requests)
            // 投稿などともらったいいねはフィルターが違う別の取得なので、並べて取る。
            val fetched = coroutineScope {
                requests.map { request -> async { request to fetchPages(token, request, replace) } }.awaitAll()
            }
            if (fetched.any { it.second == null }) return
            fetched.forEach { (request, paged) -> scheduleRelayRetries(request, paged!!.retryRelays) }
            log { "backfill done month=${token.month} ${store.value.summary()}" }
            val fetchedStats = loadStats.snapshot()
            // 参照先は日ごとではなく、月の分がそろってから1回で取る。返信の親やいいねの対象が
            // 同じ月の自分の投稿なら、取得済みの行から解決できる。
            fetchReferences(store.value.monthEvents(token.month, kinds))
            // 月一覧は名前がそろってから出す（16進のまま出て後から差し替わらないように）。待ちには上限がある。
            awaitWatchedProfiles()
            log { monthStatLine(token.month, kinds, fetchedStats) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            log { "backfill failed: ${e::class.simpleName}: ${e.message}" }
            if (isCurrent(token)) {
                update { it.copy(isLoading = false, error = e.message ?: "ジャーナルの月間データの読み込みに失敗しました") }
            }
        }
    }

    /**
     * [request]の範囲を、打ち切られるたびに`until`を下げて取る。取り切れた日は取得済みにし（[replace]なら置き換え）、
     * 取り切れなかった日のイベントは足すだけにする。[token]の月を離れたら null。
     * [token]が null なら世代を見ない（取り直しは`JournalRelayRetries.cancelAll`で処理ごと止める）。
     * [record]が false なら足すだけで、取得済みにしない（受信用リレーだけの取得）。
     */
    private suspend fun fetchPages(
        token: LoadToken?,
        request: JournalFetchRequest,
        replace: Boolean,
        record: Boolean = true,
    ): PagedFetch? {
        val pager = JournalRangePager(request, clock)
        val accepted = mutableListOf<NostrEvent>()
        // 今日が取り切れるのは最初のページを始めた時刻まで（後のページは`until`を下げて古い分を取る）。
        // リレーごとの取り直し（[token]が null）はそのリレーの分しか取らないので、取り終えた時刻にしない。
        val syncAt = if (token != null) clock.nowMillis() / 1_000 else null
        while (true) {
            // 2ページ目からは、上限に届いたリレーごとのリクエストになる。並べて送る。
            val pages = pager.next()
            if (pages.isEmpty()) break
            val results = fetchAll(pages)
            if (token != null && !isCurrent(token)) {
                logStale("backfill ${request.kinds}", token)
                return null
            }
            val outcome = pager.accept(results)
            if (outcome.closedDates.isNotEmpty() || outcome.events.isNotEmpty()) {
                accepted += applyResults(
                    listOf(
                        JournalFetchResult(
                            request.copy(dates = if (record) outcome.closedDates else emptyList()),
                            outcome.events,
                            complete = true,
                            allRelaysFinished = outcome.allRelaysFinished,
                        ),
                    ),
                    replace,
                    syncAt = syncAt,
                )
            }
        }
        val leftovers = pager.leftovers()
        if (leftovers.isNotEmpty()) {
            log { "backfill left ${leftovers.size} events unrecorded" }
            accepted += applyResults(
                listOf(JournalFetchResult(request.copy(dates = emptyList()), leftovers, complete = false)),
                replace,
            )
        }
        return PagedFetch(accepted, pager.retryRelays)
    }

    private class PagedFetch(val accepted: List<NostrEvent>, val retryRelays: Set<String>)

    private fun scheduleRelayRetries(results: List<JournalFetchResult>) {
        results.forEach { scheduleRelayRetries(it.request, it.retryRelays) }
    }

    /**
     * [relays]で取り終えなかった[request]を、そのリレーだけに送り直す。届いた分は足すだけにする（置き換えない）。
     * 取得済みの記録は、ほかのリレーで取り終えた時点で付いている。
     * 種類やメンバーを切り替えても続け、月の移動・リレーの切り替え・手動の更新でやめる（`loadMonth`）。
     */
    private fun scheduleRelayRetries(request: JournalFetchRequest, relays: Set<String>, record: Boolean = true) {
        relays.forEach { url ->
            relayRetries.schedule(url) { retryUrl ->
                val retry = request.copy(target = journalRelayTarget(retryUrl))
                val fetched = (if (record) fetchPages(null, retry, replace = false) else fetchInboxPages(retry))
                    ?: return@schedule true
                if (fetched.accepted.isNotEmpty()) {
                    log { "retry relay=$retryUrl kinds=${request.kinds} accepted=${fetched.accepted.size}" }
                    fetchReferences(fetched.accepted)
                }
                retryUrl !in fetched.retryRelays
            }
        }
    }

    /**
     * [requests]のうちもらった種類を、受信用リレー（[relays]）にも裏で聞き、届いた分を足す。
     * 一覧を待たせないよう終わりを待たず、取得済みの記録も付けない（記録は[readRelays]の取得が付ける）。
     */
    private fun fetchFromInbox(requests: List<JournalFetchRequest>, relays: Set<String> = inboxRelays) {
        if (relays.isEmpty()) return
        inboxJobs.removeAll { !it.isActive }
        requests.filter { it.target == RelayTarget.AllEnabled && ReceivedJournalKinds.containsAll(it.kinds) }.forEach { request ->
            inboxJobs += launcher.launch {
                try {
                    val startedAt = clock.nowMillis()
                    val fetched = fetchInboxPages(request.copy(target = RelayTarget.Explicit(relays))) ?: return@launch
                    log { "inbox relays=$relays accepted=${fetched.accepted.size} ms=${clock.nowMillis() - startedAt}" }
                    scheduleRelayRetries(request, fetched.retryRelays, record = false)
                    if (fetched.accepted.isNotEmpty()) fetchReferences(fetched.accepted)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // 裏で足すだけなので、失敗は表示しない。
                    log { "inbox failed: ${e::class.simpleName}: ${e.message}" }
                }
            }
        }
    }

    private suspend fun fetchInboxPages(request: JournalFetchRequest): PagedFetch? {
        if (request.dates.isNotEmpty()) return fetchPages(null, request, replace = false, record = false)
        // 取り直し（`catchUp`）は、丸ごと取る日が無いことがある。
        val result = fetchAll(listOf(request)).single()
        return PagedFetch(applyResults(listOf(result), replace = false), result.retryRelays)
    }

    /** 表示中の月のもらった種類を、後から加わった受信用リレー（[relays]）から足す。 */
    private fun fetchMonthFromInbox(relays: Set<String>) {
        val state = store.value
        val requests = JournalFetchPlanner.forRange(
            state.selectedMonth.daysOfMonthUntil(clock.today()),
            JournalCoverage(),
            state.kinds intersect ReceivedJournalKinds,
            state.fetchMembers,
            relayUrl = null,
            clock,
        )
        fetchFromInbox(requests, relays)
    }

    private fun cancelInboxJobs() {
        inboxJobs.forEach { it.cancel() }
        inboxJobs.clear()
    }

    /** 選択中の月の1日を開く。[force]なら取得済みでも取り直し、完了した分だけ結果で置き換える。 */
    private fun loadDate(date: LocalDate, force: Boolean = false) {
        loadJob?.cancel()
        engagementJob?.cancel()
        visibleNoteIds = emptySet()
        val current = store.value
        if (force) loadedEngagementNoteIds -= current.timeline.eventIdsOn(listOf(date))
        update { it.copy(selectedMonth = date.monthStart(), selectedDate = date, error = null) }
        if (currentMembers() == null) return
        val token = LoadToken(monthGeneration, date.monthStart())
        val targets = current.fetchMembers
        val missing = if (force) {
            targets.associateWith { current.kinds }
        } else {
            current.coverage.missingByMember(date, current.kinds, targets)
        }
        log { "loadDate date=$date force=$force missing=$missing" }
        if (missing.isEmpty() || !hasConfiguredRelayUrl || !hasLoadedMembers) {
            update { it.copy(isLoading = false) }
            loadJob = launcher.launch {
                fetchReferences(store.value.timeline.entries(date, current.kinds).map { it.event })
            }
            return
        }
        update { it.copy(isLoading = true) }
        loadJob = launcher.launch {
            try {
                val startedAt = clock.nowMillis() / 1_000
                val requests = JournalFetchPlanner.forDate(date, missing, relayUrl, clock)
                fetchFromInbox(requests)
                val results = fetchAll(requests)
                if (!isCurrent(token)) return@launch logStale("date $date", token)
                val accepted = applyResults(results, replace = force, syncAt = startedAt)
                scheduleRelayRetries(results)
                update { it.copy(isLoading = false) }
                log { "loadDate done date=$date entries=${store.value.visibleEntries.size} ${store.value.summary()}" }
                fetchReferences(accepted)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                log { "loadDate failed: ${e::class.simpleName}: ${e.message}" }
                if (isCurrent(token)) {
                    update { it.copy(isLoading = false, error = e.message ?: "この日の投稿の読み込みに失敗しました") }
                }
            }
        }
    }

    /** 一緒に読むリレーがあれば、全リレーへの要求をそのリレーへ向ける。取り直し（1本を決めた要求）はそのまま。 */
    private fun JournalFetchRequest.forReadRelays(): JournalFetchRequest {
        val relays = readRelays ?: return this
        return if (target == RelayTarget.AllEnabled) copy(target = RelayTarget.Explicit(relays)) else this
    }

    private fun isCurrent(token: LoadToken): Boolean =
        monthGeneration == token.generation && store.value.selectedMonth == token.month

    private suspend fun fetchAll(requests: List<JournalFetchRequest>): List<JournalFetchResult> =
        coroutineScope {
            requests.map { request ->
                async {
                    eventSource.fetch(request.forReadRelays()).also { result ->
                        loadStats.record(result)
                        log {
                            val dates = request.dates.let {
                                when {
                                    it.isEmpty() -> "-"
                                    it.size == 1 -> "${it.single()}"
                                    else -> "${it.first()}..${it.last()}(${it.size}d)"
                                }
                            }
                            "fetch dates=$dates kinds=${request.kinds} target=${request.target} " +
                                "eventKinds=${request.filters.map { it.kinds }} until=${request.filters.firstOrNull()?.until} " +
                                "events=${result.events.size} complete=${result.complete} truncatedAt=${result.truncatedAt}"
                        }
                    }
                }
            }.awaitAll()
        }

    /**
     * TODO(調査用・一時): 月を開いてから一覧を出すまでのまとめ。`grep '\[Journal\] .*stat month'` で拾う。
     * [fetched]は月の取得が終わった時点（参照先と名前を待つ前）。日ごとの件数の分布から、日ごと・範囲の取り方を比べる。
     */
    private fun monthStatLine(month: LocalDate, kinds: Set<JournalActivityKind>, fetched: JournalLoadStats.Snapshot): String {
        val state = store.value
        val perDay = state.timeline.countsByDate(month, kinds, state.visibleMembers).values.sortedDescending()
        val total = loadStats.snapshot()
        return "stat month month=$month mode=${if (state.isDateSelected) "day" else "month"} " +
            "members=${state.fetchMembers.size} kinds=${kinds.joinToString(",")} " +
            "requests=${fetched.requests} received=${fetched.events} fetchMs=${fetched.elapsedMs} " +
            "readyMs=${total.elapsedMs} rows=${perDay.sum()} days=${perDay.size} " +
            "maxPerDay=${perDay.firstOrNull() ?: 0} medianPerDay=${perDay.getOrNull(perDay.size / 2) ?: 0} " +
            "daysOver100=${perDay.count { it > 100 }} truncatedPages=${fetched.truncated}"
    }

    private fun logStale(stage: String, token: LoadToken) = log {
        "dropped stale result stage=$stage token=${token.generation}/${token.month} " +
            "current=$monthGeneration/${store.value.selectedMonth}"
    }

    /**
     * 取得結果を日付索引と取得済み範囲へ反映し、採用したイベントを返す。
     * [replace]なら、全リレーが完了し、打ち切られなかった取得の日付・種類だけを結果で置き換える。
     */
    private fun applyResults(
        results: List<JournalFetchResult>,
        replace: Boolean,
        syncAt: Long? = null,
        syncWithoutDates: Boolean = false,
    ): List<NostrEvent> {
        // 取得中にメンバーを外しても取得は続くため、判定は結果が届いた時点のメンバーで行い、
        // 外した人の取得記録も残さない。
        val members = currentMembers() ?: return emptyList()
        // 分類は状態更新の外で1回だけ行う（更新関数は競合時に再実行されるため）。
        val accepted = results.map { result -> result to result.acceptedActivities(members) }
        update { state ->
            var timeline = state.timeline
            var coverage = state.coverage
            accepted.forEach { (result, activities) ->
                val request = result.request
                // 件数の上限で打ち切られた結果は、取り切れていない日があるため未完了と同じに扱う。
                val complete = result.complete && result.truncatedAt == null
                // 取り終えなかったリレーにしかない行を消さないよう、置き換えは全リレーが取り終えたときだけにする。
                // もらった種類を受信用リレーからも足しているときは、そちらにしかない行を消さないよう置き換えない。
                val hasInboxRows = inboxRelays.isNotEmpty() && request.kinds.any { it in ReceivedJournalKinds }
                if (replace && complete && result.allRelaysFinished && !hasInboxRows) {
                    request.dates.forEach { date ->
                        timeline = timeline.removeMatching(date, request.kinds, request.members)
                    }
                }
                timeline = timeline.upsert(activities)
                if (complete) {
                    coverage = coverage.markLoaded(request.dates, request.kinds, request.members intersect members.pubkeys)
                }
                // 取り終えた時刻は、全リレーが取り終え、[syncAt]の日（その時点の今日）を丸ごと取ったときだけ進める。
                // 取り直し（[syncWithoutDates]）は前回の時刻から続けて取るので、日を丸ごと取っていなくてもよい。
                if (syncAt != null && complete && result.allRelaysFinished) {
                    val syncDate = clock.dateOf(syncAt)
                    if (syncWithoutDates || syncDate in request.dates) {
                        coverage = coverage.markSynced(
                            request.members intersect members.pubkeys,
                            request.kinds,
                            JournalSyncPoint(syncDate, syncAt),
                        )
                    }
                }
            }
            state.copy(timeline = timeline, coverage = coverage)
        }
        log {
            val acceptedCount = accepted.sumOf { (_, activities) -> activities.size }
            val received = accepted.sumOf { (result, _) -> result.events.size }
            "apply accepted=$acceptedCount/$received replace=$replace ${store.value.summary()}"
        }
        return accepted.flatMap { (_, activities) -> activities.map { it.event } }
    }

    private fun JournalFetchResult.acceptedActivities(members: JournalMembers): List<JournalActivity> =
        events.mapNotNull { event ->
            // 種類は全メンバーで判定し、このリクエストのメンバーと種類に当たるものだけ採る。
            val roles = JournalActivityClassifier.classify(event, members)
            if (request.accepts(roles)) JournalActivity(event, clock.dateOf(event.createdAt), roles) else null
        }

    private fun fetchEngagement(noteIds: Set<String>) {
        engagementJob?.cancel()
        engagementJob = launcher.launch {
            val aggregator = JournalEngagementAggregator(noteIds, ownPubkey)
            val dirty = mutableSetOf<String>()
            var lastEmission = 0L
            var pendingFlush: Job? = null

            fun emitProgress(force: Boolean) {
                if (dirty.isEmpty()) return
                val now = clock.nowMillis()
                val wait = ENGAGEMENT_STATE_BATCH_MS - (now - lastEmission)
                if (!force && wait > 0) {
                    // 間引いた分は、次のイベントや取得の完了を待たずに間隔が明けたら出す。
                    // リレーのEOSEが遅いと、まとめて届いた残りがその間ずっと表示されないため。
                    if (pendingFlush == null) {
                        pendingFlush = launch {
                            delay(wait)
                            pendingFlush = null
                            emitProgress(force = true)
                        }
                    }
                    return
                }
                pendingFlush?.cancel()
                pendingFlush = null
                val progress = aggregator.snapshot(dirty.toSet())
                log { "engagement progress ${progress.reactionTrace()} force=$force" }
                update { it.copy(engagement = it.engagement.mergeProgressive(progress)) }
                dirty.clear()
                lastEmission = now
            }

            // 取り直したリレーからも同じイベントが届くため、数えるのは1回だけにする。
            val counted = mutableSetOf<String>()
            var received = 0
            val status = try {
                engagementSource.fetch(noteIds, relayUrl) { event ->
                    received += 1
                    if (counted.add(event.id)) dirty += aggregator.add(event)
                    emitProgress(force = false)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                // TODO(調査用・一時)
                log {
                    "engagement cancelled notes=${noteIds.size} events=$received " +
                        "unflushed=${dirty.size} shown=${aggregator.snapshot().reactionTrace()}"
                }
                throw cancelled
            }
            pendingFlush?.cancel()
            val snapshot = aggregator.snapshot()
            log {
                "engagement notes=${noteIds.size} events=$received withData=${snapshot.size} " +
                    "complete=${status.complete} allRelays=${status.allRelaysFinished} retry=${status.retryRelays} " +
                    "cachedNotes=${store.value.engagement.size}"
            }
            log { "engagement result ${snapshot.reactionTrace()}" }
            if (status.complete) {
                commitEngagement(noteIds, snapshot, status.allRelaysFinished)
                dirty.clear()
            } else {
                emitProgress(force = true)
            }
            scheduleEngagementRetries(noteIds, aggregator, counted, status.retryRelays)
            showEngagementDetails(snapshot)
        }
    }

    /**
     * 取得したエンゲージメントを反映する。全リレーが取り終えていれば結果で置き換え、そうでなければ足すだけにする。
     */
    private fun commitEngagement(
        noteIds: Set<String>,
        snapshot: Map<String, JournalNoteEngagement>,
        allRelaysFinished: Boolean,
    ) {
        update {
            it.copy(
                engagement = if (allRelaysFinished) {
                    it.engagement.replaceCompleted(noteIds, snapshot)
                } else {
                    it.engagement.mergeProgressive(snapshot)
                },
            )
        }
        loadedEngagementNoteIds += noteIds
    }

    /**
     * 取り終えなかったリレーだけにエンゲージメントを取り直し、最初の取得の集計に足して反映する。
     * 置き換えはしない。集計には最初の取得の後に表示へ入った分（確定した自分のいいね等）が含まれず、置き換えると消えるため。
     */
    private fun scheduleEngagementRetries(
        noteIds: Set<String>,
        aggregator: JournalEngagementAggregator,
        counted: MutableSet<String>,
        retryRelays: Set<String>,
    ) {
        retryRelays.forEach { url ->
            relayRetries.schedule(url) { retryUrl ->
                val retried = engagementSource.fetch(noteIds, retryUrl) { event ->
                    if (counted.add(event.id)) aggregator.add(event)
                }
                log { "engagement retry url=$retryUrl complete=${retried.complete} ${aggregator.snapshot().reactionTrace()}" }
                if (retried.complete) {
                    val snapshot = aggregator.snapshot()
                    commitEngagement(noteIds, snapshot, allRelaysFinished = false)
                    showEngagementDetails(snapshot)
                }
                retried.complete
            }
        }
    }

    private suspend fun showEngagementDetails(snapshot: Map<String, JournalNoteEngagement>) {
        fetchReferences(snapshot.values.flatMap { it.replies })
        watchProfiles(
            snapshot.values.flatMapTo(mutableSetOf()) { engagement ->
                engagement.reactionEvents.map { it.pubkey } + engagement.repostPubkeys
            },
        )
    }

    /**
     * 行の表示に必要な参照先を用意し、作者と参照先の作者のプロフィールを監視に加える。
     * ジャーナルに取得済みの行はそのまま使い、残りだけを指定のリレー優先で取得する。
     */
    private suspend fun fetchReferences(events: Collection<NostrEvent>) {
        if (events.isEmpty()) return
        val current = store.value
        val ids = events.flatMapTo(mutableSetOf()) { it.journalReferencedEventIds() } - current.referencedEvents.keys
        val inTimeline = ids.mapNotNull { id -> current.timeline[id]?.event }
        if (inTimeline.isNotEmpty()) {
            update { it.copy(referencedEvents = it.referencedEvents + inTimeline.associateBy(NostrEvent::id)) }
        }
        val missing = ids - inTimeline.mapTo(mutableSetOf(), NostrEvent::id) - referencesFetchingElsewhere
        val fetched = mutableListOf<NostrEvent>()
        if (missing.isNotEmpty()) {
            try {
                referenceSource.fetch(missing, referenceRelays()) { event -> fetched += event }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // 取得できなかった参照先は行の側で「読み込み中」と表示する。
            }
            if (fetched.isNotEmpty()) {
                update { it.copy(referencedEvents = it.referencedEvents + fetched.associateBy(NostrEvent::id)) }
                reclassifyReceivedReplies()
            }
            fetchReferencesElsewhere(missing - fetched.mapTo(mutableSetOf(), NostrEvent::id))
        }
        if (ids.isNotEmpty()) {
            log {
                "references requested=${ids.size} inTimeline=${inTimeline.size} fetched=${fetched.size}/${missing.size} " +
                    "cached=${store.value.referencedEvents.size}"
            }
        }
        // 本文でメンションされた人も取る。取らないと名前の代わりに公開鍵が出る。
        // リポスト・リアクションの行は対象の作者を主役にするので、対象が取れなくても作者は取る。
        val targetAuthors = events.filter { it.kind in listOf(6, 7, 16) }
            .mapNotNull { activityTargetAuthor(it, it.embeddedRepostTarget()) }
        watchProfiles((events + inTimeline + fetched).withMentionedPubkeys() + targetAuthors)
    }

    /**
     * もらった返信は、返信先の作者が分からないうちは`p`タグで仮に決める（[JournalActivityClassifier]）。
     * 返信先が届いたら分類し直し、ほかの人への返信だったものを外す。
     */
    private fun reclassifyReceivedReplies() {
        val current = store.value
        if (JournalActivityKind.ReceivedReply !in current.kinds) return
        val members = JournalMembers(current.members.toSet())
        val referenced = current.referencedEvents
        update {
            it.copy(
                timeline = it.timeline.reclassify { event ->
                    JournalActivityClassifier.classify(
                        event,
                        members,
                        knownAuthorOf = { id -> referenced[id]?.pubkey ?: ReactionEventStore.knownAuthorOf(id) },
                    )
                },
            )
        }
    }

    /**
     * 選択中のリレーになかった参照先を、ほかのリレーへ裏で問い合わせる。一覧を出すのは待たせない
     * （遅いリレーの答えを待って月の一覧が数秒出ないことがあった）。届いたものから行のプレビューを埋める。
     * 月を移っても続ける（参照先は中身が変わらないので、戻ったときにも使える）。
     */
    private fun fetchReferencesElsewhere(ids: Set<String>) {
        val asking = ids - referencesFetchingElsewhere
        if (asking.isEmpty()) return
        referencesFetchingElsewhere += asking
        val relays = referenceRelays()
        launcher.launch {
            val found = mutableListOf<NostrEvent>()
            try {
                referenceSource.fetchElsewhere(asking, relays) { event ->
                    found += event
                    update { it.copy(referencedEvents = it.referencedEvents + (event.id to event)) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // 見つからなかったものは行の側で「読み込み中」のまま。
            } finally {
                referencesFetchingElsewhere -= asking
            }
            log { "references elsewhere asked=${asking.size} found=${found.size}" }
            if (found.isNotEmpty()) reclassifyReceivedReplies()
            if (found.isNotEmpty()) watchProfiles(found.withMentionedPubkeys())
        }
    }

    /** 参照先を先に聞くリレー（投稿を読んでいるリレー）。null なら有効な全リレー。 */
    private fun referenceRelays(): Set<String>? = readRelays ?: relayUrl?.let(::setOf)

    /** 監視中の人のプロフィールがそろうのを[REVEAL_PROFILE_WAIT_MS]まで待つ。取得はその後も続く。 */
    private suspend fun awaitWatchedProfiles() {
        val pubkeys = watchedPubkeys.toSet()
        if (pubkeys.isEmpty() || store.value.profiles.keys.containsAll(pubkeys)) return
        withTimeoutOrNull(REVEAL_PROFILE_WAIT_MS) {
            profileSource.observe(pubkeys).firstOrNull { profiles -> (store.value.profiles.keys + profiles.keys).containsAll(pubkeys) }
        }?.let { profiles -> update { it.copy(profiles = it.profiles + profiles) } }
    }

    private fun watchProfiles(pubkeys: Set<String>) {
        val added = pubkeys - watchedPubkeys
        if (added.isEmpty()) return
        watchedPubkeys += added
        val watched = watchedPubkeys.toSet()
        val cached = profileSource.cached(added)
        log { "profiles added=${added.size} cachedHit=${cached.size} watched=${watched.size}" }
        if (cached.isNotEmpty()) update { it.copy(profiles = it.profiles + cached) }
        profileObserverJob?.cancel()
        profileObserverJob = launcher.launch {
            profileSource.observe(watched).collect { profiles ->
                update { it.copy(profiles = it.profiles + profiles) }
            }
        }
        launcher.launch { profileSource.ensure(added, relayUrl) }
    }

    private fun runEngagementOperation(
        eventId: String,
        request: EngagementRequest,
        command: NoteEngagementCommand,
        failureMessage: String,
    ) {
        val operationId = EngagementOperationId("journal-${++nextEngagementOperationId}")
        val before = store.value.engagementOf(eventId)
        val optimistic = engagementCoordinator.begin(before.summary, operationId, request)
        if (optimistic == before.summary) return
        update { it.withSummary(eventId, optimistic).copy(engagementError = null) }
        launcher.launch {
            var committed = false
            var failure: Throwable? = null
            try {
                val published = engagementCoordinator.execute(command).getOrThrow()
                update {
                    it.withSummary(
                        eventId,
                        engagementCoordinator.commit(it.engagementOf(eventId).summary, operationId, published.id),
                    )
                }
                committed = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                failure = error
            } finally {
                if (!committed) {
                    update {
                        it.withSummary(
                            eventId,
                            engagementCoordinator.rollback(it.engagementOf(eventId).summary, operationId),
                        )
                    }
                }
            }
            if (failure != null) update { it.copy(engagementError = failureMessage) }
        }
    }

    private fun update(transform: (JournalState) -> JournalState) {
        store.dispatch { previous ->
            val today = clock.today()
            val next = transform(previous).let { if (it.today == today) it else it.copy(today = today) }
            if (needsDerivedUpdate(previous, next)) next.withDerived() else next
        }
    }
}

/** ログ用の状態の要約。保持量の増え方を追えるよう件数だけを出す。 */
private fun JournalState.summary(): String =
    "timeline=${timeline.size} coveredDays=${coverage.coveredDays} refs=${referencedEvents.size} " +
        "engagement=${engagement.size} profiles=${profiles.size} month=$selectedMonth selected=$selectedDate"

/** 表示中の[members]が、選択中の月の選択中の種類をすべて取得し終えたか。 */
private fun JournalState.hasLoadedMonthFor(members: Set<String>, today: LocalDate): Boolean =
    coverage.hasLoadedMonth(selectedMonth, kinds, today, members)

private fun Map<String, Set<JournalActivityKind>>.withoutReceived(): Map<String, Set<JournalActivityKind>> =
    mapValues { (_, kinds) -> kinds - ReceivedJournalKinds }.filterValues { it.isNotEmpty() }

/** 選択中の月の[kinds]に当たる行のイベント。メンバーは非表示の人も含める。 */
private fun JournalState.monthEvents(month: LocalDate, kinds: Set<JournalActivityKind>): List<NostrEvent> =
    timeline.monthEntries(month, kinds).map { it.event }

private fun JournalState.datesWithEntries(month: LocalDate): List<LocalDate> =
    timeline.datesWithEntries(month, kinds, visibleMembers)

private fun JournalState.withSummary(
    eventId: String,
    summary: NoteEngagementState,
): JournalState = copy(engagement = engagement + (eventId to engagementOf(eventId).copy(summary = summary)))

private fun JournalState.withDeleteError(message: String): JournalState =
    copy(noteDeleteDialog = noteDeleteDialog?.copy(isDeleting = false, error = message))

private fun JournalCatchUpPlan.describe(): String = when (this) {
    JournalCatchUpPlan.None -> "none"
    is JournalCatchUpPlan.Reload -> "reload dates=${dates.first()}..${dates.last()}"
    is JournalCatchUpPlan.Fetch -> "fetch since=$since members=${members.size} requests=${requests.size} " +
        "wholeDates=${requests.firstOrNull()?.dates}"
}

/** 取り直しの間隔。タブを行き来するたびに取らない。 */
private const val CATCH_UP_MIN_INTERVAL_MS = 60_000L
private const val ENGAGEMENT_STATE_BATCH_MS = 100L
private const val PROFILE_MAX_AGE_MS = 15 * 60 * 1_000L
private const val REVEAL_PROFILE_WAIT_MS = 1_000L
private const val CANDIDATE_LIMIT = 30

// TODO(調査用・一時): 投稿IDの先頭8文字とリアクション数。
private fun Map<String, JournalNoteEngagement>.reactionTrace(): String =
    entries.joinToString(prefix = "[", postfix = "]") { (id, e) -> "${id.take(8)}=${e.summary.reactionCount}" }

/** TODO(調査用・一時): 月を開いてからの取得の回数・件数・打ち切られた回数と経過時間。 */
private class JournalLoadStats {
    private val startedAt = kotlin.time.TimeSource.Monotonic.markNow()
    private var requests = 0
    private var events = 0
    private var truncated = 0

    fun record(result: JournalFetchResult) {
        requests += 1
        events += result.events.size
        if (result.truncatedAt != null) truncated += 1
    }

    fun snapshot() = Snapshot(requests, events, truncated, startedAt.elapsedNow().inWholeMilliseconds)

    class Snapshot(val requests: Int, val events: Int, val truncated: Int, val elapsedMs: Long)
}

/** 書いた人と、本文でメンションされた人。 */
private fun Collection<NostrEvent>.withMentionedPubkeys(): Set<String> =
    flatMapTo(mutableSetOf()) { event -> listOf(event.pubkey) + com.nostr.torinos.model.extractMentionedPubkeys(event.content) }
