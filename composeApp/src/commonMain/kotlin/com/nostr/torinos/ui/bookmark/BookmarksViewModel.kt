package com.nostr.torinos.ui.bookmark

import com.nostr.torinos.account.AccountSession
import com.nostr.torinos.bookmark.BookmarkFolderNode
import com.nostr.torinos.bookmark.BookmarkItemLoader
import com.nostr.torinos.bookmark.BookmarkItemState
import com.nostr.torinos.bookmark.BookmarkList
import com.nostr.torinos.bookmark.BookmarkListFetcher
import com.nostr.torinos.bookmark.BookmarkLocation
import com.nostr.torinos.bookmark.BookmarkRef
import com.nostr.torinos.bookmark.RelayBookmarkListFetcher
import com.nostr.torinos.bookmark.UserBookmarkSummary
import com.nostr.torinos.bookmark.bookmarkChildFolders
import com.nostr.torinos.bookmark.bookmarkFolderTree
import com.nostr.torinos.bookmark.bookmarkRefsAt
import com.nostr.torinos.bookmark.followedBookmarkSummaries
import com.nostr.torinos.bookmark.publicBookmarkLists
import com.nostr.torinos.bookmark.retainRemovedBookmarks
import com.nostr.torinos.bookmark.sortAllByCreatedAt
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrProfile
import com.nostr.torinos.network.ProfileFetchPolicy
import com.nostr.torinos.network.ProfileRepository
import com.nostr.torinos.network.RelayStore
import com.nostr.torinos.ui.SafeViewModel
import com.nostr.torinos.ui.search.RepositorySearchGateway
import com.nostr.torinos.ui.search.SearchConfig
import com.nostr.torinos.ui.search.SearchEngagement
import com.nostr.torinos.ui.search.SearchResultEnricher
import androidx.lifecycle.viewModelScope
import com.nostr.torinos.util.SynchronousLock
import com.nostr.torinos.util.TraceStopwatch
import com.nostr.torinos.util.bookmarkTraceLog
import com.nostr.torinos.util.withLock
import kotlin.random.Random
import kotlin.time.Clock
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first

/** 一覧の1行。[state] が null ならまだ取りに行っていない。 */
internal data class BookmarkEntry(val ref: BookmarkRef, val state: BookmarkItemState?)

internal data class BookmarksUiState(
    val ownerPubkey: String,
    val isOwn: Boolean,
    val location: BookmarkLocation = BookmarkLocation.Root,
    /** リスト。読み込み前は null。 */
    val lists: List<BookmarkList>? = null,
    /** ほかの人のリストで、答えのそろわないリレーがあった。 */
    val listsIncomplete: Boolean = false,
    val folders: List<BookmarkFolderNode> = emptyList(),
    val entries: List<BookmarkEntry> = emptyList(),
    val hasMore: Boolean = false,
    val profiles: Map<String, NostrProfile> = emptyMap(),
    val engagements: Map<String, SearchEngagement> = emptyMap(),
    /** 引っ張って更新している間だけ true（開いたときの読み込みでは回さない）。 */
    val isRefreshing: Boolean = false,
) {
    val allCount: Int get() = lists?.let { bookmarkRefsAt(it, BookmarkLocation.All).size } ?: 0
}

/**
 * ブックマークのタブ（docs/bookmark-design.md「ブックマークのタブ」）。[ownerPubkey] のブックマークを出す。
 * 自分なら [com.nostr.torinos.bookmark.BookmarkStore] の値を、ほかの人ならその人の公開の項目を使う（B14・B16）。
 * 投稿のカードは検索結果と同じ作りで、プロフィールと返信・リアクション数を [SearchResultEnricher] で取る。
 */
