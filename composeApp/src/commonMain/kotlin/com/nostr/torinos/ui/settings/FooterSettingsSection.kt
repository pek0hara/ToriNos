package com.nostr.torinos.ui.settings

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.material.icons.outlined.CallToAction
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.nostr.torinos.editorGroups
import com.nostr.torinos.key
import com.nostr.torinos.rowShifts
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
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

/** 左端の取っ手の幅。 */
private val HandleWidth = 52.dp

/** 取っ手と項目のアイコンの上。ここに指を置いて動かすと、すぐドラッグにする。 */
private val ImmediateGrabWidth = 84.dp

/** 右端の目のアイコン（「固定」）の幅。ここは押すだけで、ドラッグにしない。 */
private val TrailingWidth = 52.dp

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
            text = "取っ手（＝）をドラッグするか、名前を長押ししてから動かして並べ替えます。目を閉じた機能は一覧に出しませんが、リンクなどからは開けます。",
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
    val density = LocalDensity.current
    val rowHeight = with(density) { EditorRowHeight.toPx() }
    var dragItem by remember { mutableStateOf<FooterItem?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    val currentConfig by rememberUpdatedState(config)
    val currentOnConfigChange by rememberUpdatedState(onConfigChange)
    val currentShowFooterBar by rememberUpdatedState(showFooterBar)
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    // 行ごとの「新しい位置からのずれ」。並びが変わった行を前の位置からずらして描き、0へ戻して滑らせる。
    val slides = remember { mutableMapOf<String, Animatable<Float, AnimationVector1D>>() }
    fun slideOf(key: String) = slides.getOrPut(key) { Animatable(0f) }
    fun slide(key: String, by: Float) {
        if (by == 0f) return
        val anim = slideOf(key)
        // すぐ動かし始めて、描き直す前に前の位置へずらしておく（1コマだけ新しい位置に出ないように）。
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            anim.snapTo(anim.value + by)
            anim.animateTo(0f, tween(SlideMillis))
        }
    }

    // 並びを変える。ドラッグ中の行は指についてくるので滑らせない。
    fun apply(next: FooterConfig, dragging: FooterItem? = null) {
        if (next == currentConfig) return
        val before = currentConfig.editorRows(currentShowFooterBar)
        val after = next.editorRows(currentShowFooterBar)
        rowShifts(before, after).forEach { (key, shift) ->
            if (key != dragging?.storageId) slide(key, shift * rowHeight)
        }
        currentOnConfigChange(next)
    }

    // 半行を超えるたびに1行ずつ動かす。動いた行数だけ残りの量を戻し、動けないときは半行で止める。
    fun dragBy(item: FooterItem, amount: Float) {
        var offset = dragOffset + amount
        var config = currentConfig
        var jump = 0f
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
            // 指の下から飛んだ先へは滑らせる。
            if (moved !in -1..1) {
                jump += offset
                offset = 0f
            }
            config = next
        }
        if (config != currentConfig) {
            apply(config, dragging = item)
            slide(item.storageId, jump)
            haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
        }
        dragOffset = offset
    }

    fun startDrag(item: FooterItem) {
        dragItem = item
        dragOffset = 0f
    }

    // 指を離したら、指の位置から行の位置へ滑らせて戻す。
    fun endDrag(item: FooterItem) {
        val left = dragOffset
        dragItem = null
        dragOffset = 0f
        slide(item.storageId, left)
    }

    val immediateGrabWidth = with(density) { ImmediateGrabWidth.toPx() }
    val trailingWidth = with(density) { TrailingWidth.toPx() }
    val currentRows by rememberUpdatedState(rows)

    // まとまりごとの背景。行と同じ速さで伸び縮みさせる。
    val groups = editorGroups(rows)
    val groupColor = MaterialTheme.colorScheme.surfaceContainer
    val groupCorner = with(density) { GroupCorner.toPx() }
    val groupBounds = FooterPlacement.entries.associateWith { placement ->
        val group = groups.firstOrNull { it.placement == placement }
        val top by animateFloatAsState((group?.first ?: 0) * rowHeight, tween(SlideMillis))
        val bottom by animateFloatAsState(((group?.last ?: -1) + 1) * rowHeight, tween(SlideMillis))
        Triple(group != null, top, bottom)
    }

    // ドラッグは動かない一覧全体で受ける。行ごとに受けると、並びが変わって行が動いたところでドラッグが切れるため。
    // 取っ手とアイコンの上（左端）はすぐ、名前のあたりは長押ししてからドラッグにする。
    // 名前のあたりをすぐ動かしたときと、右端の目のアイコンは親（スクロール・ボタン）に任せる。
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .drawBehind {
                groupBounds.values.forEach { (shown, top, bottom) ->
                    if (!shown) return@forEach
                    drawRoundRect(
                        color = groupColor,
                        topLeft = Offset(0f, top),
                        size = Size(size.width, bottom - top),
                        cornerRadius = CornerRadius(groupCorner),
                    )
                }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val row = currentRows.getOrNull((down.position.y / rowHeight).toInt()) as? FooterEditorRow.Item
                        ?: return@awaitEachGesture
                    val item = row.item
                    suspend fun AwaitPointerEventScope.dragUntilUp(pointer: PointerId) {
                        drag(pointer) { change ->
                            // 処理済みにすると positionChange() が 0 になるので、先に読む。
                            val amount = change.positionChange().y
                            change.consume()
                            dragBy(item, amount)
                        }
                    }
                    when {
                        down.position.x <= immediateGrabWidth -> {
                            startDrag(item)
                            try {
                                val start = awaitTouchSlopOrCancellation(down.id) { change, over ->
                                    change.consume()
                                    dragBy(item, over.y)
                                } ?: return@awaitEachGesture
                                dragUntilUp(start.id)
                            } finally {
                                endDrag(item)
                            }
                        }
                        down.position.x < size.width - trailingWidth -> {
                            // 長押しの前に指が動いたらスクロールなので、そこでやめる。
                            val pressed = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            startDrag(item)
                            try {
                                dragUntilUp(pressed.id)
                            } finally {
                                endDrag(item)
                            }
                        }
                    }
                }
            },
    ) {
        rows.forEach { row ->
            key(row.key) {
                val slideAnim = slideOf(row.key)
                val slideModifier = Modifier.graphicsLayer { translationY = slideAnim.value }
                when (row) {
                    is FooterEditorRow.Header -> EditorHeader(row.placement, slideModifier)
                    is FooterEditorRow.Empty -> EditorEmptyRow(row.placement, slideModifier)
                    is FooterEditorRow.Item -> {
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
                                .graphicsLayer {
                                    translationY = slideAnim.value + if (dragging) dragOffset else 0f
                                }
                                .semantics {
                                    // ドラッグできない人のために、上下の移動を読み上げの操作にも出す。
                                    customActions = listOfNotNull(
                                        up?.let { CustomAccessibilityAction("上へ移動") { apply(it); true } },
                                        down?.let { CustomAccessibilityAction("下へ移動") { apply(it); true } },
                                    )
                                },
                            handleModifier = Modifier.testTag(footerHandleTag(item)),
                            onToggleHidden = { apply(config.toggleHidden(item)) },
                        )
                    }
                }
            }
        }
    }
}

