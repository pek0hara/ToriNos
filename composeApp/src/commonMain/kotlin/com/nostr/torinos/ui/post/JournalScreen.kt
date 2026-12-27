package com.nostr.torinos.ui.post

import com.nostr.torinos.ui.components.dismissKeyboardOnListTouch
import com.nostr.torinos.ui.components.*

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.nostr.torinos.account.accountSessionViewModel
import com.nostr.torinos.crypto.isWebPlatform
import com.nostr.torinos.engagement.EngagementRequest
import com.nostr.torinos.engagement.EngagementSlot
import com.nostr.torinos.engagement.displayOwnEmojiReactionEventIds
import com.nostr.torinos.journal.JournalActivity
import com.nostr.torinos.journal.JournalActivityKind
import com.nostr.torinos.journal.JournalRelayProbe
import com.nostr.torinos.journal.JournalRelayProbeState
import com.nostr.torinos.journal.activityTargetId
import com.nostr.torinos.journal.availableJournalKinds
import com.nostr.torinos.journal.isReceived
import com.nostr.torinos.journal.defaultJournalKinds
import com.nostr.torinos.journal.embeddedRepostTarget
import com.nostr.torinos.model.COMMENT_EVENT_KIND
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrProfile
import com.nostr.torinos.model.quotedEventIds
import com.nostr.torinos.model.replyTargetId
import com.nostr.torinos.network.NostrRepository
import com.nostr.torinos.network.OutboxRelayObservations
import com.nostr.torinos.network.RelayConnectionState
import com.nostr.torinos.network.RelayStore
import com.nostr.torinos.network.DisplayPreferencesStore
import com.nostr.torinos.network.recommendedRelayUrls
import com.nostr.torinos.ui.article.LocalMatometrSelectionEnabled
import com.nostr.torinos.ui.components.AppTopBar
import com.nostr.torinos.ui.components.DeleteNoteDialog
import com.nostr.torinos.ui.components.NoteSkeletonList
import com.nostr.torinos.ui.components.QuotedEvent
import com.nostr.torinos.ui.profile.AvatarCircle
import com.nostr.torinos.util.journalTraceLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.LocalDate
import kotlin.time.Clock

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JournalScreen(
    onBack: () -> Unit,
    toggleCalendarRequest: Int = 0,
    /** スクロールでカレンダーを畳んだら true。フッターも一緒に隠す。 */
    onFooterHiddenChange: (Boolean) -> Unit = {},
    onOpenThread: (eventId: String) -> Unit = {},
    onReply: ((event: NostrEvent, preview: String) -> Unit)? = null,
    onUserClick: (pubkey: String) -> Unit = {},
    ownPubkey: String? = null,
    accountKey: String? = ownPubkey,
    ownProfile: NostrProfile? = null,
    onOpenRelaySettings: () -> Unit = {},
    targetPubkey: String? = null,
    viewModel: JournalViewModel = accountSessionViewModel(
        key = targetPubkey?.let { "journal-$it" } ?: "journal-${accountKey ?: "anonymous"}",
    ) { accountSession ->
        JournalViewModel(targetPubkey, accountSession = accountSession)
    },
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val chrome = rememberJournalChromeState(accountKey, targetPubkey)
    val isUserJournal = targetPubkey != null
    val headerContentColor = MaterialTheme.colorScheme.onBackground

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            Column {
            AppTopBar(
                title = {
                    Text("ジャーナル", maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                navigationIcon = {
                    if (isUserJournal) {
                        IconButton(onClick = onBack) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "戻る",
                                tint = headerContentColor,
                            )
                        }
                    } else if (ownPubkey != null) {
                        com.nostr.torinos.ui.components.HeaderAccountButton(onClick = { onUserClick(ownPubkey) }) {
                            AvatarCircle(
                                pubkey = ownPubkey,
                                name = ownProfile?.bestName,
                                pictureUrl = ownProfile?.picture,
                                size = HeaderAccountAvatarSize,
                            )
                        }
                    } else {
                        Box(modifier = Modifier.size(48.dp))
                    }
                },
                actions = {
                    com.nostr.torinos.ui.article.MatometrStartButton()
                    // 日の一覧と月の一覧は、カレンダーの日・月の見出し・ジャーナルタブの再タップで切り替える。
                    JournalHeaderToggle(
                        icon = Icons.Default.Groups,
                        visible = chrome.isMemberBarVisible,
                        openLabel = "表示する人を開く",
                        closeLabel = "表示する人を閉じる",
                        inactiveTint = headerContentColor,
                        onToggle = chrome::toggleMemberBar,
                    )
                    JournalHeaderToggle(
                        icon = Icons.Default.FilterList,
                        visible = chrome.isKindFilterVisible,
                        openLabel = "フィルターを開く",
                        closeLabel = "フィルターを閉じる",
                        inactiveTint = headerContentColor,
                        onToggle = chrome::toggleKindFilter,
                    )
                },
            )
            com.nostr.torinos.ui.article.MatometrSelectionBar()
            }
        },
    ) { padding ->
        JournalBody(
            viewModel = viewModel,
            chrome = chrome,
            snackbarHostState = snackbarHostState,
            accountKey = accountKey,
            targetPubkey = targetPubkey,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            toggleCalendarRequest = toggleCalendarRequest,
            onFooterHiddenChange = onFooterHiddenChange,
            onOpenThread = onOpenThread,
            onReply = onReply,
            onUserClick = onUserClick,
            ownPubkey = ownPubkey,
            onOpenRelaySettings = onOpenRelaySettings,
        )
    }
}

/** 一覧が先頭にあるか。[JournalBody] が中身を差し替え、外側の nested scroll が毎回たずねる。 */
internal class JournalListAtTop {
    var provider: () -> Boolean = { true }
    fun get(): Boolean = provider()
}