internal class BookmarksViewModel(
    private val session: AccountSession?,
    private val ownerPubkey: String,
    private val listFetcher: BookmarkListFetcher = RelayBookmarkListFetcher,
    private val loader: BookmarkItemLoader = BookmarkItemLoader(extraRelays = { ownerWriteRelays(ownerPubkey) }),
) : SafeViewModel() {
    private val isOwn = session?.pubkey == ownerPubkey
    private val _state = MutableStateFlow(BookmarksUiState(ownerPubkey = ownerPubkey, isOwn = isOwn))
    val state: StateFlow<BookmarksUiState> = _state.asStateFlow()

    private val ownerId = "bmk-" + Random.nextLong(0, 36L * 36 * 36 * 36).toString(36)
    private var subscriptionSerial = 0
    private val enricher = SearchResultEnricher(
        scope = viewModelScope,
        gateway = RepositorySearchGateway,
        // ブックマークは古い投稿も多いので、付随情報はさかのぼって数える。
        config = SearchConfig(engagementLookbackSeconds = 10L * 365L * 24L * 60L * 60L),
        nowEpochSeconds = { Clock.System.now().epochSeconds },
        nextSubscriptionId = { "$ownerId-e${++subscriptionSerial}" },
        onChanged = ::publish,
        sessionId = session?.sessionId,
        ownPubkey = session?.pubkey,
    )

    private var lists: List<BookmarkList>? = null
    private var listsIncomplete = false
    private var location: BookmarkLocation = BookmarkLocation.Root
    private val visibleCounts = mutableMapOf<BookmarkLocation, Int>()

    /**
     * いまの場所で前に出していた並び。外したブックマークもここに残し、すぐには消さない。
     * 引っ張って更新・別の場所を開く・タブを開き直すで捨てる（そのとき外したものが消える）。
     */
    private var shownRefs: List<BookmarkRef>? = null
    private val enrichedIds = mutableSetOf<String>()
    private var itemStates: Map<String, BookmarkItemState> = emptyMap()
    private var refreshJob: Job? = null
    private var started = false

    /** 計測：開いた（場所を移った）時点から、リスト・最初の項目・見えている項目全部が出るまで。 */
    private var openWatch = TraceStopwatch()
    private var loggedLists = false
    private var loggedFirstItem = false
    private var loggedAllItems = false
    private val who = if (isOwn) "own" else "other:${ownerPubkey.take(8)}"

    private fun markOpened(label: String) {
        openWatch = TraceStopwatch()
        loggedFirstItem = false
        loggedAllItems = false
        bookmarkTraceLog { "tab.open $who $label" }
    }

    /** 画面に出たとき。 */
    fun start() {
        if (started) {
            enricher.resume()
            return
        }
        started = true
        shownRefs = null
        loggedLists = false
        markOpened("start")
        enricher.resume()
        enricher.referencePubkey(ownerPubkey)
        launch {
            loader.states.collect { states ->
                itemStates = states
                states.values.forEach { state ->
                    val event = (state as? BookmarkItemState.Loaded)?.event ?: return@forEach
                    if (!enrichedIds.add(event.id)) return@forEach
                    if (event.kind == 1) enricher.onPostAdded(event) else enricher.referencePubkey(event.pubkey)
                }
                publish()
            }
        }
        val store = session?.bookmarks
        if (isOwn && store != null) {
            launch {
                store.lists.collect { value ->
                    lists = value
                    onListsChanged()
                }
            }
        } else {
            loadOthersLists()
        }
    }

    fun stop() {
        enricher.stop()
    }

    fun open(location: BookmarkLocation) {
        this.location = location
        shownRefs = null
        markOpened(location.label)
        onListsChanged()
    }

    /** 戻る。最上位なら false。 */
    fun back(): Boolean {
        val parent = location.parent ?: return false
        open(parent)
        return true
    }

    fun loadMore() {
        visibleCounts[location] = (visibleCounts[location] ?: PAGE_SIZE) + PAGE_SIZE
        onListsChanged()
    }

    /** カードのいいね・絵文字・リポスト（フィードと同じ動き）。 */
    val cardActions = com.nostr.torinos.ui.timeline.CardEngagementActions(
        scope = viewModelScope,
        session = session,
        stateOf = { id -> _state.value.engagements[id]?.state ?: com.nostr.torinos.engagement.NoteEngagementState() },
        onChanged = ::publish,
        ownerTag = "bookmarks-$ownerId",
    )

    /** 見つからない投稿の「外す」。これはすぐ一覧から消す。 */
    fun dismiss(ref: BookmarkRef) {
        shownRefs = shownRefs?.filterNot { it.key == ref.key }
        publish()
    }

    fun retryFailed() {
        val refs = _state.value.entries.filter { it.state == BookmarkItemState.Failed }.map { it.ref }
        if (refs.isNotEmpty()) launch { loader.retryFailed(refs) }
    }

    /** 引っ張って更新。 */
    fun refresh() {
        if (refreshJob?.isActive == true) return
        refreshJob = launch {
            _state.value = _state.value.copy(isRefreshing = true)
            // 画面の更新で、外したブックマークを一覧から消す。
            shownRefs = null
            publish()
            try {
                val store = session?.bookmarks
                if (isOwn && store != null) store.refresh() else fetchOthersLists()
                retryFailed()
            } finally {
                _state.value = _state.value.copy(isRefreshing = false)
            }
        }
    }

    private fun loadOthersLists() {
        if (refreshJob?.isActive == true) return
        refreshJob = launch { fetchOthersLists() }
    }

    /** ほかの人のリスト。届いたものから一覧に出す（全部のリレーの答えを待たない）。 */
    private suspend fun fetchOthersLists() {
        RelayStore.isLoaded.first { it }
        val watch = TraceStopwatch()
        // 受け取りは別スレッドから来る。
        val lock = SynchronousLock()
        val events = mutableListOf<NostrEvent>()
        var scheduled = false
        fun applyEvents() {
            lists = publicBookmarkLists(lock.withLock { events.toList() }, ownerPubkey)
            onListsChanged()
        }
        val answered = listFetcher.fetch(listOf(ownerPubkey)) { event ->
            val schedule = lock.withLock {
                events += event
                (!scheduled).also { scheduled = true }
            }
            // 続けて届く分をまとめて反映する。
            if (schedule) launch {
                kotlinx.coroutines.delay(LIST_APPLY_DELAY_MS)
                lock.withLock { scheduled = false }
                applyEvents()
            }
        }
        bookmarkTraceLog { "tab.lists.fetch $who ms=${watch.ms} events=${lock.withLock { events.size }} answered=$answered" }
        // 早めに打ち切るので、全リレーがそろわないのはふつう。何も届かなかったときだけ知らせる。
        listsIncomplete = !answered && lock.withLock { events.isEmpty() }
        applyEvents()
    }

    private fun onListsChanged() {
        val current = lists
        if (current != null) {
            // フォルダが消えていたら（ほかの端末で削除など）、残っている親へ戻る。
            var here = location
            while (here is BookmarkLocation.Folder && bookmarkFolderTree(current).find(here.path) == null) {
                here = here.parent ?: BookmarkLocation.Root
            }
            if (here != location) shownRefs = null
            location = here
            val wanted = requestedRefs(current)
            if (wanted.isNotEmpty()) launch { wanted.chunked(LOAD_CHUNK).forEach { loader.load(it) } }
        }
        publish()
    }

    /** 取りに行く項目。「すべて」は投稿の時刻で並べるので、上限まで全部取る。 */
    private fun requestedRefs(current: List<BookmarkList>): List<BookmarkRef> {
        val refs = refsHere(current)
        return if (location == BookmarkLocation.All) refs.take(ALL_LIMIT) else refs.take(visibleCounts[location] ?: PAGE_SIZE)
    }

    private fun traceProgress(shown: List<BookmarkRef>) {
        if (!loggedLists && lists != null) {
            loggedLists = true
            bookmarkTraceLog { "tab.lists.ready $who ms=${openWatch.ms} lists=${lists?.size} items=${lists?.let { bookmarkRefsAt(it, BookmarkLocation.All).size }}" }
        }
        if (shown.isEmpty()) return
        val states = shown.map { itemStates[it.key] }
        if (!loggedFirstItem && states.any { it is BookmarkItemState.Loaded }) {
            loggedFirstItem = true
            bookmarkTraceLog { "tab.items.first $who ${location.label} ms=${openWatch.ms}" }
        }
        if (!loggedAllItems && states.none { it == null || it == BookmarkItemState.Loading }) {
            loggedAllItems = true
            bookmarkTraceLog {
                "tab.items.all $who ${location.label} ms=${openWatch.ms} shown=${shown.size} " +
                    "loaded=${states.count { it is BookmarkItemState.Loaded }} missing=${states.count { it == BookmarkItemState.Missing }} " +
                    "failed=${states.count { it == BookmarkItemState.Failed }}"
            }
        }
    }

    /** いまの場所の並び。外したものも前の位置に残す。 */
    private fun refsHere(current: List<BookmarkList>): List<BookmarkRef> =
        retainRemovedBookmarks(shownRefs, bookmarkRefsAt(current, location))

    private fun publish() {
        val current = lists
        val refs = current?.let(::refsHere).orEmpty()
        if (current != null) shownRefs = refs
        val shown = if (location == BookmarkLocation.All) {
            sortAllByCreatedAt(refs.take(ALL_LIMIT)) { (itemStates[it.key] as? BookmarkItemState.Loaded)?.event?.createdAt }
        } else {
            refs.take(visibleCounts[location] ?: PAGE_SIZE)
        }
        traceProgress(shown)
        _state.value = _state.value.copy(
            location = location,
            lists = current,
            listsIncomplete = listsIncomplete,
            // ほかの人のブックマークでは、投稿・記事の無いフォルダ（人のリストなど）を出さない。
            folders = current?.let { bookmarkChildFolders(it, location, includeEmpty = isOwn) }.orEmpty(),
            entries = shown.map { BookmarkEntry(it, itemStates[it.key]) },
            hasMore = location != BookmarkLocation.All && refs.size > shown.size,
            profiles = enricher.currentProfiles,
            engagements = enricher.engagementSnapshot(),
        )
    }

    override fun onCleared() {
        enricher.reset()
        super.onCleared()
    }

    companion object {
        const val PAGE_SIZE = 30
        const val LOAD_CHUNK = 100
        const val ALL_LIMIT = 500

        /** ほかの人のリストを、続けて届く分をまとめて反映する間隔。 */
        const val LIST_APPLY_DELAY_MS = 150L
    }
}

