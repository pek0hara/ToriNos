package com.nostr.torinos

import com.nostr.torinos.FooterItem.Articles
import com.nostr.torinos.FooterItem.Bookmarks
import com.nostr.torinos.FooterItem.Channels
import com.nostr.torinos.FooterItem.Chat
import com.nostr.torinos.FooterItem.Emojis
import com.nostr.torinos.FooterItem.Feed
import com.nostr.torinos.FooterItem.Journal
import com.nostr.torinos.FooterItem.Settings
import com.nostr.torinos.FooterItem.Status
import kotlin.test.Test
import kotlin.test.assertEquals

/** docs/settings-pages-design.md の「画面の切り替えの並べ替え」。 */
class FooterEditorTest {
    private val default = FooterConfig.Default

    private fun FooterConfig.zones() = Triple(barItems, menuItems, hiddenItems)

    // ---- フッターを表示しているとき ----

    @Test
    fun stepSwapsWithTheNeighborInTheSameZone() {
        val down = default.stepped(Journal, 1, showFooterBar = true)
        assertEquals(listOf(Feed, Chat, Journal), down.barItems)
        assertEquals(default, down.stepped(Journal, -1, showFooterBar = true))

        val menu = default.stepped(Articles, -1, showFooterBar = true)
        assertEquals(listOf(Articles, Channels, Emojis, Status, Bookmarks, Settings), menu.menuItems)
    }

    @Test
    fun stepPastTheEndOfTheBarEntersTheTopOfTheMenu() {
        val config = default.stepped(Chat, 1, showFooterBar = true)
        assertEquals(listOf(Feed, Journal), config.barItems)
        assertEquals(listOf(Chat, Channels, Articles, Emojis, Status, Bookmarks, Settings), config.menuItems)

        assertEquals(default, config.stepped(Chat, -1, showFooterBar = true))
    }

    @Test
    fun stepPastTheTopOfTheMenuEntersTheEndOfTheBar() {
        val config = default.stepped(Channels, -1, showFooterBar = true)
        assertEquals(listOf(Feed, Journal, Chat, Channels), config.barItems)
        assertEquals(listOf(Articles, Emojis, Status, Bookmarks, Settings), config.menuItems)
    }

    @Test
    fun stepPastTheEndOfTheMenuHidesAndBackRestoresBeforeSettings() {
        val hidden = default.stepped(Bookmarks, 1, showFooterBar = true)
        assertEquals(listOf(Channels, Articles, Emojis, Status, Settings), hidden.menuItems)
        assertEquals(listOf(Bookmarks), hidden.hiddenItems)

        assertEquals(default, hidden.stepped(Bookmarks, -1, showFooterBar = true))
    }

    @Test
    fun stepIntoTheHiddenZoneGoesToItsTop() {
        val config = default
            .setPlacement(Status, FooterPlacement.Hidden)
            .stepped(Bookmarks, 1, showFooterBar = true)
        assertEquals(listOf(Bookmarks, Status), config.hiddenItems)
    }

    @Test
    fun feedNeverLeavesTheBar() {
        assertEquals(default, default.stepped(Feed, -1, showFooterBar = true))
        val last = default.stepped(Feed, 1, showFooterBar = true).stepped(Feed, 1, showFooterBar = true)
        assertEquals(listOf(Journal, Chat, Feed), last.barItems)
        assertEquals(last, last.stepped(Feed, 1, showFooterBar = true))
    }

    @Test
    fun settingsInTheMenuJumpsToTheBarOrToHidden() {
        val up = default.stepped(Settings, -1, showFooterBar = true)
        assertEquals(listOf(Feed, Journal, Chat, Settings), up.barItems)
        assertEquals(listOf(Channels, Articles, Emojis, Status, Bookmarks), up.menuItems)

        val down = default.stepped(Settings, 1, showFooterBar = true)
        assertEquals(listOf(Settings), down.hiddenItems)
        assertEquals(listOf(Channels, Articles, Emojis, Status, Bookmarks), down.menuItems)
    }

    @Test
    fun otherItemsDoNotPassSettingsAtTheEndOfTheMenu() {
        // ブックマークの下は設定。設定とは入れ替えず、まとまりを越えて非表示へ入る。
        val config = default.stepped(Bookmarks, 1, showFooterBar = true)
        assertEquals(FooterPlacement.Hidden, config.placementOf(Bookmarks))
    }

