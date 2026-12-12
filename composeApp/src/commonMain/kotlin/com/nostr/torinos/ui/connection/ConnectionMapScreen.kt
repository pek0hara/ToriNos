package com.nostr.torinos.ui.connection

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.nostr.torinos.account.LocalAccountSession
import com.nostr.torinos.interaction.InteractionStatsStore
import com.nostr.torinos.model.NostrProfile
import com.nostr.torinos.network.ProfileFetchPolicy
import com.nostr.torinos.network.ProfileRepository
import com.nostr.torinos.ui.components.AppTopBar
import com.nostr.torinos.ui.components.DrawerBackHandler
import com.nostr.torinos.ui.components.avoidStaleAccessibilityFocus
import com.nostr.torinos.ui.profile.AvatarCircle
import com.nostr.torinos.ui.profile.rememberCachedProfiles
import com.nostr.torinos.ui.search.SearchConfig
import com.nostr.torinos.util.connectionMapTraceLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlin.math.roundToInt

private const val PROFILE_MAX_AGE_MS = 15 * 60 * 1_000L
private const val NODE_SIZE_DP = 44
private const val ROOT_SIZE_DP = 56
private const val LABEL_WIDTH_DP = 84
private const val FOCUS_ANIMATION_FRAMES = 18
private const val HIGHLIGHT_MS = 2_500L
/** 候補の名前は絞り込みに使うだけなので、古くても取り直さない。フォロー中の人を開くたびに取り直さないため。 */
private const val CANDIDATE_PROFILE_MAX_AGE_MS = 24 * 60 * 60 * 1_000L

/**
 * [root]を中心に、やりとりの多い人を糸でつないだ図（docs/connection-map-design.md）。
 * タップで広げる・閉じる、長押しでプロフィール、ピンチとドラッグで拡大縮小・移動、🔍で人を探して足す。
 */
