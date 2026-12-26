package com.nostr.torinos.ui.relay

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RelayRowSubtitleTest {
    @Test
    fun namedRelayShowsHostAndUsage() {
        assertEquals(RelayRowSubtitle("yabu.me", "フォロー中の120人が利用"), relayRowSubtitle("wss://yabu.me", "やぶみ", 120))
    }

    @Test
    fun unnamedRelayDoesNotRepeatTheHost() {
        assertEquals(RelayRowSubtitle(null, "フォロー中の5人が利用"), relayRowSubtitle("wss://r.bitcoinhold.net", null, 5))
        assertNull(relayRowSubtitle("wss://r.bitcoinhold.net", "  ", 0))
    }

    @Test
    fun pathIsKeptBecauseTheNameShowsOnlyTheHost() {
        assertEquals(RelayRowSubtitle("lang.relays.land/ja", null), relayRowSubtitle("wss://lang.relays.land/ja", null, null))
    }

    @Test
    fun insecureSchemeIsShown() {
        assertEquals(RelayRowSubtitle("ws://192.168.0.2:7777", null), relayRowSubtitle("ws://192.168.0.2:7777", "local", 0))
    }

    @Test
    fun namedRelayWithoutUsageShowsOnlyTheHost() {
        assertEquals(RelayRowSubtitle("nos.lol", null), relayRowSubtitle("wss://nos.lol/", "nos.lol relay", 0))
    }
}

class RelayRowStatusTest {
    @Test
    fun modeLabelOnlyWhenOneSideIsOff() {
        kotlin.test.assertNull(relayModeLabel(read = true, write = true))
        assertEquals("受信のみ", relayModeLabel(read = true, write = false))
        assertEquals("送信のみ", relayModeLabel(read = false, write = true))
    }

    @Test
    fun activeHeaderCountsRowsAndNamesPendingChanges() {
        assertEquals("使用中 7", activeRelayHeaderTitle(rowCount = 7, additions = 0, removals = 0))
        assertEquals("使用中 7（外す 1）", activeRelayHeaderTitle(rowCount = 7, additions = 0, removals = 1))
        assertEquals("使用中 8（追加 1・外す 2）", activeRelayHeaderTitle(rowCount = 8, additions = 1, removals = 2))
    }
}
