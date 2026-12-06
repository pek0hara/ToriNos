package com.nostr.torinos.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

/** ヘッダーのアバター: タップはプロフィール、長押しはアカウント切り替え。 */
@OptIn(ExperimentalTestApi::class)
class HeaderAccountButtonTest {
    private val tag = "avatar"

    @Test
    fun tapOpensProfileOnly() = runComposeUiTest {
        var profile = 0
        var switcher = 0
        setContent {
            CompositionLocalProvider(LocalOpenAccountSwitcher provides { switcher++ }) {
                HeaderAccountButton(onClick = { profile++ }, modifier = Modifier.testTag(tag)) { Box(Modifier.size(32.dp)) }
            }
        }

        onNodeWithTag(tag).performClick()

        assertEquals(1, profile)
        assertEquals(0, switcher)
    }

    @Test
    fun longPressOpensAccountSwitcherOnly() = runComposeUiTest {
        var profile = 0
        var switcher = 0
        setContent {
            CompositionLocalProvider(LocalOpenAccountSwitcher provides { switcher++ }) {
                HeaderAccountButton(onClick = { profile++ }, modifier = Modifier.testTag(tag)) { Box(Modifier.size(32.dp)) }
            }
        }

        onNodeWithTag(tag).performTouchInput { longClick() }

        assertEquals(0, profile)
        assertEquals(1, switcher)
    }

    @Test
    fun longPressWithoutSwitcherActsAsTap() = runComposeUiTest {
        var profile = 0
        setContent {
            HeaderAccountButton(onClick = { profile++ }, modifier = Modifier.testTag(tag)) { Box(Modifier.size(32.dp)) }
        }

        onNodeWithTag(tag).performTouchInput { longClick() }

        assertEquals(1, profile)
    }

    @Test
    fun longPressIsAnnouncedAsAccountSwitch() = runComposeUiTest {
        setContent {
            CompositionLocalProvider(LocalOpenAccountSwitcher provides {}) {
                HeaderAccountButton(onClick = {}, modifier = Modifier.testTag(tag)) { Box(Modifier.size(32.dp)) }
            }
        }

        onNodeWithTag(tag).assert(
            SemanticsMatcher("長押しの説明が「${HeaderAccountLongClickLabel}」") { node ->
                SemanticsActions.OnLongClick in node.config &&
                    node.config[SemanticsActions.OnLongClick].label == HeaderAccountLongClickLabel
            },
        )
    }
}
