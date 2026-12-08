package com.nostr.torinos.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * リレーの複数選択ダイアログ(第8.4節の `RelayMultiSelector`)。単一選択の [RelaySelector] とは別。
 *
 * [confirmLabel] を渡すと、選択はダイアログ内だけで持ち、確定ボタンで [onSelectionChange] に渡す
 * (キャンセルなら捨てる)。null のときは選ぶたびに反映し、ボタンは「閉じる」だけ。
 *
 * [noteForSelection] は選択中の内容に応じた注記で、null を返すと [note] を出す。
 *
 * [onAddCustomRelay] を渡すと手入力欄を出す。戻り値はエラー文言で、null なら追加できた。
 * 手入力で追加したリレーの選択は呼び出し側が持つので、[confirmLabel] とは併用しない。
 */
@Composable
internal fun RelayMultiSelectDialog(
    title: String,
    candidates: List<String>,
    selected: Set<String>,
    onSelectionChange: (Set<String>) -> Unit,
    onDismiss: () -> Unit,
    emptyMessage: String = "リレーが設定されていません",
    note: String? = null,
    noteForSelection: ((Set<String>) -> String?)? = null,
    onAddCustomRelay: ((String) -> String?)? = null,
    confirmLabel: String? = null,
) {
    var customInput by remember { mutableStateOf("") }
    var customError by remember { mutableStateOf<String?>(null) }
    var draft by remember { mutableStateOf(selected) }
    val current = if (confirmLabel != null) draft else selected
    val update: (Set<String>) -> Unit = if (confirmLabel != null) {
        { draft = it }
    } else {
        onSelectionChange
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                (noteForSelection?.invoke(current) ?: note)?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (candidates.isEmpty()) {
                    Text(
                        text = emptyMessage,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    val selectedCount = candidates.count { it in current }
                    val allSelected = selectedCount == candidates.size
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "${candidates.size}件中 ${selectedCount}件に送信",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (selectedCount == 0) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = {
                                update(if (allSelected) current - candidates.toSet() else current + candidates)
                            },
                        ) {
                            Text(if (allSelected) "すべて外す" else "すべて選択")
                        }
                    }
                    LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                        items(candidates, key = { it }) { url ->
                            RelayCheckRow(
                                url = url,
                                checked = url in current,
                                onToggle = { enabled ->
                                    update(if (enabled) current + url else current - url)
                                },
                            )
                        }
                    }
                }
                if (onAddCustomRelay != null) {
                    OutlinedTextField(
                        value = customInput,
                        onValueChange = {
                            customInput = it
                            customError = null
                        },
                        label = { Text("リレーを追加") },
                        placeholder = { Text("wss://") },
                        singleLine = true,
                        isError = customError != null,
                        supportingText = customError?.let { error -> { Text(error) } },
                        trailingIcon = {
                            TextButton(
                                onClick = {
                                    val error = onAddCustomRelay(customInput)
                                    customError = error
                                    if (error == null) customInput = ""
                                },
                                enabled = customInput.isNotBlank(),
                            ) { Text("追加") }
                        },
                        modifier = Modifier.fillMaxWidth().avoidStaleAccessibilityFocus(),
                    )
                }
            }
        },
        confirmButton = {
            if (confirmLabel != null) {
                TextButton(
                    onClick = {
                        onSelectionChange(draft)
                        onDismiss()
                    },
                    // 1件も選ばずに確定すると投稿先が無くなる。
                    enabled = candidates.isEmpty() || candidates.any { it in draft },
                ) {
                    Text(confirmLabel)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(if (confirmLabel != null) "キャンセル" else "閉じる")
            }
        },
    )
}

/** 表示用に `wss://` と末尾の `/` を落とす。暗号化なしの `ws://` は気づけるよう残す。 */
private fun relayDisplayName(url: String): String =
    url.removePrefix("wss://").trimEnd('/')

@Composable
private fun RelayCheckRow(
    url: String,
    checked: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onToggle)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null, modifier = Modifier.padding(12.dp))
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = relayDisplayName(url),
            style = MaterialTheme.typography.bodyLarge,
            color = if (checked) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}
