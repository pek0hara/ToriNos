package com.nostr.torinos.ui.article

import com.nostr.torinos.ui.components.HeaderAccountAvatarSize
import com.nostr.torinos.ui.post.PostQuote
import com.nostr.torinos.ui.post.articleQuote
import com.nostr.torinos.model.MATOMETR_TOPIC
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import com.nostr.torinos.network.LocalSettingsStorage

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.EditNote
import com.nostr.torinos.ui.components.GuestAccountButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import com.nostr.torinos.account.accountSessionViewModel
import com.nostr.torinos.model.NostrProfile
import com.nostr.torinos.network.RelayStore
import com.nostr.torinos.ui.components.AppTopBar
import com.nostr.torinos.ui.components.RelaySelector
import com.nostr.torinos.ui.profile.AvatarCircle
import com.nostr.torinos.ui.service.ServiceHeaderDivider
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.drop
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArticleHubScreen(
    ownPubkey: String?,
    onOpenDrafts: () -> Unit = {},
    ownProfile: NostrProfile?,
    onOpenProfile: () -> Unit,
    onOpenSettings: () -> Unit,
    onLogin: () -> Unit = {},
    onOpenRelaySettings: () -> Unit,
    onArticleClick: (pubkey: String, identifier: String) -> Unit,
    onAuthorClick: (pubkey: String) -> Unit,
    authorFilter: ArticleAuthorFilter,
    onAuthorFilterChange: (ArticleAuthorFilter) -> Unit,
    topic: String?,
    onTopicChange: (String?) -> Unit,
    onShareToFeed: ((PostQuote) -> Unit)? = null,
    /** false の間は描画だけして、一覧や件数を取得しない。 */
    isActive: Boolean = true,
) {
    val relays by RelayStore.relays.collectAsState(initial = emptyList())
    val selectedRelayUrl by RelayStore.selectedArticleRelayUrl.collectAsState()
    val isRelayStoreLoaded by RelayStore.isLoaded.collectAsState()

    val activeRelayUrl = selectedRelayUrl
    if (!isRelayStoreLoaded || activeRelayUrl == null) {
        Column {
            if (ownPubkey != null) androidx.compose.material3.TextButton(onClick = onOpenDrafts) { androidx.compose.material3.Text("記事下書き") }
            RelaySelectionPendingContent(
                isLoaded = isRelayStoreLoaded,
                hasEnabledRelays = relays.isNotEmpty(),
            )
        }
        return
    }

    // 未ログイン時は著者セグメントを出さず「すべて」に固定する。
    val showAuthorFilter = ownPubkey != null
    val pageFilters = if (showAuthorFilter) ArticleAuthorFilter.entries else listOf(ArticleAuthorFilter.All)
    // 著者フィルターごとに一覧を持ち、左右のスワイプで切り替える。戻ったときは前の一覧をそのまま出す。
    // 選んだリレーから読むのは「すべて」だけ。「フォロー」「自分」は投稿者ごとに振り分ける（docs/relay-selection-outbox-design.md 5.3）。
    val viewModels = pageFilters.map { filter ->
        val query = ArticleQuery(authorScope = filter.toAuthorScope(ownPubkey), topic = topic)
        val pageRelayUrl = activeRelayUrl.takeIf { filter.readsSelectedRelay() }
        val viewModel: ArticleListViewModel = accountSessionViewModel(key = "article-hub-${pageRelayUrl ?: "routed"}-${filter.name}") { session ->
            ArticleListViewModel(initialQuery = query, relayUrl = pageRelayUrl, accountSession = session, autoStart = false)
        }
        LaunchedEffect(viewModel, query) { viewModel.setQuery(query) }
        viewModel
    }
    val selectedPage = pageFilters.indexOf(authorFilter).coerceAtLeast(0)
    val pagerState = rememberPagerState(initialPage = selectedPage) { pageFilters.size }
    val currentOnAuthorFilterChange by rememberUpdatedState(onAuthorFilterChange)
    LaunchedEffect(pagerState, showAuthorFilter) {
        // 未ログインの間は選んだフィルターを書き換えない。最初の値は今の選択そのものなので送らない。
        if (!showAuthorFilter) return@LaunchedEffect
        snapshotFlow { pagerState.settledPage }
            .drop(1)
            .collect { page -> pageFilters.getOrNull(page)?.let { currentOnAuthorFilterChange(it) } }
    }
    LaunchedEffect(selectedPage) {
        if (pagerState.settledPage != selectedPage) pagerState.animateScrollToPage(selectedPage)
    }
    val activeViewModel = viewModels[pagerState.settledPage.coerceIn(0, viewModels.lastIndex)]
    LaunchedEffect(activeViewModel, isActive) { if (isActive) activeViewModel.start() }
    val activeState by activeViewModel.state.collectAsState()
    // Remember topics the user filtered by, whether chosen from the menu or tapped on a card.
    var recentTags by remember { mutableStateOf<List<String>?>(null) }
    LaunchedEffect(Unit) { recentTags = loadRecentArticleTags() }
    LaunchedEffect(topic, recentTags == null) {
        // Wait for the stored list, or saving the current topic would overwrite it.
        val loaded = recentTags ?: return@LaunchedEffect
        val chosen = topic ?: return@LaunchedEffect
        if (chosen.equals(MATOMETR_TOPIC, ignoreCase = true)) return@LaunchedEffect
        val next = (listOf(chosen) + loaded.filterNot { it.equals(chosen, ignoreCase = true) }).take(RecentTagLimit)
        if (next == loaded) return@LaunchedEffect
        recentTags = next
        saveRecentArticleTags(next)
    }
    val headerBackgroundColor = MaterialTheme.colorScheme.background
    val headerContentColor = MaterialTheme.colorScheme.onBackground
    val pagerScope = rememberCoroutineScope()

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            Column(modifier = Modifier.background(headerBackgroundColor)) {
                AppTopBar(
                    navigationIcon = {
                        if (ownPubkey != null) {
                            com.nostr.torinos.ui.components.HeaderAccountButton(onClick = onOpenProfile) {
                                AvatarCircle(
                                    pubkey = ownPubkey,
                                    name = ownProfile?.bestName,
                                    pictureUrl = ownProfile?.picture,
                                    size = HeaderAccountAvatarSize,
                                )
                            }
                        } else {
                            GuestAccountButton(onLogin = onLogin, onOpenSettings = onOpenSettings)
                        }
                    },
                    title = {
                        val settledFilter = pageFilters.getOrNull(pagerState.settledPage) ?: ArticleAuthorFilter.All
                        if (settledFilter.readsSelectedRelay()) {
                            RelaySelector(
                                relays = relays,
                                selectedRelayUrl = selectedRelayUrl,
                                onRelaySelected = RelayStore::setSelectedArticleRelayUrl,
                                onOpenRelaySettings = onOpenRelaySettings,
                            )
                        } else {
                            androidx.compose.material3.Text("記事", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    },
                    actions = {
                        if (ownPubkey != null) {
                            // アイコンだけでは用途が伝わりにくいので文字を添える。
                            androidx.compose.material3.TextButton(
                                onClick = onOpenDrafts,
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp),
                            ) {
                                Icon(Icons.Default.EditNote, contentDescription = null, tint = headerContentColor,
                                    modifier = Modifier.size(20.dp))
                                androidx.compose.foundation.layout.Spacer(Modifier.width(4.dp))
                                androidx.compose.material3.Text("下書き", color = headerContentColor,
                                    style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    },
                )
                ServiceHeaderDivider()
            }
        },
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
                key = { pageFilters[it].name },
            ) { page ->
                ArticleHubPage(
                    viewModel = viewModels[page],
                    // 隣のページはスワイプ中に見えるだけなので、読み込みと件数の取得は落ち着いたページだけにする。
                    isActive = isActive && page == pagerState.settledPage,
                    relayUrl = activeRelayUrl.takeIf { pageFilters[page].readsSelectedRelay() },
                    authorFilter = pageFilters[page],
                    topic = topic,
                    showAuthorFilter = showAuthorFilter,
                    onArticleClick = onArticleClick,
                    onAuthorClick = onAuthorClick,
                    onTopicChange = onTopicChange,
                    onShareToFeed = onShareToFeed,
                )
            }
            ArticleFloatingFilters(
                // スワイプ中も指の位置に合わせて選択を動かす。
                authorFilter = pageFilters.getOrNull(pagerState.currentPage)?.takeIf { showAuthorFilter },
                onAuthorFilterChange = { filter ->
                    val page = pageFilters.indexOf(filter)
                    if (page >= 0) pagerScope.launch { pagerState.animateScrollToPage(page) }
                },
                topic = topic,
                onClearTopic = { onTopicChange(null) },
                tagCandidates = remember(activeState.articles, recentTags) { articleTagCandidates(activeState.articles, recentTags.orEmpty()) },
                onSelectTag = onTopicChange,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun ArticleHubPage(
    viewModel: ArticleListViewModel,
    isActive: Boolean,
    /** 選んだリレーから読んでいるページだけ。共有の naddr のヒントに使う。 */
    relayUrl: String?,
    authorFilter: ArticleAuthorFilter,
    topic: String?,
    showAuthorFilter: Boolean,
    onArticleClick: (pubkey: String, identifier: String) -> Unit,
    onAuthorClick: (pubkey: String) -> Unit,
    onTopicChange: (String?) -> Unit,
    onShareToFeed: ((PostQuote) -> Unit)?,
) {
    val state by viewModel.state.collectAsState()
    val listState = rememberSaveable(relayUrl, authorFilter, topic, saver = LazyListState.Saver) { LazyListState() }

    LaunchedEffect(listState, state.canLoadMore, state.isLoadingMore) {
        snapshotFlow {
            val layoutInfo = listState.layoutInfo
            shouldLoadMoreArticles(
                lastVisibleIndex = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1,
                totalItemsCount = layoutInfo.totalItemsCount,
                canLoadMore = state.canLoadMore,
                isLoadingMore = state.isLoadingMore,
            )
        }
            .distinctUntilChanged()
            .filter { it }
            .collect { viewModel.loadMore() }
    }

    ArticleListContent(
        state = state,
        listState = listState,
        onArticleClick = onArticleClick,
        onAuthorClick = onAuthorClick,
        onTopicClick = onTopicChange,
        engagementFor = viewModel::engagementFlow,
        onVisibleArticlesChanged = if (isActive) viewModel::onVisibleArticlesChanged else null,
        contentPadding = PaddingValues(
            top = articleFloatingFiltersHeight(
                hasAuthorFilter = showAuthorFilter,
                hasTopic = topic != null,
                hasTagSelector = true,
            ),
        ),
        hiddenTopic = topic,
        onShareToFeed = onShareToFeed?.let { share ->
            { article -> share(articleQuote(article.event.pubkey, article.meta.identifier, article.displayTitle,
                relayUrl ?: com.nostr.torinos.network.NostrRepository.observedEventRelay(article.event.id))) }
        },
        emptyText = when {
            topic != null -> "条件に合う記事がありません"
            authorFilter == ArticleAuthorFilter.Following && showAuthorFilter -> "フォロー中のユーザーの記事がありません"
            authorFilter == ArticleAuthorFilter.Own && showAuthorFilter -> "条件に合う記事がありません"
            else -> "記事がありません"
        },
        modifier = Modifier.fillMaxSize(),
    )
}

private const val RecentTagLimit = 5
private const val RecentTagsKey = "article_recent_tags"

private suspend fun loadRecentArticleTags(): List<String> =
    runCatching { LocalSettingsStorage.getString(RecentTagsKey) }.getOrNull()
        ?.split('\n')?.filter { it.isNotBlank() }?.take(RecentTagLimit).orEmpty()

private suspend fun saveRecentArticleTags(tags: List<String>) {
    runCatching { LocalSettingsStorage.putString(RecentTagsKey, tags.joinToString("\n")) }
}