    @Test
    fun lastHiddenItemStaysAtTheBottom() {
        val config = default.setPlacement(Status, FooterPlacement.Hidden)
        assertEquals(config, config.stepped(Status, 1, showFooterBar = true))
    }

    // ---- フッターを隠しているとき ----

    @Test
    fun withoutTheBarStepInsideTheVisibleItemsIsMoveVisible() {
        assertEquals(default.moveVisible(Chat, 1), default.stepped(Chat, 1, showFooterBar = false))
        assertEquals(default.moveVisible(Journal, -1), default.stepped(Journal, -1, showFooterBar = false))
        assertEquals(default.barItems.size, default.stepped(Chat, 1, showFooterBar = false).barItems.size)
    }

    @Test
    fun withoutTheBarStepPastTheLastVisibleItemHides() {
        val hidden = default.stepped(Bookmarks, 1, showFooterBar = false)
        assertEquals(listOf(Bookmarks), hidden.hiddenItems)

        val back = hidden.stepped(Bookmarks, -1, showFooterBar = false)
        assertEquals(FooterPlacement.Menu, back.placementOf(Bookmarks))
        assertEquals(Bookmarks, back.menuItems.dropLast(1).last())
    }

    @Test
    fun withoutTheBarSettingsOnlyMovesDownToHidden() {
        assertEquals(default, default.stepped(Settings, -1, showFooterBar = false))
        assertEquals(listOf(Settings), default.stepped(Settings, 1, showFooterBar = false).hiddenItems)
    }

    // ---- 目のアイコン ----

    @Test
    fun toggleHiddenHidesAndRestoresToTheMenu() {
        val hidden = default.toggleHidden(Journal)
        assertEquals(listOf(Feed, Chat), hidden.barItems)
        assertEquals(listOf(Journal), hidden.hiddenItems)

        val back = hidden.toggleHidden(Journal)
        assertEquals(FooterPlacement.Menu, back.placementOf(Journal))
        assertEquals(listOf(Journal, Settings), back.menuItems.takeLast(2))
    }

    @Test
    fun toggleHiddenNeverHidesFeed() {
        assertEquals(default, default.toggleHidden(Feed))
    }

    // ---- 行の並び ----

    @Test
    fun editorRowsWithTheBarHaveThreeZones() {
        val config = default.setPlacement(Status, FooterPlacement.Hidden)
        assertEquals(
            listOf(
                FooterEditorRow.Header(FooterPlacement.Bar),
                FooterEditorRow.Item(Feed, FooterPlacement.Bar),
                FooterEditorRow.Item(Journal, FooterPlacement.Bar),
                FooterEditorRow.Item(Chat, FooterPlacement.Bar),
                FooterEditorRow.Header(FooterPlacement.Menu),
                FooterEditorRow.Item(Channels, FooterPlacement.Menu),
                FooterEditorRow.Item(Articles, FooterPlacement.Menu),
                FooterEditorRow.Item(Emojis, FooterPlacement.Menu),
                FooterEditorRow.Item(Bookmarks, FooterPlacement.Menu),
                FooterEditorRow.Item(Settings, FooterPlacement.Menu),
                FooterEditorRow.Header(FooterPlacement.Hidden),
                FooterEditorRow.Item(Status, FooterPlacement.Hidden),
            ),
            config.editorRows(showFooterBar = true),
        )
    }

    @Test
    fun editorRowsWithoutTheBarShowVisibleItemsAsTheMenu() {
        val rows = default.editorRows(showFooterBar = false)
        assertEquals(FooterEditorRow.Header(FooterPlacement.Menu), rows.first())
        assertEquals(
            default.visibleItems.map { FooterEditorRow.Item(it, FooterPlacement.Menu) },
            rows.drop(1).dropLast(1),
        )
        assertEquals(FooterEditorRow.Header(FooterPlacement.Hidden), rows.last())
    }

    @Test
    fun eachStepMovesTheRowByItsDistanceInTheEditor() {
        // ドラッグの残りの量を、行の位置の変化から出す。見出しをまたいでも1行分。
        val before = default.editorRows(showFooterBar = true)
        val after = default.stepped(Chat, 1, showFooterBar = true).editorRows(showFooterBar = true)
        assertEquals(1, after.indexOfItem(Chat) - before.indexOfItem(Chat))
    }
}
