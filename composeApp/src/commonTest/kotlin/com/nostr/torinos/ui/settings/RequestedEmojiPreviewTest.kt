package com.nostr.torinos.ui.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RequestedEmojiPreviewTest {
    @Test
    fun noteFollowsTheSearchForTheRequestedEmoji() {
        assertEquals("この絵文字を含むセットを探しています…",
            requestedEmojiPreviewNote(EmojiDiscoveryListContent.Loading, queryChanged = false, showRegisteredOnly = false))
        assertEquals("この絵文字を含む公開セットは見つかりませんでした",
            requestedEmojiPreviewNote(EmojiDiscoveryListContent.Empty, queryChanged = false, showRegisteredOnly = false))
        assertEquals("同じ名前の絵文字を含むセットの候補です（画像が違うことがあります）",
            requestedEmojiPreviewNote(EmojiDiscoveryListContent.Sets, queryChanged = false, showRegisteredOnly = false))
    }

    @Test
    fun noNoteOnceTheListNoLongerSearchesForTheEmoji() {
        assertNull(requestedEmojiPreviewNote(EmojiDiscoveryListContent.Empty, queryChanged = true, showRegisteredOnly = false))
        assertNull(requestedEmojiPreviewNote(EmojiDiscoveryListContent.Empty, queryChanged = false, showRegisteredOnly = true))
    }
}
