package com.nostr.torinos.ui.settings

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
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
        assertEquals(listOf(FooterItem.Feed, FooterItem.Chat, FooterItem.Journal), config.barItems)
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
        assertEquals(listOf(FooterItem.Feed, FooterItem.Chat), config.barItems)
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
        onNodeWithTag(footerHandleTag(FooterItem.Chat)).performTouchInput {
            down(center)
            repeat(40) { moveBy(Offset(0f, -rowPx * 4 / 40)) }
            up()
        }
        waitForIdle()
        assertEquals(listOf(FooterItem.Chat, FooterItem.Feed, FooterItem.Journal), config.barItems)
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
