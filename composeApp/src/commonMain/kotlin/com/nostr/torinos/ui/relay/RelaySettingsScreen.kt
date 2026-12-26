package com.nostr.torinos.ui.relay

import androidx.compose.material.icons.outlined.Info
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nostr.torinos.account.accountSessionViewModel
import com.nostr.torinos.network.RelayConnectionState
import com.nostr.torinos.network.RelayEntry
import com.nostr.torinos.network.RelayInformation
import com.nostr.torinos.network.RelayLimitation
import com.nostr.torinos.ui.components.AppTopBar
import com.nostr.torinos.ui.components.DismissKeyboardOnLeave
import com.nostr.torinos.ui.components.NetworkImage
import com.nostr.torinos.ui.components.avoidStaleAccessibilityFocus
import com.nostr.torinos.ui.components.dismissKeyboardOnListTouch
import com.nostr.torinos.ui.components.rememberDismissKeyboard
import com.nostr.torinos.ui.profile.FollowedUsersPage
import com.nostr.torinos.ui.profile.FollowedUsersSummary
import io.ktor.http.Url
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import com.nostr.torinos.network.DisplayPreferencesStore
import com.nostr.torinos.network.FeedRelayRedundancy
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalClipboard
import kotlinx.coroutines.launch
import androidx.compose.material.icons.filled.ContentCopy
import com.nostr.torinos.ui.settings.setPlainText
import com.nostr.torinos.ui.settings.CustomEmojiSettingsBackHandler

/** 候補セクションを折りたたんでいるときに表示する件数。 */
private const val COLLAPSED_CANDIDATE_COUNT = 10

