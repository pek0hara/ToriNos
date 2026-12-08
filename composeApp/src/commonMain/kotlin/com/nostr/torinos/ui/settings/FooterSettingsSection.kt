package com.nostr.torinos.ui.settings

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.nostr.torinos.FooterConfig
import com.nostr.torinos.FooterEditorRow
import com.nostr.torinos.FooterItem
import com.nostr.torinos.FooterMenuLabel
import com.nostr.torinos.FooterPlacement
import com.nostr.torinos.editorRows
import com.nostr.torinos.indexOfItem
import com.nostr.torinos.stepped
import com.nostr.torinos.toggleHidden

internal fun footerHandleTag(item: FooterItem) = "footer-handle-${item.storageId}"

/** 見出しも項目も同じ高さにする。ドラッグの量を行数に直すため（見出しをまたいでも1行分）。 */
internal val EditorRowHeight = 52.dp

/** 左端の取っ手の幅。ここで指を置いたときだけドラッグにする。 */
private val HandleWidth = 52.dp

/**
 * 設定の「画面の切り替え」。フッターの表示と、フッター・メニュー・非表示に置く項目とその順（docs/settings-pages-design.md）。
 * 項目は左端の取っ手をドラッグして並べ替え、目のアイコンで隠す・戻す。変更はその場で反映する。
 */
@Composable
internal fun FooterSettingsSection(
    config: FooterConfig,
    onConfigChange: (FooterConfig) -> Unit,
    showFooterBar: Boolean,
    onShowFooterBarChange: (Boolean) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp)) {
        Column(modifier = Modifier.padding(horizontal = 16.dp)) {
            DisplayToggleRow(
                label = "フッターを表示",
                checked = showFooterBar,
                onCheckedChange = onShowFooterBarChange,
                description = "オフのときは、ヘッダーのアバターの右の≡から切り替えます。広い画面の左端のメニューは常に出します。",
            )
            if (showFooterBar) FooterPreview(config)
        }
        FooterEditor(config = config, onConfigChange = onConfigChange, showFooterBar = showFooterBar)
        Text(
            text = "取っ手（＝）をドラッグして並べ替えます。目を閉じた機能は一覧に出しませんが、リンクなどからは開けます。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
        )
        // フッターの表示のスイッチは並びとは別の設定なので戻さない。
        TextButton(
            onClick = { onConfigChange(FooterConfig.Default) },
            enabled = config != FooterConfig.Default,
            modifier = Modifier.align(Alignment.End).padding(end = 8.dp),
        ) {
            Text("初期設定に戻す")
        }
    }
}

/** フッターの見え方。並べ替えた結果がすぐ分かるように、フッターのアイコンと右端の≡を並べる。 */
@Composable
private fun FooterPreview(config: FooterConfig) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
    ) {
        Row(
            modifier = Modifier.padding(vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            config.barItems.forEach { item ->
                Icon(item.icon, contentDescription = null, modifier = Modifier.size(22.dp))
            }
            if (config.menuItems.isNotEmpty()) {
                Icon(Icons.Default.Menu, contentDescription = null, modifier = Modifier.size(22.dp))
            }
        }
    }
}

