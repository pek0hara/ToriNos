package com.nostr.torinos.ui.profile

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Constraints
import com.nostr.torinos.account.LocalAccountSession
import com.nostr.torinos.account.accountSessionViewModel
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrProfile
import com.nostr.torinos.ui.article.MatometrSelectionBar
import com.nostr.torinos.ui.post.JournalBody
import com.nostr.torinos.network.RelayListEventCache
import com.nostr.torinos.network.relayListReadOnlyUrls
import com.nostr.torinos.network.relayListReadUrls
import com.nostr.torinos.network.relayListUrls
import com.nostr.torinos.ui.post.JournalListAtTop
import com.nostr.torinos.ui.post.JournalProfileRelays
import com.nostr.torinos.ui.post.JournalViewModel
import com.nostr.torinos.ui.post.rememberJournalChromeState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * 畳めるプロフィールのヘッダーと、その下のジャーナル（docs/profile-journal-design.md「画面の組み立て」）。
 * ヘッダーは [collapse] の量だけ上へずらして切り取り、畳み切ると上に重ねた [CompactProfileHeader] だけが見える。
 */
@Composable
internal fun ProfileJournalLayout(
    pubkey: String,
    profile: NostrProfile?,
    onBack: (() -> Unit)?,
    bannerHeightPx: Int,
    collapse: ProfileHeaderCollapseState,
    listAtTop: JournalListAtTop,
    modifier: Modifier = Modifier,
    onOpenSettings: (() -> Unit)? = null,
    header: @Composable ColumnScope.() -> Unit,
    /** ジャーナル。2つ目はヘッダーを畳み切っているか（カレンダーも週に畳む）。 */
    journal: @Composable (modifier: Modifier, headerCollapsed: Boolean) -> Unit,
) {
    var compactHeaderHeightPx by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    // ヘッダー・カレンダー・チップは一覧ではないので、上をドラッグしても nested scroll が来ない。
    // 自分では動かない縦スクロールを全体に付け、量を外側（ヘッダーを畳む connection）へ渡す。
    // 一覧は自分でドラッグを受けるので、こちらは一覧の外をドラッグしたときだけ動く。慣性も同じ経路で効く。
    val passThroughScroll = rememberScrollableState { 0f }
    val headerCollapsed by remember(collapse) {
        derivedStateOf { collapse.rangePx > 0f && collapse.offsetPx >= collapse.rangePx }
    }
    val connection = remember(collapse, listAtTop) { ProfileHeaderCollapseConnection(collapse, listAtTop::get) }
    val collapseProgress = remember(collapse, bannerHeightPx, compactHeaderHeightPx) {
        derivedStateOf {
            calculateProfileCollapseProgress(
                firstVisibleItemIndex = 0,
                firstVisibleItemScrollOffset = collapse.offsetPx.roundToInt(),
                bannerHeightPx = bannerHeightPx,
                compactHeaderHeightPx = compactHeaderHeightPx,
            )
        }
    }

    // まとめ選択の間は、畳んだヘッダーと選択バーを固定で出す。
    val selection = LocalAccountSession.current?.matometrSelection?.state?.collectAsState()?.value
    if (selection?.active == true) {
        Column(modifier.fillMaxSize()) {
            CompactProfileHeader(pubkey, profile, onBack, onOpenSettings, remember { mutableStateOf(1f) })
            MatometrSelectionBar()
            journal(Modifier.weight(1f), true)
        }
        return
    }

    Box(modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .nestedScroll(connection)
                .scrollable(passThroughScroll, Orientation.Vertical),
        ) {
            Column(
                modifier = Modifier
                    .clipToBounds()
                    .layout { measurable, constraints ->
                        // 高さの制限なしで測り、畳んだ量だけ上へずらして切り取る。
                        val placeable = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
                        val range = (placeable.height - compactHeaderHeightPx).coerceAtLeast(0).toFloat()
                        if (range != collapse.rangePx) collapse.updateRange(range)
                        val offset = collapse.offsetPx.roundToInt()
                        layout(placeable.width, (placeable.height - offset).coerceAtLeast(0)) {
                            placeable.place(0, -offset)
                        }
                    },
                content = header,
            )
            journal(Modifier.weight(1f), headerCollapsed)
        }
        CompactProfileHeader(
            pubkey = pubkey,
            profile = profile,
            onBack = onBack,
            onOpenSettings = onOpenSettings,
            collapseProgress = collapseProgress,
            modifier = Modifier
                .align(Alignment.TopStart)
                .onSizeChanged { compactHeaderHeightPx = it.height },
            onClick = { scope.launch { collapse.animateTo(0f) } },
        )
    }
}