@Composable
internal fun ConnectionMapScreen(
    root: String,
    onBack: () -> Unit,
    onUserClick: (String) -> Unit,
) {
    val accountSession = LocalAccountSession.current
    val muteStore = accountSession?.muteStore
    // 戻るで閉じたときだけ図を捨てる。長押しでプロフィールへ移ったときは残し、戻ってきたら続きから（C14）。
    val session = remember(root) {
        ConnectionMapSessions.obtain(root) {
            val store = InteractionStatsStore.shared
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
            ConnectionMapSession(
                root = root,
                scope = scope,
                controller = ConnectionMapController(
                    root = root,
                    scope = scope,
                    observe = store::observe,
                    request = { store.request(it) },
                    muted = muteStore?.mutedPubkeys ?: MutableStateFlow(emptySet()),
                    searchUsers = { query ->
                        val config = SearchConfig()
                        ProfileRepository.searchProfiles(query, config.searchRelayUrl, config.userSearchLimit).map { it.first }
                    },
                ),
            )
        }
    }
    val controller = session.controller
    var searchOpen by rememberSaveable(root) { mutableStateOf(false) }
    val closeSearch = {
        searchOpen = false
        controller.setQuery("")
    }
    val close = {
        ConnectionMapSessions.close(root)
        onBack()
    }
    DrawerBackHandler(onBack = { if (searchOpen) closeSearch() else close() })

    LaunchedEffect(controller) { controller.start() }
    val state by controller.state.collectAsState()
    val graph = state.graph

    val profiles = rememberCachedProfiles(graph.nodes)
    LaunchedEffect(graph.nodes) {
        ProfileRepository.ensureProfiles(graph.nodes.toSet(), ProfileFetchPolicy.CacheFirst(PROFILE_MAX_AGE_MS))
    }

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(state.notice) {
        val message = when (state.notice) {
            ConnectionMapNotice.NoConnections -> "最近30日のやりとりが見つかりません"
            ConnectionMapNotice.FetchFailed -> "つながりを取得できませんでした"
            ConnectionMapNotice.LimitReached -> "これ以上広げられません"
            null -> return@LaunchedEffect
        }
        controller.consumeNotice()
        snackbarHostState.showSnackbar(message)
    }

    // 配置は図が変わるたびに動かし、落ち着いたらこまを止める（C10）。
    val layout = session.layout
    var positions by remember(session) { mutableStateOf(layout.positions()) }
    LaunchedEffect(layout) {
        // controller.state は StateFlow なので snapshotFlow では追えない。Flow として受ける。
        controller.state.map { it.graph }.distinctUntilChanged().collectLatest { current ->
            layout.sync(current)
            positions = layout.positions()
            do {
                val moved = withFrameNanos { layout.step() }
                positions = layout.positions()
            } while (moved > ConnectionLayout.SETTLED)
        }
    }

    var zoom by remember(session) { mutableFloatStateOf(session.zoom) }
    var pan by remember(session) { mutableStateOf(session.pan) }
    var highlighted by remember(session) { mutableStateOf<String?>(null) }
    val dpPx = LocalDensity.current.density

    // 検索で選んだ人まで図を動かし、しばらく光らせる（C15）。
    LaunchedEffect(state.focus) {
        val focus = state.focus ?: return@LaunchedEffect
        val target = snapshotFlow { positions[focus.pubkey] }.first { it != null }!!
        val from = pan
        val to = Offset(-target.x * dpPx * zoom, -target.y * dpPx * zoom)
        highlighted = focus.pubkey
        for (frame in 1..FOCUS_ANIMATION_FRAMES) {
            withFrameNanos { }
            val t = frame.toFloat() / FOCUS_ANIMATION_FRAMES
            val eased = 1 - (1 - t) * (1 - t)
            pan = from + (to - from) * eased
        }
        session.pan = pan
        delay(HIGHLIGHT_MS)
        if (highlighted == focus.pubkey) highlighted = null
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            AppTopBar(
                title = {
                    Column {
                        Text("つながり", maxLines = 1)
                        Text(
                            text = "線の太さはやりとりの件数・タップで広げる・長押しでプロフィール",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = close) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る")
                    }
                },
                actions = {
                    IconButton(onClick = { if (searchOpen) closeSearch() else searchOpen = true }) {
                        if (searchOpen) {
                            Icon(Icons.Default.Close, contentDescription = "検索を閉じる")
                        } else {
                            Icon(Icons.Default.Search, contentDescription = "人を探して足す")
                        }
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RectangleShape)
                    .pointerInput(Unit) {
                        detectTransformGestures { centroid, panChange, zoomChange, _ ->
                            val nextZoom = (zoom * zoomChange).coerceIn(0.3f, 3f)
                            // 指の間を中心に拡大縮小する。
                            val center = Offset(size.width / 2f, size.height / 2f)
                            val anchor = centroid - center
                            pan = anchor - (anchor - pan) * (nextZoom / zoom) + panChange
                            zoom = nextZoom
                            session.zoom = zoom
                            session.pan = pan
                        }
                    },
            ) {
                val centerPx = Offset(constraints.maxWidth / 2f, constraints.maxHeight / 2f)
                ConnectionMapCanvas(
                    graph = graph,
                    positions = positions,
                    profiles = profiles,
                    loading = state.loading,
                    highlighted = highlighted,
                    toScreen = { centerPx + pan + Offset(it.x * dpPx * zoom, it.y * dpPx * zoom) },
                    edgeScale = dpPx * zoom.coerceAtLeast(0.6f),
                    dpPx = dpPx,
                    onTap = controller::tap,
                    onLongPress = onUserClick,
                    onRemove = controller::remove,
                )
            }
            if (searchOpen) {
                ConnectionSearchPanel(
                    state = state,
                    follows = accountSession?.followRepository?.followedPubkeys?.collectAsState()?.value.orEmpty(),
                    muted = muteStore?.mutedPubkeys?.collectAsState()?.value.orEmpty(),
                    onQueryChange = controller::setQuery,
                    onPick = { candidate ->
                        connectionMapTraceLog { "pick source=${candidate.source} ${candidate.pubkey.take(8)}" }
                        closeSearch()
                        controller.add(candidate.pubkey)
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ConnectionMapCanvas(
    graph: ConnectionGraph,
    positions: Map<String, LayoutPoint>,
    profiles: Map<String, NostrProfile>,
    loading: Set<String>,
    highlighted: String?,
    toScreen: (LayoutPoint) -> Offset,
    edgeScale: Float,
    dpPx: Float,
    onTap: (String) -> Unit,
    onLongPress: (String) -> Unit,
    onRemove: (String) -> Unit,
) {
    val edgeColor = MaterialTheme.colorScheme.outline
    val rootEdgeColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)
    Canvas(Modifier.fillMaxSize()) {
        // 2人の間に1本。太さはやりとりの件数（C12・C16）。
        graph.edges.forEach { edge ->
            val a = positions[edge.from]?.let(toScreen) ?: return@forEach
            val b = positions[edge.to]?.let(toScreen) ?: return@forEach
            drawLine(
                color = if (edge.from == graph.root || edge.to == graph.root) rootEdgeColor else edgeColor,
                start = a,
                end = b,
                strokeWidth = connectionEdgeWidthDp(edge.weight) * edgeScale,
                cap = StrokeCap.Round,
            )
        }
    }
    graph.nodes.forEach { pubkey ->
        val at = positions[pubkey]?.let(toScreen) ?: return@forEach
        val isRoot = pubkey == graph.root
        val sizeDp = if (isRoot) ROOT_SIZE_DP else NODE_SIZE_DP
        val sizePx = sizeDp * dpPx
        val labelHalfPx = LABEL_WIDTH_DP * dpPx / 2f
        val profile = profiles[pubkey]
        val expanded = pubkey in graph.expanded
        val isHighlighted = pubkey == highlighted
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .offset { IntOffset((at.x - labelHalfPx).roundToInt(), (at.y - sizePx / 2f).roundToInt()) }
                .width(LABEL_WIDTH_DP.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                AvatarCircle(
                    pubkey = pubkey,
                    name = profile?.bestName,
                    pictureUrl = profile?.picture,
                    size = sizeDp,
                    modifier = Modifier
                        .border(
                            width = when {
                                isHighlighted -> 4.dp
                                isRoot -> 3.dp
                                else -> 2.dp
                            },
                            color = when {
                                isHighlighted -> MaterialTheme.colorScheme.secondary
                                isRoot -> MaterialTheme.colorScheme.primary
                                expanded -> MaterialTheme.colorScheme.tertiary
                                else -> MaterialTheme.colorScheme.surface
                            },
                            shape = CircleShape,
                        )
                        .clip(CircleShape)
                        .combinedClickable(
                            onClickLabel = if (expanded) "閉じる" else "つながりを広げる",
                            onLongClickLabel = "プロフィール",
                            onClick = { onTap(pubkey) },
                            onLongClick = { onLongPress(pubkey) },
                        ),
                )
                if (pubkey in loading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size((sizeDp + 8).dp),
                        strokeWidth = 2.dp,
                    )
                }
                if (pubkey in graph.pinned) {
                    // 検索から足した人は、右上の ✕ で外せる（C15）。
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .offset(x = 6.dp, y = (-6).dp)
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .clickable(onClickLabel = "マップから外す") { onRemove(pubkey) },
                    ) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "マップから外す",
                            modifier = Modifier.size(14.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Text(
                text = profile?.bestName ?: pubkey.take(8),
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** 🔍で開く、人を探して足すパネル（C15）。図の上に重ねる。 */
@Composable
private fun ConnectionSearchPanel(
    state: ConnectionMapState,
    follows: Set<String>,
    muted: Set<String>,
    onQueryChange: (String) -> Unit,
    onPick: (ConnectionCandidate) -> Unit,
) {
    val lookup = remember(state.graph.nodes, state.rootRanked, follows, state.searchResults) {
        (state.graph.nodes + state.rootRanked.map { it.first } + follows + state.searchResults).toSet()
    }
    val profiles = rememberCachedProfiles(lookup)
    val candidates = remember(state.query, state.graph, state.rootRanked, follows, profiles, state.searchResults, muted) {
        connectionCandidates(state.query, state.graph, state.rootRanked, follows, profiles, state.searchResults, muted)
    }
    // 名前が分からないと手元の候補で絞れないので、出している候補と、やりとりのある人・フォロー中の人の名前を取る。
    val toFetch = remember(candidates, state.rootRanked, follows) {
        (candidates.map { it.pubkey } + state.rootRanked.map { it.first } + follows).toSet()
    }
    LaunchedEffect(toFetch) {
        val cached = ProfileRepository.getCached(toFetch).size
        connectionMapTraceLog { "candidate profiles asked=${toFetch.size} cached=$cached follows=${follows.size} rootRanked=${state.rootRanked.size}" }
        ProfileRepository.ensureProfiles(toFetch, ProfileFetchPolicy.CacheFirst(CANDIDATE_PROFILE_MAX_AGE_MS))
    }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface),
    ) {
        OutlinedTextField(
            value = state.query,
            onValueChange = onQueryChange,
            placeholder = { Text("名前・NIP-05 で探す") },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .focusRequester(focusRequester)
                .avoidStaleAccessibilityFocus(),
        )
        LazyColumn(Modifier.fillMaxSize()) {
            items(candidates, key = { it.pubkey }) { candidate ->
                val profile = profiles[candidate.pubkey]
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onPick(candidate) }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    AvatarCircle(
                        pubkey = candidate.pubkey,
                        name = profile?.bestName,
                        pictureUrl = profile?.picture,
                        size = 36,
                    )
                    Column(Modifier.fillMaxWidth()) {
                        Text(
                            text = profile?.bestName ?: candidate.pubkey.take(8),
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = candidateLabel(candidate),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
                HorizontalDivider()
            }
            if (state.isSearching) {
                item(key = "searching") {
                    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    }
                }
            } else if (candidates.isEmpty() && state.query.isNotBlank()) {
                item(key = "empty") {
                    Text(
                        text = "見つかりません",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        }
    }
}

private fun candidateLabel(candidate: ConnectionCandidate): String = when (candidate.source) {
    CandidateSource.OnMap -> "マップにいます"
    CandidateSource.Interaction -> "やりとり ${candidate.interactions ?: 0}件"
    CandidateSource.Follow -> candidate.interactions?.let { "フォロー中・やりとり ${it}件" } ?: "フォロー中"
    CandidateSource.Search -> candidate.interactions?.let { "検索・やりとり ${it}件" } ?: "検索"
}