@Composable
private fun FooterEditor(
    config: FooterConfig,
    onConfigChange: (FooterConfig) -> Unit,
    showFooterBar: Boolean,
) {
    val rows = config.editorRows(showFooterBar)
    val rowHeight = with(LocalDensity.current) { EditorRowHeight.toPx() }
    var dragItem by remember { mutableStateOf<FooterItem?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    val currentConfig by rememberUpdatedState(config)
    val currentOnConfigChange by rememberUpdatedState(onConfigChange)
    val currentShowFooterBar by rememberUpdatedState(showFooterBar)

    // 半行を超えるたびに1行ずつ動かす。動いた行数だけ残りの量を戻し、動けないときは半行で止める。
    fun dragBy(item: FooterItem, amount: Float) {
        var offset = dragOffset + amount
        var config = currentConfig
        while (offset > rowHeight / 2 || offset < -rowHeight / 2) {
            val delta = if (offset > 0) 1 else -1
            val next = config.stepped(item, delta, currentShowFooterBar)
            if (next == config) {
                offset = offset.coerceIn(-rowHeight / 2, rowHeight / 2)
                break
            }
            val moved = next.editorRows(currentShowFooterBar).indexOfItem(item) -
                config.editorRows(currentShowFooterBar).indexOfItem(item)
            offset -= moved * rowHeight
            // メニューの設定はフッターの末尾へ飛ぶので、何行も動く。飛んだ先で逆向きに動き続けないよう、そこで止める。
            if (moved !in -1..1) offset = 0f
            config = next
        }
        if (config != currentConfig) currentOnConfigChange(config)
        dragOffset = offset
    }

    val handleWidth = with(LocalDensity.current) { HandleWidth.toPx() }
    val currentRows by rememberUpdatedState(rows)
    // ドラッグは動かない一覧全体で受ける。行ごとに受けると、並びが変わって行が動いたところでドラッグが切れるため。
    // 取っ手（左端）で始まったときだけ受け、それ以外は親のスクロールに任せる。
    Column(
        modifier = Modifier.fillMaxWidth().pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                if (down.position.x > handleWidth) return@awaitEachGesture
                val row = currentRows.getOrNull((down.position.y / rowHeight).toInt()) as? FooterEditorRow.Item
                    ?: return@awaitEachGesture
                val item = row.item
                dragItem = item
                dragOffset = 0f
                try {
                    val start = awaitTouchSlopOrCancellation(down.id) { change, over ->
                        change.consume()
                        dragBy(item, over.y)
                    } ?: return@awaitEachGesture
                    drag(start.id) { change ->
                        // 処理済みにすると positionChange() が 0 になるので、先に読む。
                        val amount = change.positionChange().y
                        change.consume()
                        dragBy(item, amount)
                    }
                } finally {
                    dragItem = null
                    dragOffset = 0f
                }
            }
        },
    ) {
        rows.forEach { row ->
            when (row) {
                is FooterEditorRow.Header -> key("header-${row.placement}") {
                    EditorHeader(row.placement)
                }
                is FooterEditorRow.Item -> key(row.item.storageId) {
                    val item = row.item
                    val dragging = dragItem == item
                    val up = config.stepped(item, -1, showFooterBar).takeIf { it != config }
                    val down = config.stepped(item, 1, showFooterBar).takeIf { it != config }
                    EditorItemRow(
                        item = item,
                        hidden = row.placement == FooterPlacement.Hidden,
                        dragging = dragging,
                        modifier = Modifier
                            .zIndex(if (dragging) 1f else 0f)
                            .graphicsLayer { translationY = if (dragging) dragOffset else 0f }
                            .semantics {
                                // ドラッグできない人のために、上下の移動を読み上げの操作にも出す。
                                customActions = listOfNotNull(
                                    up?.let { CustomAccessibilityAction("上へ移動") { onConfigChange(it); true } },
                                    down?.let { CustomAccessibilityAction("下へ移動") { onConfigChange(it); true } },
                                )
                            },
                        handleModifier = Modifier.testTag(footerHandleTag(item)),
                        onToggleHidden = { onConfigChange(config.toggleHidden(item)) },
                    )
                }
            }
        }
    }
}

private fun FooterPlacement.title(): String = when (this) {
    FooterPlacement.Bar -> "フッター"
    FooterPlacement.Menu -> "≡ $FooterMenuLabel"
    FooterPlacement.Hidden -> "非表示"
}

@Composable
private fun EditorHeader(placement: FooterPlacement) {
    Box(
        modifier = Modifier.fillMaxWidth().height(EditorRowHeight).padding(horizontal = 16.dp),
        contentAlignment = Alignment.BottomStart,
    ) {
        Text(
            text = placement.title(),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(bottom = 6.dp),
        )
    }
}

@Composable
private fun EditorItemRow(
    item: FooterItem,
    hidden: Boolean,
    dragging: Boolean,
    modifier: Modifier,
    handleModifier: Modifier,
    onToggleHidden: () -> Unit,
) {
    Surface(
        color = if (dragging) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.surface,
        shadowElevation = if (dragging) 6.dp else 0.dp,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().height(EditorRowHeight).padding(end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = handleModifier.size(width = HandleWidth, height = EditorRowHeight),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Default.DragHandle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(
                modifier = Modifier.weight(1f).alpha(if (hidden) 0.45f else 1f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(item.icon, contentDescription = null, modifier = Modifier.size(24.dp))
                Text(
                    text = item.label,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    modifier = Modifier.padding(start = 16.dp),
                )
            }
            if (item.canLeaveBar) {
                IconButton(onClick = onToggleHidden) {
                    Icon(
                        if (hidden) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                        contentDescription = if (hidden) "${item.label}を表示する" else "${item.label}を非表示にする",
                        tint = if (hidden) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    )
                }
            } else {
                // フィードは隠せない。目のアイコンの場所に「固定」と出して、行の右端をそろえる。
                Box(modifier = Modifier.width(48.dp), contentAlignment = Alignment.Center) {
                    Text(
                        text = "固定",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
