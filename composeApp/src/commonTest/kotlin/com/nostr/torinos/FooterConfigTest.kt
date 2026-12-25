package com.nostr.torinos

import androidx.compose.ui.unit.dp
import com.nostr.torinos.ui.service.ServiceTab
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** フッターとメニューの間で移す（置き場所の指定は [FooterConfig.setPlacement]）。 */
private fun FooterConfig.togglePlacement(item: FooterItem): FooterConfig =
    setPlacement(item, if (isInMenu(item)) FooterPlacement.Bar else FooterPlacement.Menu)

class FooterConfigTest {
    private val defaultBar = listOf(FooterItem.Feed, FooterItem.Journal, FooterItem.Channels)
    private val defaultMenu =
        listOf(FooterItem.Chat, FooterItem.Articles, FooterItem.Emojis, FooterItem.Status, FooterItem.Bookmarks, FooterItem.Settings, FooterItem.Profile)

    /** 設定とプロフィールはメニューの末尾に固定なので、メニューへ足した項目は設定の手前に入る。 */
    private fun defaultMenuPlus(vararg items: FooterItem) = defaultMenu.dropLast(2) + items + FooterItem.Settings + FooterItem.Profile

    /** docs/bookmark-design.md B8：保存値にブックマークが無い人には、メニューの末尾（設定の手前）に足す。 */
    @Test
    fun bookmarksIsAddedToTheMenuBeforeSettings() {
        val config = FooterConfig.parse("v2:home,journal,channels,~chat,~articles,~emojis,~status,~settings")
        assertEquals(FooterItem.Bookmarks, config.menuItems.dropLast(2).last())
        assertEquals(listOf(FooterItem.Settings, FooterItem.Profile), config.menuItems.takeLast(2))
        assertTrue(ServiceTab.Bookmarks in config.serviceTabs)
    }

    @Test
    fun defaultPutsFeedJournalChannelsInTheBarAndTheRestInTheMenu() {
        assertEquals(defaultBar, FooterConfig.Default.barItems)
        assertEquals(defaultMenu, FooterConfig.Default.menuItems)
    }

    @Test
    fun togglePlacementMovesItemToTheEndOfTheOtherSide() {
        val config = FooterConfig.Default.togglePlacement(FooterItem.Journal)
        assertEquals(listOf(FooterItem.Feed, FooterItem.Channels), config.barItems)
        assertEquals(defaultMenuPlus(FooterItem.Journal), config.menuItems)

        val back = config.togglePlacement(FooterItem.Articles)
        assertEquals(listOf(FooterItem.Feed, FooterItem.Channels, FooterItem.Articles), back.barItems)
        assertEquals(
            listOf(FooterItem.Chat, FooterItem.Emojis, FooterItem.Status, FooterItem.Bookmarks, FooterItem.Journal, FooterItem.Settings, FooterItem.Profile),
            back.menuItems,
        )
    }

    @Test
    fun feedStaysInTheBar() {
        assertFalse(FooterItem.Feed.canLeaveBar)
        assertEquals(FooterConfig.Default, FooterConfig.Default.togglePlacement(FooterItem.Feed))
        assertEquals(listOf(FooterItem.Feed), FooterConfig.parse("v2:~home,~journal").barItems.take(1))
        assertFalse(FooterConfig.parse("v2:~home").isInMenu(FooterItem.Feed))
    }

    @Test
    fun moveSwapsWithinTheSameSideAndStopsAtEnds() {
        val bar = FooterConfig.Default.move(FooterItem.Channels, -1)
        assertEquals(listOf(FooterItem.Feed, FooterItem.Channels, FooterItem.Journal), bar.barItems)
        assertEquals(defaultMenu, bar.menuItems)
        assertEquals(FooterConfig.Default, bar.move(FooterItem.Channels, 1))

        val menu = FooterConfig.Default.move(FooterItem.Chat, 1)
        assertEquals(
            listOf(FooterItem.Articles, FooterItem.Chat, FooterItem.Emojis, FooterItem.Status, FooterItem.Bookmarks, FooterItem.Settings, FooterItem.Profile),
            menu.menuItems,
        )
        assertEquals(defaultBar, menu.barItems)

        assertEquals(FooterConfig.Default, FooterConfig.Default.move(FooterItem.Feed, -1))
        assertEquals(FooterConfig.Default, FooterConfig.Default.move(FooterItem.Channels, 1))
        assertEquals(FooterConfig.Default, FooterConfig.Default.move(FooterItem.Chat, -1))
        assertEquals(FooterConfig.Default, FooterConfig.Default.move(FooterItem.Settings, 1))
    }

