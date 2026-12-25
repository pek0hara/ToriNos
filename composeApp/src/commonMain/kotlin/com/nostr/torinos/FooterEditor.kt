package com.nostr.torinos

/**
 * 設定の「画面の切り替え」に並べる行（docs/settings-pages-design.md）。見出しと項目を1列に並べ、
 * 項目をドラッグで1行ずつ動かす（[stepped]）。見出しをまたぐと隣のまとまりへ入る。
 */
internal sealed interface FooterEditorRow {
    data class Header(val placement: FooterPlacement) : FooterEditorRow

    /** [placement] は見せている置き場所。フッターを隠しているときは、フッターの項目も「メニュー」として出す。 */
    data class Item(val item: FooterItem, val placement: FooterPlacement) : FooterEditorRow

    /** まとまりが空のときに見出しの下に出す案内。動かした先が見えるようにする。 */
    data class Empty(val placement: FooterPlacement) : FooterEditorRow
}

/** 行を見分ける鍵。並びが変わっても同じ行は同じ鍵になる（Compose の key と、滑らせる量の計算に使う）。 */
internal val FooterEditorRow.key: String
    get() = when (this) {
        is FooterEditorRow.Header -> "header-$placement"
        is FooterEditorRow.Item -> item.storageId
        is FooterEditorRow.Empty -> "empty-$placement"
    }

/**
 * 並びが [before] から [after] に変わったとき、動いた行ごとに「前の位置 - 後の位置」の行数を返す。
 * 動いた行を前の位置からその差の分ずらして描き、0へ戻していくと、新しい位置へ滑って見える。
 */
internal fun rowShifts(before: List<FooterEditorRow>, after: List<FooterEditorRow>): Map<String, Int> {
    val beforeIndex = before.withIndex().associate { (index, row) -> row.key to index }
    return buildMap {
        after.forEachIndexed { index, row ->
            val old = beforeIndex[row.key] ?: return@forEachIndexed
            if (old != index) put(row.key, old - index)
        }
    }
}

/** 見出しの下の行のまとまり（[first]〜[last] は行の番号、両端を含む）。まとまりごとに角の丸い背景を敷く。 */
internal data class EditorGroup(val placement: FooterPlacement, val first: Int, val last: Int)

internal fun editorGroups(rows: List<FooterEditorRow>): List<EditorGroup> = buildList {
    rows.forEachIndexed { index, row ->
        if (row !is FooterEditorRow.Header) return@forEachIndexed
        val end = (index + 1 until rows.size).firstOrNull { rows[it] is FooterEditorRow.Header } ?: rows.size
        if (end > index + 1) add(EditorGroup(row.placement, first = index + 1, last = end - 1))
    }
}

internal fun FooterConfig.editorRows(showFooterBar: Boolean): List<FooterEditorRow> = buildList {
    fun zone(placement: FooterPlacement, items: List<FooterItem>) {
        add(FooterEditorRow.Header(placement))
        if (items.isEmpty()) add(FooterEditorRow.Empty(placement))
        items.forEach { add(FooterEditorRow.Item(it, placement)) }
    }
    if (showFooterBar) {
        zone(FooterPlacement.Bar, barItems)
        zone(FooterPlacement.Menu, menuItems)
    } else {
        zone(FooterPlacement.Menu, visibleItems)
    }
    zone(FooterPlacement.Hidden, hiddenItems)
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
            // 非表示の先頭から上へ: メニューの末尾（設定とプロフィールの前）に戻す。
            else -> setPlacement(item, FooterPlacement.Menu)
        }
    }
    val pinnedInMenu = !item.isTab && placement == FooterPlacement.Menu
    if (!showFooterBar) {
        // 表示中の項目の中は moveVisible（フッターに置く数を変えない）。メニューの設定とプロフィールは末尾に固定。
        val group = visibleItems.filterNot { !it.isTab && it in menu }
        val index = group.indexOf(item) + if (down) 1 else -1
        return when {
            !pinnedInMenu && index in group.indices -> moveVisible(item, delta)
            down -> placedAt(item, FooterPlacement.Hidden, 0)
            else -> this
        }
    }
    if (pinnedInMenu) {
        // メニューの中では動かないので、上へはフッターの末尾、下へは非表示の先頭へ移す。
        return if (down) {
            placedAt(item, FooterPlacement.Hidden, 0)
        } else {
            placedAt(item, FooterPlacement.Bar, barItems.size)
        }
    }
    val group = if (placement == FooterPlacement.Bar) barItems else menuItems.filter { it.isTab }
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
