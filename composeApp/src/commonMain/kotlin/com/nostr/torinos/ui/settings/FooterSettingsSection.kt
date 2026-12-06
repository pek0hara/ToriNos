package com.nostr.torinos.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nostr.torinos.FooterConfig
import com.nostr.torinos.FooterItem
import com.nostr.torinos.FooterMenuLabel
import com.nostr.torinos.FooterPlacement

/**
 * フッターの表示と、フッター・「メニュー」・非表示に置く項目とその順。変更はその場で反映する。
 * フッターを隠しているときは「メニュー」と「非表示」の2つだけを見せる（≡の一覧にフッターとメニューの区別は無いため）。
 * そのときもフッターとメニューの区別は広い画面のレールのために残し、並べ替えは [FooterConfig.moveVisible] で行う。
 */
@Composable
internal fun FooterSettingsSection(
    config: FooterConfig,
    onConfigChange: (FooterConfig) -> Unit,
    showFooterBar: Boolean,
    onShowFooterBarChange: (Boolean) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
    ) {
        DisplayToggleRow(
            label = "フッターを表示",
            checked = showFooterBar,
            onCheckedChange = onShowFooterBarChange,
            description = "オフにすると、各画面のヘッダーのアバターの右にある≡から画面を切り替えます。広い画面の左端のメニューは常に表示します。",
        )
        Spacer(Modifier.height(12.dp))
        if (showFooterBar) {
            FooterGroup(
                title = "フッター",
                items = config.barItems,
                choices = AllPlacements,
                config = config,
                onConfigChange = onConfigChange,
                canMove = config::canMove,
                move = config::move,
            )
            Spacer(Modifier.height(12.dp))
            FooterGroup(
                title = FooterMenuLabel,
                items = config.menuItems,
                choices = AllPlacements,
                config = config,
                onConfigChange = onConfigChange,
                canMove = config::canMove,
                move = config::move,
            )
        } else {
            FooterGroup(
                title = FooterMenuLabel,
                items = config.visibleItems,
                choices = HiddenBarPlacements,
                config = config,
                onConfigChange = onConfigChange,
                canMove = config::canMoveVisible,
                move = config::moveVisible,
            )
        }
        Spacer(Modifier.height(12.dp))
        FooterGroup(
            title = "非表示",
            items = config.hiddenItems,
            choices = if (showFooterBar) AllPlacements else HiddenBarPlacements,
            config = config,
            onConfigChange = onConfigChange,
            canMove = null,
            move = config::move,
        )
        Text(
            text = if (showFooterBar) {
                "「${FooterMenuLabel}」はフッターの右端に置きます。メニューに入れる項目が無いときは出しません。" +
                    "非表示にした機能も、リンクなどからは開けます。"
            } else {
                "非表示にした機能も、リンクなどからは開けます。"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp),
        )
        // フッターの表示のスイッチは並びとは別の設定なので戻さない。
        TextButton(
            onClick = { onConfigChange(FooterConfig.Default) },
            enabled = config != FooterConfig.Default,
            modifier = Modifier.align(Alignment.End),
        ) {
            Text("初期設定に戻す")
        }
    }
}

private val AllPlacements = listOf(FooterPlacement.Bar, FooterPlacement.Menu, FooterPlacement.Hidden)

/** フッターを隠しているときに選べる置き場所。メニューを選ぶと、フッターの項目もメニューの項目もそのまま（区切りは見せない）。 */
private val HiddenBarPlacements = listOf(FooterPlacement.Menu, FooterPlacement.Hidden)

private fun FooterPlacement.label(): String = when (this) {
    FooterPlacement.Bar -> "フッター"
    FooterPlacement.Menu -> FooterMenuLabel
    FooterPlacement.Hidden -> "非表示"
}

/**
 * フッターを隠しているときの「メニュー」は、フッターの項目とメニューの項目をまとめて見せる。
 * そこでフッターの項目を「メニュー」と出し、選び直しても何も変えない。
 */
private fun FooterConfig.displayedPlacement(item: FooterItem, choices: List<FooterPlacement>): FooterPlacement {
    val placement = placementOf(item)
    return if (placement in choices) placement else FooterPlacement.Menu
}

