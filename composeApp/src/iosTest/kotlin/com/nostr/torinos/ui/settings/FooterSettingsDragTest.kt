package com.nostr.torinos.ui.settings

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runComposeUiTest
import com.nostr.torinos.FooterConfig
import com.nostr.torinos.FooterItem
import com.nostr.torinos.FooterPlacement
import kotlin.test.Test
import kotlin.test.assertEquals

/** 画面の切り替えの取っ手を実際にドラッグして、設定の LazyColumn の中でも並びが変わることを確かめる。 */
@OptIn(ExperimentalTestApi::class)
class FooterSettingsDragTest {
    @Test
    fun dragDownOneRowSwapsInsideTheBar() = runComposeUiTest {
        var config by mutableStateOf(FooterConfig.Default)
        setContent {
            LazyColumn {
                item {
                    FooterSettingsSection(config, { config = it }, showFooterBar = true, onShowFooterBarChange = {})
                }
            }
        }
        val rowPx = with(density) { EditorRowHeight.toPx() }
        onNodeWithTag(footerHandleTag(FooterItem.Journal)).performTouchInput {
            down(center)
            repeat(20) { moveBy(Offset(0f, rowPx / 20)) }
            up()
        }
        waitForIdle()
        assertEquals(listOf(FooterItem.Feed, FooterItem.Channels, FooterItem.Journal), config.barItems)
    }

    @Test
    fun dragDownPastTheHeaderEntersTheMenu() = runComposeUiTest {
        var config by mutableStateOf(FooterConfig.Default)
        setContent {
            LazyColumn {
                item {
                    FooterSettingsSection(config, { config = it }, showFooterBar = true, onShowFooterBarChange = {})
                }
            }
        }
        val rowPx = with(density) { EditorRowHeight.toPx() }
        onNodeWithTag(footerHandleTag(FooterItem.Journal)).performTouchInput {
            down(center)
            repeat(40) { moveBy(Offset(0f, rowPx * 2 / 40)) }
            up()
        }
        waitForIdle()
        assertEquals(listOf(FooterItem.Feed, FooterItem.Channels), config.barItems)
        assertEquals(FooterItem.Journal, config.menuItems.first())
    }

    @Test
    fun dragUpStopsFeedAtTheTop() = runComposeUiTest {
        var config by mutableStateOf(FooterConfig.Default)
        setContent {
            LazyColumn {
                item {
                    FooterSettingsSection(config, { config = it }, showFooterBar = true, onShowFooterBarChange = {})
                }
            }
        }
        val rowPx = with(density) { EditorRowHeight.toPx() }
        onNodeWithTag(footerHandleTag(FooterItem.Channels)).performTouchInput {
            down(center)
            repeat(40) { moveBy(Offset(0f, -rowPx * 4 / 40)) }
            up()
        }
        waitForIdle()
        assertEquals(listOf(FooterItem.Channels, FooterItem.Feed, FooterItem.Journal), config.barItems)
    }

    @Test
    fun dragFromTheItemIconStartsRightAway() = runComposeUiTest {
        var config by mutableStateOf(FooterConfig.Default)
        setContent {
            LazyColumn {
                item {
                    FooterSettingsSection(config, { config = it }, showFooterBar = true, onShowFooterBarChange = {})
                }
            }
        }
        val rowPx = with(density) { EditorRowHeight.toPx() }
        // 取っ手の右のアイコンの上からでも、長押しせずにつかめる。
        onNodeWithTag(footerHandleTag(FooterItem.Journal)).performTouchInput {
            down(Offset(width + with(density) { 20.dp.toPx() }, centerY))
            repeat(20) { moveBy(Offset(0f, rowPx / 20)) }
            up()
        }
        waitForIdle()
        assertEquals(listOf(FooterItem.Feed, FooterItem.Channels, FooterItem.Journal), config.barItems)
    }

    @Test
    fun longPressOnTheNameThenDragMoves() = runComposeUiTest {
        var config by mutableStateOf(FooterConfig.Default)
        setContent {
            LazyColumn {
                item {
                    FooterSettingsSection(config, { config = it }, showFooterBar = true, onShowFooterBarChange = {})
                }
            }
        }
        val rowPx = with(density) { EditorRowHeight.toPx() }
        onNodeWithText("ジャーナル").performTouchInput {
            down(center)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            repeat(20) { moveBy(Offset(0f, rowPx / 20)) }
            up()
        }
        waitForIdle()
        assertEquals(listOf(FooterItem.Feed, FooterItem.Channels, FooterItem.Journal), config.barItems)
    }

    @Test
    fun swipeOnTheNameWithoutLongPressDoesNotMove() = runComposeUiTest {
        var config by mutableStateOf(FooterConfig.Default)
        setContent {
            LazyColumn {
                item {
                    FooterSettingsSection(config, { config = it }, showFooterBar = true, onShowFooterBarChange = {})
                }
            }
        }
        val rowPx = with(density) { EditorRowHeight.toPx() }
        // 名前の上をすぐ動かすのはページのスクロール。並びは変えない。
        onNodeWithText("ジャーナル").performTouchInput {
            down(center)
            repeat(20) { moveBy(Offset(0f, rowPx / 20)) }
            up()
        }
        waitForIdle()
        assertEquals(FooterConfig.Default, config)
    }

    @Test
    fun eyeHidesAndRestores() = runComposeUiTest {
        var config by mutableStateOf(FooterConfig.Default)
        setContent {
            LazyColumn {
                item {
                    FooterSettingsSection(config, { config = it }, showFooterBar = true, onShowFooterBarChange = {})
                }
            }
        }
        onNodeWithContentDescription("記事を非表示にする").performClick()
        waitForIdle()
        assertEquals(FooterPlacement.Hidden, config.placementOf(FooterItem.Articles))

        onNodeWithContentDescription("記事を表示する").performClick()
        waitForIdle()
        assertEquals(FooterPlacement.Menu, config.placementOf(FooterItem.Articles))
    }
}
