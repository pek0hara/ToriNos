package com.nostr.torinos.ui.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SettingsMenuTest {
    private fun targets(isSignedIn: Boolean, canSign: Boolean, canPush: Boolean) =
        settingsMenuEntries(isSignedIn = isSignedIn, canSign = canSign, canPush = canPush).map { it.target }

    @Test
    fun signedInWithSignerShowsEveryCategoryInOrder() {
        assertEquals(
            listOf(
                SettingsMenuTarget.Page(SettingsPage.Display),
                SettingsMenuTarget.Page(SettingsPage.Navigation),
                SettingsMenuTarget.Page(SettingsPage.Posting),
                SettingsMenuTarget.Page(SettingsPage.Notifications),
                SettingsMenuTarget.Page(SettingsPage.Chat),
                SettingsMenuTarget.Page(SettingsPage.Mute),
                SettingsMenuTarget.CustomEmoji,
                SettingsMenuTarget.Relays,
            ),
            targets(isSignedIn = true, canSign = true, canPush = true),
        )
    }

    @Test
    fun notificationsNeedPushSupport() {
        val result = targets(isSignedIn = true, canSign = true, canPush = false)
        assertEquals(false, SettingsMenuTarget.Page(SettingsPage.Notifications) in result)
    }

    @Test
    fun chatNeedsASigner() {
        // 読み取り専用（npub だけ）のアカウントではチャットの設定を出さない。
        val result = targets(isSignedIn = true, canSign = false, canPush = false)
        assertEquals(false, SettingsMenuTarget.Page(SettingsPage.Chat) in result)
        assertEquals(true, SettingsMenuTarget.Page(SettingsPage.Display) in result)
    }

    @Test
    fun guestStillSeesDisplayAndNavigation() {
        assertEquals(
            listOf(
                SettingsMenuTarget.Page(SettingsPage.Display),
                SettingsMenuTarget.Page(SettingsPage.Navigation),
                SettingsMenuTarget.Page(SettingsPage.Posting),
                SettingsMenuTarget.Page(SettingsPage.Mute),
                SettingsMenuTarget.CustomEmoji,
                SettingsMenuTarget.Relays,
            ),
            targets(isSignedIn = false, canSign = false, canPush = false),
        )
    }

    @Test
    fun emojiAndRelaysAreSeparatedFromTheSettingsPages() {
        val entries = settingsMenuEntries(isSignedIn = true, canSign = true, canPush = true)
        val firstOfSecondGroup = entries.indexOfFirst { it.startsGroup }
        assertEquals(SettingsMenuTarget.Page(SettingsPage.Mute), entries[firstOfSecondGroup].target)
        assertEquals(1, entries.count { it.startsGroup })
    }

    @Test
    fun pageRoundTripsThroughItsRouteKey() {
        SettingsPage.entries.forEach { page ->
            assertEquals(page, SettingsPage.fromKey(page.key))
        }
        assertNull(SettingsPage.fromKey("unknown"))
    }
}