    @Test
    fun settingsStaysLastInTheMenu() {
        // 並べ替えでは動かず、隣の項目も設定の後ろへは行かない。
        assertEquals(FooterConfig.Default, FooterConfig.Default.move(FooterItem.Settings, -1))
        assertEquals(FooterConfig.Default, FooterConfig.Default.move(FooterItem.Bookmarks, 1))
        assertFalse(FooterConfig.Default.canMove(FooterItem.Settings, -1))
        assertFalse(FooterConfig.Default.canMove(FooterItem.Bookmarks, 1))
        assertTrue(FooterConfig.Default.canMove(FooterItem.Bookmarks, -1))
        // 保存値で途中にあっても末尾に置き直す。
        assertEquals(
            listOf(FooterItem.Chat, FooterItem.Articles, FooterItem.Emojis, FooterItem.Status, FooterItem.Bookmarks, FooterItem.Settings, FooterItem.Profile),
            FooterConfig.parse("v2:home,journal,channels,~settings,~chat,~articles,~emojis,~status,~bookmarks").menuItems,
        )
    }

    @Test
    fun profileIsAddedBelowSettingsForStoredConfigsAndIsNotALaunchTab() {
        val config = FooterConfig.parse("v2:home,journal,channels,~chat,~articles,~emojis,~status,~bookmarks,~settings")
        assertEquals(FooterConfig.Default, config)
        assertEquals(FooterItem.Profile, config.menuItems.last())
        // 保存値で設定より前にあっても、設定の下に置き直す。
        assertEquals(FooterItem.Profile, FooterConfig.parse("v2:home,~profile,~settings").menuItems.last())
        assertEquals(FooterConfig.Default, FooterConfig.Default.move(FooterItem.Profile, -1))
        assertEquals(FooterItem.Feed, FooterConfig.Default.launchItem(FooterItem.Profile))
    }

    @Test
    fun settingsMovedToTheBarCanBeReordered() {
        val config = FooterConfig.Default.togglePlacement(FooterItem.Settings)
        assertEquals(defaultBar + FooterItem.Settings, config.barItems)

        val moved = config.move(FooterItem.Settings, -1)
        assertEquals(listOf(FooterItem.Feed, FooterItem.Journal, FooterItem.Settings, FooterItem.Channels), moved.barItems)
    }

    @Test
    fun serializeRoundTripsOrderAndPlacement() {
        val config = FooterConfig.Default
            .togglePlacement(FooterItem.Channels)
            .togglePlacement(FooterItem.Articles)
            .move(FooterItem.Articles, -1)
        val stored = config.serialize()

        assertEquals("v2:home,articles,journal,~chat,~emojis,~status,~bookmarks,~channels,~settings,~profile", stored)
        assertEquals(config, FooterConfig.parse(stored))
    }

    @Test
    fun parseFallsBackToDefaultForMissingOrBrokenValue() {
        assertEquals(FooterConfig.Default, FooterConfig.parse(null))
        assertEquals(FooterConfig.Default, FooterConfig.parse(""))
        assertEquals(FooterConfig.Default, FooterConfig.parse(",,!,unknown"))
        assertEquals(FooterConfig.Default, FooterConfig.parse("v2:,,~,unknown"))
    }