/** 選んだ置き場所へ移す。フッターを隠しているときに「メニュー」を選び直したフッターの項目は動かさない。 */
private fun FooterConfig.choose(item: FooterItem, placement: FooterPlacement, choices: List<FooterPlacement>): FooterConfig =
    if (displayedPlacement(item, choices) == placement) this else setPlacement(item, placement)

@Composable
private fun FooterGroup(
    title: String,
    items: List<FooterItem>,
    choices: List<FooterPlacement>,
    config: FooterConfig,
    onConfigChange: (FooterConfig) -> Unit,
    /** null のときは上下ボタンを出さない（非表示の中の並びは意味がないため）。 */
    canMove: ((FooterItem, Int) -> Boolean)?,
    move: (FooterItem, Int) -> FooterConfig,
) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(bottom = 4.dp),
    )
    if (items.isEmpty()) {
        Text(
            text = "なし",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 8.dp),
        )
    }
    items.forEach { item ->
        FooterItemRow(
            item = item,
            canMoveUp = canMove?.invoke(item, -1),
            canMoveDown = canMove?.invoke(item, 1),
            placement = config.displayedPlacement(item, choices),
            choices = choices,
            canChangePlacement = item.canLeaveBar,
            onMove = { delta -> onConfigChange(move(item, delta)) },
            onChoose = { placement -> onConfigChange(config.choose(item, placement, choices)) },
        )
    }
}

@Composable
private fun FooterItemRow(
    item: FooterItem,
    /** null のときは上下ボタンの場所を空けるだけにする（行の幅をそろえるため）。 */
    canMoveUp: Boolean?,
    canMoveDown: Boolean?,
    placement: FooterPlacement,
    choices: List<FooterPlacement>,
    canChangePlacement: Boolean,
    onMove: (Int) -> Unit,
    onChoose: (FooterPlacement) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(item.icon, contentDescription = null, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(8.dp))
        Text(
            text = item.label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        if (canMoveUp != null && canMoveDown != null) {
            IconButton(onClick = { onMove(-1) }, enabled = canMoveUp) {
                Icon(Icons.Default.KeyboardArrowUp, contentDescription = "${item.label}を上へ")
            }
            IconButton(onClick = { onMove(1) }, enabled = canMoveDown) {
                Icon(Icons.Default.KeyboardArrowDown, contentDescription = "${item.label}を下へ")
            }
        } else {
            Spacer(Modifier.width(MoveButtonsWidth))
        }
        PlacementPicker(
            label = item.label,
            placement = placement,
            choices = choices,
            enabled = canChangePlacement,
            onChoose = onChoose,
        )
    }
}

/** 置き場所を選ぶプルダウン。3択をボタン1つの切り替えで表すと、押したあとどこへ行くか分からないため一覧から選ぶ。 */
@Composable
private fun PlacementPicker(
    label: String,
    placement: FooterPlacement,
    choices: List<FooterPlacement>,
    enabled: Boolean,
    onChoose: (FooterPlacement) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        // フィードは動かせないが、行の幅を揃えるためにボタンの場所は空けておく。
        TextButton(
            onClick = { expanded = true },
            enabled = enabled,
            modifier = Modifier
                .width(FooterPlacementButtonWidth)
                .semantics {
                    contentDescription = "${label}の置き場所"
                    stateDescription = if (enabled) placement.label() else "常にフッター"
                },
        ) {
            Text(if (enabled) placement.label() else "固定", maxLines = 1)
            if (enabled) Icon(Icons.Default.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            choices.forEach { choice ->
                DropdownMenuItem(
                    text = {
                        Text(
                            choice.label(),
                            fontWeight = if (choice == placement) FontWeight.Medium else FontWeight.Normal,
                            color = if (choice == placement) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        )
                    },
                    onClick = {
                        expanded = false
                        onChoose(choice)
                    },
                )
            }
        }
    }
}

/** 「メニュー」と▼が縮まずに入る幅。 */
private val FooterPlacementButtonWidth = 120.dp

/** 上下ボタン2つ分（IconButton 48dp ×2 と、行の要素の間隔 4dp ×2）。ボタンを出さない行も右端の位置をそろえる。 */
private val MoveButtonsWidth = 104.dp