private val ConnectedColor = Color(0xFF0B8F55)
private val ConnectingColor = Color(0xFFC47700)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RelaySettingsScreen(
    onBack: () -> Unit,
    onOpenProfile: (String) -> Unit = {},
    viewModel: RelaySettingsViewModel = accountSessionViewModel("relay-settings") { accountSession ->
        RelaySettingsViewModel(accountSession)
    },
) {
    DismissKeyboardOnLeave()
    val dismissKeyboard = rememberDismissKeyboard()
    val entries by viewModel.entries.collectAsState()
    val informationState by viewModel.informationState.collectAsState()
    val relayInformation by viewModel.relayInformation.collectAsState()
    val connectionStates by viewModel.connectionStates.collectAsState()
    val unavailableRelayUrls by viewModel.unavailableRelayUrls.collectAsState()
    val discoveryState by viewModel.discoveryState.collectAsState()
    val publishedRelayListState by viewModel.publishedRelayListState.collectAsState()
    val relayUsers by viewModel.relayUsers.collectAsState()
    val usageCounts = remember(relayUsers) { relayUsers.mapValues { it.value.size } }
    // 利用者一覧を表示しているシートのリレー。null ならシートは先頭の詳細を表示する。
    var usersPageUrl by remember { mutableStateOf<String?>(null) }
    var input by remember { mutableStateOf("") }
    var showAllCandidates by remember { mutableStateOf(false) }
    val searchQuery = input.trim()
    val isSearching = searchQuery.isNotEmpty()
    val isEditable = !publishedRelayListState.isPublishing
    val sections = relaySections(
        entries = entries,
        pendingRemovals = publishedRelayListState.pendingRemovals,
        usageCounts = usageCounts,
        searchQuery = searchQuery,
        relayNames = relayInformation.mapValues { it.value.name },
    )
    val inputRelayUrl = relayUrlFromInput(input)
        ?.takeIf { url -> entries.none { it.url == url && it.enabled } }
    // 未保存の追加はまだ接続対象ではないため、接続状況の集計から外す。
    val connectionTargets = entries.filter { entry ->
        entry.enabled && entry.url !in publishedRelayListState.pendingAdditions
    }
    val connectedCount = connectionTargets.count { entry ->
        connectionStates[entry.url] == RelayConnectionState.Connected
    }
    val visibleCandidates = if (isSearching || showAllCandidates) {
        sections.candidates
    } else {
        sections.candidates.take(COLLAPSED_CANDIDATE_COUNT)
    }
    val showsBottomBar = publishedRelayListState.hasChanges || publishedRelayListState.isPublishing
    // 変更は「保存」まで下書き。保存しないで戻ると消えるので、戻る前に確かめる。
    val hasUnsavedChanges = publishedRelayListState.hasChanges && !publishedRelayListState.isPublishing
    var showsLeaveDialog by remember { mutableStateOf(false) }
    var showsAddDialog by remember { mutableStateOf(false) }
    var leaveAfterSave by remember { mutableStateOf(false) }
    val requestBack = { if (hasUnsavedChanges) showsLeaveDialog = true else onBack() }
    CustomEmojiSettingsBackHandler(enabled = hasUnsavedChanges, onBack = { showsLeaveDialog = true })
    LaunchedEffect(leaveAfterSave, publishedRelayListState) {
        if (!leaveAfterSave || publishedRelayListState.isPublishing) return@LaunchedEffect
        leaveAfterSave = false
        // 保存できなかったときは画面に残り、エラーを見せる。
        if (!publishedRelayListState.hasChanges) onBack()
    }
    if (showsLeaveDialog) {
        LeaveWithChangesDialog(
            canSave = publishedRelayListState.canPublishChanges,
            onSave = {
                showsLeaveDialog = false
                leaveAfterSave = true
                viewModel.publishRelayListChanges()
            },
            onDiscard = {
                showsLeaveDialog = false
                viewModel.cancelRelayListChanges()
                onBack()
            },
            onDismiss = { showsLeaveDialog = false },
        )
    }
    if (showsAddDialog) {
        AddRelayDialog(
            entries = entries,
            onAdd = { url ->
                showsAddDialog = false
                viewModel.add(url)
            },
            onDismiss = { showsAddDialog = false },
        )
    }

    fun submitInput() {
        val url = inputRelayUrl ?: return
        viewModel.add(url)
        input = ""
    }

    fun showDetail(url: String) {
        // 検索中に開くと、キーボードが詳細シートに重なるため先に閉じる。
        dismissKeyboard()
        viewModel.showRelayInformation(url)
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            AppTopBar(
                title = { Text("リレー設定") },
                navigationIcon = {
                    IconButton(onClick = requestBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "戻る",
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { showsAddDialog = true }, enabled = isEditable) {
                        Icon(Icons.Default.Add, contentDescription = "リレーを追加")
                    }
                },
            )
        },
        bottomBar = {
            if (showsBottomBar) {
                PendingChangesBar(
                    state = publishedRelayListState,
                    isAnonymous = viewModel.isAnonymous,
                    onCancel = viewModel::cancelRelayListChanges,
                    onUpdate = viewModel::publishRelayListChanges,
                )
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .avoidStaleAccessibilityFocus(),
                // 文字サイズを大きくしても欄の高さが変わらないよう、1行に収めて超えた分は省略する。
                placeholder = { Text("リレーを検索", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (input.isNotEmpty()) {
                        IconButton(onClick = { input = "" }) {
                            Icon(Icons.Default.Close, contentDescription = "入力を消去")
                        }
                    }
                },
                singleLine = true,
                enabled = isEditable,
                shape = RoundedCornerShape(28.dp),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(
                    onDone = {
                        submitInput()
                        dismissKeyboard()
                    },
                ),
            )

            // 一覧の先頭へ差し込むと、スクロール位置の維持で画面外に押し出されるため一覧の外に置く。
            if (inputRelayUrl != null) {
                AddRelayRow(
                    url = inputRelayUrl,
                    isKnown = entries.any { it.url == inputRelayUrl },
                    enabled = isEditable,
                    onAdd = ::submitInput,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
            val bannerError = publishedRelayListState.errorMessage
                ?.takeUnless { publishedRelayListState.hasChanges }
            val bannerModifier = Modifier.padding(horizontal = 16.dp)
            if (bannerError != null) {
                NoticeBanner(
                    text = bannerError,
                    isError = true,
                    actionLabel = "再試行",
                    onAction = viewModel::refreshPublishedRelayList,
                    modifier = bannerModifier,
                )
            } else if (publishedRelayListState.message != null) {
                NoticeBanner(
                    text = publishedRelayListState.message.orEmpty(),
                    detail = publishedRelayListState.failedRelayUrls
                        .takeIf { it.isNotEmpty() }
                        ?.joinToString(separator = "\n"),
                    modifier = bannerModifier,
                )
            }

            LazyColumn(
                modifier = Modifier.weight(1f).dismissKeyboardOnListTouch(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            ) {
                if (viewModel.isAnonymous) {
                    item(key = "anonymous-note") {
                        NoticeText(
                            text = "未ログイン中のリレー設定です。変更はこの端末内に保存されます。",
                        )
                    }
                }

                if (!isSearching || sections.active.isNotEmpty()) {
                    item(key = "active-header") {
                        SectionHeader(
                            title = activeRelayHeaderTitle(
                                rowCount = entries.count { it.enabled || it.url in publishedRelayListState.pendingRemovals },
                                additions = publishedRelayListState.pendingAdditions.size,
                                removals = publishedRelayListState.pendingRemovals.size,
                            ),
                        ) {
                            if (publishedRelayListState.isAwaitingFirstResponse) {
                                ProgressLabel("公開リストを取得中")
                            } else if (connectionTargets.isNotEmpty()) {
                                ConnectionSummary(connected = connectedCount, total = connectionTargets.size)
                            }
                        }
                    }
                }
                items(sections.active, key = { "active-${it.url}" }) { entry ->
                    ActiveRelayRow(
                        entry = entry,
                        information = relayInformation[entry.url],
                        connectionState = connectionStates[entry.url],
                        isUnavailable = entry.url in unavailableRelayUrls,
                        usageCount = usageCounts[entry.url],
                        change = publishedRelayListState.changeOf(entry.url),
                        enabled = isEditable,
                        onClick = { showDetail(entry.url) },
                        onRevert = { viewModel.revertChange(entry.url) },
                    )
                }
                if (!isSearching && sections.active.isEmpty()) {
                    item(key = "active-empty") {
                        NoticeText(text = "使用中のリレーはありません")
                    }
                }
                if (isSearching && inputRelayUrl == null && sections.active.isEmpty() && sections.candidates.isEmpty()) {
                    item(key = "search-empty") {
                        NoticeText(text = "一致するリレーはありません")
                    }
                }

                if (sections.candidates.isNotEmpty() || discoveryState.isLoading || discoveryState.errorMessage != null) {
                    item(key = "candidate-header") {
                        val hasUsage = usageCounts.isNotEmpty()
                        SectionHeader(
                            title = if (hasUsage) "フォロー先のリレー" else "その他のリレー",
                            subtitle = buildString {
                                append("${sections.candidates.size}件")
                                if (hasUsage) append(" · 利用人数の多い順")
                            },
                        ) {
                            when {
                                discoveryState.isLoading -> ProgressLabel("フォロー先を取得中")
                                discoveryState.errorMessage != null -> TextButton(
                                    onClick = viewModel::retryFollowedRelayDiscovery,
                                ) {
                                    Text("再取得")
                                }
                            }
                        }
                    }
                    discoveryState.errorMessage?.let { message ->
                        item(key = "discovery-error") {
                            NoticeText(text = message, isError = true)
                        }
                    }
                    discoveryState.message?.let { message ->
                        item(key = "discovery-message") {
                            NoticeText(text = message)
                        }
                    }
                }
                items(visibleCandidates, key = { "candidate-${it.url}" }) { entry ->
                    CandidateRelayRow(
                        entry = entry,
                        information = relayInformation[entry.url],
                        usageCount = usageCounts[entry.url],
                        enabled = isEditable,
                        onClick = { showDetail(entry.url) },
                        onAdd = { viewModel.setEnabled(entry.url, true) },
                    )
                }
                if (!isSearching && sections.candidates.size > COLLAPSED_CANDIDATE_COUNT) {
                    item(key = "candidate-toggle") {
                        TextButton(
                            onClick = { showAllCandidates = !showAllCandidates },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                if (showAllCandidates) {
                                    "上位 $COLLAPSED_CANDIDATE_COUNT 件だけ表示"
                                } else {
                                    "すべて表示（${sections.candidates.size}件）"
                                },
                            )
                        }
                    }
                }

                // めったに変えない設定なので、リレーの一覧より下に置く。
                if (!isSearching && !viewModel.isAnonymous) {
                    item(key = "feed-relay-redundancy") {
                        val redundancy by DisplayPreferencesStore.feedRelayRedundancy.collectAsState()
                        HorizontalDivider(modifier = Modifier.padding(top = 16.dp, bottom = 8.dp))
                        FeedRelayRedundancyRow(
                            selected = redundancy,
                            onSelect = DisplayPreferencesStore::setFeedRelayRedundancy,
                        )
                    }
                }
            }
        }
    }

    val sheetUrl = informationState.relayUrl
    if (sheetUrl != null) {
        RelayDetailSheet(
            url = sheetUrl,
            entry = entries.firstOrNull { it.url == sheetUrl },
            state = informationState,
            connectionState = connectionStates[sheetUrl],
            users = relayUsers[sheetUrl].orEmpty(),
            showsUsers = usersPageUrl == sheetUrl,
            onShowUsers = { usersPageUrl = sheetUrl },
            onHideUsers = { usersPageUrl = null },
            onOpenProfile = { pubkey ->
                // シートはプロフィールより手前に出るため、閉じてから開く。
                usersPageUrl = null
                viewModel.dismissRelayInformation()
                onOpenProfile(pubkey)
            },
            enabled = isEditable,
            onDismiss = {
                usersPageUrl = null
                viewModel.dismissRelayInformation()
            },
            onRefresh = viewModel::refreshRelayInformation,
            onSetEnabled = { viewModel.setEnabled(sheetUrl, it) },
            onSetReadWrite = { read, write -> viewModel.setReadWrite(sheetUrl, read, write) },
        )
    }
}

internal enum class RelayChange { None, Added, Removed, Updated }

internal fun PublishedRelayListUiState.changeOf(url: String): RelayChange = when (url) {
    in pendingAdditions -> RelayChange.Added
    in pendingRemovals -> RelayChange.Removed
    in pendingUpdates -> RelayChange.Updated
    else -> RelayChange.None
}

internal data class RelaySections(
    val active: List<RelayEntry>,
    val candidates: List<RelayEntry>,
)

/**
 * 使用中（外す予定を含む）と候補に分ける。
 * 未確定の変更も一覧に残し、候補はフォロー先の利用人数が多い順に並べる。
 */
internal fun relaySections(
    entries: List<RelayEntry>,
    pendingRemovals: Set<String>,
    usageCounts: Map<String, Int>,
    searchQuery: String,
    relayNames: Map<String, String?> = emptyMap(),
): RelaySections {
    val matched = entries.filter { entry ->
        searchQuery.isEmpty() ||
            entry.url.contains(searchQuery, ignoreCase = true) ||
            relayNames[entry.url]?.contains(searchQuery, ignoreCase = true) == true
    }
    val (active, candidates) = matched.partition { it.enabled || it.url in pendingRemovals }
    return RelaySections(
        active = active,
        candidates = candidates.sortedByDescending { usageCounts[it.url] ?: 0 },
    )
}

@Composable
private fun SectionHeader(
    title: String,
    subtitle: String? = null,
    trailing: @Composable () -> Unit = {},
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(top = 12.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        trailing()
    }
}

/** フォロー中のタイムラインで、投稿者ごとに何本のリレーから読むか（docs/feed-outbox-assignment-design.md 8章）。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FeedRelayRedundancyRow(
    selected: FeedRelayRedundancy,
    onSelect: (FeedRelayRedundancy) -> Unit,
) {
    var showsDescription by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp, bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "投稿を探すリレーの数",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = "フォロー中のタイムライン",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = { showsDescription = !showsDescription }) {
                Icon(
                    Icons.Outlined.Info,
                    contentDescription = if (showsDescription) "説明を閉じる" else "説明を表示",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (showsDescription) {
            Text(
                text = "投稿した人ごとに、その人が書き込み先として公開しているリレーのうち何本から読むかです。" +
                    "増やすと取りこぼしにくくなり、通信量が増えます。「すべて」は使用中のリレーすべてから読みます。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            FeedRelayRedundancy.entries.forEachIndexed { index, option ->
                val label = when (option) {
                    FeedRelayRedundancy.One -> "少なめ"
                    FeedRelayRedundancy.Two -> "標準"
                    FeedRelayRedundancy.All -> "すべて"
                }
                SegmentedButton(
                    selected = option == selected,
                    onClick = { onSelect(option) },
                    shape = SegmentedButtonDefaults.itemShape(index, FeedRelayRedundancy.entries.size),
                    modifier = Modifier.semantics { contentDescription = "投稿を探すリレーの数 $label" },
                    label = {
                        Text(
                            text = label,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                )
            }
        }
        Text(
            text = when (selected) {
                FeedRelayRedundancy.One -> "1人につき1本から読みます。通信量を抑えますが、投稿を取りこぼすことがあります。"
                FeedRelayRedundancy.Two -> "1人につき2本から読みます。通信量と取りこぼしにくさのバランスを取ります。"
                FeedRelayRedundancy.All -> "使用中のリレーすべてから読みます。最も取りこぼしにくく、通信量が増えます。"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ProgressLabel(text: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(14.dp),
            strokeWidth = 2.dp,
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ConnectionSummary(connected: Int, total: Int) {
    val color = when {
        connected == 0 -> MaterialTheme.colorScheme.onSurfaceVariant
        connected < total -> ConnectingColor
        else -> ConnectedColor
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color),
        )
        Text(
            text = "$connected/$total 接続中",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun NoticeText(text: String, isError: Boolean = false) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = 8.dp),
    )
}

@Composable
private fun NoticeBanner(
    text: String,
    detail: String? = null,
    isError: Boolean = false,
    actionLabel: String? = null,
    onAction: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(text = text, style = MaterialTheme.typography.bodySmall, color = color)
                if (detail != null) {
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            if (actionLabel != null) {
                TextButton(onClick = onAction) { Text(actionLabel) }
            }
        }
    }
}

@Composable
private fun AddRelayRow(
    url: String,
    isKnown: Boolean,
    enabled: Boolean,
    onAdd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onAdd)
            .padding(vertical = 10.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = Icons.Default.Add,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = if (isKnown) "$url を使用する" else "$url を追加",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun ActiveRelayRow(
    entry: RelayEntry,
    information: RelayInformation?,
    connectionState: RelayConnectionState?,
    isUnavailable: Boolean,
    usageCount: Int?,
    change: RelayChange,
    enabled: Boolean,
    onClick: () -> Unit,
    onRevert: () -> Unit,
) {
    val isRemoved = change == RelayChange.Removed
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RelayIcon(
            relayUrl = entry.url,
            iconUrl = relayIconUrl(entry.url, information?.icon),
            connectionState = if (isRemoved) null else connectionState ?: RelayConnectionState.Disconnected,
            dimmed = isRemoved,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = relayDisplayName(entry.url, information?.name),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    textDecoration = if (isRemoved) TextDecoration.LineThrough else null,
                    color = if (isRemoved) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                ChangeLabel(change)
            }
            relayRowSubtitle(entry.url, information?.name, usageCount)?.let { RelayRowSubtitleText(it) }
            // 受信・送信の切り替えは詳細シートで行う。使用をやめる操作も詳細シートにある。一覧では、片方だけのときと、つながらないときだけ知らせる。
            val modeLabel = relayModeLabel(entry.read, entry.write)
            val showsUnavailable = isUnavailable && !isRemoved
            if (!isRemoved && (modeLabel != null || showsUnavailable)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    modeLabel?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    if (showsUnavailable) {
                        Text(
                            text = "つながりません",
                            style = MaterialTheme.typography.labelMedium,
                            color = ConnectingColor,
                        )
                    }
                }
            }
        }
        if (change != RelayChange.None) {
            IconButton(onClick = onRevert, enabled = enabled) {
                Icon(
                    Icons.AutoMirrored.Filled.Undo,
                    contentDescription = "${relayDisplayName(entry.url, information?.name)} の変更を取り消す",
                )
            }
        }
    }
}

@Composable
private fun ChangeLabel(change: RelayChange) {
    val (label, color) = when (change) {
        RelayChange.None -> return
        RelayChange.Added -> "追加" to MaterialTheme.colorScheme.primary
        RelayChange.Removed -> "外す" to MaterialTheme.colorScheme.error
        RelayChange.Updated -> "変更" to MaterialTheme.colorScheme.tertiary
    }
    Surface(
        color = color.copy(alpha = 0.14f),
        contentColor = color,
        shape = RoundedCornerShape(6.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
            maxLines = 1,
        )
    }
}

/** NIP-65 の受信・送信。最後に残った一方は外せない。 */
@Composable
private fun ReadWriteChips(
    read: Boolean,
    write: Boolean,
    enabled: Boolean,
    onChange: (read: Boolean, write: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ModeChip(
            label = "受信",
            selected = read,
            enabled = enabled && !(read && !write),
            onClick = { onChange(!read, write) },
        )
        ModeChip(
            label = "送信",
            selected = write,
            enabled = enabled && !(write && !read),
            onClick = { onChange(read, !write) },
        )
    }
}

@Composable
private fun ModeChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val baseColor = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    // 最後に残った一方は外せないため、押せないことが見て分かるよう薄くする。
    val color = if (enabled) baseColor else baseColor.copy(alpha = 0.55f)
    Surface(
        color = if (selected) color.copy(alpha = 0.14f) else Color.Transparent,
        contentColor = color,
        shape = RoundedCornerShape(50),
        border = BorderStroke(1.dp, color.copy(alpha = if (selected) 0.5f else 0.35f)),
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .toggleable(
                value = selected,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = { onClick() },
            ),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            textDecoration = if (selected) null else TextDecoration.LineThrough,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
            maxLines = 1,
        )
    }
}

