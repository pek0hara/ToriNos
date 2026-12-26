package com.nostr.torinos.ui.connection

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ZoomOutMap
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import com.nostr.torinos.ui.components.DismissKeyboardOnLeave
import com.nostr.torinos.ui.components.dismissKeyboardOnListTouch
import com.nostr.torinos.account.accountSessionViewModel
import com.nostr.torinos.interaction.DirectedPair
import com.nostr.torinos.interaction.InteractionSummary
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.SideEffect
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.nostr.torinos.account.LocalAccountSession
import com.nostr.torinos.model.NostrProfile
import com.nostr.torinos.network.ProfileFetchPolicy
import com.nostr.torinos.network.ProfileRepository
import com.nostr.torinos.ui.components.AppTopBar
import com.nostr.torinos.ui.components.HapticCue
import com.nostr.torinos.ui.components.perform
import com.nostr.torinos.ui.components.DrawerBackHandler
import com.nostr.torinos.ui.components.OverlayBackHandler
import com.nostr.torinos.ui.components.avoidStaleAccessibilityFocus
import com.nostr.torinos.ui.profile.AvatarCircle
import com.nostr.torinos.ui.profile.InteractionTimelineScreen
import com.nostr.torinos.ui.profile.rememberCachedProfiles
import com.nostr.torinos.util.connectionMapTraceLog
import kotlinx.coroutines.delay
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
private const val FIT_EASE_FRAMES = 20
private const val FIT_RATE = 0.2f
private const val DIMMED_NODE_ALPHA = 0.3f
private const val DIMMED_EDGE_ALPHA = 0.2f
private const val FIT_MIN_BOTTOM_DP = 64f
/** 下に重ねたものの上に、いちばん下の人の名前が入る分。 */
private const val FIT_LABEL_ROOM_DP = 28f
private const val HIGHLIGHT_MS = 2_500L
/** 候補の名前は絞り込みに使うだけなので、古くても取り直さない。フォロー中の人を開くたびに取り直さないため。 */
private const val CANDIDATE_PROFILE_MAX_AGE_MS = 24 * 60 * 60 * 1_000L

/**
 * [root]を中心に、やりとりの多い人を糸でつないだ図（docs/connection-map-design.md）。
 * タップで選んで広げる、カードで閉じる・プロフィール・外す、長押しでプロフィール、ピンチとドラッグで拡大縮小・移動、
 * 🔍で人を探して足す。中央の画面（ConnectionMapRoute）に出す（C14）。
 */