    @Test
    fun parseIgnoresUnknownAndDuplicateIdsAndAppendsMissingItemsOnTheirDefaultSide() {
        val config = FooterConfig.parse("v2:~channels,unknown,emojis,~channels,home")

        assertEquals(listOf(FooterItem.Emojis, FooterItem.Feed, FooterItem.Journal), config.barItems)
        assertEquals(
            listOf(FooterItem.Channels, FooterItem.Chat, FooterItem.Articles, FooterItem.Status, FooterItem.Bookmarks, FooterItem.Settings, FooterItem.Profile),
            config.menuItems,
        )
    }

    @Test
    fun legacyValuePutsServicesAndHiddenItemsInTheMenu() {
        // メニューが無かった頃の保存値。「!」は非表示。隠していた項目もメニューから開けるようにする。
        val config = FooterConfig.parse("channels,home,!journal,articles,chat,!status,!emojis")

        assertEquals(listOf(FooterItem.Channels, FooterItem.Feed), config.barItems)
        assertEquals(defaultMenuPlus(FooterItem.Journal), config.menuItems)
    }

    @Test
    fun legacyValueWithoutChannelsKeepsChannelsInTheBar() {
        val config = FooterConfig.parse("home,journal,articles,chat,!status,!emojis")

        assertEquals(defaultBar, config.barItems)
        assertEquals(defaultMenu, config.menuItems)
    }

    @Test
    fun everythingButFeedCanLeaveTheMenuEmpty() {
        val config = defaultMenu.fold(FooterConfig.Default) { acc, item -> acc.togglePlacement(item) }

        assertEquals(emptyList(), config.menuItems)
        assertEquals(defaultBar + defaultMenu, config.barItems)
        assertEquals(config, FooterConfig.parse(config.serialize()))
    }

    @Test
    fun settingsIsNeverTheLaunchScreen() {
        assertEquals(FooterItem.Feed, FooterConfig.Default.launchItem(FooterItem.Settings))
        assertNull(footerItemOf("settings", ServiceTab.Channels))
    }

    @Test
    fun legacyFeedIsNeverHidden() {
        assertFalse(FooterConfig.parse("!home,journal").isInMenu(FooterItem.Feed))
    }

    @Test
    fun servicePagesIncludeBothSides() {
        val config = FooterConfig.Default.togglePlacement(FooterItem.Channels)

        assertEquals(
            listOf(ServiceTab.Chat, ServiceTab.Articles, ServiceTab.Emojis, ServiceTab.Status, ServiceTab.Bookmarks, ServiceTab.Channels),
            config.serviceTabs,
        )
    }

    @Test
    fun resolveServiceTabKeepsVisibleTabAndFallsBackToFirstVisible() {
        val pages = listOf(ServiceTab.Status, ServiceTab.Emojis)

        assertEquals(ServiceTab.Emojis, resolveServiceTab(ServiceTab.Emojis, pages))
        assertEquals(ServiceTab.Status, resolveServiceTab(ServiceTab.Chat, pages))
        assertNull(resolveServiceTab(ServiceTab.Chat, emptyList()))
    }

    @Test
    fun itemsShareWidthEquallyWhenTheyFit() {
        val layout = footerItemLayout(maxWidth = 480.dp, itemCount = 6)

        assertEquals(80.dp, layout.itemWidth)
        assertFalse(layout.scrollable)
    }

    @Test
    fun overflowingItemsLeaveHalfOfTheNextItemVisible() {
        val narrow = footerItemLayout(maxWidth = 360.dp, itemCount = 6)
        assertEquals(80.dp, narrow.itemWidth)
        assertTrue(narrow.scrollable)

        val iphone = footerItemLayout(maxWidth = 390.dp, itemCount = 6)
        assertEquals(390f / 4.5f, iphone.itemWidth.value, absoluteTolerance = 0.01f)
        assertTrue(iphone.scrollable)
    }

    @Test
    fun veryNarrowBarStillShowsMoreThanOneItem() {
        val layout = footerItemLayout(maxWidth = 100.dp, itemCount = 6)

        assertEquals(100f / 1.5f, layout.itemWidth.value, absoluteTolerance = 0.01f)
        assertTrue(layout.scrollable)
    }

