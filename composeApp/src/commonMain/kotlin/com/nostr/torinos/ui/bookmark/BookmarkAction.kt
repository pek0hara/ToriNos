package com.nostr.torinos.ui.bookmark

import com.nostr.torinos.ui.components.hapticCue
import com.nostr.torinos.ui.components.perform
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import com.nostr.torinos.account.LocalAccountSession
import com.nostr.torinos.bookmark.BookmarkFolderNode
import com.nostr.torinos.bookmark.BookmarkListKey
import com.nostr.torinos.bookmark.BookmarkRef
import com.nostr.torinos.bookmark.BookmarkStore
import com.nostr.torinos.bookmark.MAX_FOLDER_DEPTH
import com.nostr.torinos.bookmark.bookmarkFolderTree
import com.nostr.torinos.bookmark.isValidFolderName
import com.nostr.torinos.model.NostrEvent
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** フォルダに入れないブックマーク（kind 10003）の呼び名。タブではフォルダの外（トップ）に並ぶ。 */
internal const val DEFAULT_LIST_LABEL = "トップ"

/** 投稿・記事のブックマーク対象。リポストのカードでは元の投稿を渡す（B3）。対象外の kind は null。 */
internal fun bookmarkRefOf(event: NostrEvent): BookmarkRef? = when (event.kind) {
    1 -> BookmarkRef.note(event.id)
    com.nostr.torinos.bookmark.KIND_LONG_FORM -> event.tags.firstOrNull { it.firstOrNull() == "d" }?.getOrNull(1)
        ?.let { BookmarkRef.article(event.pubkey, it) }
    else -> null
}

/**
 * 操作列のブックマークのボタン（docs/bookmark-design.md「ブックマークのボタン」）。
 * タップでトップへ入れる・外す、長押しでフォルダ選択のシート（B5）。ゲストでは出さない（B12）。
 */
@Composable
internal fun BookmarkAction(ref: BookmarkRef?, hidden: Boolean = false, modifier: Modifier = Modifier) {
    val session = LocalAccountSession.current ?: return
    if (hidden || ref == null) return
    val store = session.bookmarks
    val isBookmarked by remember(store, ref.key) {
        store.membership.map { ref.key in it }.distinctUntilChanged()
    }.collectAsState(ref.key in store.membership.value)
    var showSheet by remember(ref.key) { mutableStateOf(false) }
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current

    // 送信中も薄くせず、押しても無視する（リアクションのボタンと同じ。判定はストア側）。
    Box(
        modifier = modifier
            .size(32.dp)
            .combinedClickable(
                // 送信中で無視されたタップ（null）では鳴らさない（docs/haptic-feedback-design.md H4）。
                onClick = { haptic.perform(store.tap(ref).hapticCue()) },
                onLongClick = { showSheet = true },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = if (isBookmarked) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
            contentDescription = if (isBookmarked) "ブックマーク済み" else "ブックマーク",
            // 操作列のほかのアイコン（EngagementCount）と同じ大きさ。
            modifier = Modifier.size(22.dp),
            tint = if (isBookmarked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (showSheet) {
        BookmarkFolderSheet(store = store, ref = ref, onDismiss = { showSheet = false })
    }
}

/** シートの1行。[depth] は字下げ。 */
private data class FolderRow(val node: BookmarkFolderNode, val depth: Int)

private fun BookmarkFolderNode.flatten(depth: Int = 0): List<FolderRow> =
    children.flatMap { child -> listOf(FolderRow(child, depth)) + child.flatten(depth + 1) }

/**
 * フォルダ選択のシート。チェックの付け外しごとに、そのリストだけを書き換える。
 * 仮のフォルダ（中身の無い親）はチェックできないが、その下にフォルダを作れる。
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun BookmarkFolderSheet(store: BookmarkStore, ref: BookmarkRef, onDismiss: () -> Unit) {
    val lists by store.lists.collectAsState()
    val membership by store.membership.collectAsState()
    val pending by store.pendingItemKeys.collectAsState()
    val memberOf = membership[ref.key].orEmpty()
    val rows = remember(lists) { bookmarkFolderTree(lists.orEmpty()).flatten() }
    var createUnder by remember { mutableStateOf<List<String>?>(null) }
    val scope = rememberCoroutineScope()
    val busy = ref.key in pending

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("ブックマーク", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = { createUnder = emptyList() }) {
                    Icon(Icons.Default.CreateNewFolder, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("新しいフォルダ")
                }
            }
            LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                item(key = "default") {
                    val defaultList = lists?.firstOrNull { it.isDefault }
                    SheetRow(
                        label = DEFAULT_LIST_LABEL,
                        depth = 0,
                        checked = BookmarkListKey.Default in memberOf,
                        enabled = !busy,
                        isPrivate = defaultList?.let(store::isPrivate) == true,
                        onCheckedChange = { store.setMembership(ref, BookmarkListKey.Default, it) },
                        onCreateChild = null,
                    )
                }
                items(rows, key = { "folder:" + it.node.path.joinToString("/") }) { row ->
                    val primary = row.node.primaryList
                    val checked = row.node.lists.any { it.key in memberOf }
                    SheetRow(
                        label = row.node.name,
                        depth = row.depth,
                        checked = checked,
                        enabled = !busy && primary != null,
                        isPrivate = primary?.let(store::isPrivate) == true,
                        onCheckedChange = { member ->
                            if (member) {
                                primary?.let { store.setMembership(ref, it.key, true) }
                            } else {
                                // 同じパスのフォルダが複数あれば、入っているもの全部から外す。
                                row.node.lists.filter { it.key in memberOf }.forEach { store.setMembership(ref, it.key, false) }
                            }
                        },
                        onCreateChild = if (row.node.path.size < MAX_FOLDER_DEPTH) ({ createUnder = row.node.path }) else null,
                    )
                }
            }
            if (memberOf.isNotEmpty()) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                TextButton(
                    onClick = {
                        store.removeEverywhere(ref)
                        onDismiss()
                    },
                    enabled = !busy,
                    modifier = Modifier.padding(horizontal = 8.dp),
                ) {
                    Text("ブックマークを外す", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }

    createUnder?.let { parent ->
        FolderNameDialog(
            title = if (parent.isEmpty()) "新しいフォルダ" else "「${parent.last()}」の中に作る",
            initial = "",
            onDismiss = { createUnder = null },
            onConfirm = { name ->
                createUnder = null
                scope.launch { store.createFolder(parent + name.trim(), initial = ref) }
            },
        )
    }
}

@Composable
private fun SheetRow(
    label: String,
    depth: Int,
    checked: Boolean,
    enabled: Boolean,
    isPrivate: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onCreateChild: (() -> Unit)?,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(start = 8.dp + (depth * 20).dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f, fill = false))
        if (isPrivate) {
            Icon(Icons.Default.Lock, contentDescription = "非公開", modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.weight(1f))
        if (onCreateChild != null) {
            IconButton(onClick = onCreateChild) {
                Icon(Icons.Default.CreateNewFolder, contentDescription = "「$label」の中にフォルダを作る", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** フォルダ名の入力。「/」は段の区切りなので入れさせない。 */
@Composable
internal fun FolderNameDialog(title: String, initial: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    val valid = isValidFolderName(name)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                label = { Text("フォルダ名") },
                isError = name.isNotEmpty() && !valid,
                supportingText = if ('/' in name) ({ Text("「/」は使えません") }) else null,
            )
        },
        confirmButton = { TextButton(onClick = { onConfirm(name) }, enabled = valid) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("キャンセル") } },
    )
}
