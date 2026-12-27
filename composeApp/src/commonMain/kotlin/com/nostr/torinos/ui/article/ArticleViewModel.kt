package com.nostr.torinos.ui.article

import com.nostr.torinos.engagement.RepostNotice
import com.nostr.torinos.engagement.RepostNotices
import com.nostr.torinos.account.AccountSession
import com.nostr.torinos.article.toEngagementState
import com.nostr.torinos.engagement.EngagementOperationId
import com.nostr.torinos.engagement.EngagementRequest
import com.nostr.torinos.engagement.NoteEngagementCommand
import com.nostr.torinos.engagement.NoteEngagementState
import com.nostr.torinos.engagement.NoteTarget
import com.nostr.torinos.model.ReactionOption
import com.nostr.torinos.ui.timeline.NoteEngagementCoordinator
import com.nostr.torinos.article.ArticleEngagementSummary
import com.nostr.torinos.article.ArticleEngagementSummaryStore
import com.nostr.torinos.article.ArticleEngagementTarget
import com.nostr.torinos.article.articleEngagementFilters
import com.nostr.torinos.article.articleSubscriptionId
import com.nostr.torinos.article.fetchArticleEngagementEvents
import com.nostr.torinos.article.articleEngagementSummaryOf
import com.nostr.torinos.article.withoutDeletedEvents
import com.nostr.torinos.article.articleListEngagementFilters
import com.nostr.torinos.article.selectArticleEngagementBatches
import com.nostr.torinos.article.summarizeArticleEngagementBatch
import com.nostr.torinos.article.articleTopLevelComments
import com.nostr.torinos.article.summarizeArticleReactions
import com.nostr.torinos.article.ArticleReactor
import com.nostr.torinos.article.articleReactors
import com.nostr.torinos.model.ArticleItem
import com.nostr.torinos.model.NIP23_ARTICLE_KIND
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.model.NostrProfile
import com.nostr.torinos.model.articleAddress
import com.nostr.torinos.model.latestArticleVersions
import com.nostr.torinos.model.quotedEventIds
import com.nostr.torinos.model.toArticleMeta
import com.nostr.torinos.network.NostrRepository
import com.nostr.torinos.network.RelayTarget
import com.nostr.torinos.network.SubscriptionSpec
import com.nostr.torinos.network.SubscriptionBehavior
import com.nostr.torinos.network.fetchFiniteEvents
import com.nostr.torinos.network.ProfileFetchPolicy
import com.nostr.torinos.network.ProfileRepository
import com.nostr.torinos.network.RelayStore
import com.nostr.torinos.network.outbox.RoutedFilters
import com.nostr.torinos.network.outbox.route
import com.nostr.torinos.ui.SafeViewModel
import com.nostr.torinos.util.engagementTraceLog
import com.nostr.torinos.util.BoundedLruCache
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class ArticleListState(
    val articles: List<ArticleItem> = emptyList(),
    val profiles: Map<String, NostrProfile> = emptyMap(),
    val isInitialLoad: Boolean = true,
    val isLoadingMore: Boolean = false,
    val canLoadMore: Boolean = false,
    val error: String? = null,
)

internal object ArticleMemoryCache {
    private val articlesByRelayAndAddress =
        BoundedLruCache<String, ArticleItem>(MaximumArticleEntries)
    private val eventsByRelayAndId =
        BoundedLruCache<String, NostrEvent>(MaximumEventEntries)
    private val localArticleEvents = MutableSharedFlow<LocalArticleEvent>(extraBufferCapacity = 16)
    private val localArticleDeletions = MutableSharedFlow<LocalArticleDeletion>(extraBufferCapacity = 16)

    val articleEvents = localArticleEvents
    val articleDeletions = localArticleDeletions

    fun putArticles(relayUrl: String?, articles: List<ArticleItem>) {
        articles.forEach { article ->
            articlesByRelayAndAddress[articleKey(relayUrl, article.address)] = article
        }
    }

    fun putEvent(relayUrl: String?, event: NostrEvent) {
        eventsByRelayAndId[eventKey(relayUrl, event.id)] = event
    }

    fun publishArticle(event: NostrEvent, relayUrls: Collection<String>) {
        val meta = event.toArticleMeta() ?: return
        val article = ArticleItem(event = event, meta = meta)
        putArticles(null, listOf(article))
        relayUrls.forEach { relayUrl ->
            putArticles(relayUrl, listOf(article))
        }
        localArticleEvents.tryEmit(LocalArticleEvent(event, relayUrls.toSet()))
    }

    fun deleteArticle(article: ArticleItem, relayUrls: Collection<String>) {
        removeArticle(null, article.address)
        relayUrls.forEach { relayUrl ->
            removeArticle(relayUrl, article.address)
        }
        localArticleDeletions.tryEmit(
            LocalArticleDeletion(
                address = article.address,
                pubkey = article.event.pubkey,
                relayUrls = relayUrls.toSet(),
            ),
        )
    }

    fun article(relayUrl: String?, pubkey: String, identifier: String): ArticleItem? =
        articlesByRelayAndAddress[articleKey(relayUrl, articleAddress(pubkey, identifier))]

    fun events(relayUrl: String?, eventIds: Collection<String>): Map<String, NostrEvent> =
        eventIds.mapNotNull { eventId ->
            eventsByRelayAndId[eventKey(relayUrl, eventId)]?.let { eventId to it }
        }.toMap()

