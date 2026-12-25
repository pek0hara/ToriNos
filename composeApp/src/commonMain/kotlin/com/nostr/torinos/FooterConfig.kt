package com.nostr.torinos

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Today
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nostr.torinos.ui.service.ServiceTab

/**
 * フッター（横長画面ではナビゲーションレール）か、その右端の「メニュー」に並べる機能。
 * [storageId] は保存値に使うので変えない。
 */
internal enum class FooterItem(
    val storageId: String,
    val label: String,
    val icon: ImageVector,
    val serviceTab: ServiceTab? = null,
) {
    /** 保存値の互換のため [storageId] は旧名の home のまま。 */
    Feed("home", "フィード", Icons.Default.Public),
    Journal("journal", "ジャーナル", Icons.Default.Today),
    Articles("articles", ServiceTab.Articles.label, ServiceTab.Articles.icon, ServiceTab.Articles),
    Channels("channels", ServiceTab.Channels.label, ServiceTab.Channels.icon, ServiceTab.Channels),
    Status("status", ServiceTab.Status.label, ServiceTab.Status.icon, ServiceTab.Status),
    Emojis("emojis", ServiceTab.Emojis.label, ServiceTab.Emojis.icon, ServiceTab.Emojis),
    /** 既定はメニューの中。 */
    Chat("chat", ServiceTab.Chat.label, ServiceTab.Chat.icon, ServiceTab.Chat),
    /** 既定はメニューの中（docs/bookmark-design.md B8）。 */
    Bookmarks("bookmarks", ServiceTab.Bookmarks.label, ServiceTab.Bookmarks.icon, ServiceTab.Bookmarks),
    /** タブではなく、設定画面を重ねて開く。 */
    Settings("settings", "設定", Icons.Default.Settings),
    /** タブではなく、自分のプロフィールを重ねて開く。 */
    Profile("profile", "プロフィール", Icons.Default.AccountCircle),
    ;

    /** 画面を切り替えるタブか。タブではない設定とプロフィールは、メニューでは区切り線の下に、この順で末尾に固定する。 */
    val isTab: Boolean get() = this != Settings && this != Profile

    /**
     * フィードはメニューへ移せず、隠せない。URLから開いた画面や、最上位の Back の戻り先になるため。
     * 起動時の画面はフッターの並び順ではなく、前回最後に開いていたタブ（[FooterConfig.launchItem]）。
     */
    val canLeaveBar: Boolean get() = this != Feed

    /** この項目を選んだときのナビゲーションのルート。サービスのタブは "services" の中で切り替える。 */
    val route: String
        get() = when (this) {
            Feed -> "feed"
            Journal -> "journal"
            Settings -> "settings"
            Profile -> "myprofile"
            else -> "services"
        }

    companion object {
        fun fromStorageId(id: String): FooterItem? = entries.firstOrNull { it.storageId == id }
    }
}

/** 項目の置き場所。 */
internal enum class FooterPlacement { Bar, Menu, Hidden }

/**
 * フッター（フッターを隠しているときはヘッダーの≡）の一覧の中身。[trailingEntries]（メニューに入れた設定とプロフィール）は区切り線の下に並べる。
 */
internal data class FooterHeaderMenu(val entries: List<FooterItem>, val trailingEntries: List<FooterItem>) {
    /** フィードしか選べないときは切り替え先が無いので、ボタンを出さない。 */
    val isEmpty: Boolean get() = (entries + trailingEntries).all { it == FooterItem.Feed }
}

/**
 * フッターと「メニュー」に並べる項目とその順。端末単位の表示設定として保存する。
 * 項目はフッター・メニュー・非表示のどれか1つに入る。[order] の順で、[menu] に入るものはメニューに、[hidden] に入るものはどこにも出さず、
 * 残りはフッターに並ぶ。
 */