@Composable
internal fun ConnectionMapScreen(
    root: String,
    onBack: () -> Unit,
    onUserClick: (String) -> Unit,
    onOpenThread: ((String) -> Unit)? = null,
) {
    val accountSession = LocalAccountSession.current
    val muteStore = accountSession?.muteStore
    // 図はルートの ViewModel が持つ。プロフィールのドロワーを重ねても残り、戻るでルートを外すと捨てる（C14）。
    val viewModel = accountSessionViewModel(key = "connection-map-$root") { ConnectionMapViewModel(root, it) }
    val controller = viewModel.controller
    val account = accountSession?.pubkey
    // カードの「やりとり」で開いた2人（C6）。開いている間は図の代わりに2人のやりとりの画面を出す。
    var pairSubject by rememberSaveable(root) { mutableStateOf<String?>(null) }
    var pairOther by rememberSaveable(root) { mutableStateOf<String?>(null) }
    val openPairSubject = pairSubject
    val openPairOther = pairOther
    if (openPairSubject != null && openPairOther != null) {
        // iOS の画面端スワイプでも、マップごと閉じずに図へ戻る。
        OverlayBackHandler {
            pairSubject = null
            pairOther = null
        }
        InteractionTimelineScreen(
            subject = openPairSubject,
            other = openPairOther,
            accountPubkey = account,
            onBack = {
                pairSubject = null
                pairOther = null
            },
            onUserClick = onUserClick,
            onOpenThread = onOpenThread,
        )
        return
    }
    var searchOpen by rememberSaveable(root) { mutableStateOf(false) }
    // まだ誰もタップしていない間だけ、操作のヒントを出す（C19）。
    var hintDismissed by rememberSaveable(root) { mutableStateOf(false) }
    val closeSearch = {
        searchOpen = false
        controller.setQuery("")
    }

    LaunchedEffect(controller) { controller.start() }
    val state by controller.state.collectAsState()
    val graph = state.graph
    val selected = state.selected
    if (selected != null) DrawerBackHandler(onBack = controller::clearSelection)
    // 検索中の戻るは検索だけを閉じる。iOS の画面端スワイプでもマップごと閉じないよう、iOS でも効くものを使う（C15）。
    OverlayBackHandler(enabled = searchOpen, onBack = closeSearch)

    val profiles = rememberCachedProfiles(graph.nodes)
    LaunchedEffect(graph.nodes) {
        ProfileRepository.ensureProfiles(graph.nodes.toSet(), ProfileFetchPolicy.CacheFirst(PROFILE_MAX_AGE_MS))
    }

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(state.notice) {
        val message = when (state.notice) {
            ConnectionMapNotice.NoConnections -> "最近のやりとりが見つかりません"
            ConnectionMapNotice.FetchFailed -> "つながりを取得できませんでした"
            ConnectionMapNotice.LimitReached -> "これ以上広げられません"
            null -> return@LaunchedEffect
        }
        controller.consumeNotice()
        snackbarHostState.showSnackbar(message)
    }

    val layout = viewModel.layout
    var positions by remember(viewModel) { mutableStateOf(layout.positions()) }
    var zoom by remember(viewModel) { mutableFloatStateOf(viewModel.zoom) }
    var pan by remember(viewModel) { mutableStateOf(viewModel.pan) }
    var autoFit by remember(viewModel) { mutableStateOf(viewModel.autoFit) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    // 下に重ねるカード・ヒント・ボタンの高さ（px）。図はその上に収める（C18）。
    var overlayHeight by remember { mutableIntStateOf(0) }
    var highlighted by remember(viewModel) { mutableStateOf<String?>(null) }
    val dpPx = LocalDensity.current.density
    // 触覚は状態が切り替わる操作だけ（docs/haptic-feedback-design.md、C20）。
    val haptic = LocalHapticFeedback.current

    fun setView(nextZoom: Float, nextPan: Offset) {
        zoom = nextZoom
        pan = nextPan
        viewModel.zoom = nextZoom
        viewModel.pan = nextPan
    }
    fun setAutoFit(enabled: Boolean) {
        autoFit = enabled
        viewModel.autoFit = enabled
    }
    // 図全体が収まる拡大と位置へ、[rate]の割合だけ寄せる（C18）。1 ならすぐ合わせる。
    fun fitStep(rate: Float) {
        if (viewport == IntSize.Zero || positions.isEmpty()) return
        val fit = fitConnectionViewport(
            positions = connectionFitPoints(positions, controller.state.value.graph, controller.state.value.selected),
            widthDp = viewport.width / dpPx,
            heightDp = viewport.height / dpPx,
            marginBottom = maxOf(FIT_MIN_BOTTOM_DP, overlayHeight / dpPx + FIT_LABEL_ROOM_DP),
        )
        val targetPan = Offset(fit.panX * dpPx, fit.panY * dpPx)
        setView(zoom + (fit.zoom - zoom) * rate, pan + (targetPan - pan) * rate)
    }
    suspend fun easeToFit() {
        repeat(FIT_EASE_FRAMES) {
            withFrameNanos { }
            if (!viewModel.autoFit) return
            fitStep(FIT_RATE)
        }
        fitStep(1f)
    }

    // 配置は図が変わるたびに動かし、落ち着いたらこまを止める（C10）。合わせている間は、動きに合わせて寄せる（C18）。
    LaunchedEffect(layout) {
        // controller.state は StateFlow なので snapshotFlow では追えない。Flow として受ける。
        controller.state.map { it.graph }.distinctUntilChanged().collectLatest { current ->
            layout.sync(current)
            positions = layout.positions()
            do {
                val moved = withFrameNanos { layout.step() }
                positions = layout.positions()
                if (viewModel.autoFit) fitStep(FIT_RATE)
            } while (moved > ConnectionLayout.SETTLED)
            if (viewModel.autoFit) easeToFit()
        }
    }
    // 画面の大きさが決まった・変わったとき（回転など）。
    LaunchedEffect(viewport) {
        if (viewModel.autoFit) fitStep(1f)
    }
    // 下のカードが出た・消えたときは、ゆっくり合わせ直す。
    LaunchedEffect(overlayHeight) {
        if (viewModel.autoFit) easeToFit()
    }
    // 選んだ人が変わったら、その人のまわり（選ぶのをやめたら全体）に合わせ直す（C21）。
    LaunchedEffect(selected) {
        if (viewModel.autoFit) easeToFit()
    }

    // 検索で選んだ人まで図を動かし、しばらく光らせる（C15）。動かすので、全体に合わせるのはやめる（C18）。
    LaunchedEffect(state.focus) {
        val focus = state.focus ?: return@LaunchedEffect
        setAutoFit(false)
        val target = snapshotFlow { positions[focus.pubkey] }.first { it != null }!!
        val from = pan
        val to = Offset(-target.x * dpPx * zoom, -target.y * dpPx * zoom)
        highlighted = focus.pubkey
        for (frame in 1..FOCUS_ANIMATION_FRAMES) {
            withFrameNanos { }
            val t = frame.toFloat() / FOCUS_ANIMATION_FRAMES
            val eased = 1 - (1 - t) * (1 - t)
            setView(zoom, from + (to - from) * eased)
        }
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
                        Text("コネクションマップ", maxLines = 1)
                        Text(
                            text = "${graph.nodes.size}人・${graph.edges.size}本",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { if (searchOpen) closeSearch() else onBack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る")
                    }
                },
                actions = {
                    if (!searchOpen) {
                        IconButton(onClick = { searchOpen = true }) {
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
                    .onSizeChanged { viewport = it }
                    .pointerInput(Unit) {
                        detectTransformGestures { centroid, panChange, zoomChange, _ ->
                            // 指で動かしたら、全体に合わせるのをやめる（C18）。
                            if (viewModel.autoFit) setAutoFit(false)
                            val nextZoom = (zoom * zoomChange).coerceIn(0.3f, 3f)
                            // 指の間を中心に拡大縮小する。
                            val center = Offset(size.width / 2f, size.height / 2f)
                            val anchor = centroid - center
                            setView(nextZoom, anchor - (anchor - pan) * (nextZoom / zoom) + panChange)
                        }
                    }
                    .pointerInput(Unit) {
                        // 何もないところのタップで、選ぶのをやめる（C6）。点のタップは点が受け取る。
                        detectTapGestures(onTap = { controller.clearSelection() })
                    },
            ) {
                val centerPx = Offset(constraints.maxWidth / 2f, constraints.maxHeight / 2f)
                ConnectionMapCanvas(
                    graph = graph,
                    positions = positions,
                    profiles = profiles,
                    loading = state.loading,
                    selected = selected,
                    windows = state.windows,
                    links = state.links,
                    highlighted = highlighted,
                    toScreen = { centerPx + pan + Offset(it.x * dpPx * zoom, it.y * dpPx * zoom) },
                    edgeScale = dpPx * zoom.coerceAtLeast(0.6f),
                    zoom = zoom,
                    dpPx = dpPx,
                    onTap = { pubkey ->
                        hintDismissed = true
                        val current = controller.state.value
                        haptic.perform(connectionTapCue(pubkey, current.graph, current.loading))
                        controller.tap(pubkey)
                    },
                    onLongPress = { pubkey ->
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onUserClick(pubkey)
                    },
                )
            }
            if (searchOpen) {
                SideEffect { overlayHeight = 0 }
            } else {
                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .fillMaxWidth()
                        .onSizeChanged { overlayHeight = it.height }
                        .padding(12.dp),
                ) {
                    if (!autoFit) {
                        SmallFloatingActionButton(
                            onClick = {
                                setAutoFit(true)
                                fitStep(1f)
                            },
                        ) {
                            Icon(Icons.Default.ZoomOutMap, contentDescription = "全体を表示")
                        }
                    }
                    when {
                        selected != null -> ConnectionPersonCard(
                            pubkey = selected,
                            graph = graph,
                            profiles = profiles,
                            loading = selected in state.loading,
                            pair = connectionInteractionPair(selected, root, account),
                            onOpenPair = { pair ->
                                pairSubject = pair.subject
                                pairOther = pair.other
                            },
                            onToggle = {
                                val current = controller.state.value
                                haptic.perform(connectionToggleCue(selected, current.graph, current.loading))
                                controller.toggle(selected)
                            },
                            onExpandMore = {
                                haptic.perform(HapticCue.ToggleOn)
                                controller.expandMore(selected)
                            },
                            onOpenProfile = { onUserClick(selected) },
                            onRemove = {
                                haptic.perform(HapticCue.ToggleOff)
                                controller.remove(selected)
                            },
                            onDismiss = controller::clearSelection,
                            remaining = state.remaining[selected] ?: 0,
                        )
                        !hintDismissed -> Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = if (graph.edges.any { it.link && it.from != graph.root && it.to != graph.root }) {
                                    "ピンクの線は、この人たちどうしのやりとり・人をタップすると広がります"
                                } else {
                                    "人をタップすると、その人のつながりが広がります・長押しでプロフィール"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            )
                        }
                    }
                }
            }
            if (searchOpen) {
                ConnectionSearchPanel(
                    state = state,
                    follows = accountSession?.followRepository?.followedPubkeys?.collectAsState()?.value.orEmpty(),
                    muted = muteStore?.mutedPubkeys?.collectAsState()?.value.orEmpty(),
                    onQueryChange = controller::setQuery,
                    onClose = closeSearch,
                    onPick = { candidate ->
                        connectionMapTraceLog { "pick source=${candidate.source} ${candidate.pubkey.take(8)}" }
                        closeSearch()
                        // 図にまだいない人を足すときだけ鳴らす。いる人はそこへ動かすだけ。
                        if (candidate.pubkey !in controller.state.value.graph.nodes) haptic.perform(HapticCue.ToggleOn)
                        controller.add(candidate.pubkey)
                    },
                )
            }
        }
    }
}

