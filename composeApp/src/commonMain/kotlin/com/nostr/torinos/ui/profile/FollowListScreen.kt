package com.nostr.torinos.ui.profile

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.FilledTonalButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import com.nostr.torinos.ui.components.dismissKeyboardOnListTouch
import com.nostr.torinos.account.LocalAccountSession
import com.nostr.torinos.interaction.InteractionStats
import kotlinx.coroutines.launch
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import com.nostr.torinos.ui.components.AppTopBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nostr.torinos.crypto.hexToNpub
import com.nostr.torinos.model.NostrProfile
import com.nostr.torinos.ui.components.ProfileNameText
import com.nostr.torinos.ui.components.DismissKeyboardOnLeave
import com.nostr.torinos.ui.components.avoidStaleAccessibilityFocus

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FollowListScreen(
    mode: FollowListMode,
    ownPubkey: String,
    onBack: () -> Unit,
    onUserClick: (pubkey: String) -> Unit,
    accountPubkey: String? = LocalAccountSession.current?.signer?.pubkey,
    onOpenThread: ((eventId: String) -> Unit)? = null,
    viewModel: FollowListViewModel = viewModel(
        key = "${mode.name}-$ownPubkey-$accountPubkey",
    ) { FollowListViewModel(mode, ownPubkey, accountPubkey) },
) {
    DismissKeyboardOnLeave()
    val state by viewModel.state.collectAsState()
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var query by remember(mode, ownPubkey) { mutableStateOf("") }
    LaunchedEffect(listState, viewModel) {
        snapshotFlow { listState.firstVisibleItemIndex == 0 }.collect(viewModel::setAtTop)
    }
    // やりとりの画面を開いている相手。開いている間は一覧の代わりに出す（一覧の位置と検索語は、ここより前に覚えているので保たれる）。
    var interactionsWith by rememberSaveable(mode, ownPubkey) { mutableStateOf<String?>(null) }
    interactionsWith?.let { other ->
        InteractionTimelineScreen(
            subject = ownPubkey,
            other = other,
            accountPubkey = accountPubkey,
            onBack = { interactionsWith = null },
            onUserClick = onUserClick,
            onOpenThread = onOpenThread,
        )
        return
    }
    val title = if (mode == FollowListMode.FOLLOWING) "フォロー" else "フォロワー"
    val filteredEntries = remember(state.entries, query) {
        state.entries.filterByQuery(query)
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            AppTopBar(
                title = { Text(title) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "戻る",
                        )
                    }
                },
            )
        },
    ) { padding ->
        if (state.isLoading && state.entries.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center,
            ) { CircularProgressIndicator() }
        } else if (state.entries.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (mode == FollowListMode.FOLLOWING) "フォローしているユーザーはいません"
                    else "フォロワーはいません",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            Box(modifier = Modifier.fillMaxSize().padding(padding)) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize().dismissKeyboardOnListTouch(),
                    state = listState,
                ) {
                    item(contentType = "search") {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp)
                                .avoidStaleAccessibilityFocus(),
                            singleLine = true,
                            placeholder = { Text("ユーザー検索") },
                        )
                        HorizontalDivider()
                    }

                    if (filteredEntries.isEmpty()) {
                        item(contentType = "empty-search") {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(32.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "一致するユーザーはいません",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    val isSearching = query.isNotBlank()
                    if (!isSearching && state.isCountingInteractions) {
                        item(key = "interactions-counting", contentType = "section") {
                            SectionLabel("やりとりを集計中…")
                        }
                    } else if (!isSearching && filteredEntries.firstOrNull()?.interactions != null) {
                        item(key = "interactions-header", contentType = "section") {
                            SectionLabel(
                                text = "最近30日のやりとりが多い順",
                                description = "お互いの返信やいいねなどの合計",
                            )
                        }
                    }

                    items(filteredEntries, key = { it.pubkey }, contentType = { "user" }) { entry ->
                        UserRow(
                            pubkey = entry.pubkey,
                            profile = entry.profile,
                            interactions = entry.interactions,
                            onOpenInteractions = { interactionsWith = entry.pubkey },
                            onClick = { onUserClick(entry.pubkey) },
                        )
                        HorizontalDivider()
                    }

                    // 検索は読み込んだ人の中だけを探すので、検索中も続きを取れるようにする。
                    if (state.canLoadMore) {
                        item(key = "load-more", contentType = "load-more") {
                            Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                                if (state.isLoadingMore) CircularProgressIndicator()
                                else FilledTonalButton(onClick = viewModel::loadMoreFollowers) {
                                    Text(if (state.hasUncheckedRelaysOnly) "ほかのリレーも確認する" else "さらに読み込む")
                                }
                            }
                        }
                    }
                }
                if (state.pendingReorder && query.isBlank()) {
                    FilledTonalButton(
                        onClick = {
                            viewModel.applyReorder()
                            scope.launch { listState.scrollToItem(0) }
                        },
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp),
                    ) { Text("並び順を更新") }
                }
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String, description: String? = null) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (description != null) {
            Text(
                text = description,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun List<FollowListEntry>.filterByQuery(query: String): List<FollowListEntry> {
    val normalized = query.trim().lowercase()
    if (normalized.isEmpty()) return this
    return filter { entry ->
        val pubkey = entry.pubkey
        val profile = entry.profile
        val fields = listOfNotNull(
            pubkey,
            runCatching { hexToNpub(pubkey) }.getOrNull(),
            profile?.name,
            profile?.displayName,
            profile?.nip05,
            profile?.about,
        )
        fields.any { it.lowercase().contains(normalized) }
    }
}

@Composable
private fun UserRow(
    pubkey: String,
    profile: NostrProfile?,
    interactions: InteractionStats?,
    onOpenInteractions: () -> Unit,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AvatarCircle(
            pubkey = pubkey,
            name = profile?.bestName,
            pictureUrl = profile?.picture,
            size = 44,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            ProfileNameText(
                profile = profile,
                fallback = pubkey.take(8) + "…" + pubkey.takeLast(8),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            profile?.nip05?.takeIf { it.isNotBlank() }?.let { nip05 ->
                Text(
                    text = nip05,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    // 途中で折り返すとドメインが2行に割れ、行の高さもばらつく。1行に収めて省く。
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            profile?.about?.takeIf { it.isNotBlank() }?.let { about ->
                Text(
                    text = about,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
        if (interactions != null) {
            InteractionCountLink(
                stats = interactions,
                onClick = onOpenInteractions,
            )
        }
    }
}
