package com.nostr.torinos.ui.post

import com.nostr.torinos.model.NostrEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class JournalRowsTest {
    private val author = "a".repeat(64)
    private val other = "b".repeat(64)

    private fun event(kind: Int, content: String = "", tags: List<List<String>> = emptyList(), pubkey: String = other) =
        NostrEvent("c".repeat(64), pubkey, 1, kind, tags, content, "d".repeat(128))

    @Test
    fun authorComesFromTargetThenFromTheLastPTag() {
        val reaction = event(7, "+", listOf(listOf("p", other), listOf("p", author)))
        assertEquals(author, activityTargetAuthor(reaction, null))
        assertEquals(other, activityTargetAuthor(reaction, event(1, "hi", pubkey = other)))
        assertNull(activityTargetAuthor(event(7, "+", listOf(listOf("p", "bad"))), null))
        assertNull(activityTargetAuthor(event(7, "+"), null))
    }

    @Test
    fun previewSaysWhatAPostWithoutTextIs() {
        assertEquals("対象ポストを読み込み中", activityPreviewText(null))
        assertEquals("こんにちは 二行目", activityPreviewText(event(1, "こんにちは\n\n二行目 https://example.com/a.jpg")))
        assertEquals("画像", activityPreviewText(event(1, "https://example.com/a.jpg")))
        assertEquals("本文のないポスト", activityPreviewText(event(1, " ")))
    }

    @Test
    fun thumbnailIsTheFirstImageUnlessThePostHasAContentWarning() {
        val image = "https://example.com/a.jpg"
        assertEquals(image, activityThumbnailUrl(event(1, "見て $image https://example.com/b.png"), 144))
        val noExtension = "https://example.com/abc"
        val imeta = listOf(listOf("imeta", "url $noExtension", "m image/webp"))
        assertEquals(noExtension, activityThumbnailUrl(event(1, "見て $noExtension", imeta), 144))
        assertNull(activityThumbnailUrl(event(1, image, listOf(listOf("content-warning", ""))), 144))
        assertNull(activityThumbnailUrl(event(1, "文字だけ"), 144))
        assertNull(activityThumbnailUrl(event(0, "{\"picture\":\"$image\"}"), 144))
    }

    @Test
    fun actionLabelFollowsTheNameOfWhoReacted() {
        val like = event(7, "+")
        assertEquals(" がリアクション", activityActionLabel(like, isRepost = false, isProfileReaction = false))
        assertEquals(" がリポスト", activityActionLabel(event(6), isRepost = true, isProfileReaction = false))
        assertEquals(" がプロフィールにリアクション", activityActionLabel(like, isRepost = false, isProfileReaction = true))
    }
}