    fun removeArticle(relayUrl: String?, address: String) {
        articlesByRelayAndAddress.remove(articleKey(relayUrl, address))
    }

    private fun articleKey(relayUrl: String?, address: String): String =
        "${relayUrl.orEmpty()}|$address"

    private fun eventKey(relayUrl: String?, eventId: String): String =
        "${relayUrl.orEmpty()}|$eventId"

    private const val MaximumArticleEntries = 500
    private const val MaximumEventEntries = 1_000
}

internal data class LocalArticleEvent(
    val event: NostrEvent,
    val relayUrls: Set<String>,
) {
    fun matches(relayUrl: String?): Boolean =
        relayUrl == null || relayUrl in relayUrls
}

internal data class LocalArticleDeletion(
    val address: String,
    val pubkey: String,
    val relayUrls: Set<String>,
) {
    fun matches(relayUrl: String?): Boolean =
        relayUrl == null || relayUrl in relayUrls
}

internal val articleDisplayOrder: Comparator<ArticleItem> =
    compareByDescending<ArticleItem> { it.sortTime }.thenByDescending { it.event.createdAt }

/**
 * 対象addressだけを比較して追加/置換する(9.1: 新規イベントで全件のlatestArticleVersions()を
 * 再実行しない)。既存より古いバージョンなら変化なしとして同じリスト参照を返す。
 */
internal fun List<ArticleItem>.withUpsertedArticle(candidate: ArticleItem): List<ArticleItem> {
    val existingIndex = indexOfFirst { it.address == candidate.address }
    if (existingIndex >= 0 && this[existingIndex].event.createdAt >= candidate.event.createdAt) {
        return this
    }
    val result = ArrayList<ArticleItem>(size + 1)
    for (i in indices) {
        if (i != existingIndex) result += this[i]
    }
    val insertAt = result.indexOfFirst { articleDisplayOrder.compare(candidate, it) < 0 }
        .let { if (it < 0) result.size else it }
    result.add(insertAt, candidate)
    return result
}

/** 記事一覧で取得する著者の範囲。 */
sealed interface ArticleAuthorScope {
    /** 選択中リレーの全著者。 */
    data object All : ArticleAuthorScope

    /** ログイン中アカウントのフォロー中ユーザー。 */
    data object Following : ArticleAuthorScope

    /** 指定した1人の著者。 */
    data class Only(val pubkey: String) : ArticleAuthorScope
}

/** 記事一覧の取得条件。著者の範囲とトピックはAND条件でリレーのフィルターへ変換する。 */
data class ArticleQuery(
    val authorScope: ArticleAuthorScope = ArticleAuthorScope.All,
    val topic: String? = null,
)

/**
 * [relayUrl] を渡すとそのリレーだけから取る（「すべて」のリレー選択）。null なら投稿者を振り分ける
 * （docs/relay-selection-outbox-design.md 5.3）。
 */
