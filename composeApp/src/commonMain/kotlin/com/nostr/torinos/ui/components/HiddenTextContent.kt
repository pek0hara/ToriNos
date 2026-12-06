package com.nostr.torinos.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.nostr.torinos.model.findHiddenTextRuns

/**
 * 開いた隠し文字を枠で出す。絵文字で運ばれていないもの（行頭・空白の後）は、開くための文字ボタンを出す。
 * [revealed] は本文の中での順番（[findHiddenTextRuns] の並び）。
 */
@Composable
internal fun HiddenTextContent(
    text: String,
    revealed: Set<Int>,
    onToggle: (Int) -> Unit,
    customEmojis: Map<String, String> = emptyMap(),
    depth: Int = 0,
) {
    // Match the source tool's maximum nesting depth.
    if (depth >= 20) return
    val runs = remember(text) { findHiddenTextRuns(text) }
    val visible = runs.withIndex().filter { (index, run) -> index in revealed || run.carrierStart == null }
    if (visible.isEmpty()) return

    Column(
        modifier = Modifier.padding(top = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        visible.forEach { (index, run) ->
            if (index !in revealed) {
                InlineTextAction(label = "隠し文字を表示", onClick = { onToggle(index) })
                return@forEach
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .dashedBorder(MaterialTheme.colorScheme.outline)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                HiddenTextMessage(run.message, customEmojis, depth + 1)
            }
        }
    }
}

/** 隠し文字の中身。中にさらに隠し文字があれば、同じように絵文字のタップで開く。 */
@Composable
private fun HiddenTextMessage(message: String, customEmojis: Map<String, String>, depth: Int) {
    var revealed by remember(message) { mutableStateOf(emptySet<Int>()) }
    val toggle: (Int) -> Unit = { index -> revealed = if (index in revealed) revealed - index else revealed + index }
    SelectionContainer {
        LinkedText(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            customEmojis = customEmojis,
            hiddenTexts = if (depth < 20) HiddenTextReveal(revealed, toggle) else null,
        )
    }
    HiddenTextContent(message, revealed, toggle, customEmojis, depth)
}

internal fun Modifier.dashedBorder(color: Color): Modifier = drawBehind {
    val strokeWidth = 1.dp.toPx()
    val inset = strokeWidth / 2
    drawRoundRect(
        color = color,
        topLeft = Offset(inset, inset),
        size = Size(size.width - strokeWidth, size.height - strokeWidth),
        cornerRadius = CornerRadius(6.dp.toPx()),
        style = Stroke(
            width = strokeWidth,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())),
        ),
    )
}