@Composable
private fun CandidateRelayRow(
    entry: RelayEntry,
    information: RelayInformation?,
    usageCount: Int?,
    enabled: Boolean,
    onClick: () -> Unit,
    onAdd: () -> Unit,
) {
    val name = relayDisplayName(entry.url, information?.name)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RelayIcon(
            relayUrl = entry.url,
            iconUrl = relayIconUrl(entry.url, information?.icon),
            connectionState = null,
            size = 40,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = name,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            relayRowSubtitle(entry.url, information?.name, usageCount)?.let { RelayRowSubtitleText(it) }
        }
        IconButton(onClick = onAdd, enabled = enabled) {
            Icon(
                Icons.Default.Add,
                contentDescription = "$name を使用する",
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun RelayIcon(
    relayUrl: String,
    iconUrl: String?,
    connectionState: RelayConnectionState?,
    size: Int = 44,
    dimmed: Boolean = false,
) {
    val shape = RoundedCornerShape(12.dp)
    // 透過アイコンの裏に頭文字が透けないよう、画像を表示できたら頭文字を消す。
    var isImageShown by remember(iconUrl) { mutableStateOf(false) }
    Box(modifier = Modifier.size(size.dp)) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(size.dp)
                .clip(shape)
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            if (!isImageShown) {
                Text(
                    text = relayDisplayName(relayUrl, null).firstOrNull()?.uppercase() ?: "R",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.Bold,
                )
            }
            if (iconUrl != null) {
                NetworkImage(
                    url = iconUrl,
                    contentDescription = "${relayDisplayName(relayUrl, null)} のアイコン",
                    contentScale = ContentScale.Crop,
                    maxDecodeSizePx = 144,
                    animate = false,
                    onSuccessSize = { isImageShown = true },
                    modifier = Modifier
                        .size(size.dp)
                        .clip(shape),
                )
            }
            if (dimmed) {
                Box(
                    modifier = Modifier
                        .size(size.dp)
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.6f)),
                )
            }
        }
        if (connectionState != null) {
            ConnectionDot(
                state = connectionState,
                modifier = Modifier.align(Alignment.BottomEnd),
            )
        }
    }
}