internal data class FollowedBookmarksUiState(
    val summaries: List<UserBookmarkSummary> = emptyList(),
    val profiles: Map<String, NostrProfile> = emptyMap(),
    val isLoading: Boolean = false,
    /** 引っ張って更新している間だけ true。 */
    val isPullRefreshing: Boolean = false,
    val loadedOnce: Boolean = false,
    val incomplete: Boolean = false,
)

/** 「フォロー中」（B13・B15）。届いたものから一覧に足す。 */
internal class FollowedBookmarksViewModel(
    private val session: AccountSession?,
    private val listFetcher: BookmarkListFetcher = RelayBookmarkListFetcher,
) : SafeViewModel() {
    private val _state = MutableStateFlow(FollowedBookmarksUiState())
    val state: StateFlow<FollowedBookmarksUiState> = _state.asStateFlow()
    private var job: Job? = null
    private var profileJob: Job? = null

    fun start() {
        if (_state.value.loadedOnce || job?.isActive == true) return
        refresh()
    }

    fun refresh(pulled: Boolean = false) {
        val session = session ?: return
        job?.cancel()
        job = launch {
            _state.value = _state.value.copy(isLoading = true, isPullRefreshing = pulled)
            RelayStore.isLoaded.first { it }
            val follows = session.followRepository.followedPubkeys.value
            val muted = session.muteStore.mutedPubkeys.value
            // 受け取りは別スレッドから来る。
            val lock = SynchronousLock()
            val events = mutableListOf<NostrEvent>()
            var lastPublished = 0L
            fun publishSummaries() {
                val summaries = lock.withLock { events.toList() }.let { followedBookmarkSummaries(it, follows, muted) }
                _state.value = _state.value.copy(summaries = summaries)
                requestProfiles(summaries.map { it.pubkey })
            }
            val watch = TraceStopwatch()
            var firstAt: Long? = null
            bookmarkTraceLog { "following.open follows=${follows.size}" }
            val answered = listFetcher.fetch(follows.toList()) { event ->
                if (firstAt == null) firstAt = watch.ms
                val now = Clock.System.now().toEpochMilliseconds()
                val due = lock.withLock {
                    events += event
                    (now - lastPublished > 300).also { if (it) lastPublished = now }
                }
                if (due) launch { publishSummaries() }
            }
            publishSummaries()
            bookmarkTraceLog {
                "following.done ms=${watch.ms} firstEvent=${firstAt}ms events=${lock.withLock { events.size }} " +
                    "users=${_state.value.summaries.size} answered=$answered"
            }
            _state.value = _state.value.copy(isLoading = false, isPullRefreshing = false, loadedOnce = true, incomplete = !answered)
        }
    }

    private fun requestProfiles(pubkeys: List<String>) {
        _state.value = _state.value.copy(profiles = ProfileRepository.getCached(pubkeys))
        if (profileJob?.isActive == true) return
        profileJob = launch {
            ProfileRepository.ensureProfiles(pubkeys.toSet(), ProfileFetchPolicy.CacheFirst(15 * 60 * 1_000L))
            _state.value = _state.value.copy(profiles = ProfileRepository.getCached(_state.value.summaries.map { it.pubkey }))
        }
    }
}

/** ブックマークの持ち主の書き込みリレー（kind 10002）。見つからない投稿を聞き直す先にする。 */
private suspend fun ownerWriteRelays(pubkey: String): Set<String> =
    com.nostr.torinos.network.RelayListEventCache.getOrLoad(pubkey)?.tags.orEmpty()
        .let { com.nostr.torinos.network.relayEntriesFromTags(it) }
        .filter { it.write }
        .map { it.url }
        .toSet()