internal data class FooterConfig(
    val order: List<FooterItem>,
    val menu: Set<FooterItem>,
    val hidden: Set<FooterItem> = emptySet(),
) {
    /** フッターに並べる項目。「メニュー」はその右端に置く。 */
    val barItems: List<FooterItem> get() = order.filter { placementOf(it) == FooterPlacement.Bar }

    /** 「メニュー」に並べる項目。 */
    val menuItems: List<FooterItem> get() = order.filter { it in menu }

    /** どこにも出さない項目。画面そのものはリンクなど別の入口から開ける。 */
    val hiddenItems: List<FooterItem> get() = order.filter { it in hidden }

    /** 表示中の項目。フッターを隠しているときは、この順でヘッダーの≡の一覧と設定画面に並べる。 */
    val visibleItems: List<FooterItem> get() = barItems + menuItems

    /**
     * 起動時に開く項目。前回最後に開いていたタブ [lastOpened] を開き直す。記録が無いときはフィード。
     * 設定とプロフィールはタブではないので開かない。非表示のタブは、リンクから開いて最後にいただけなので開き直さない。
     */
    fun launchItem(lastOpened: FooterItem?): FooterItem =
        lastOpened?.takeIf { it.isTab && it !in hidden } ?: FooterItem.Feed

    /** サービス画面で切り替えられるタブ。非表示のタブもリンクから開けるので全部。 */
    val serviceTabs: List<ServiceTab> get() = order.mapNotNull { it.serviceTab }

    fun isInMenu(item: FooterItem): Boolean = item in menu

    fun isHidden(item: FooterItem): Boolean = item in hidden

    fun placementOf(item: FooterItem): FooterPlacement = when (item) {
        in menu -> FooterPlacement.Menu
        in hidden -> FooterPlacement.Hidden
        else -> FooterPlacement.Bar
    }

    /** [item] を [placement] へ移し、移した先の末尾に並べる。フィードはフッターから動かさない。 */
    fun setPlacement(item: FooterItem, placement: FooterPlacement): FooterConfig {
        if (placementOf(item) == placement) return this
        if (placement != FooterPlacement.Bar && !item.canLeaveBar) return this
        return of(
            order - item + item,
            if (placement == FooterPlacement.Menu) menu + item else menu - item,
            if (placement == FooterPlacement.Hidden) hidden + item else hidden - item,
        )
    }

    /**
     * [item] を [placement] のまとまりの [index] 番目（[item] 自身を除いて数える）に置く。範囲外の [index] は端に寄せる。
     * フィードはフッターから出さない。メニューの設定とプロフィールは [of] で末尾に戻る。
     */
    fun placedAt(item: FooterItem, placement: FooterPlacement, index: Int): FooterConfig {
        if (placement != FooterPlacement.Bar && !item.canLeaveBar) return this
        fun zone(p: FooterPlacement) = order.filter { it != item && placementOf(it) == p }.toMutableList()
        val zones = FooterPlacement.entries.associateWith(::zone)
        val target = zones.getValue(placement)
        target.add(index.coerceIn(0, target.size), item)
        return of(
            FooterPlacement.entries.flatMap(zones::getValue),
            if (placement == FooterPlacement.Menu) menu + item else menu - item,
            if (placement == FooterPlacement.Hidden) hidden + item else hidden - item,
        )
    }

    /**
     * [item] を、同じ置き場所の [delta] 方向の隣と入れ替える。端を越える移動は無視する。
     * メニューの設定とプロフィールは末尾に固定なので動かさず、ほかの項目もその後ろへは行かない。
     */
    fun move(item: FooterItem, delta: Int): FooterConfig {
        val group = when (placementOf(item)) {
            FooterPlacement.Bar -> barItems
            FooterPlacement.Menu -> menuItems.filter { it.isTab }
            FooterPlacement.Hidden -> hiddenItems
        }
        val neighbor = group.neighborOf(item, delta) ?: return this
        return of(order.swapped(item, neighbor), menu, hidden)
    }

    fun canMove(item: FooterItem, delta: Int): Boolean = move(item, delta) != this

    /**
     * フッターを隠しているときの並べ替え。表示中の項目（[visibleItems]）の中で隣と入れ替える。
     * フッターとメニューの境目をまたぐときは置き場所も入れ替え、≡の一覧の順を見たとおりに変えつつ、
     * フッターに置く項目の数（広い画面のレールの並び）は変えない。メニューの設定とプロフィールとは入れ替えない。
     */
    fun moveVisible(item: FooterItem, delta: Int): FooterConfig {
        if (item in hidden) return this
        val group = visibleItems.filterNot { !it.isTab && it in menu }
        val neighbor = group.neighborOf(item, delta) ?: return this
        if (placementOf(item) == placementOf(neighbor)) return move(item, delta)
        // 境目をまたぐ: 並びを入れ替え、置き場所も入れ替える。フィードはフッターから出さない。
        if (!item.canLeaveBar || !neighbor.canLeaveBar) return this
        val swappedMenu = if (item in menu) menu - item + neighbor else menu - neighbor + item
        return of(order.swapped(item, neighbor), swappedMenu, hidden)
    }

    fun canMoveVisible(item: FooterItem, delta: Int): Boolean = moveVisible(item, delta) != this

    /** フッターを隠しているときの≡の一覧。メニューに入れた設定とプロフィールだけ区切り線の下に分ける（今のメニューと同じ）。 */
    fun headerMenu(): FooterHeaderMenu {
        val trailing = menuItems.filterNot { it.isTab }
        return FooterHeaderMenu(visibleItems - trailing.toSet(), trailing)
    }

    fun serialize(): String =
        FormatPrefix + order.joinToString(",") { item ->
            when (placementOf(item)) {
                FooterPlacement.Bar -> item.storageId
                FooterPlacement.Menu -> "$MenuMarker${item.storageId}"
                FooterPlacement.Hidden -> "$HiddenMarker${item.storageId}"
            }
        }

    companion object {
        /** 今の保存形式の印。これが無い保存値は、メニューが無かった頃の形式（"!" が非表示）として読む。 */
        private const val FormatPrefix = "v2:"
        private const val MenuMarker = "~"
        /** 今の形式での非表示。旧形式（[FormatPrefix] の無い値）の "!" は非表示だったがメニューへ寄せて読む。 */
        private const val HiddenMarker = "!"
        private const val LegacyHiddenMarker = "!"

        /**
         * [order] をフッターの項目、メニューの項目、非表示の項目の順に並べ直す。同じ並びの設定が同じ値になるようにする。
         * 設定とプロフィールはタブではないので、メニューでは区切り線の下、末尾にこの順で置く。
         */
        private fun of(order: List<FooterItem>, menu: Set<FooterItem>, hidden: Set<FooterItem> = emptySet()): FooterConfig {
            val hiddenOnly = hidden - menu
            return FooterConfig(
                order.filterNot { it in menu || it in hiddenOnly } +
                    order.filter { it in menu }.sortedBy { if (it.isTab) -1 else it.ordinal } +
                    order.filter { it in hiddenOnly },
                menu,
                hiddenOnly,
            )
        }

        private val DefaultMenu =
            listOf(FooterItem.Chat, FooterItem.Articles, FooterItem.Emojis, FooterItem.Status, FooterItem.Bookmarks, FooterItem.Settings, FooterItem.Profile)

        val Default = FooterConfig(
            order = listOf(FooterItem.Feed, FooterItem.Journal, FooterItem.Channels) + DefaultMenu,
            menu = DefaultMenu.toSet(),
        )

        /**
         * 未知のIDと重複は無視する。保存値にない項目（後から追加した機能）は、既定の順で末尾に既定の側へ足す。
         * フィードは常にフッターに置く。
         */
        fun parse(stored: String?): FooterConfig {
            val value = stored.orEmpty()
            if (!value.startsWith(FormatPrefix)) return parseLegacy(value)
            val order = mutableListOf<FooterItem>()
            val menu = mutableSetOf<FooterItem>()
            val hidden = mutableSetOf<FooterItem>()
            value.removePrefix(FormatPrefix).split(',').forEach { token ->
                // 印は "~" と "!" のどちらが先でも読む。両方あれば非表示。
                val marks = token.takeWhile { it.toString() == MenuMarker || it.toString() == HiddenMarker }
                val item = FooterItem.fromStorageId(token.drop(marks.length).trim()) ?: return@forEach
                if (item in order) return@forEach
                order += item
                if (!item.canLeaveBar) return@forEach
                when {
                    HiddenMarker in marks -> hidden += item
                    MenuMarker in marks -> menu += item
                }
            }
            return withMissingItems(order, menu, hidden)
        }

        /**
         * メニューが無かった頃の保存値。チャット・記事・絵文字・ステータスは既定どおりメニューへ、
         * それ以外で隠していた項目もメニューへ入れる（隠すことはなくなったので、メニューから開けるようにする）。
         */
        private fun parseLegacy(value: String): FooterConfig {
            val order = mutableListOf<FooterItem>()
            val menu = mutableSetOf<FooterItem>()
            value.split(',').forEach { token ->
                val hidden = token.startsWith(LegacyHiddenMarker)
                val item = FooterItem.fromStorageId(token.removePrefix(LegacyHiddenMarker).trim()) ?: return@forEach
                if (item in order || item in DefaultMenu) return@forEach
                order += item
                if (hidden && item.canLeaveBar) menu += item
            }
            // メニューは既定の項目を先に、元は隠していた項目を後に並べる。
            val legacyHidden = order.filter { it in menu }
            order -= legacyHidden
            order += DefaultMenu + legacyHidden
            menu += DefaultMenu
            return withMissingItems(order, menu)
        }

        private fun withMissingItems(
            order: MutableList<FooterItem>,
            menu: MutableSet<FooterItem>,
            hidden: Set<FooterItem> = emptySet(),
        ): FooterConfig {
            Default.order.filterNot { it in order }.forEach { item ->
                order += item
                if (item in Default.menu) menu += item
            }
            return of(order, menu, hidden)
        }
    }
}