/** 色を見分けにくくても分かるよう、形も変える。接続済みは塗り、接続中は二重丸、未接続は輪。 */
@Composable
private fun ConnectionDot(state: RelayConnectionState, modifier: Modifier = Modifier) {
    val color = connectionColor(state)
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(14.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surface)
            .padding(2.dp)
            .semantics { contentDescription = connectionLabel(state) },
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (state == RelayConnectionState.Connected) {
                        Modifier.background(color, CircleShape)
                    } else {
                        Modifier.border(2.dp, color, CircleShape)
                    },
                ),
        ) {
            if (state == RelayConnectionState.Connecting) {
                Box(modifier = Modifier.size(3.dp).background(color, CircleShape))
            }
        }
    }
}

@Composable
private fun connectionColor(state: RelayConnectionState): Color = when (state) {
    RelayConnectionState.Connected -> ConnectedColor
    RelayConnectionState.Connecting -> ConnectingColor
    RelayConnectionState.Disconnected -> MaterialTheme.colorScheme.outline
}

private fun connectionLabel(state: RelayConnectionState): String = when (state) {
    RelayConnectionState.Connected -> "オンライン"
    RelayConnectionState.Connecting -> "接続中"
    RelayConnectionState.Disconnected -> "未接続"
}

@Composable
private fun AddRelayDialog(
    entries: List<RelayEntry>,
    onAdd: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var input by remember { mutableStateOf("") }
    val url = relayUrlFromInput(input)
    val isInUse = url != null && entries.any { it.url == url && it.enabled }
    val submit = { if (url != null && !isInUse) onAdd(url) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("リレーを追加") },
        text = {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                label = { Text("アドレス") },
                placeholder = { Text("nos.lol") },
                supportingText = {
                    Text(if (isInUse) "このリレーは使用中です" else "先頭の wss:// は省略できます")
                },
                isError = isInUse,
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = submit, enabled = url != null && !isInUse) { Text("追加") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("キャンセル") }
        },
    )
}