    @Test
    fun singleOrNoItemFillsTheBar() {
        assertEquals(360.dp, footerItemLayout(maxWidth = 360.dp, itemCount = 1).itemWidth)
        assertFalse(footerItemLayout(maxWidth = 360.dp, itemCount = 0).scrollable)
    }

    @Test
    fun feedKeepsTheStoredIdOfFormerHome() {
        // 旧名「ホーム」の保存値をそのまま読めるようにする。
        assertEquals(FooterItem.Feed, FooterItem.fromStorageId("home"))
        assertEquals("フィード", FooterItem.Feed.label)
    }

    @Test
    fun launchItemIsTheLastOpenedTab() {
        assertEquals(FooterItem.Chat, FooterConfig.Default.launchItem(FooterItem.Chat))
        assertEquals(FooterItem.Journal, FooterConfig.Default.launchItem(FooterItem.Journal))
        // メニューへ移したタブも開き直す。
        assertEquals(FooterItem.Channels, FooterConfig.Default.togglePlacement(FooterItem.Channels).launchItem(FooterItem.Channels))
    }

    @Test
    fun launchItemFallsBackToFeed() {
        assertEquals(FooterItem.Feed, FooterConfig.parse("v2:channels,journal,home").launchItem(null))
    }

    @Test
    fun footerItemOfTopLevelScreens() {
        assertEquals(FooterItem.Feed, footerItemOf("feed", ServiceTab.Channels))
        assertEquals(FooterItem.Journal, footerItemOf("journal", ServiceTab.Channels))
        assertEquals(FooterItem.Channels, footerItemOf("services", ServiceTab.Channels))
        assertEquals(FooterItem.Articles, footerItemOf("services", ServiceTab.Articles))
        // タブに属さない画面（設定・詳細など）は記録しない。
        assertNull(footerItemOf("settings", ServiceTab.Channels))
        assertNull(footerItemOf(null, ServiceTab.Channels))
    }

    @Test
    fun routeOfEachItem() {
        assertEquals("feed", FooterItem.Feed.route)
        assertEquals("journal", FooterItem.Journal.route)
        assertEquals("services", FooterItem.Channels.route)
    }

    // ---- 非表示 ----

    @Test
    fun setPlacementHidesAndRestoresToTheEndOfTheChosenSide() {
        val hidden = FooterConfig.Default.setPlacement(FooterItem.Journal, FooterPlacement.Hidden)
        assertEquals(listOf(FooterItem.Feed, FooterItem.Channels), hidden.barItems)
        assertEquals(defaultMenu, hidden.menuItems)
        assertEquals(listOf(FooterItem.Journal), hidden.hiddenItems)
        assertTrue(hidden.isHidden(FooterItem.Journal))
        assertFalse(hidden.isInMenu(FooterItem.Journal))
        assertEquals(FooterPlacement.Hidden, hidden.placementOf(FooterItem.Journal))

        val toMenu = hidden.setPlacement(FooterItem.Journal, FooterPlacement.Menu)
        assertEquals(defaultMenuPlus(FooterItem.Journal), toMenu.menuItems)
        assertEquals(emptyList(), toMenu.hiddenItems)

        val toBar = hidden.setPlacement(FooterItem.Journal, FooterPlacement.Bar)
        assertEquals(listOf(FooterItem.Feed, FooterItem.Channels, FooterItem.Journal), toBar.barItems)
    }

    @Test
    fun hiddenItemsAreOrderedAfterTheMenuInTheOrderTheyWereHidden() {
        val config = FooterConfig.Default
            .setPlacement(FooterItem.Status, FooterPlacement.Hidden)
            .setPlacement(FooterItem.Channels, FooterPlacement.Hidden)

        assertEquals(listOf(FooterItem.Status, FooterItem.Channels), config.hiddenItems)
        assertEquals(config.barItems + config.menuItems + config.hiddenItems, config.order)
    }