/**
 * ジャーナルの上のバーを除いた中身（カレンダー・種類チップ・人の選択・一覧）。
 * ジャーナルのタブとプロフィールで使う。[chrome]は上のバーの開閉ボタンと共有する。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun JournalBody(
    viewModel: JournalViewModel,
    chrome: JournalChromeState,
    snackbarHostState: SnackbarHostState,
    accountKey: String?,
    targetPubkey: String?,
    modifier: Modifier = Modifier,
    toggleCalendarRequest: Int = 0,
    onFooterHiddenChange: (Boolean) -> Unit = {},
    onOpenThread: (eventId: String) -> Unit = {},
    onReply: ((event: NostrEvent, preview: String) -> Unit)? = null,
    onUserClick: (pubkey: String) -> Unit = {},
    ownPubkey: String? = null,
    onOpenRelaySettings: () -> Unit = {},
    /** false なら人の選択（メンバーバー・追加シート）を出さない。 */
    showMemberControls: Boolean = true,
    /** true なら一覧の見出しの右にリレーの切り替えボタンを出す（上のバーにリレーの切り替えがない画面向け）。 */
    showRelaySelector: Boolean = false,
    /** 一覧が先頭にあるかを外側（プロフィールのヘッダーを畳む nested scroll）へ渡す。 */
    listAtTop: JournalListAtTop? = null,
    /** 一覧が空のときに、空の案内の下へ足す一文。 */
    emptyHint: String? = null,
    /** 一覧が空と分かったら月全体のカレンダーを出す（ジャーナルのタブ）。プロフィールでは週のままにする。 */
    expandCalendarWhenEmpty: Boolean = true,
    /** true になったらカレンダーを週に畳む（プロフィールのヘッダーを畳み切ったとき）。 */
    collapseCalendarRequest: Boolean = false,
    /**
     * 上へ戻したとき・先頭で引っ張ったときに、スクロールで畳んだカレンダー・チップを広げるか（ジャーナルのタブ）。
     * false なら、下へ読み進めたときに畳むだけで、スクロールでは戻さない（プロフィール）。
     * そのときチップとカレンダーの週の行は[collapseCalendarRequest]が false に戻ったとき（ヘッダーを広げたとき）に出し直す。
     */
    expandOnScroll: Boolean = true,
    /** プロフィール用。その人のリレーリスト。null なら自分のリレー設定で選んでいるリレーを読む。 */
    profileRelays: JournalProfileRelays? = null,
) {
    val isUserJournal = targetPubkey != null
    val state by viewModel.state.collectAsState()
    // 画面に出たとき（タブを戻った・プロフィールを開き直した）と前面に戻ったときに、最近の分を取り直す。
    // 最初に開いたときは読み込み中なので何もしない（docs/journal-catch-up-design.md 4.4）。
    LifecycleStartEffect(viewModel) {
        viewModel.catchUp()
        onStopOrDispose { }
    }
    val relays by RelayStore.relays.collectAsState(initial = emptyList())
    val selectedRelayUrl by RelayStore.selectedMemoRelayUrl.collectAsState()
    var selectedKindNames by rememberSaveable(accountKey, targetPubkey) {
        mutableStateOf(emptyList<String>())
    }
    val availableKinds = remember { availableJournalKinds() }
    var showMemberSheet by remember { mutableStateOf(false) }
    // 読み込んだ範囲の手元検索。開いている間はカレンダーを隠し、見出しの位置に検索欄を出す。
    var isSearchOpen by rememberSaveable(accountKey, targetPubkey) { mutableStateOf(false) }
    var searchText by rememberSaveable(accountKey, targetPubkey) { mutableStateOf("") }
    LaunchedEffect(viewModel, searchText) {
        // 打っている途中の1文字ごとに全件を照らし直さないよう、少し待ってから渡す。消したときはすぐ戻す。
        if (searchText.isNotBlank()) delay(JournalSearchDebounceMs)
        viewModel.setSearchQuery(searchText)
    }
    val explicitlySelectedKinds = remember(selectedKindNames, availableKinds) {
        journalKindsFromNames(selectedKindNames, availableKinds)
    }
    val visibleEntries = state.visibleEntries
    val journalListState = rememberLazyListState()
    // 検索語が変わったら（検索をやめたときも）先頭の一番新しい当たりから見せる。画面を作り直したときは位置を保つ。
    LaunchedEffect(viewModel, journalListState) {
        viewModel.state.map { it.searchQuery }.distinctUntilChanged().drop(1).collect {
            journalListState.scrollToItem(0)
        }
    }
    // 引っ張って更新したか。そのときは出している一覧を残し、スケルトンに替えない（引っ張りの表示だけにする）。
    var pullRefreshRequested by remember(accountKey, targetPubkey) { mutableStateOf(false) }
    val isListLoading = isJournalListLoading(state.isLoading, state.isBackfilling, state.listWaitsLikeDay)
    val isPullRefreshing = pullRefreshRequested && isListLoading
    LaunchedEffect(isListLoading) {
        if (!isListLoading) pullRefreshRequested = false
    }
    val footerHidden = chrome.footerHidden
    val currentOnFooterHiddenChange by rememberUpdatedState(onFooterHiddenChange)
    LaunchedEffect(footerHidden) { currentOnFooterHiddenChange(footerHidden) }
    DisposableEffect(Unit) { onDispose { currentOnFooterHiddenChange(false) } }
    // 先頭へ合わせ済みの月。詳細から戻って画面を作り直したときに、読み返していた位置から飛ばさない。
    var openScrolledMonth by rememberSaveable(accountKey, targetPubkey) { mutableStateOf<String?>(null) }
    // 日表示から月表示へ切り替えたか。切り替えたときは先頭ではなく、日表示で見ていた行から見せる。
    var listEnteredFromDay by rememberSaveable(accountKey, targetPubkey) { mutableStateOf(false) }
    // 月を開いたとき、一覧の最初の配置の前に最初の行へ合わせる（前の位置で1コマ描いてから跳ばないように）。
    val pendingOpenScroll = remember { booleanArrayOf(false) }
    // 日表示で先頭に見えていた行と、その行の中のずれ。
    var dayViewAnchor by remember(accountKey, targetPubkey) { mutableStateOf<JournalDayViewAnchor?>(null) }
    val isKindFilterVisible = chrome.isKindFilterVisible
    val isMemberBarVisible = showMemberControls && chrome.isMemberBarVisible
    val collapseThresholdPx = with(LocalDensity.current) { JournalCalendarCollapseThreshold.toPx() }
    val calendarCollapseConnection = remember(journalListState, chrome, collapseThresholdPx, expandOnScroll) {
        JournalCalendarCollapseConnection(
            listState = journalListState,
            thresholdPx = collapseThresholdPx,
            // 戻さないときは「広げられるものはない」として扱う（上へ戻す・先頭で引っ張るが効かない）。
            isCalendarCollapsed = { expandOnScroll && chrome.calendarCollapsed },
            isHiddenByScroll = { chrome.footerHidden },
            setCollapsed = chrome::collapseByScroll,
        )
    }

    LaunchedEffect(visibleEntries, journalListState) {
        if (visibleEntries.isEmpty()) {
            viewModel.setVisibleNoteIds(emptySet())
            return@LaunchedEffect
        }
        snapshotFlow {
            val visibleItems = journalListState.layoutInfo.visibleItemsInfo
            visibleItems.firstOrNull()?.index to visibleItems.lastOrNull()?.index
        }.collectLatest { (firstVisible, lastVisible) ->
            delay(JournalVisibleEngagementDelayMs)
            if (firstVisible == null || lastVisible == null) return@collectLatest
            val fromIndex = (firstVisible - JournalEngagementPrefetchItems).coerceAtLeast(0)
            val toIndex = (lastVisible + JournalEngagementPrefetchItems)
                .coerceAtMost(visibleEntries.lastIndex)
            val noteIds = (fromIndex..toIndex).mapNotNullTo(mutableSetOf()) { index ->
                visibleEntries[index].event
                    .takeIf { it.kind == 1 || it.kind == COMMENT_EVENT_KIND }
                    ?.id
            }
            viewModel.setVisibleNoteIds(noteIds)
        }
    }

    // 日表示の間は、先頭に見えている行を覚えておく。
    LaunchedEffect(state.isDateSelected, state.isSearching, journalListState) {
        if (!state.isDateSelected || state.isSearching) return@LaunchedEffect
        listEnteredFromDay = true
        snapshotFlow {
            JournalDayViewAnchor(
                date = state.selectedDate,
                eventId = (journalListState.layoutInfo.visibleItemsInfo.firstOrNull()?.key as? String)
                    ?.removePrefix(JournalNoteKeyPrefix),
                offset = journalListState.firstVisibleItemScrollOffset,
            )
        }.collect { dayViewAnchor = it }
    }

    // 月表示は次のどちらかから見せる。戻る操作で作り直したときは、どちらもせず位置を保つ。
    // - 日表示から切り替えたとき: 日表示で先頭に見えていた行（記録のない日なら、その日の位置）。
    // - 月を開いたとき: 今日までで一番新しい行（一覧は新しい順なので、ふつうは先頭）。
    //   取得が進んで行が増えても追いかけ、利用者がほかの行へスクロールしたらやめる。
    LaunchedEffect(state.isDateSelected, state.selectedMonth, journalListState) {
        if (state.isDateSelected) return@LaunchedEffect
        val month = state.selectedMonth.toString()
        if (listEnteredFromDay) {
            listEnteredFromDay = false
            openScrolledMonth = month
            val anchor = dayViewAnchor ?: return@LaunchedEffect
            val index = state.dayAnchorIndex(anchor.eventId, anchor.date) ?: return@LaunchedEffect
            journalListState.scrollWhenLaidOut(index, if (anchor.eventId != null) anchor.offset else 0)
            return@LaunchedEffect
        }
        if (openScrolledMonth == month) return@LaunchedEffect
        openScrolledMonth = month
        pendingOpenScroll[0] = true
        // 最後に自分で合わせた位置。ここから動いていれば利用者がスクロールしたとみなす。
        var anchored: Pair<Any?, Int>? = null
        fun currentPosition(): Pair<Any?, Int> =
            journalListState.layoutInfo.visibleItemsInfo.firstOrNull()?.key to
                journalListState.firstVisibleItemScrollOffset
        fun isUntouched(): Boolean = anchored == null || anchored == currentPosition()
        snapshotFlow { state.monthOpenScrollIndex() }
            .filterNotNull()
            .distinctUntilChanged()
            .takeWhile { isUntouched() }
            .collect { index ->
                // 一覧がまだ配置されていなければ位置を比べられないため、次の更新でも合わせ直す。
                val laidOut = journalListState.scrollWhenLaidOut(index)
                anchored = currentPosition().takeIf { laidOut && it.first != null }
            }
    }

    // 一覧が消えると引っ張りで広げられないため、空の日は月全体を見せる。
    // 取得中も一覧は空なので、取得を終えて空だと分かってから広げる（開いた直後に畳んだ状態を崩さない）。
    val isConfirmedEmpty = visibleEntries.isEmpty() && !isListLoading && !state.isSearching
    LaunchedEffect(isConfirmedEmpty) {
        if (isConfirmedEmpty && expandCalendarWhenEmpty) chrome.calendarCollapsed = false
    }
    LaunchedEffect(collapseCalendarRequest) {
        if (collapseCalendarRequest) {
            chrome.calendarCollapsed = true
        } else if (!expandOnScroll) {
            chrome.showHiddenByScroll()
        }
    }

    LaunchedEffect(state.engagementError) {
        val error = state.engagementError ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(error)
        viewModel.consumeEngagementError()
    }

    LaunchedEffect(viewModel, toggleCalendarRequest) {
        viewModel.applyCalendarToggleRequest(toggleCalendarRequest)
    }

    // 自分で選んでいないときに読むリレー。つながらないと分かったら、リストの次へ移る。
    // 接続できなかったリレーは取得が終わると接続プールから外れて見えなくなるため、ここで覚えておく。
    val profileRelayUrls = profileRelays?.urls.orEmpty()
    // リストのリレーに投稿が無い人のため、自分の読むリレーも尋ねる（docs/profile-journal-relay-probe-design.md 6.3）。
    // 自分のリレーがその人と同じこともある（自分のプロフィールなど）ため、おすすめのリレーも足す。
    val outsideRelayUrls = remember(profileRelayUrls, relays) {
        journalOutsideRelays(profileRelayUrls, relays + recommendedRelayUrls())
    }
    val probeRelayUrls = remember(profileRelayUrls, outsideRelayUrls) { profileRelayUrls + outsideRelayUrls }
    // 詳細から戻って画面を作り直したときは、前に読んでいた組から始める。選び直して別の組になると、一覧を読み直すため。
    val restoredReadRelays = remember(viewModel) { if (profileRelays != null) viewModel.readRelayUrls else emptyList() }
    var autoRelay by remember(viewModel) { mutableStateOf(restoredReadRelays.firstOrNull()) }
    var failedProfileRelays by remember(accountKey, targetPubkey) { mutableStateOf(emptySet<String>()) }
    val unavailableRelays by NostrRepository.unavailableRelayUrls.collectAsState()
    val connectionStates by NostrRepository.relayConnectionStates.collectAsState()
    LaunchedEffect(unavailableRelays, probeRelayUrls) {
        val newlyFailed = unavailableRelays.filter { it in probeRelayUrls && it !in failedProfileRelays }
        if (newlyFailed.isNotEmpty()) failedProfileRelays = failedProfileRelays + newlyFailed
    }
    // リストの各リレーに投稿があるかを尋ね、投稿の無い・断る・古いリレーを避ける（docs/profile-journal-relay-probe-design.md）。
    val relayProbe by produceState<JournalRelayProbeState?>(null, targetPubkey, probeRelayUrls) {
        value = null
        val pubkey = targetPubkey ?: return@produceState
        if (profileRelayUrls.isEmpty()) return@produceState
        try {
            JournalRelayProbe.Shared.probe(pubkey, probeRelayUrls).collect { value = it }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // 尋ねられなくても、今までどおり接続できるかだけで選ぶ。
            value = JournalRelayProbeState(value?.results.orEmpty(), isComplete = true)
        }
    }
    var relayProbeWaitedOut by remember(accountKey, targetPubkey) { mutableStateOf(false) }
    LaunchedEffect(accountKey, targetPubkey) {
        delay(JournalRelayProbeWaitMs)
        relayProbeWaitedOut = true
    }
    // 最初の1個は、問い合わせの結果を少し待ってから選ぶ（空のリレーを読んでから移るのを減らす）。
    val keepsRestored = keepsRestoredReadRelays(restoredReadRelays, relayProbe)
    val nextAutoRelay = if (keepsRestored) {
        autoRelay
    } else if (autoRelay == null && !isAutoRelayProbeSettled(relayProbe, relayProbeWaitedOut)) {
        null
    } else {
        autoProfileRelay(
            urls = profileRelayUrls,
            current = autoRelay,
            connected = connectionStates.filterValues { it == RelayConnectionState.Connected }.keys,
            failed = failedProfileRelays,
            readOnly = profileRelays?.readOnly.orEmpty(),
            probe = relayProbe?.results.orEmpty(),
            outside = outsideRelayUrls,
        )
    }
    if (nextAutoRelay != autoRelay) {
        SideEffect {
            journalTraceLog {
                "auto-relay $autoRelay -> $nextAutoRelay probe=${relayProbe?.results} complete=${relayProbe?.isComplete} " +
                    "waitedOut=$relayProbeWaitedOut failed=$failedProfileRelays readOnly=${profileRelays?.readOnly}"
            }
            autoRelay = nextAutoRelay
        }
    }
    // リスト外を選んだら、宣言とずれた取得先としてフィードなどの振り分けに教える（docs/author-relay-evidence-design.md 4.2）。
    val observedOutsideRelay = journalObservedOutsideRelay(autoRelay, outsideRelayUrls, relayProbe)
    LaunchedEffect(observedOutsideRelay, targetPubkey, ownPubkey) {
        val relay = observedOutsideRelay ?: return@LaunchedEffect
        val author = targetPubkey ?: return@LaunchedEffect
        val account = ownPubkey ?: return@LaunchedEffect
        OutboxRelayObservations.remember(account, mapOf(author to relay), Clock.System.now().epochSeconds)
    }
    val relayChoice = journalRelayChoice(
        profileRelays,
        nextAutoRelay,
        relays,
        selectedRelayUrl,
        awaitingAutoRelay = nextAutoRelay == null,
        outsideRelays = outsideRelayUrls,
    )
    // プロフィールでは、その人のリストから本数の設定どおりに選んだリレーを一緒に読む（docs/relay-selection-outbox-design.md 5.2）。
    val redundancy by DisplayPreferencesStore.feedRelayRedundancy.collectAsState()
    var readRelays by remember(viewModel) { mutableStateOf(restoredReadRelays) }
    val nextReadRelays = if (keepsRestored && relayChoice?.isProfileList != false) {
        readRelays
    } else if (relayChoice?.isProfileList == true) {
        profileJournalReadRelays(
            urls = profileRelayUrls,
            current = readRelays,
            connected = connectionStates.filterValues { it == RelayConnectionState.Connected }.keys,
            failed = failedProfileRelays,
            readOnly = profileRelays?.readOnly.orEmpty(),
            probe = relayProbe?.results.orEmpty(),
            outside = outsideRelayUrls,
            count = redundancy.relays,
        )
    } else {
        emptyList()
    }
    if (nextReadRelays != readRelays) SideEffect { readRelays = nextReadRelays }
    // もらった種類は、その人の受信用リレーにも聞く（開いたときの既定の種類では取りに行かない）。
    val inboxRelays = if (relayChoice?.isProfileList == true && readRelays.isNotEmpty()) {
        journalInboxRelays(
            inbox = profileRelays?.inbox.orEmpty(),
            reading = readRelays,
            failed = failedProfileRelays,
            readOnly = profileRelays?.readOnly.orEmpty(),
            probe = relayProbe?.results.orEmpty(),
            count = redundancy.relays,
        )
    } else {
        emptySet()
    }
    // 自分のジャーナルと、リレーリストが無い人は、有効な全リレーからメンバーごとに振り分けて読む（5.1）。
    val hasRelays = relays.isNotEmpty()
    val readsProfileList = relayChoice?.isProfileList
    LaunchedEffect(isUserJournal, readsProfileList, readRelays, inboxRelays, hasRelays) {
        when {
            !isUserJournal -> if (!hasRelays) return@LaunchedEffect
            readsProfileList == null -> return@LaunchedEffect
            readsProfileList && readRelays.isEmpty() -> return@LaunchedEffect
        }
        delay(JournalInitialLoadDelayMs)
        if (isUserJournal && readsProfileList == true) {
            viewModel.setReadRelays(readRelays.toSet(), inboxRelays)
        } else {
            viewModel.setReadRelays(emptySet())
        }
    }

    LaunchedEffect(explicitlySelectedKinds) {
        viewModel.setKinds(explicitlySelectedKinds)
    }

    // 月を移ったら、畳んだカレンダーを広げてその月の全体を見せる。
    val previousMonth = {
        chrome.collapseByScroll(false)
        viewModel.previousMonth()
    }
    val nextMonth = {
        chrome.collapseByScroll(false)
        viewModel.nextMonth()
    }
    val horizontalSwipe = if (isSearchOpen) Modifier else Modifier.journalHorizontalSwipe(
        canGoNext = if (state.isDateSelected) state.canGoNextDate else state.canGoNextMonth,
        onPrevious = if (state.isDateSelected) viewModel::previousDate else previousMonth,
        onNext = if (state.isDateSelected) viewModel::nextDate else nextMonth,
    )
    Column(
        modifier = modifier.then(horizontalSwipe),
    ) {
        // 検索中はカレンダーを隠す（検索は選んだ日・月によらず、読み込んだ範囲全体から探す）。
        AnimatedVisibility(
            visible = !isSearchOpen,
            enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(),
            exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut(),
        ) {
            Column {
                JournalCalendarHeader(
                    state = state,
                    onPreviousMonth = previousMonth,
                    onNextMonth = nextMonth,
                    onToggleCalendar = viewModel::toggleDateSelection,
                    isCalendarHidden = !chrome.isCalendarVisible,
                    onShowCalendar = { chrome.collapseByScroll(false) },
                )
                // 日を選んでいないときもカレンダーは出したままにし、押した日の一覧へ切り替えられるようにする。
                // 読み進めている間だけは週の行も隠し、年月の見出しだけにする。
                AnimatedVisibility(
                    visible = chrome.isCalendarVisible,
                    enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(),
                    exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut(),
                ) {
                    JournalCalendarGrid(
                        state = state,
                        collapsed = chrome.calendarCollapsed,
                        onSelectDate = viewModel::toggleDate,
                        onExpand = { chrome.calendarCollapsed = false },
                    )
                }
            }
        }
        AnimatedVisibility(
            visible = isKindFilterVisible,
            enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(),
            exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut(),
        ) {
            JournalFilterHeader(
                kinds = JournalActivityKind.entries.filter { it in availableKinds },
                selectedKinds = explicitlySelectedKinds,
                defaultKinds = defaultJournalKinds(),
                counts = state.kindCounts,
                onToggle = { kind ->
                    val nextKinds = if (kind in explicitlySelectedKinds) {
                        explicitlySelectedKinds - kind
                    } else {
                        explicitlySelectedKinds + kind
                    }
                    selectedKindNames = nextKinds.sortedBy { it.ordinal }.map { it.name }
                },
            )
        }
        AnimatedVisibility(
            visible = isMemberBarVisible,
            enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(),
            exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut(),
        ) {
            // 先頭（自分、または開いた人）は外せない。他人のジャーナルで足した人は保存しない。
            JournalMemberBar(
                members = state.members,
                selectedMembers = state.selectedMembers,
                profiles = state.profiles,
                removablePubkey = { it != state.members.firstOrNull() },
                canAdd = state.canAddMember,
                onToggle = viewModel::toggleMemberSelection,
                onRemove = viewModel::removeMember,
                onAdd = { showMemberSheet = true },
            )
        }
        HorizontalDivider()
        val scope = rememberCoroutineScope()
        if (isSearchOpen) {
            JournalSearchBar(
                value = searchText,
                onValueChange = { searchText = it },
                onClose = {
                    searchText = ""
                    isSearchOpen = false
                },
            )
        }
        JournalSelectionHeading(
            state = state,
            isPullRefreshing = isPullRefreshing,
            canScrollUp = journalListState.canScrollBackward,
            canScrollDown = journalListState.canScrollForward,
            onGoToToday = viewModel::goToToday,
            isSearchOpen = isSearchOpen,
            onOpenSearch = if (isSearchOpen) null else ({ isSearchOpen = true }),
            onScrollToTop = { scope.launch { journalListState.scrollToItem(0) } },
            onScrollToBottom = {
                scope.launch { journalListState.scrollToItem(visibleEntries.lastIndex.coerceAtLeast(0)) }
            },
            trailing = if (showRelaySelector) {
                {
                    val isProfileList = relayChoice?.isProfileList == true
                    // 読んでいるリレーを確かめるだけ。切り替えはしない（5.2）。
                    RelayStatusMenuButton(
                        relays = if (isProfileList) relayChoice?.menuRelays.orEmpty() else relays,
                        readingRelays = if (isProfileList) readRelays.toSet() else relays.toSet(),
                        onOpenRelaySettings = onOpenRelaySettings,
                        menuDescription = if (isProfileList) {
                            "この人のリレーリストから${readRelays.size}本を読んでいます"
                        } else {
                            "リレーリストが無いため、有効な全リレーから読んでいます"
                        },
                        relayNotes = if (isProfileList) {
                            journalRelayNotes(
                                urls = relayChoice?.menuRelays.orEmpty(),
                                readOnly = profileRelays?.readOnly.orEmpty(),
                                probe = relayProbe?.results.orEmpty(),
                                outside = outsideRelayUrls.toSet(),
                            )
                        } else {
                            emptyMap()
                        },
                    )
                }
            } else {
                null
            },
        )
        val listContent = journalListContent(
            isLoading = state.isLoading,
            isBackfilling = state.isBackfilling,
            isDateSelected = state.listWaitsLikeDay,
            hasEntries = visibleEntries.isNotEmpty(),
            hasError = state.error != null,
            isPullRefreshing = isPullRefreshing,
        )
        // 一覧以外（スケルトン・空・エラー）は動かないので先頭とみなす。一覧の状態は前の位置を残していることがある。
        if (listAtTop != null) {
            val currentListContent by rememberUpdatedState(listContent)
            SideEffect {
                listAtTop.provider = {
                    currentListContent != JournalListContent.Entries || !journalListState.canScrollBackward
                }
            }
        }
        val journalContent: @Composable BoxScope.() -> Unit = {
            when (listContent) {
                // 行は投稿カードと同じなので、フィードと同じスケルトンにする。
                JournalListContent.Loading -> NoteSkeletonList(
                    contentPadding = PaddingValues(0.dp),
                    modifier = Modifier.fillMaxSize(),
                )
                JournalListContent.Error -> JournalMessage(
                    text = state.error.orEmpty(),
                    color = MaterialTheme.colorScheme.error,
                )
                JournalListContent.Empty -> JournalMessage(
                    text = when {
                        state.isSearching -> "${state.searchRangeLabel}に一致する投稿はありません"
                        state.kinds.all { it.isReceived } -> "もらった反応はありません"
                        state.isDateSelected -> "この日の投稿はありません"
                        else -> "この月の投稿はありません"
                    } + emptyHint?.let { "\n$it" }.orEmpty(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                JournalListContent.Entries -> {
                    if (pendingOpenScroll[0] && !state.isDateSelected && !state.isSearching) {
                        state.monthOpenScrollIndex()?.let { index ->
                            journalListState.requestScrollToItem(index)
                            pendingOpenScroll[0] = false
                        }
                    }
                    LazyColumn(
                        state = journalListState,
                        modifier = Modifier.fillMaxSize().dismissKeyboardOnListTouch(),
                    ) {
                        itemsIndexed(
                            items = visibleEntries,
                            key = { _, entry -> JournalNoteKeyPrefix + entry.event.id },
                            contentType = { _, _ -> "note" },
                        ) { index, entry ->
                            // 見出しを別の項目にすると、行の番号で決めているスクロール位置がずれるので、行に含める。
                            // 1日だけの一覧は、上の見出しに日付が出ている。
                            if ((!state.isDateSelected || state.isSearching) &&
                                visibleEntries.getOrNull(index - 1)?.date != entry.date
                            ) {
                                JournalDayHeader(entry.date)
                            }
                            JournalEntryRow(
                                entry = entry,
                                state = state,
                                viewModel = viewModel,
                                ownPubkey = ownPubkey,
                                onOpenThread = onOpenThread,
                                onReply = onReply,
                                onUserClick = onUserClick,
                            )
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
        // ブラウザではプルで更新が動かないため、Web 版では付けない。
        // 折りたたみはプルで更新より外側で受け、畳まれている間の引っ張りは展開に使う。
        val contentModifier = Modifier
            .fillMaxSize()
            .nestedScroll(calendarCollapseConnection)
        if (isWebPlatform) {
            Box(modifier = contentModifier, content = journalContent)
        } else {
            PullToRefreshBox(
                isRefreshing = isPullRefreshing,
                onRefresh = {
                    if (!state.isLoading) {
                        pullRefreshRequested = true
                        viewModel.refresh()
                    }
                },
                modifier = contentModifier,
                content = journalContent,
            )
        }
    }

    if (showMemberControls && showMemberSheet) {
        JournalMemberSheet(
            candidates = state.memberCandidates,
            members = state.members,
            profiles = state.profiles,
            rankingLabel = if (isUserJournal) "この人と最近30日のやりとりが多い順" else "最近30日のやりとりが多い順",
            onLoadCandidates = viewModel::loadMemberCandidates,
            onAdd = { pubkey ->
                viewModel.addMember(pubkey)
                showMemberSheet = false
            },
            onDismiss = { showMemberSheet = false },
        )
    }

    state.noteDeleteDialog?.let { dialog ->
        DeleteNoteDialog(
            isDeleting = dialog.isDeleting,
            error = dialog.error,
            preview = dialog.event.content,
            onDismiss = viewModel::dismissNoteDeleteDialog,
            onConfirm = viewModel::deleteSelectedNote,
        )
    }
}

@Composable
private fun JournalEntryRow(
    entry: JournalActivity,
    state: JournalState,
    viewModel: JournalViewModel,
    ownPubkey: String?,
    onOpenThread: (String) -> Unit,
    onReply: ((event: NostrEvent, preview: String) -> Unit)?,
    onUserClick: (String) -> Unit,
) {
    val event = entry.event
    CompositionLocalProvider(LocalMatometrSelectionEnabled provides true) {
        when (event.kind) {
            1, COMMENT_EVENT_KIND -> {
                val engagement = state.engagementOf(event.id)
                val summary = engagement.summary
                val isLiked = summary.ownLikeEventId != null ||
                    summary.pendingOperations[EngagementSlot.Reaction]?.request is EngagementRequest.AddLike
                // 送信中の追加も押した状態として出す（フィードと同じ判定）。
                val isReposted = summary.ownRepostEventId != null ||
                    summary.pendingOperations[EngagementSlot.Repost]?.request is EngagementRequest.AddRepost
                val replyParentId = event.replyTargetId()
                NoteCardHost(
                    model = NoteCardModel(
                        event = event,
                        profiles = state.profiles,
                        author = NoteAuthorPresentation(
                            profile = state.profiles[event.pubkey],
                            ownPubkey = ownPubkey,
                        ),
                        engagement = NoteEngagementPresentation(
                            replyCount = engagement.replyCount,
                            replies = engagement.replies,
                            reactionCount = summary.reactionCount,
                            likeReactionCount = summary.likeReactionCount,
                            customReactions = summary.customReactions,
                            unicodeReactions = summary.unicodeReactions,
                            reactionEvents = engagement.reactionEvents,
                            repostCount = summary.repostCount,
                            repostPubkeys = engagement.repostPubkeys,
                            isLiked = isLiked,
                            isReposted = isReposted,
                            ownEmojiReactionEventIds = summary.displayOwnEmojiReactionEventIds,
                        ),
                        references = NoteReferencePresentation(
                            replyParent = replyParentId
                            ?.let { state.referencedEvents[it] }
                            ?.let { QuotedEvent(event = it, profile = state.profiles[it.pubkey]) },
                            quotedEvents = quotedEventIds(event)
                            .filter { it != replyParentId }
                            .mapNotNull { id ->
                                state.referencedEvents[id]?.let { QuotedEvent(event = it, profile = state.profiles[it.pubkey]) }
                            },
                        ),
                        policy = NoteCardPolicy(
                        ),
                    ),
                    actions = NoteCardActions(
                        onUserClick = onUserClick,
                        onDelete = if (event.pubkey == ownPubkey) {
                            { viewModel.showNoteDeleteDialog(event) }
                        } else null,
                        onLike = if (ownPubkey != null) {
                            {
                                if (isLiked) viewModel.unreact(event.id) else viewModel.react(event.id, event.pubkey)
                            }
                        } else null,
                        onEmojiReact = if (ownPubkey != null) {
                            { option -> viewModel.reactWithEmoji(event.id, event.pubkey, option) }
                        } else null,
                        onEmojiUnreact = if (ownPubkey != null) {
                            { option -> viewModel.unreactWithEmoji(event.id, option) }
                        } else null,
                        onReply = if (ownPubkey != null && onReply != null) {
                            { onReply(event, event.content.take(100)) }
                        } else null,
                        onRepost = if (ownPubkey != null && event.kind == 1) {
                            { if (isReposted) viewModel.unrepost(event.id) else viewModel.repost(event) }
                        } else null,
                        onOpenReplies = { onOpenThread(event.id) },
                        onNoteClick = { onOpenThread(event.id) },
                    ),
                )
            }
            6, 16, 7 -> {
                val target = event.activityTargetId()?.let { state.referencedEvents[it] }
                JournalActivityRow(
                    event = event,
                    targetEvent = target ?: event.embeddedRepostTarget(),
                    profiles = state.profiles,
                    // 1人のジャーナルでは、その人自身の反応は対象の作者を主役にする。もらった反応と複数人のときは反応した人。
                    style = if (state.fetchMembers.singleOrNull() == event.pubkey) JournalActivityStyle.Author else JournalActivityStyle.Actor,
                    onUserClick = onUserClick,
                    onOpenThread = onOpenThread,
                )
            }
            else -> Unit
        }
    }
}

/** 一覧が何日（月一覧では何月）の記録かと件数。今日以外を見ているときは今日へ戻るボタンを出す。 */
@Composable
private fun JournalSelectionHeading(
    state: JournalState,
    isPullRefreshing: Boolean,
    canScrollUp: Boolean,
    canScrollDown: Boolean,
    onGoToToday: () -> Unit,
    /** 検索欄を開いているか。まだ入力していなければ、見出しで検索の対象を示す。 */
    isSearchOpen: Boolean,
    /** 検索欄を開く。開いている間は null（ボタンを出さない）。 */
    onOpenSearch: (() -> Unit)?,
    onScrollToTop: () -> Unit,
    onScrollToBottom: () -> Unit,
    /** 見出しの右端（上下の移動ボタンの前）に置くもの。 */
    trailing: (@Composable () -> Unit)? = null,
) {
    // 月一覧では真上に月の見出しがあるため、ここでは繰り返さない。
    val title = when {
        state.isSearching -> state.searchRangeLabel
        isSearchOpen -> "${state.searchRangeLabel}を検索"
        state.isDateSelected -> journalDayTitle(state.selectedDate)
        else -> "この月"
    }
    // 検索欄を開いて未入力の間は、下の一覧（選んでいた日・月）の件数を出すと検索の件数に見えるので出さない。
    val countText = state.visibleEntries.size
        .takeIf { !isSearchOpen || state.isSearching }
        ?.takeIf {
            journalListContent(
                state.isLoading,
                state.isBackfilling,
                state.listWaitsLikeDay,
                it > 0,
                state.error != null,
                isPullRefreshing,
            ) in
                setOf(JournalListContent.Entries, JournalListContent.Empty)
        }
        ?.let { "・${it}件" }
        .orEmpty()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 40.dp)
            .padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title + countText,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // 月表示は一番新しい行から開くうえ、月の移動は見出しの矢印でできるため「今日」は日表示だけに出す。
        if (state.isDateSelected && !state.isShowingToday && !state.isSearching) {
            TextButton(onClick = onGoToToday) {
                Text("今日")
            }
        }
        if (onOpenSearch != null) {
            JournalJumpButton(
                icon = Icons.Default.Search,
                contentDescription = "投稿を検索",
                enabled = true,
                onClick = onOpenSearch,
            )
        }
        trailing?.invoke()
        // 1画面に収まるときは出さない。端にいる側は押しても動かないため薄くする。
        if (canScrollUp || canScrollDown) {
            JournalJumpButton(
                icon = Icons.Default.ArrowUpward,
                contentDescription = "一番上へ",
                enabled = canScrollUp,
                onClick = onScrollToTop,
            )
            JournalJumpButton(
                icon = Icons.Default.ArrowDownward,
                contentDescription = "一番下へ",
                enabled = canScrollDown,
                onClick = onScrollToBottom,
            )
        }
    }
}

/** 見出しの開閉ボタン。開いている間は色を付ける。 */
@Composable
private fun JournalHeaderToggle(
    icon: ImageVector,
    visible: Boolean,
    openLabel: String,
    closeLabel: String,
    inactiveTint: Color,
    onToggle: () -> Unit,
) {
    IconButton(onClick = onToggle) {
        Icon(
            icon,
            contentDescription = if (visible) closeLabel else openLabel,
            tint = if (visible) MaterialTheme.colorScheme.primary else inactiveTint,
        )
    }
}

@Composable
private fun JournalJumpButton(
    icon: ImageVector,
    contentDescription: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(36.dp)) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            modifier = Modifier.size(20.dp),
        )
    }
}

internal fun journalDayTitle(date: LocalDate): String =
    "${date.month.ordinal + 1}月${date.day}日（${JournalWeekdayLabels[date.dayOfWeek.ordinal]}）"

/** `DayOfWeek`の宣言順（月曜始まり）に合わせた曜日名。 */
private val JournalWeekdayLabels = listOf("月", "火", "水", "木", "金", "土", "日")

/**
 * カレンダーを一覧のスクロールの向きで開閉する。フィードのフッターと同じく、下へ読み進めたら畳み、上へ戻したら広げる。
 * スクロール位置からではなく指の動きで決める。位置から決めると、畳んで一覧が広がった拍子に位置が動き開閉が揺れるため。
 * 指の小さな揺れで開閉しないよう、同じ向きに[thresholdPx]だけ動いてから切り替える。
 */
private class JournalCalendarCollapseConnection(
    private val listState: LazyListState,
    private val thresholdPx: Float,
    /** カレンダーが畳まれているか。開いた直後も畳まれている。 */
    private val isCalendarCollapsed: () -> Boolean,
    /** スクロールでカレンダー・フィルター・フッターを隠しているか。開いた直後の畳んだ状態は含まない。 */
    private val isHiddenByScroll: () -> Boolean,
    /** true ならスクロールで隠し、false なら全部出してカレンダーも広げる。 */
    private val setCollapsed: (Boolean) -> Unit,
) : NestedScrollConnection {
    private val tracker = JournalCalendarCollapseTracker(thresholdPx)

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput) return Offset.Zero
        // 先頭で畳まれているときの引っ張りは、プルで更新より先に展開へ使う（一覧が動かないので向きでは拾えない）。
        if (available.y > 0f && isCalendarCollapsed() && !listState.canScrollBackward) {
            setCollapsed(false)
            tracker.reset()
            return Offset(0f, available.y)
        }
        return Offset.Zero
    }

    // 慣性も含め、一覧が実際に動いた量で向きを見る。
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        // 開いた直後はカレンダーだけが畳まれている。下へ読み進めたらフィルターとフッターも隠し、上へ戻したら全部出す。
        val next = tracker.onScroll(
            deltaY = consumed.y,
            canCollapse = !isHiddenByScroll(),
            canExpand = isCalendarCollapsed(),
        ) ?: return Offset.Zero
        // 一覧が1画面に収まっていて、畳んでもスクロールできないなら畳まない。
        if (next && !listState.canScrollForward && !listState.canScrollBackward) return Offset.Zero
        setCollapsed(next)
        return Offset.Zero
    }
}