@Composable
private fun LeaveWithChangesDialog(
    canSave: Boolean,
    onSave: () -> Unit,
    onDiscard: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("変更を保存しますか？") },
        text = { Text("保存しないで戻ると、リレーの変更は取り消されます。") },
        confirmButton = {
            TextButton(onClick = onSave, enabled = canSave) { Text("保存") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onDismiss) { Text("キャンセル") }
                TextButton(onClick = onDiscard) {
                    Text("保存しない", color = MaterialTheme.colorScheme.error)
                }
            }
        },
    )
}

@Composable
private fun PendingChangesBar(
    state: PublishedRelayListUiState,
    isAnonymous: Boolean,
    onCancel: () -> Unit,
    onUpdate: () -> Unit,
) {
    Surface(tonalElevation = 3.dp) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val warning = state.errorMessage
                ?: "送信できるリレーが残りません。いずれかのリレーで送信をオンにしてください。"
                    .takeUnless { state.hasWritableRelay }
            warning?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "変更 ${state.changeCount}件",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = listOfNotNull(
                            state.pendingAdditions.size.takeIf { it > 0 }?.let { "追加 $it" },
                            state.pendingRemovals.size.takeIf { it > 0 }?.let { "外す $it" },
                            state.pendingUpdates.size.takeIf { it > 0 }?.let { "変更 $it" },
                        ).joinToString(" · ").ifEmpty { if (state.isPublishing) "送信中" else "" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(
                    onClick = onCancel,
                    enabled = !state.isPublishing,
                ) {
                    Text("取り消す")
                }
                Spacer(modifier = Modifier.width(4.dp))
                Button(
                    onClick = onUpdate,
                    enabled = state.canPublishChanges,
                ) {
                    if (state.isPublishing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Text("保存")
                    }
                }
            }
            if (!isAnonymous) {
                // 保存すると、ほかのアプリが読む公開リスト（kind:10002）も書き換わる。
                Text(
                    text = "公開リスト（ほかのアプリ）にも反映されます",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RelayDetailSheet(
    url: String,
    entry: RelayEntry?,
    state: RelayInformationUiState,
    connectionState: RelayConnectionState?,
    users: List<String>,
    showsUsers: Boolean,
    onShowUsers: () -> Unit,
    onHideUsers: () -> Unit,
    onOpenProfile: (String) -> Unit,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onRefresh: () -> Unit,
    onSetEnabled: (Boolean) -> Unit,
    onSetReadWrite: (read: Boolean, write: Boolean) -> Unit,
) {
    val information = state.information
    val clipboard = LocalClipboard.current
    val coroutineScope = rememberCoroutineScope()
    ModalBottomSheet(onDismissRequest = onDismiss) {
        if (showsUsers) {
            FollowedUsersPage(
                title = "${relayDisplayName(url, information?.name)} を利用している人 ${users.size}人",
                users = users,
                onBack = onHideUsers,
                onOpenProfile = onOpenProfile,
            )
            return@ModalBottomSheet
        }
        Column(
            modifier = Modifier
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
                .heightIn(max = 640.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                RelayIcon(
                    relayUrl = url,
                    iconUrl = relayIconUrl(url, information?.icon),
                    connectionState = if (entry?.enabled == true) {
                        connectionState ?: RelayConnectionState.Disconnected
                    } else {
                        null
                    },
                    size = 56,
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = relayDisplayName(url, information?.name),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    SelectionContainer {
                        Text(
                            text = url,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = listOfNotNull(
                            if (entry?.enabled == true) {
                                connectionLabel(connectionState ?: RelayConnectionState.Disconnected)
                            } else {
                                "未使用"
                            },
                            users.size.takeIf { it > 0 }?.let { "フォロー先 $it 人が利用" },
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = { coroutineScope.launch { clipboard.setPlainText(url) } }) {
                    Icon(
                        Icons.Default.ContentCopy,
                        contentDescription = "アドレスをコピー",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (entry != null) {
                if (entry.enabled) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ReadWriteChips(
                            read = entry.read,
                            write = entry.write,
                            enabled = enabled,
                            onChange = onSetReadWrite,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedButton(
                            onClick = {
                                onSetEnabled(false)
                                onDismiss()
                            },
                            enabled = enabled,
                        ) {
                            Text("使用をやめる", color = MaterialTheme.colorScheme.error)
                        }
                    }
                } else {
                    Button(
                        onClick = {
                            onSetEnabled(true)
                            onDismiss()
                        },
                        enabled = enabled,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("このリレーを使用する")
                    }
                }
            }

            if (users.isNotEmpty()) {
                HorizontalDivider()
                FollowedUsersSummary(
                    title = "利用しているフォロー先 ${users.size}人",
                    users = users,
                    onClick = onShowUsers,
                    avatarOutline = BottomSheetDefaults.ContainerColor,
                )
            }

            HorizontalDivider()

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "リレー情報",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onRefresh, enabled = !state.isLoading) {
                    Text("再読み込み")
                }
            }
            when {
                state.isLoading -> ProgressLabel("取得中")
                state.errorMessage != null -> Text(
                    text = state.errorMessage,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                )
                information != null -> RelayInformationContent(information)
            }
        }
    }
}

/** 受信・送信の片方だけを使うときの印。両方使うなら出さない。 */
internal fun relayModeLabel(read: Boolean, write: Boolean): String? = when {
    read && !write -> "受信のみ"
    write && !read -> "送信のみ"
    else -> null
}

/** 使用中の見出し。数は一覧の行数（外す予定のリレーも含む）にそろえ、保存前の変更を添える。 */
internal fun activeRelayHeaderTitle(rowCount: Int, additions: Int, removals: Int): String {
    val pending = listOfNotNull(
        additions.takeIf { it > 0 }?.let { "追加 $it" },
        removals.takeIf { it > 0 }?.let { "外す $it" },
    )
    return "使用中 $rowCount" + if (pending.isEmpty()) "" else pending.joinToString("・", prefix = "（", postfix = "）")
}

/** 一覧で名前の下に出す内容。アドレス（`wss://` は省く）と、フォロー中で使っている人の数。 */
internal data class RelayRowSubtitle(val address: String?, val usage: String?)

/** 名前がアドレスと同じ（名前を持たない）ときはアドレスを繰り返さない。どちらも無ければ null。 */
internal fun relayRowSubtitle(relayUrl: String, metadataName: String?, usageCount: Int?): RelayRowSubtitle? {
    val address = relayUrl.removePrefix("wss://").trimEnd('/')
    val showsAddress = relayDisplayName(relayUrl, metadataName) != address
    val usage = usageCount?.takeIf { it > 0 }?.let { "フォロー中の${it}人が利用" }
    return RelayRowSubtitle(address.takeIf { showsAddress }, usage).takeIf { it.address != null || it.usage != null }
}

/** 横に並べるとアドレスがほとんど切れるため、アドレスと人数は行を分ける。 */
@Composable
private fun RelayRowSubtitleText(subtitle: RelayRowSubtitle) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        listOfNotNull(subtitle.address, subtitle.usage).forEach { line ->
            Text(
                text = line,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

internal fun relayDisplayName(relayUrl: String, metadataName: String?): String =
    metadataName?.trim()?.takeIf { it.isNotEmpty() }
        ?: runCatching { Url(relayUrl).host }.getOrNull()?.takeIf { it.isNotBlank() }
        ?: relayUrl

internal fun relayIconUrl(relayUrl: String, metadataIcon: String?): String? {
    metadataIcon?.trim()?.takeIf { icon ->
        icon.startsWith("https://", ignoreCase = true) ||
            icon.startsWith("http://", ignoreCase = true) ||
            // Buzz などは絵を data URL で直接入れている。
            icon.startsWith("data:image/", ignoreCase = true)
    }?.let { return it }
    val host = runCatching { Url(relayUrl).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null
    return "https://$host/favicon.ico"
}


@Composable
private fun RelayInformationContent(information: RelayInformation) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        InfoLine("名前", information.name)
        InfoLine("説明", information.description)
        InfoLine("連絡先", information.contact)
        InfoLine("公開鍵", information.pubkey)
        InfoLine("ソフトウェア", listOfNotNull(information.software, information.version).joinToString(" ").ifBlank { null })
        InfoLine("対応 NIP", information.supportedNips.sorted().joinToString(", ").ifBlank { null })
        InfoLine("国・地域", information.relayCountries.joinToString(", ").ifBlank { null })
        InfoLine("言語", information.languageTags.joinToString(", ").ifBlank { null })
        InfoLine("タグ", information.tags.joinToString(", ").ifBlank { null })
        InfoLine("投稿ポリシー", information.postingPolicy)
        InfoLine("支払い URL", information.paymentsUrl)
        information.limitation?.let { RelayLimitationContent(it) }
    }
}

@Composable
private fun RelayLimitationContent(limitation: RelayLimitation) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "制限",
            style = MaterialTheme.typography.titleSmall,
        )
        InfoLine("認証必須", limitation.authRequired?.toJapanese())
        InfoLine("支払い必須", limitation.paymentRequired?.toJapanese())
        InfoLine("書き込み制限", limitation.restrictedWrites?.toJapanese())
        InfoLine("最大メッセージ長", limitation.maxMessageLength?.toString())
        InfoLine("最大購読数", limitation.maxSubscriptions?.toString())
        InfoLine("最大フィルター数", limitation.maxFilters?.toString())
        InfoLine("最大 limit", limitation.maxLimit?.toString())
        InfoLine("最大 sub id 長", limitation.maxSubIdLength?.toString())
        InfoLine("最大イベントタグ数", limitation.maxEventTags?.toString())
        InfoLine("最大本文長", limitation.maxContentLength?.toString())
        InfoLine("最小 PoW 難易度", limitation.minPowDifficulty?.toString())
    }
}

@Composable
private fun InfoLine(label: String, value: String?) {
    if (value.isNullOrBlank()) return
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SelectionContainer {
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

private fun Boolean.toJapanese(): String = if (this) "はい" else "いいえ"