    @Test
    fun feedCannotBeHiddenButSettingsCan() {
        assertEquals(FooterConfig.Default, FooterConfig.Default.setPlacement(FooterItem.Feed, FooterPlacement.Hidden))
        assertEquals(FooterConfig.Default, FooterConfig.Default.setPlacement(FooterItem.Feed, FooterPlacement.Menu))

        val config = FooterConfig.Default.setPlacement(FooterItem.Settings, FooterPlacement.Hidden)
        assertEquals(defaultMenu - FooterItem.Settings, config.menuItems)
        assertEquals(listOf(FooterItem.Settings), config.hiddenItems)
    }

    @Test
    fun settingIsTheSamePlacementAgainDoesNothing() {
        assertEquals(FooterConfig.Default, FooterConfig.Default.setPlacement(FooterItem.Journal, FooterPlacement.Bar))
        assertEquals(FooterConfig.Default, FooterConfig.Default.setPlacement(FooterItem.Chat, FooterPlacement.Menu))
    }

    @Test
    fun moveDoesNotCrossIntoOrOutOfHidden() {
        val config = FooterConfig.Default
            .setPlacement(FooterItem.Status, FooterPlacement.Hidden)
            .setPlacement(FooterItem.Emojis, FooterPlacement.Hidden)

        // メニュー末尾（設定の手前）のブックマークは、後ろの非表示とは入れ替わらない。
        assertEquals(config, config.move(FooterItem.Bookmarks, 1))
        val swapped = config.move(FooterItem.Status, 1)
        assertEquals(listOf(FooterItem.Emojis, FooterItem.Status), swapped.hiddenItems)
        assertEquals(config.menuItems, swapped.menuItems)
    }

    @Test
    fun serializeRoundTripsHiddenItems() {
        val config = FooterConfig.Default
            .setPlacement(FooterItem.Status, FooterPlacement.Hidden)
            .setPlacement(FooterItem.Journal, FooterPlacement.Hidden)
        val stored = config.serialize()

        assertEquals("v2:home,channels,~chat,~articles,~emojis,~bookmarks,~settings,~profile,!status,!journal", stored)
        assertEquals(config, FooterConfig.parse(stored))
    }

    @Test
    fun parseReadsBothMarkersAsHiddenAndNeverHidesFeed() {
        val config = FooterConfig.parse("v2:!home,journal,~!channels,!~status")

        assertEquals(FooterItem.Feed, config.barItems.first())
        assertFalse(config.isHidden(FooterItem.Feed))
        assertTrue(config.isHidden(FooterItem.Channels))
        assertTrue(config.isHidden(FooterItem.Status))
        assertFalse(config.isInMenu(FooterItem.Channels))
    }

    @Test
    fun legacyHiddenMarkerStillMeansMenu() {
        val config = FooterConfig.parse("home,!journal")

        assertEquals(emptyList(), config.hiddenItems)
        assertTrue(config.isInMenu(FooterItem.Journal))
    }

    @Test
    fun hiddenServiceTabsCanStillBeOpenedFromLinks() {
        val config = FooterConfig.Default.setPlacement(FooterItem.Channels, FooterPlacement.Hidden)

        assertTrue(ServiceTab.Channels in config.serviceTabs)
    }

    @Test
    fun hiddenLastTabIsNotReopenedAtLaunch() {
        val config = FooterConfig.Default.setPlacement(FooterItem.Channels, FooterPlacement.Hidden)

        assertEquals(FooterItem.Feed, config.launchItem(FooterItem.Channels))
        assertEquals(FooterItem.Journal, config.launchItem(FooterItem.Journal))
    }

    // ---- フッターを隠しているとき ----

    @Test
    fun visibleItemsAreBarThenMenu() {
        val config = FooterConfig.Default.setPlacement(FooterItem.Status, FooterPlacement.Hidden)

        assertEquals(
            listOf(
                FooterItem.Feed, FooterItem.Journal, FooterItem.Channels,
                FooterItem.Chat, FooterItem.Articles, FooterItem.Emojis, FooterItem.Bookmarks, FooterItem.Settings, FooterItem.Profile,
            ),
            config.visibleItems,
        )
    }

