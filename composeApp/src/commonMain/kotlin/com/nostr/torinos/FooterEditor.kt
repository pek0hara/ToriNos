package com.nostr.torinos

/**
 * 設定の「画面の切り替え」に並べる行（docs/settings-pages-design.md）。見出しと項目を1列に並べ、
 * 項目をドラッグで1行ずつ動かす（[stepped]）。見出しをまたぐと隣のまとまりへ入る。
 */
internal sealed interface FooterEditorRow {
    data class Header(val placement: FooterPlacement) : FooterEditorRow

    /** [placement] は見せている置き場所。フッターを隠しているときは、フッターの項目も「メニュー」として出す。 */
    data class Item(val item: FooterItem, val placement: FooterPlacement) : FooterEditorRow
}

internal fun FooterConfig.editorRows(showFooterBar: Boolean): List<FooterEditorRow> = buildList {
    if (showFooterBar) {
        add(FooterEditorRow.Header(FooterPlacement.Bar))
        barItems.forEach { add(FooterEditorRow.Item(it, FooterPlacement.Bar)) }
        add(FooterEditorRow.Header(FooterPlacement.Menu))
        menuItems.forEach { add(FooterEditorRow.Item(it, FooterPlacement.Menu)) }
    } else {
        add(FooterEditorRow.Header(FooterPlacement.Menu))
        visibleItems.forEach { add(FooterEditorRow.Item(it, FooterPlacement.Menu)) }
    }
    add(FooterEditorRow.Header(FooterPlacement.Hidden))
    hiddenItems.forEach { add(FooterEditorRow.Item(it, FooterPlacement.Hidden)) }
}

internal fun List<FooterEditorRow>.indexOfItem(item: FooterItem): Int =
    indexOfFirst { it is FooterEditorRow.Item && it.item == item }

/**
 * [item] を1行上（[delta] < 0）か下（[delta] > 0）へ動かす。動かせないときは同じ値を返す。
 * まとまりの端を越えると隣のまとまりへ入る（下へ越えたら先頭、上へ越えたら末尾）。
 */
internal fun FooterConfig.stepped(item: FooterItem, delta: Int, showFooterBar: Boolean): FooterConfig {
    val down = delta > 0
    val placement = placementOf(item)
    if (placement == FooterPlacement.Hidden) {
        val index = hiddenItems.indexOf(item) + if (down) 1 else -1
        return when {
            index in hiddenItems.indices -> placedAt(item, FooterPlacement.Hidden, index)
            down -> this
            // 非表示の先頭から上へ: メニューの末尾（設定の前）に戻す。
            else -> setPlacement(item, FooterPlacement.Menu)
        }
    }
    val settingsInMenu = item == FooterItem.Settings && placement == FooterPlacement.Menu
    if (!showFooterBar) {
        // 表示中の項目の中は moveVisible（フッターに置く数を変えない）。メニューの設定は末尾に固定。
        val group = visibleItems.filterNot { it == FooterItem.Settings && it in menu }
        val index = group.indexOf(item) + if (down) 1 else -1
        return when {
            !settingsInMenu && index in group.indices -> moveVisible(item, delta)
            down -> placedAt(item, FooterPlacement.Hidden, 0)
            else -> this
        }
    }
    if (settingsInMenu) {
        // メニューの中では動かないので、上へはフッターの末尾、下へは非表示の先頭へ移す。
        return if (down) {
            placedAt(item, FooterPlacement.Hidden, 0)
        } else {
            placedAt(item, FooterPlacement.Bar, barItems.size)
        }
    }
    val group = if (placement == FooterPlacement.Bar) barItems else menuItems - FooterItem.Settings
    val index = group.indexOf(item) + if (down) 1 else -1
    if (index in group.indices) return placedAt(item, placement, index)
    return when {
        placement == FooterPlacement.Bar && down -> placedAt(item, FooterPlacement.Menu, 0)
        placement == FooterPlacement.Bar -> this
        down -> placedAt(item, FooterPlacement.Hidden, 0)
        else -> placedAt(item, FooterPlacement.Bar, barItems.size)
    }
}

/** 目のアイコン。表示中なら非表示へ、非表示ならメニューの末尾へ戻す。フィードは変わらない。 */
internal fun FooterConfig.toggleHidden(item: FooterItem): FooterConfig =
    if (isHidden(item)) setPlacement(item, FooterPlacement.Menu) else setPlacement(item, FooterPlacement.Hidden)