class ArticleListViewModel internal constructor(
    initialQuery: ArticleQuery,
    private val relayUrl: String? = null,
    private val accountSession: AccountSession? = null,
    autoStart: Boolean = true,
    private val route: suspend (List<NostrFilter>) -> RoutedFilters = articleAuthorRoute(accountSession),
) : SafeViewModel() {
    private var query = initialQuery
    // false の間は取得条件だけを受け取り、[start] まで読み込まない。
    private var started = false
    private val engagementAccountKey = accountSession?.signer?.pubkey
    private var visibleEngagementTargets: List<ArticleEngagementTarget> = emptyList()
    private val inFlightEngagementAddresses = mutableSetOf<String>()
    private var engagementJob: Job? = null
    private val _state = MutableStateFlow(ArticleListState())
    val state: StateFlow<ArticleListState> = _state.asStateFlow()

    private val rawEvents = linkedMapOf<String, NostrEvent>()
    private var oldestCreatedAt: Long? = null
    private var lastPageSize = 0
    private var loadJob: Job? = null

    init {
        launch {
            accountSession?.muteStore?.mutedPubkeys?.drop(1)?.collect { updateStateFromEvents() }
        }
        launch {
            accountSession?.followRepository?.followedPubkeys?.drop(1)?.collect {
                if (started && query.authorScope == ArticleAuthorScope.Following) refresh()
            }
        }
        launch {
            ArticleMemoryCache.articleEvents.collect { localEvent ->
                if (!localEvent.matches(relayUrl) || !matchesQuery(localEvent.event)) return@collect
                rawEvents[localEvent.event.id] = localEvent.event
                applyLocalArticleEvent(localEvent.event)
                fetchMissingProfiles()
            }
        }
        launch {
            ArticleMemoryCache.articleDeletions.collect { deletion ->
                if (!deletion.matches(relayUrl) || !matchesAuthorScope(deletion.pubkey)) return@collect
                removeRawArticle(deletion.address)
                applyLocalArticleDeletion(deletion.address)
            }
        }
        if (autoStart) start()
    }

    /** 最初の読み込みを始める。2回目以降は何もしない。 */
    fun start() {
        if (started) return
        started = true
        refresh()
    }

    /** 取得条件を変更する。条件が変わった場合だけ一覧を読み込み直す。 */
    fun setQuery(newQuery: ArticleQuery) {
        if (newQuery == query) return
        query = newQuery
        if (started) refresh()
    }

    /** カードが自分の記事の件数だけを購読するための[StateFlow]。 */
    fun engagementFlow(address: String): StateFlow<ArticleEngagementSummary?> =
        ArticleEngagementSummaryStore.flow(engagementAccountKey, address)

    /**
     * 画面に見えている記事（と直後の数件）を受け取り、未取得・期限切れの分だけを
     * 20件ずつ直列に取得する。空リストを渡すと待機中の取得をやめる。
     */
    fun onVisibleArticlesChanged(targets: List<ArticleEngagementTarget>) {
        visibleEngagementTargets = targets
        if (engagementJob?.isActive == true || targets.isEmpty()) return
        engagementJob = launch { drainEngagementRequests() }
    }

    private suspend fun drainEngagementRequests() {
        while (true) {
            val now = Clock.System.now().toEpochMilliseconds()
            val batch = selectArticleEngagementBatches(
                candidates = visibleEngagementTargets,
                isFresh = { ArticleEngagementSummaryStore.isFresh(engagementAccountKey, it, now) },
                inFlight = inFlightEngagementAddresses,
                batchSize = ARTICLE_LIST_ENGAGEMENT_BATCH_SIZE,
            ).firstOrNull() ?: return
            val addresses = batch.map { it.address }
            engagementTraceLog {
                "article-list batch=${addresses.size} visible=${visibleEngagementTargets.size} " +
                    addresses.joinToString(",") { it.substringAfterLast(':').take(12) }
            }
            inFlightEngagementAddresses += addresses
            try {
                // 応答の早いリレーの分から件数を出し、遅いリレーの分は届き次第更新する。
                fetchArticleEngagementEvents(
                    articleListEngagementFilters(addresses, engagementAccountKey, ARTICLE_LIST_ENGAGEMENT_LIMIT),
                    ownPubkey = engagementAccountKey,
                ) { events, _ ->
                    val summaries = withContext(Dispatchers.Default) {
                        summarizeArticleEngagementBatch(
                            events = events,
                            targets = batch,
                            ownPubkey = engagementAccountKey,
                            limit = ARTICLE_LIST_ENGAGEMENT_LIMIT,
                            nowMillis = Clock.System.now().toEpochMilliseconds(),
                            isMuted = { accountSession?.muteStore?.isMuted(it) == true },
                        )
                    }
                    summaries.forEach { (address, summary) ->
                        ArticleEngagementSummaryStore.put(engagementAccountKey, address, summary)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // 件数は補助表示のため、失敗しても一覧は止めない。次に見えたときに取り直す。
                return
            } finally {
                inFlightEngagementAddresses -= addresses.toSet()
            }
        }
    }

    fun refresh() {
        ArticleEngagementSummaryStore.markStale(engagementAccountKey, _state.value.articles.map { it.address })
        loadJob?.cancel()
        rawEvents.clear()
        oldestCreatedAt = null
        lastPageSize = 0
        _state.value = ArticleListState()
        loadJob = launch { loadPage(until = null, append = false) }
    }

    fun loadMore() {
        val state = _state.value
        if (state.isInitialLoad || state.isLoadingMore || !state.canLoadMore) return
        val until = oldestCreatedAt ?: return
        loadJob = launch { loadPage(until = until, append = true) }
    }

    private suspend fun loadPage(until: Long?, append: Boolean) {
        _state.value = _state.value.copy(
            isInitialLoad = !append && _state.value.articles.isEmpty(),
            isLoadingMore = append,
            error = null,
        )
        try {
            val authors = when (val scope = query.authorScope) {
                ArticleAuthorScope.All -> null
                ArticleAuthorScope.Following -> followedPubkeys().toList()
                is ArticleAuthorScope.Only -> listOf(scope.pubkey)
            }
            // フォローが0人のとき、空のauthorsをリレーへ送らず結果なしとして扱う。
            val filter = NostrFilter(
                kinds = listOf(NIP23_ARTICLE_KIND),
                authors = authors,
                tTags = query.topic?.let(::listOf),
                until = until,
                // untilは包含境界。同秒の既読分を再取得してから、その先へ進む。
                limit = (ARTICLE_PAGE_SIZE + rawEvents.values.count { it.createdAt == until })
                    .coerceAtMost(ARTICLE_PAGE_SIZE * 4),
            )
            val page = if (authors?.isEmpty() == true) {
                null
            } else {
                fetchArticleEventPage(articlePageRoute(filter, relayUrl, route))
            }
            val events = page?.events.orEmpty()
            val complete = page == null || page.anyAnswered
            // 複数のリレーから取るので、続きは打ち切られたリレーの境界から取る（どのリレーも取り切ったら終わり）。
            val nextUntil = page?.let { articleNextUntil(it, requested = filter.limit ?: ARTICLE_PAGE_SIZE) }
            val pagination = articlePaginationDecision(page, rawEvents.keys, append)
                .let { if (it.canLoadMore && nextUntil == null) it.copy(canLoadMore = false) else it }
            lastPageSize = if (pagination.canLoadMore) ARTICLE_PAGE_SIZE else 0
            events.forEach { event -> rawEvents[event.id] = event }
            if (complete && nextUntil != null) oldestCreatedAt = nextUntil
            trimRawEventWindow()
            updateStateFromEvents()
            if (pagination.incomplete) {
                _state.value = _state.value.copy(error = "記事の取得範囲を確認できませんでした。更新して再試行してください")
            }
            fetchMissingProfiles()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            _state.value = _state.value.copy(
                isInitialLoad = false,
                isLoadingMore = false,
                error = e.message ?: "記事を読み込めませんでした",
            )
        }
    }

    private fun updateStateFromEvents() {
        val profiles = _state.value.profiles
        val articles = rawEvents.values
            .filterNot { accountSession?.muteStore?.isMuted(it.pubkey) == true }
            .mapNotNull { event ->
                val meta = event.toArticleMeta() ?: return@mapNotNull null
                ArticleItem(event = event, meta = meta, authorProfile = profiles[event.pubkey])
            }
            .latestArticleVersions()
        ArticleMemoryCache.putArticles(relayUrl, articles)
        _state.value = _state.value.copy(
            articles = articles,
            isInitialLoad = false,
            isLoadingMore = false,
            canLoadMore = lastPageSize >= ARTICLE_PAGE_SIZE,
            error = null,
        )
    }

    /** 9.1: 単一のローカル公開イベントだけを比較し、既存のarticlesに差分反映する。 */
    private fun applyLocalArticleEvent(event: NostrEvent) {
        val meta = event.toArticleMeta() ?: return
        if (accountSession?.muteStore?.isMuted(event.pubkey) == true) return
        val candidate = ArticleItem(event = event, meta = meta, authorProfile = _state.value.profiles[event.pubkey])
        val articles = _state.value.articles.withUpsertedArticle(candidate)
        if (articles === _state.value.articles) return
        ArticleMemoryCache.putArticles(relayUrl, listOf(candidate))
        _state.value = _state.value.copy(articles = articles)
    }

    /** 9.1: 削除対象のaddressだけをarticlesから取り除く。 */
    private fun applyLocalArticleDeletion(address: String) {
        val articles = _state.value.articles
        if (articles.none { it.address == address }) return
        _state.value = _state.value.copy(articles = articles.filterNot { it.address == address })
    }

    /**
     * 9.2: ページ追加のたびに増え続けるrawEventsを、直近ARTICLE_RAW_EVENT_WINDOW(1,000)件へ収める。
     * loadMore()は現在のスクロール位置付近(末尾)へ追記する形でしか呼ばれないため、末尾側は常に
     * 現在の閲覧アンカーを含む。先頭側(挿入が最も古い = 時系列で最も新しい = 既にスクロールし
     * 終えた記事)から間引くことで、表示中の窓を飛ばさずに上限を維持する。
     */
    private fun trimRawEventWindow() {
        while (rawEvents.size > ARTICLE_RAW_EVENT_WINDOW) {
            val eldestKey = rawEvents.keys.firstOrNull() ?: break
            rawEvents.remove(eldestKey)
        }
    }

    private fun removeRawArticle(address: String) {
        rawEvents.entries.removeAll { (_, event) ->
            val meta = event.toArticleMeta() ?: return@removeAll false
            articleAddress(event.pubkey, meta.identifier) == address
        }
    }

    /** 9.1: プロフィール変更では記事本文を再解析せず、著者プロフィールだけを差し替える。 */
    private fun applyProfileUpdates(newProfiles: Map<String, NostrProfile>) {
        if (newProfiles.isEmpty()) return
        _state.value = _state.value.copy(profiles = _state.value.profiles + newProfiles)
        val changedArticles = mutableListOf<ArticleItem>()
        val articles = _state.value.articles.map { article ->
            val profile = newProfiles[article.event.pubkey]
            if (profile != null && article.authorProfile != profile) {
                article.copy(authorProfile = profile).also { changedArticles += it }
            } else {
                article
            }
        }
        if (changedArticles.isEmpty()) return
        ArticleMemoryCache.putArticles(relayUrl, changedArticles)
        _state.value = _state.value.copy(articles = articles)
    }

    private fun followedPubkeys(): Set<String> =
        accountSession?.followRepository?.followedPubkeys?.value.orEmpty()

    private fun matchesAuthorScope(pubkey: String): Boolean = when (val scope = query.authorScope) {
        ArticleAuthorScope.All -> true
        ArticleAuthorScope.Following -> pubkey in followedPubkeys()
        is ArticleAuthorScope.Only -> scope.pubkey == pubkey
    }

    private fun matchesQuery(event: NostrEvent): Boolean {
        if (!matchesAuthorScope(event.pubkey)) return false
        val topic = query.topic ?: return true
        return event.toArticleMeta()?.topics?.contains(topic) == true
    }

    /** 著者指定の一覧では、記事が1件もなくても見出し用に著者のプロフィールを取得する。 */
    private suspend fun fetchMissingProfiles() {
        val scopedAuthor = (query.authorScope as? ArticleAuthorScope.Only)?.pubkey
        val missing = (listOfNotNull(scopedAuthor) + rawEvents.values.map { it.pubkey })
            .distinct()
            .filterNot { it in _state.value.profiles }
        val cachedProfiles = ProfileRepository.getCached(missing)
        if (cachedProfiles.isNotEmpty()) {
            applyProfileUpdates(cachedProfiles)
        }
        val uncached = missing.filterNot { it in cachedProfiles }
        if (uncached.isEmpty()) return
        val profiles = fetchProfiles(uncached, relayUrl)
        if (profiles.isEmpty()) return
        applyProfileUpdates(profiles)
    }
}

data class ArticleDetailState(
    val article: ArticleItem? = null,
    val profile: NostrProfile? = null,
    val quotedEvents: Map<String, NostrEvent> = emptyMap(),
    val quotedProfiles: Map<String, NostrProfile> = emptyMap(),
    val loadingQuoteIds: Set<String> = emptySet(),
    val isLoading: Boolean = true,
    val isDeleting: Boolean = false,
    val deleteCompletedCount: Int = 0,
    val deleteError: String? = null,
    val error: String? = null,
    val engagement: ArticleEngagementState = ArticleEngagementState.Loading,
)

/** 記事詳細のリアクションとコメントの取得状態。 */
sealed interface ArticleEngagementState {
    data object Loading : ArticleEngagementState

    data class Loaded(
        val reactions: NoteEngagementState,
        val comments: List<NostrEvent>,
        /** コメントした人とリアクションした人のプロフィール。 */
        val profiles: Map<String, NostrProfile>,
        val reactors: List<ArticleReactor> = emptyList(),
        val reactionError: String? = null,
    ) : ArticleEngagementState

    data class Failed(val message: String) : ArticleEngagementState
}

/** [relayUrl] が null なら、記事は作者の書き込み先リレーから取る（docs/relay-selection-outbox-design.md 5.3）。 */
class ArticleDetailViewModel internal constructor(
    private val pubkey: String,
    private val identifier: String,
    private val relayUrl: String? = null,
    private val accountSession: AccountSession? = null,
    private val route: suspend (List<NostrFilter>) -> RoutedFilters = articleAuthorRoute(accountSession),
) : SafeViewModel() {
    private val _state = MutableStateFlow(ArticleDetailState())
    val state: StateFlow<ArticleDetailState> = _state.asStateFlow()
    private var loadJob: Job? = null
    private var quoteJob: Job? = null
    private var engagementJob: Job? = null
    private val engagementCoordinator = NoteEngagementCoordinator(accountSession?.signer)
    private var nextEngagementOperationId = 0L

    /** ログイン中（署名できる）ときだけリアクションを送れる。 */
    val canReact: Boolean = accountSession?.signer != null

    init {
        load()
    }

    fun load() {
        loadJob?.cancel()
        quoteJob?.cancel()
        engagementJob?.cancel()
        _state.value = ArticleDetailState()
        loadJob = launch {
            try {
                val latest = ArticleMemoryCache.article(relayUrl, pubkey, identifier)
                    ?: fetchArticleFromAuthor(pubkey, identifier, relayUrl, route)
                val quoteIds = latest?.event?.let(::quotedEventIds).orEmpty()
                val cachedQuotedEvents = ArticleMemoryCache.events(relayUrl, quoteIds)
                val profilePubkeys = (listOf(pubkey) + cachedQuotedEvents.values.map { it.pubkey }).distinct()
                val cachedProfiles = ProfileRepository.getCached(profilePubkeys)
                val profile = cachedProfiles[pubkey]
                    ?: latest?.authorProfile
                    ?: ProfileRepository.getCached(pubkey)
                _state.value = ArticleDetailState(
                    article = latest?.copy(authorProfile = profile),
                    profile = profile,
                    quotedEvents = cachedQuotedEvents,
                    quotedProfiles = cachedProfiles + listOfNotNull(profile?.let { pubkey to it }),
                    loadingQuoteIds = quoteIds.filterNot { it in cachedQuotedEvents }.toSet(),
                    isLoading = false,
                    error = if (latest == null) "記事が見つかりません" else null,
                )
                if (latest != null && profile == null) {
                    launch { fetchAuthorProfile() }
                }
                val missingQuoteIds = quoteIds.filterNot { it in cachedQuotedEvents }
                if (latest != null && missingQuoteIds.isNotEmpty()) {
                    quoteJob = launch { fetchQuotedEvents(missingQuoteIds) }
                }
                if (latest != null) {
                    engagementJob = launch { loadEngagement(latest) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.value = ArticleDetailState(
                    isLoading = false,
                    error = e.message ?: "記事を読み込めませんでした",
                )
            }
        }
    }

    fun deleteArticle() {
        val article = _state.value.article ?: run {
            _state.value = _state.value.copy(error = "記事が読み込まれていません")
            return
        }
        if (_state.value.isDeleting) return

        val relayUrls = RelayStore.writableRelayUrlsSnapshot()
        if (relayUrls.isEmpty()) {
            _state.value = _state.value.copy(deleteError = "削除要求の送信先リレーが設定されていません")
            return
        }

        _state.value = _state.value.copy(isDeleting = true, deleteError = null)
        launch {
            try {
                val signer = accountSession?.signer ?: error("秘密鍵が設定されていません")
                val deletion = signer.sign(
                    content = "記事を削除",
                    kind = NIP09_DELETION_KIND,
                    tags = listOf(
                        listOf("a", article.address),
                        listOf("e", article.event.id),
                        listOf("k", NIP23_ARTICLE_KIND.toString()),
                        listOf("client", "ToriNos"),
                    ),
                )
                if (deletion.pubkey != article.event.pubkey) {
                    error("この記事を投稿したアカウントでログインしてください")
                }
                // 1つに送れたら画面を閉じる。届かなかったリレーには記事が残るので、結果がそろったら知らせる。
                val result = NostrRepository.publishToRelaysUntilFirstSuccess(deletion, relayUrls, onAllCompleted = { all ->
                    if (all.succeededRelays.isNotEmpty() && all.failureCount > 0) {
                        RepostNotices.report(RepostNotice(deletion.pubkey, all, subject = "記事の削除要求"))
                    }
                })
                check(result.succeededRelays.isNotEmpty()) {
                    "すべてのリレーへの送信に失敗しました: ${result.failedRelays.keys.joinToString()}"
                }
                ArticleMemoryCache.deleteArticle(article, relayUrls)
                _state.value = _state.value.copy(
                    article = null,
                    isDeleting = false,
                    deleteError = null,
                    deleteCompletedCount = _state.value.deleteCompletedCount + 1,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _state.value = _state.value.copy(
                    isDeleting = false,
                    deleteError = e.message ?: "記事の削除要求を送信できませんでした",
                )
            }
        }
    }

    /** コメント投稿後などに、表示中の一覧を残したままリアクションとコメントを取り直す。 */
    fun reloadEngagement() {
        val article = _state.value.article ?: return
        engagementJob?.cancel()
        engagementJob = launch { loadEngagement(article) }
    }

    fun consumeReactionError() {
        val loaded = loadedEngagement() ?: return
        if (loaded.reactionError == null) return
        _state.value = _state.value.copy(engagement = loaded.copy(reactionError = null))
    }

    fun like() {
        val article = _state.value.article ?: return
        runReaction(EngagementRequest.AddLike, NoteEngagementCommand.AddLike(article.reactionTarget()))
    }

    fun unlike() {
        val reactionId = loadedEngagement()?.reactions?.ownLikeEventId ?: return
        runReaction(EngagementRequest.RemoveLike, NoteEngagementCommand.RemoveReaction(reactionId))
    }

    fun react(option: ReactionOption) {
        val article = _state.value.article ?: return
        runReaction(
            EngagementRequest.AddEmoji(option),
            NoteEngagementCommand.AddEmoji(article.reactionTarget(), option),
        )
    }

    fun unreact(option: ReactionOption) {
        val reactionId = loadedEngagement()?.reactions?.ownEmojiReactionEventIds?.get(option.key) ?: return
        runReaction(EngagementRequest.RemoveEmoji(option), NoteEngagementCommand.RemoveReaction(reactionId))
    }

    private fun loadedEngagement(): ArticleEngagementState.Loaded? =
        _state.value.engagement as? ArticleEngagementState.Loaded

    private fun updateLoadedEngagement(transform: (ArticleEngagementState.Loaded) -> ArticleEngagementState.Loaded) {
        val loaded = loadedEngagement() ?: return
        _state.value = _state.value.copy(engagement = transform(loaded))
        publishListSummary()
    }

    /** 詳細で得た正確な件数を一覧カード用のキャッシュへ書き戻し、一覧へ戻ったときに反映させる。 */
    private fun publishListSummary() {
        val article = _state.value.article ?: return
        val loaded = loadedEngagement() ?: return
        ArticleEngagementSummaryStore.put(
            accountSession?.signer?.pubkey,
            article.address,
            articleEngagementSummaryOf(
                reactions = loaded.reactions,
                commentCount = loaded.comments.size,
                nowMillis = Clock.System.now().toEpochMilliseconds(),
            ),
        )
    }

    /** 楽観的に集計へ反映してから送信し、失敗したら巻き戻す。 */
    private fun runReaction(request: EngagementRequest, command: NoteEngagementCommand) {
        val loaded = loadedEngagement() ?: return
        val operationId = EngagementOperationId("article-${++nextEngagementOperationId}")
        val optimistic = engagementCoordinator.begin(loaded.reactions, operationId, request)
        if (optimistic == loaded.reactions) return
        updateLoadedEngagement { it.copy(reactions = optimistic, reactionError = null) }
        // 送信直後に出る自分の行の名前を、手元になければ取りにいく。
        if (optimistic.showsOwnReactor()) launch { fetchEngagementProfiles() }
        launch {
            engagementCoordinator.execute(command)
                .onSuccess { published ->
                    updateLoadedEngagement {
                        it.copy(reactions = engagementCoordinator.commit(it.reactions, operationId, published.id))
                    }
                }
                .onFailure { error ->
                    val message = when (command) {
                        is NoteEngagementCommand.RemoveReaction -> "リアクションの解除に失敗しました"
                        else -> "リアクションの送信に失敗しました"
                    }
                    updateLoadedEngagement {
                        it.copy(
                            reactions = engagementCoordinator.rollback(it.reactions, operationId),
                            reactionError = error.message?.let { detail -> "$message: $detail" } ?: message,
                        )
                    }
                }
        }
    }

    /** 記事へのリアクション対象。版IDに加えてaddressと種類を付け、編集後の版にも引き継がれるようにする。 */
    private fun ArticleItem.reactionTarget(): NoteTarget = NoteTarget(
        eventId = event.id,
        eventPubkey = event.pubkey,
        address = address,
        kind = NIP23_ARTICLE_KIND,
    )

    /** 記事へのリアクションとコメントを、有効な全リレーから有限取得する。 */
    private suspend fun loadEngagement(article: ArticleItem) {
        engagementTraceLog { "article-detail ${article.address.substringAfterLast(':').take(12)}" }
        val articleEventIds = setOf(article.event.id)
        val ownPubkey = accountSession?.signer?.pubkey
        val isMuted: (String) -> Boolean = { accountSession?.muteStore?.isMuted(it) == true }
        try {
            // 応答の早いリレーの分から表示し、遅いリレーの分は届き次第更新する。
            fetchArticleEngagementEvents(
                articleEngagementFilters(article.address, articleEventIds, ARTICLE_ENGAGEMENT_LIMIT),
                ownPubkey = ownPubkey,
            ) { received, isComplete ->
                val (reactions, comments, reactors) = withContext(Dispatchers.Default) {
                    val events = withoutDeletedEvents(received, received)
                    Triple(
                        summarizeArticleReactions(events, article.address, articleEventIds, ownPubkey, isMuted).toEngagementState(),
                        articleTopLevelComments(events, article.address, articleEventIds, isMuted),
                        articleReactors(events, article.address, articleEventIds, isMuted),
                    )
                }
                applyEngagementSnapshot(reactions, comments, reactors)
                if (isComplete) fetchEngagementProfiles()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (loadedEngagement() == null) {
                _state.value = _state.value.copy(
                    engagement = ArticleEngagementState.Failed(e.message ?: "リアクションとコメントを読み込めませんでした"),
                )
            }
        }
    }

    /**
     * 取得途中の集計を反映する。リアクションの送信中は楽観表示を上書きしないよう、
     * コメントだけを更新する。
     */
    private fun applyEngagementSnapshot(
        reactions: NoteEngagementState,
        comments: List<NostrEvent>,
        reactors: List<ArticleReactor>,
    ) {
        val current = loadedEngagement()
        val people = engagementProfilePubkeys(comments.map { it.pubkey }, reactors, accountSession?.pubkey)
        val profiles = (current?.profiles.orEmpty()) + ProfileRepository.getCached(people)
        _state.value = _state.value.copy(
            engagement = when {
                current == null -> ArticleEngagementState.Loaded(
                    reactions = reactions,
                    comments = comments,
                    profiles = profiles,
                    reactors = reactors,
                )
                // 送信中は件数の楽観表示を守る。一覧は取得した事実なのでそのまま更新する。
                current.reactions.pendingOperations.isNotEmpty() -> current.copy(
                    comments = comments,
                    profiles = profiles,
                    reactors = reactors,
                )
                else -> current.copy(
                    reactions = reactions,
                    comments = comments,
                    profiles = profiles,
                    reactors = reactors,
                )
            },
        )
        publishListSummary()
    }

    private suspend fun fetchEngagementProfiles() {
        val loaded = loadedEngagement() ?: return
        // 自分の行が出るときだけ自分の名前を取りにいく。記事を開くたびに取りにいかない。
        val ownPubkey = accountSession?.pubkey?.takeIf { loaded.reactions.showsOwnReactor() }
        val missing = engagementProfilePubkeys(loaded.comments.map { it.pubkey }, loaded.reactors, ownPubkey)
            .filterNot { it in loaded.profiles }
        if (missing.isEmpty()) return
        val fetched = fetchProfiles(missing, relayUrl)
        updateLoadedEngagement { it.copy(profiles = it.profiles + fetched) }
    }

    private suspend fun fetchAuthorProfile() {
        val profile = fetchProfiles(listOf(pubkey), relayUrl)[pubkey] ?: return
        val cur = _state.value
        val article = cur.article ?: return
        _state.value = cur.copy(
            article = article.copy(authorProfile = profile),
            profile = profile,
            quotedProfiles = cur.quotedProfiles + (pubkey to profile),
        )
    }

    private suspend fun fetchQuotedEvents(quoteIds: List<String>) {
        val eventIds = quoteIds.toSet()
        if (eventIds.isEmpty()) return
        try {
            fetchFiniteEvents(
                spec = SubscriptionSpec(
                    id = articleSubscriptionId("article-detail-quote"),
                    filters = listOf(NostrFilter(ids = eventIds.toList(), limit = eventIds.size)),
                    target = relayUrl?.let(RelayTarget::Single) ?: RelayTarget.AllEnabled,
                    behavior = SubscriptionBehavior.Fetch(ARTICLE_FETCH_TIMEOUT_MS),
                ),
                requestedIds = eventIds,
                onEvent = { _, event ->
                    ArticleMemoryCache.putEvent(relayUrl, event)
                    val cur = _state.value
                    _state.value = cur.copy(
                        quotedEvents = cur.quotedEvents + (event.id to event),
                        loadingQuoteIds = cur.loadingQuoteIds - event.id,
                    )
                },
            )
            val profiles = fetchProfiles(_state.value.quotedEvents.values.map { it.pubkey }, relayUrl)
            _state.value = _state.value.copy(quotedProfiles = _state.value.quotedProfiles + profiles)
        } finally {
            _state.value = _state.value.copy(loadingQuoteIds = emptySet())
        }
    }
}

/** 投稿者を振り分ける既定の取得先。ゲストは振り分けず、有効な全リレーへ送る。 */
internal fun articleAuthorRoute(session: AccountSession?): suspend (List<NostrFilter>) -> RoutedFilters = { filters ->
    session?.authorRelays?.route(filters, RelayStore.enabledRelayUrlsSnapshot())
        ?: RoutedFilters(filters, RelayTarget.AllEnabled, emptyMap())
}

/**
 * 選んだリレー（[relayUrl]）があればそこから、無ければ作者の書き込み先から取る。
 * 作者のリレーに見つからなければ、有効な全リレーへもう一度聞く（リレーリストが古い人もいるため）。
 */
internal suspend fun fetchArticleFromAuthor(
    pubkey: String,
    identifier: String,
    relayUrl: String?,
    route: suspend (List<NostrFilter>) -> RoutedFilters,
): ArticleItem? {
    if (relayUrl != null) return fetchLatestArticleByAddress(pubkey, identifier, RelayTarget.Single(relayUrl))
    val target = route(listOf(NostrFilter(kinds = listOf(NIP23_ARTICLE_KIND), authors = listOf(pubkey)))).target
    return fetchLatestArticleByAddress(pubkey, identifier, target)
        ?: if (target != RelayTarget.AllEnabled) fetchLatestArticleByAddress(pubkey, identifier, RelayTarget.AllEnabled) else null
}

internal suspend fun fetchLatestArticleByAddress(
    pubkey: String,
    identifier: String,
    relayUrl: String?,
): ArticleItem? = fetchLatestArticleByAddress(pubkey, identifier, relayUrl?.let(RelayTarget::Single) ?: RelayTarget.AllEnabled)

/** [target] には設定外のリレー（naddr のリレーヒントなど）も [RelayTarget.Explicit] で渡せる。 */
internal suspend fun fetchLatestArticleByAddress(
    pubkey: String,
    identifier: String,
    target: RelayTarget,
): ArticleItem? {
    val dTagEvents = fetchArticleEvents(
        filter = NostrFilter(
            kinds = listOf(NIP23_ARTICLE_KIND),
            authors = listOf(pubkey),
            dTags = listOf(identifier),
            limit = 10,
        ),
        target = target,
    )
    val exact = dTagEvents.toArticleItems()
        .filter { it.meta.identifier == identifier }
        .maxByOrNull { it.event.createdAt }
    if (exact != null) return exact

    return fetchArticleEvents(
        filter = NostrFilter(
            kinds = listOf(NIP23_ARTICLE_KIND),
            authors = listOf(pubkey),
            limit = ARTICLE_DETAIL_AUTHOR_FALLBACK_LIMIT,
        ),
        target = target,
    )
        .toArticleItems()
        .filter { it.meta.identifier == identifier }
        .maxByOrNull { it.event.createdAt }
}

private fun List<NostrEvent>.toArticleItems(): List<ArticleItem> =
    mapNotNull { event ->
        val meta = event.toArticleMeta() ?: return@mapNotNull null
        ArticleItem(event = event, meta = meta)
    }

private suspend fun fetchArticleEvents(
    filter: NostrFilter,
    target: RelayTarget,
): List<NostrEvent> {
    val result = fetchArticleEventPage(filter, target)
    check(result.events.isNotEmpty() || result.allAnswered) { "記事を取得できませんでした。再試行してください" }
    return result.events
}

private suspend fun fetchProfiles(
    pubkeys: List<String>,
    relayUrl: String? = null,
): Map<String, NostrProfile> {
    val authors = pubkeys.distinct().take(PROFILE_FETCH_LIMIT)
    if (authors.isEmpty()) return emptyMap()
    return ProfileRepository.awaitProfiles(
        pubkeys = authors.toSet(),
        policy = ProfileFetchPolicy.CacheFirst(PROFILE_MAX_AGE_MS),
        relayHint = relayUrl,
        timeoutMillis = PROFILE_FETCH_TIMEOUT_MS,
    )
}

private const val ARTICLE_PAGE_SIZE = 50
private const val ARTICLE_RAW_EVENT_WINDOW = 1_000
private const val ARTICLE_DETAIL_AUTHOR_FALLBACK_LIMIT = 100
private const val ARTICLE_FETCH_TIMEOUT_MS = 8_000L
private const val ARTICLE_ENGAGEMENT_LIMIT = 500
private const val ARTICLE_LIST_ENGAGEMENT_LIMIT = 500
private const val ARTICLE_LIST_ENGAGEMENT_BATCH_SIZE = 20
private const val PROFILE_FETCH_TIMEOUT_MS = 5_000L
private const val PROFILE_FETCH_LIMIT = 200
private const val PROFILE_MAX_AGE_MS = 15 * 60 * 1_000L
private const val NIP09_DELETION_KIND = 5

/**
 * リアクション・コメント欄で名前を引く相手。いいね直後は自分の行を画面側で足す（[withOwnReactions]）が、
 * 取得一覧にはまだ無いため、自分を常に含める。
 */
internal fun engagementProfilePubkeys(
    commentAuthors: List<String>,
    reactors: List<ArticleReactor>,
    ownPubkey: String?,
): List<String> = (commentAuthors + reactors.map { it.pubkey } + listOfNotNull(ownPubkey)).distinct()