    @Test
    fun moveVisibleWithinOneSideIsTheSameAsMove() {
        assertEquals(FooterConfig.Default.move(FooterItem.Channels, -1), FooterConfig.Default.moveVisible(FooterItem.Channels, -1))
        assertEquals(FooterConfig.Default.move(FooterItem.Articles, 1), FooterConfig.Default.moveVisible(FooterItem.Articles, 1))
    }

    @Test
    fun moveVisibleAcrossTheBoundarySwapsPlacementsAndKeepsTheBarSize() {
        // フッター末尾のチャンネルとメニュー先頭のチャット。
        val down = FooterConfig.Default.moveVisible(FooterItem.Channels, 1)
        assertEquals(listOf(FooterItem.Feed, FooterItem.Journal, FooterItem.Chat), down.barItems)
        assertEquals(
            listOf(FooterItem.Channels, FooterItem.Articles, FooterItem.Emojis, FooterItem.Status, FooterItem.Bookmarks, FooterItem.Settings, FooterItem.Profile),
            down.menuItems,
        )

        val up = FooterConfig.Default.moveVisible(FooterItem.Chat, -1)
        assertEquals(down, up)
        assertEquals(FooterConfig.Default, down.moveVisible(FooterItem.Channels, -1))
    }

    @Test
    fun moveVisibleKeepsSettingsLastAndIgnoresEndsAndHidden() {
        assertEquals(FooterConfig.Default, FooterConfig.Default.moveVisible(FooterItem.Settings, -1))
        assertEquals(FooterConfig.Default, FooterConfig.Default.moveVisible(FooterItem.Bookmarks, 1))
        assertEquals(FooterConfig.Default, FooterConfig.Default.moveVisible(FooterItem.Feed, -1))
        assertFalse(FooterConfig.Default.canMoveVisible(FooterItem.Feed, -1))
        assertTrue(FooterConfig.Default.canMoveVisible(FooterItem.Channels, 1))

        val hidden = FooterConfig.Default.setPlacement(FooterItem.Status, FooterPlacement.Hidden)
        assertEquals(hidden, hidden.moveVisible(FooterItem.Status, -1))
    }

    @Test
    fun moveVisibleWhenTheMenuIsEmptyMovesInTheBar() {
        val config = defaultMenu.fold(FooterConfig.Default) { acc, item -> acc.togglePlacement(item) }

        assertEquals(config.move(FooterItem.Settings, -1), config.moveVisible(FooterItem.Settings, -1))
    }

    @Test
    fun headerMenuListsVisibleItemsWithSettingsSeparated() {
        val config = FooterConfig.Default.setPlacement(FooterItem.Emojis, FooterPlacement.Hidden)
        val menu = config.headerMenu()

        assertEquals(
            listOf(FooterItem.Feed, FooterItem.Journal, FooterItem.Channels, FooterItem.Chat, FooterItem.Articles, FooterItem.Status, FooterItem.Bookmarks),
            menu.entries,
        )
        assertEquals(listOf(FooterItem.Settings, FooterItem.Profile), menu.trailingEntries)
    }

    @Test
    fun headerMenuKeepsSettingsInPlaceWhenItIsInTheBar() {
        // フッター側へ移した設定は、一覧でもその位置に並べる（区切りの下へは移さない）。
        val config = FooterConfig.Default.setPlacement(FooterItem.Settings, FooterPlacement.Bar)

        assertEquals(FooterItem.Settings, config.headerMenu().entries[3])
        assertEquals(listOf(FooterItem.Profile), config.headerMenu().trailingEntries)
    }

    @Test
    fun headerMenuIsEmptyWhenOnlyFeedIsVisible() {
        val config = FooterItem.entries.fold(FooterConfig.Default) { acc, item -> acc.setPlacement(item, FooterPlacement.Hidden) }

        assertEquals(listOf(FooterItem.Feed), config.visibleItems)
        assertTrue(config.headerMenu().isEmpty)
    }
}