/** タブの最上位の画面が、フッターのどの項目か。タブに属さない画面（設定・詳細など）は null。 */
internal fun footerItemOf(route: String?, serviceTab: ServiceTab): FooterItem? = when (route) {
    "feed" -> FooterItem.Feed
    "journal" -> FooterItem.Journal
    "services" -> FooterItem.entries.firstOrNull { it.serviceTab == serviceTab }
    else -> null
}

/** [current] がページにないときは、最初のコンテンツに寄せる。 */
internal fun resolveServiceTab(current: ServiceTab, pages: List<ServiceTab>): ServiceTab? =
    current.takeIf { it in pages } ?: pages.firstOrNull()

private fun List<FooterItem>.neighborOf(item: FooterItem, delta: Int): FooterItem? {
    val index = indexOf(item)
    return if (index < 0) null else getOrNull(index + delta)
}

private fun List<FooterItem>.swapped(a: FooterItem, b: FooterItem): List<FooterItem> {
    val result = toMutableList()
    val i = indexOf(a)
    val j = indexOf(b)
    result[i] = b
    result[j] = a
    return result
}

internal data class FooterItemLayout(val itemWidth: Dp, val scrollable: Boolean)

/** これより狭くなるときは均等に詰めず、横スクロールにする。 */
internal val FooterItemMinWidth = 72.dp

/**
 * 全項目が [FooterItemMinWidth] 以上で入るなら均等に並べる。入らないときは、右端の項目が半分見える幅にして
 * 横にスライドできることを示す。
 */
internal fun footerItemLayout(maxWidth: Dp, itemCount: Int): FooterItemLayout {
    if (itemCount <= 1) return FooterItemLayout(maxWidth, scrollable = false)
    val evenWidth = maxWidth / itemCount
    if (evenWidth >= FooterItemMinWidth) return FooterItemLayout(evenWidth, scrollable = false)
    val fullyVisible = (maxWidth / FooterItemMinWidth).toInt().coerceAtLeast(2)
    return FooterItemLayout(maxWidth / (fullyVisible - 0.5f), scrollable = true)
}