/**
 * スクロールの向きから開閉を決める。[onScroll]の[deltaY]は一覧が動いた量で、正なら上へ戻した（内容が下がった）。
 * 同じ向きに[thresholdPx]以上たまったら、隠す（true）か広げる（false）を返す。変えないなら null。
 * 下向きは[canCollapse]、上向きは[canExpand]のときだけ切り替える。
 */
internal class JournalCalendarCollapseTracker(private val thresholdPx: Float) {
    private var accumulated = 0f

    fun reset() {
        accumulated = 0f
    }

    fun onScroll(deltaY: Float, canCollapse: Boolean, canExpand: Boolean): Boolean? {
        if (deltaY == 0f) return null
        // 向きが変わったら数え直す。
        if (accumulated != 0f && (accumulated > 0f) != (deltaY > 0f)) accumulated = 0f
        accumulated += deltaY
        val next = when {
            accumulated <= -thresholdPx && canCollapse -> true
            accumulated >= thresholdPx && canExpand -> false
            else -> return null
        }
        accumulated = 0f
        return next
    }
}

@Composable
private fun JournalMessage(text: String, color: Color) {
    LazyColumn(modifier = Modifier.fillMaxSize()) {
        item(contentType = "message") {
            Box(
                modifier = Modifier
                    .fillParentMaxSize()
                    .padding(horizontal = 32.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = text,
                    color = color,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/**
 * 横スワイプで前後の日・月へ移る。カレンダーと一覧のどこでも受ける。
 * 次へ移れないとき（今日・今月）の左スワイプは受けずに外側へ渡し、プロフィールのドロワーを閉じる・通知を開く操作に使わせる。
 */
private fun Modifier.journalHorizontalSwipe(
    canGoNext: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
): Modifier = pointerInput(canGoNext, onPrevious, onNext) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        var dragAmount = 0f
        // 受けない向きでは消費しないので、外側が先に消費すればここは取り消しになる。
        val dragStart = awaitHorizontalTouchSlopOrCancellation(down.id) { change, overSlop ->
            if (journalSwipeAccepts(overSlop, canGoNext)) {
                dragAmount = overSlop
                change.consume()
            }
        } ?: return@awaitEachGesture
        val completed = horizontalDrag(dragStart.id) { change ->
            dragAmount += change.positionChange().x
            change.consume()
        }
        if (!completed) return@awaitEachGesture
        when {
            dragAmount < -SwipeThresholdPx && canGoNext -> onNext()
            dragAmount > SwipeThresholdPx -> onPrevious()
        }
    }
}

/** 横スワイプを日付の移動として受けるか。左（負）は次へ移れるときだけ。 */
internal fun journalSwipeAccepts(overSlop: Float, canGoNext: Boolean): Boolean =
    overSlop > 0f || (overSlop < 0f && canGoNext)

private const val SwipeThresholdPx = 80f
private val JournalCalendarCollapseThreshold = 24.dp
private const val JournalInitialLoadDelayMs = 200L
/** 自動で最初のリレーを選ぶ前に、問い合わせの結果を待つ上限。 */
private const val JournalRelayProbeWaitMs = 1_500L
private const val JournalVisibleEngagementDelayMs = 150L
private const val JournalEngagementPrefetchItems = 6
private const val JournalLayoutWaitMs = 1_000L
private const val JournalNoteKeyPrefix = "note-"

/** 日表示で先頭に見えていた行。記録のない日なら[eventId]は null。 */
private data class JournalDayViewAnchor(val date: LocalDate, val eventId: String?, val offset: Int)

/**
 * 一覧が[index]の行を配置し終えてから移り、移った位置が配置に反映されるまで待つ。反映されたら true。
 * 行が増えた直後は一覧がまだ前の行数で配置されており、そのまま移ると前の末尾で止まる。
 * また移った直後の layoutInfo は前の位置のままなので、位置を読むなら反映を待つ必要がある。
 */
private suspend fun LazyListState.scrollWhenLaidOut(index: Int, offset: Int = 0): Boolean {
    withTimeoutOrNull(JournalLayoutWaitMs) {
        snapshotFlow { layoutInfo.totalItemsCount }.first { it > index }
    }
    scrollToItem(index, offset)
    return withTimeoutOrNull(JournalLayoutWaitMs) {
        snapshotFlow { layoutInfo.visibleItemsInfo.firstOrNull()?.index == firstVisibleItemIndex }.first { it }
    } != null
}

private const val JournalSearchDebounceMs = 200L

/**
 * 一覧の読み込み中を日表示と同じに扱うか。検索は取得済みの行だけを探すので、月の残りの取得を待たずに出す。
 */
internal val JournalState.listWaitsLikeDay: Boolean get() = isDateSelected || isSearching

/** 一覧の欄に出すもの。 */
internal enum class JournalListContent { Loading, Error, Empty, Entries }

/** 一覧の欄が読み込み中か。月一覧は月の残りの取得（参照先・名前を含む）も待つ。 */
internal fun isJournalListLoading(isLoading: Boolean, isBackfilling: Boolean, isDateSelected: Boolean): Boolean =
    isLoading || (!isDateSelected && isBackfilling)

/**
 * 月一覧は月の残りの取得（参照先・名前を含む）が終わってから1回で出す。先に届いた今日の分だけを出すと、
 * 後から行が増えて一覧が跳ぶため。日表示はその日の取得が終われば出す。
 * 引っ張って更新している間は、出している一覧をそのまま残す。
 */
internal fun journalListContent(
    isLoading: Boolean,
    isBackfilling: Boolean,
    isDateSelected: Boolean,
    hasEntries: Boolean,
    hasError: Boolean,
    isPullRefreshing: Boolean,
): JournalListContent = when {
    isPullRefreshing && hasEntries -> JournalListContent.Entries
    isJournalListLoading(isLoading, isBackfilling, isDateSelected) -> JournalListContent.Loading
    hasError -> JournalListContent.Error
    hasEntries -> JournalListContent.Entries
    else -> JournalListContent.Empty
}