private const val SlideMillis = 160

private val GroupCorner = 12.dp

private fun FooterPlacement.title(): String = when (this) {
    FooterPlacement.Bar -> "フッター"
    FooterPlacement.Menu -> FooterMenuLabel
    FooterPlacement.Hidden -> "非表示"
}

/** 見出しのアイコン。フッターは画面の下の帯、メニューは≡（ヘッダーやフッターの右端と同じ）、非表示は閉じた目。 */
private fun FooterPlacement.icon(): ImageVector = when (this) {
    FooterPlacement.Bar -> Icons.Outlined.CallToAction
    FooterPlacement.Menu -> Icons.Default.Menu
    FooterPlacement.Hidden -> Icons.Outlined.VisibilityOff
}

@Composable
private fun EditorHeader(placement: FooterPlacement, modifier: Modifier) {
    Row(
        modifier = modifier.fillMaxWidth().height(EditorRowHeight).padding(start = 4.dp, bottom = 8.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Icon(
            placement.icon(),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = placement.title(),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}

/** 空のまとまりに出す案内。ここへ動かせることが分かるように。 */
@Composable
private fun EditorEmptyRow(placement: FooterPlacement, modifier: Modifier) {
    Box(
        modifier = modifier.fillMaxWidth().height(EditorRowHeight).padding(start = HandleWidth, end = 16.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text = when (placement) {
                FooterPlacement.Bar -> "ここへ動かすとフッターに出します"
                FooterPlacement.Menu -> "ここへ動かすと≡から開けます"
                FooterPlacement.Hidden -> "ここへ動かすと一覧に出しません"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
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
    // ふだんは透明にして、下に敷いたまとまりの背景を見せる。ドラッグ中だけ浮かせる。
    Surface(
        color = if (dragging) MaterialTheme.colorScheme.surfaceContainerHighest else Color.Transparent,
        // 透明の Surface は文字色を決められないので、背景の上の色を明示する。
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = if (dragging) 6.dp else 0.dp,
        shape = RoundedCornerShape(GroupCorner),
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