/**
 * プロフィールに出すその人1人のジャーナル（D2・D4）。人の選択は出さず、リレーの切り替えをカレンダーの上に出す。
 * 横スワイプはジャーナルのタブと同じく全体で受ける。次の日・月へ移れないときの左スワイプだけ、プロフィールのドロワーを閉じるのに渡す。
 */
@Composable
internal fun ProfileJournal(
    pubkey: String,
    ownPubkey: String?,
    snackbarHostState: SnackbarHostState,
    listAtTop: JournalListAtTop,
    modifier: Modifier = Modifier,
    onOpenThread: (eventId: String) -> Unit,
    onReply: ((event: NostrEvent, preview: String) -> Unit)?,
    onUserClick: (String) -> Unit,
    onOpenRelaySettings: () -> Unit,
    longBackgroundResetRequest: Int,
    headerCollapsed: Boolean,
) {
    val ownerKey = ownPubkey ?: "anonymous"
    // ジャーナルのタブ（"journal-自分"）と同じキーにならないよう、プロフィール用の名前にする。
    val viewModel: JournalViewModel = accountSessionViewModel(key = "profile-journal-$pubkey-$ownerKey") { session ->
        JournalViewModel(pubkey, accountSession = session, openLatestActiveMonthWhenEmpty = true)
    }
    val chrome = rememberJournalChromeState("profile", pubkey, ownerKey)
    val profileRelays = rememberProfileJournalRelays(pubkey)
    // 長くバックグラウンドにいたら、今日に戻して取り直す。開いたときの値では何もしない。
    val openedResetRequest = remember(pubkey) { longBackgroundResetRequest }
    LaunchedEffect(viewModel, longBackgroundResetRequest) {
        if (longBackgroundResetRequest != openedResetRequest) {
            viewModel.goToToday()
            viewModel.refresh()
        }
    }
    JournalBody(
        viewModel = viewModel,
        chrome = chrome,
        snackbarHostState = snackbarHostState,
        accountKey = ownPubkey,
        targetPubkey = pubkey,
        modifier = modifier,
        onOpenThread = onOpenThread,
        onReply = onReply,
        onUserClick = onUserClick,
        ownPubkey = ownPubkey,
        onOpenRelaySettings = onOpenRelaySettings,
        showMemberControls = false,
        showRelaySelector = true,
        listAtTop = listAtTop,
        emptyHint = "この人のリレーリストから選んだリレーを読んでいます。一覧の上のリレーのボタンで、読んでいるリレーを確かめられます。",
        expandCalendarWhenEmpty = false,
        collapseCalendarRequest = headerCollapsed,
        expandOnScroll = false,
        profileRelays = profileRelays,
    )
}

/**
 * その人のリレーリスト（kind:10002）。プロフィール画面が取得してキャッシュに入れたものを見る。
 * 手元に無ければ保存分を読み、それも無ければ[ProfileJournalRelayListWaitMs]だけ届くのを待つ。
 * 待っても無ければ、リストが無いとして自分のリレー設定のリレーを読む（あとから届いたらそちらへ切り替える）。
 */
@Composable
private fun rememberProfileJournalRelays(pubkey: String): JournalProfileRelays {
    val initial = remember(pubkey) {
        RelayListEventCache.get(pubkey)?.toJournalProfileRelays()
            ?: JournalProfileRelays(emptyList(), isResolved = false)
    }
    val relays by produceState(initial, pubkey) {
        if (!value.isResolved) {
            RelayListEventCache.getOrLoad(pubkey)?.let { value = it.toJournalProfileRelays() }
        }
        launch {
            delay(ProfileJournalRelayListWaitMs)
            if (!value.isResolved) value = value.copy(isResolved = true)
        }
        RelayListEventCache.observe(pubkey).filterNotNull().collect { event ->
            value = event.toJournalProfileRelays()
        }
    }
    return relays
}

private fun NostrEvent.toJournalProfileRelays() =
    JournalProfileRelays(
        relayListUrls(),
        isResolved = true,
        readOnly = relayListReadOnlyUrls(),
        inbox = relayListReadUrls(),
    )

private const val ProfileJournalRelayListWaitMs = 3_000L