/** 選んだ人のカード（C6・C7・C12）。名前とボタンだけ。誰と仲がいいかは図で見る。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConnectionPersonCard(
    pubkey: String,
    graph: ConnectionGraph,
    profiles: Map<String, NostrProfile>,
    loading: Boolean,
    pair: InteractionPair?,
    onOpenPair: (InteractionPair) -> Unit,
    onExpandMore: () -> Unit,
    onToggle: () -> Unit,
    onOpenProfile: () -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
    remaining: Int,
) {
    val name = profiles[pubkey]?.bestName ?: pubkey.take(8)
    val isRoot = pubkey == graph.root
    val expanded = pubkey in graph.expanded
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 3.dp,
        shadowElevation = 3.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(start = 14.dp, end = 6.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = name,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "カードを閉じる")
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 6.dp),
            ) {
                CardButton("プロフィール", onOpenProfile)
                // 2人のやりとりの投稿一覧（C6）。
                if (pair != null) CardButton("やりとり", { onOpenPair(pair) })
                // 次の5人へ伸ばす（C24）。
                if (expanded && !loading && remaining > 0) CardButton("もっと広げる", onExpandMore)
                // 中心をたたむと図が中心だけになるので、中心には「広げる」だけ出す。
                if (loading || !expanded || !isRoot) {
                    CardButton(
                        text = when {
                            loading -> "取得中…"
                            expanded -> "たたむ"
                            else -> "広げる"
                        },
                        onClick = onToggle,
                        enabled = !loading,
                    )
                }
                if (pubkey in graph.pinned) {
                    TextButton(onClick = onRemove) { Text("外す") }
                }
            }
        }
    }
}

/** 3つ並べても1行に収まるよう、左右の余白を詰めたボタン。 */
@Composable
private fun CardButton(text: String, onClick: () -> Unit, enabled: Boolean = true) {
    OutlinedButton(onClick = onClick, enabled = enabled, contentPadding = PaddingValues(horizontal = 12.dp)) {
        Text(text, maxLines = 1)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ConnectionMapCanvas(
    graph: ConnectionGraph,
    positions: Map<String, LayoutPoint>,
    profiles: Map<String, NostrProfile>,
    loading: Set<String>,
    selected: String?,
    windows: Map<String, InteractionSummary>,
    links: Map<DirectedPair, Int>,
    highlighted: String?,
    toScreen: (LayoutPoint) -> Offset,
    edgeScale: Float,
    zoom: Float,
    dpPx: Float,
    onTap: (String) -> Unit,
    onLongPress: (String) -> Unit,
) {
    val edgeColor = MaterialTheme.colorScheme.outline
    // 主役は知人どうしの線なので、中心からの線は控えめにする（C23）。
    val rootEdgeColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
    val linkEdgeColor = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.8f)
    val selectedEdgeColor = MaterialTheme.colorScheme.tertiary
    // 線の半分ずつの太さ（C12）。from 側の半分は from が to に送った件数、to 側の半分はその逆。
    val halves = remember(graph.edges, windows, links) {
        graph.edges.associateWith { edge ->
            connectionHalfEdge(connectionLineCount(edge.from, edge.to, windows, links)) to
                connectionHalfEdge(connectionLineCount(edge.to, edge.from, windows, links))
        }
    }
    val dash = remember(dpPx) { PathEffect.dashPathEffect(floatArrayOf(4f * dpPx, 4f * dpPx)) }
    Canvas(Modifier.fillMaxSize()) {
        // 2人の間に1本（C16）。太い端の側がよく送っている側（C12）。選んだ人の糸は色を変える。
        graph.edges.forEach { edge ->
            val a = positions[edge.from]?.let(toScreen) ?: return@forEach
            val b = positions[edge.to]?.let(toScreen) ?: return@forEach
            val mid = (a + b) / 2f
            val touchesSelected = selected != null && (edge.from == selected || edge.to == selected)
            val baseColor = when {
                touchesSelected -> selectedEdgeColor
                edge.from == graph.root || edge.to == graph.root -> rootEdgeColor
                edge.link -> linkEdgeColor
                else -> edgeColor
            }
            // 選んだ人がいれば、その人の線のほかは薄くする（C21）。
            val color = if (selected != null && !touchesSelected) baseColor.copy(alpha = baseColor.alpha * DIMMED_EDGE_ALPHA) else baseColor
            val (fromHalf, toHalf) = halves[edge] ?: return@forEach
            // 端から端へ、太さをなめらかに変える（C12）。分からない側があれば、分かる側から真ん中まで細くし、残りは点線。
            fun taper(start: Offset, end: Offset, startWidthDp: Float, endWidthDp: Float) {
                val corners = taperedEdgeCorners(start, end, startWidthDp * edgeScale, endWidthDp * edgeScale)
                if (corners.isEmpty()) return
                val path = Path().apply {
                    moveTo(corners[0].x, corners[0].y)
                    corners.drop(1).forEach { lineTo(it.x, it.y) }
                    close()
                }
                drawPath(path, color)
                // 端を丸くして、点との境目をなじませる。
                drawCircle(color, radius = startWidthDp * edgeScale / 2f, center = start)
                drawCircle(color, radius = endWidthDp * edgeScale / 2f, center = end)
            }
            fun dashed(start: Offset, end: Offset, half: ConnectionHalfEdge) = drawLine(
                color = color,
                start = start,
                end = end,
                strokeWidth = half.widthDp * edgeScale,
                cap = StrokeCap.Butt,
                pathEffect = dash,
            )
            when {
                !fromHalf.dashed && !toHalf.dashed -> taper(a, b, fromHalf.widthDp, toHalf.widthDp)
                !fromHalf.dashed -> {
                    taper(a, mid, fromHalf.widthDp, toHalf.widthDp)
                    dashed(mid, b, toHalf)
                }
                !toHalf.dashed -> {
                    dashed(a, mid, fromHalf)
                    taper(mid, b, fromHalf.widthDp, toHalf.widthDp)
                }
                else -> dashed(a, b, fromHalf)
            }
        }
    }
    // 縮めたらアイコンも小さくし、名前は中心と選んだ人のまわりだけにする（C10）。選んだ人のまわりのほかは薄くする（C21）。
    val nodeScale = connectionNodeScale(zoom)
    val focusPeople = connectionFocusPeople(graph, selected)
    graph.nodes.forEach { pubkey ->
        val at = positions[pubkey]?.let(toScreen) ?: return@forEach
        val isRoot = pubkey == graph.root
        val sizeDp = ((if (isRoot) ROOT_SIZE_DP else NODE_SIZE_DP) * nodeScale).roundToInt()
        val sizePx = sizeDp * dpPx
        val labelHalfPx = LABEL_WIDTH_DP * dpPx / 2f
        val profile = profiles[pubkey]
        val expanded = pubkey in graph.expanded
        val isLoading = pubkey in loading
        val isHighlighted = pubkey == highlighted
        val isSelected = pubkey == selected
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .offset { IntOffset((at.x - labelHalfPx).roundToInt(), (at.y - sizePx / 2f).roundToInt()) }
                .width(LABEL_WIDTH_DP.dp)
                .alpha(if (focusPeople == null || pubkey in focusPeople) 1f else DIMMED_NODE_ALPHA),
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
                                isHighlighted || isSelected -> 4.dp
                                isRoot || expanded -> 3.dp
                                else -> 2.dp
                            },
                            color = when {
                                isHighlighted -> MaterialTheme.colorScheme.secondary
                                isSelected -> MaterialTheme.colorScheme.tertiary
                                isRoot -> MaterialTheme.colorScheme.primary
                                expanded -> MaterialTheme.colorScheme.tertiary.copy(alpha = 0.7f)
                                else -> MaterialTheme.colorScheme.surface
                            },
                            shape = CircleShape,
                        )
                        .clip(CircleShape)
                        .combinedClickable(
                            onClickLabel = if (expanded) "選ぶ" else "つながりを広げる",
                            onLongClickLabel = "プロフィール",
                            onClick = { onTap(pubkey) },
                            onLongClick = { onLongPress(pubkey) },
                        ),
                )
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size((sizeDp + 8).dp),
                        strokeWidth = 2.dp,
                    )
                } else if (!expanded) {
                    // まだ広げていない人には「＋」（C19）。
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .offset(x = (3 * nodeScale).dp, y = (3 * nodeScale).dp)
                            .size((16 * nodeScale).dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.tertiary),
                    ) {
                        Icon(
                            Icons.Default.Add,
                            contentDescription = null,
                            modifier = Modifier.size((12 * nodeScale).dp),
                            tint = MaterialTheme.colorScheme.onTertiary,
                        )
                    }
                }
            }
            // 名前は背景つきで、糸より手前に出す（C19）。縮めたときは出す人を絞る（C10）。
            if (connectionShowsLabel(pubkey, zoom, graph, selected)) Text(
                text = profile?.bestName ?: pubkey.take(8),
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 4.dp),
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
    onClose: () -> Unit,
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
    DismissKeyboardOnLeave()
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
            // 検索を閉じる ✕ は欄の中に置く（C15）。上のバーの戻ると並ばないように。
            trailingIcon = {
                IconButton(onClick = onClose) {
                    Icon(Icons.Default.Close, contentDescription = "検索を閉じる")
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .focusRequester(focusRequester)
                .avoidStaleAccessibilityFocus(),
        )
        LazyColumn(Modifier.fillMaxSize().dismissKeyboardOnListTouch()) {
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
