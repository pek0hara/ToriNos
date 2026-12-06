package com.nostr.torinos.ui.post

import com.nostr.torinos.model.COMMENT_EVENT_KIND
import com.nostr.torinos.model.NoteContext
import com.nostr.torinos.model.ReactionOption
import com.nostr.torinos.model.decodeHiddenTexts
import com.nostr.torinos.model.encodeHiddenText
import com.nostr.torinos.emoji.CustomEmoji
import com.nostr.torinos.emoji.customEmojiTagsForContent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.encodeToString

class DraftCustomEmojisTest {
    private val bird = CustomEmoji("bird", "https://example.com/original.png")
    private val other = CustomEmoji("bird", "https://example.com/other.png")

    @Test
    fun selectedUrlSurvivesRegistryReplacementAndRemoval() {
        val retained = resolveDraftEmojis(":bird:", listOf(bird), listOf(other))
        assertEquals(listOf(bird), retained)
        assertEquals(listOf(bird), resolveDraftEmojis(":bird:", retained, emptyList()))
        assertEquals(
            listOf(listOf("emoji", "bird", bird.imageUrl)),
            customEmojiTagsForContent(":bird:", retained),
        )
    }

    @Test
    fun typedCodesResolveAndDeletedCodesAreRemoved() {
        val retained = resolveDraftEmojis(":bird: :bird: :unknown:", emptyList(), listOf(bird))
        assertEquals(listOf(bird), retained)
        assertEquals(emptyList(), resolveDraftEmojis(":unknown:", retained, listOf(bird)))
    }

    @Test
    fun conflictingSelectionUsesAnUnusedCodeAndKeepsBothImages() {
        val selected = uniqueDraftEmoji(other, listOf(bird), ":bird: :bird_2:")
        assertEquals("bird_3", selected.shortcode)
        val retained = resolveDraftEmojis(":bird: :bird_3:", listOf(bird, selected), listOf(other))
        assertEquals(listOf(bird, selected), retained)
        assertEquals(selected, uniqueDraftEmoji(other, retained, ":bird: :bird_3:"))
        assertEquals(bird, uniqueDraftEmoji(bird, retained, ":bird:"))
    }

    @Test
    fun insertingEmojiReplacesSelectionAndKeepsImagesDistinct() {
        val first = insertDraftEmoji("hi !", 3, 3, ReactionOption.Custom(bird.shortcode, bird.imageUrl), emptyList())
        assertEquals(DraftEmojiInsertion("hi :bird:!", 9, bird), first)

        val second = insertDraftEmoji(first!!.text, 9, 10, ReactionOption.Custom(other.shortcode, other.imageUrl), listOf(bird))
        assertEquals("hi :bird::bird_2:", second?.text)
        assertEquals("bird_2", second?.customEmoji?.shortcode)

        val unicode = insertDraftEmoji("ab", 2, 0, ReactionOption.Unicode("🎉"), emptyList())
        assertEquals(DraftEmojiInsertion("🎉", 2, null), unicode)
        assertNull(insertDraftEmoji("abc", 3, 3, ReactionOption.Unicode("🎉"), emptyList(), maxLength = 4))
    }

    @Test
    fun insertingEmojiWithHiddenTextPutsTheHiddenBytesRightAfterTheEmoji() {
        val hidden = encodeHiddenText("ひみつ")
        val unicode = insertDraftEmoji("ab", 1, 1, ReactionOption.Unicode("🥟"), emptyList(), hiddenText = "ひみつ")
        assertEquals(DraftEmojiInsertion("a🥟${hidden}b", 3 + hidden.length, null), unicode)
        assertEquals(listOf("ひみつ"), decodeHiddenTexts(unicode!!.text))

        val custom = insertDraftEmoji("", 0, 0, ReactionOption.Custom(bird.shortcode, bird.imageUrl), emptyList(), hiddenText = "x")
        assertEquals(":bird:${encodeHiddenText("x")}", custom?.text)
        assertEquals(bird, custom?.customEmoji)

        // 隠し文字は1バイトで2文字使う。上限を超えるなら入れない。
        assertNull(insertDraftEmoji("", 0, 0, ReactionOption.Unicode("🥟"), emptyList(), maxLength = 5, hiddenText = "ab"))
    }

    @Test
    fun memoRoundTripPreservesSelectedUrlAndSupportsOlderMemos() {
        val memo = PostMemoPayload(text = ":bird:", customEmojis = listOf(bird), updatedAt = 10)
        val restored = memoJson.decodeFromString<PostMemoPayload>(memoJson.encodeToString(memo))
            .toPostMemoData()
        assertEquals(listOf(bird), restored.customEmojis)
        val legacy = memoJson.decodeFromString<PostMemoPayload>("""{"text":":bird:","updatedAt":10}""")
        assertEquals(emptyList(), legacy.customEmojis)
    }

    @Test
    fun memoRoundTripPreservesNestedReplyRoot() {
        val payload = PostMemoPayload(
            text = "reply",
            replyToId = "parent",
            replyToPubkey = "parent-author",
            noteKind = COMMENT_EVENT_KIND,
            replyRootId = "root",
            replyRootKind = 1,
            replyRootPubkey = "root-author",
            replyParentKind = COMMENT_EVENT_KIND,
            replyRootRelayUrl = "wss://root-event.example",
            replyRootPubkeyRelayUrl = "wss://root-author.example",
            replyParentRelayUrl = "wss://parent-event.example",
            replyParentPubkeyRelayUrl = "wss://parent-author.example",
            updatedAt = 10,
        )
        val memo = memoJson.decodeFromString<PostMemoPayload>(memoJson.encodeToString(payload))
            .toPostMemoData()

        assertEquals(
            listOf(
                listOf("E", "root", "wss://root-event.example", "root-author"),
                listOf("K", "1"),
                listOf("P", "root-author", "wss://root-author.example"),
                listOf("e", "parent", "wss://parent-event.example", "parent-author"),
                listOf("k", COMMENT_EVENT_KIND.toString()),
                listOf("p", "parent-author", "wss://parent-author.example"),
            ),
            memo.restoreReplyTarget(NoteContext.Timeline)?.tags(),
        )
    }

    @Test
    fun articleCommentMemoRoundTripKeepsAddressTags() {
        val address = "30023:author:post"
        val payload = PostMemoPayload(
            text = "comment",
            replyToId = "version",
            replyToPubkey = "author",
            noteKind = COMMENT_EVENT_KIND,
            replyRootId = "version",
            replyRootKind = 30023,
            replyRootPubkey = "author",
            replyParentKind = 30023,
            replyRootAddress = address,
            replyParentAddress = address,
            updatedAt = 10,
        )
        val memo = memoJson.decodeFromString<PostMemoPayload>(memoJson.encodeToString(payload))
            .toPostMemoData()

        assertEquals(
            listOf(
                listOf("A", address, ""),
                listOf("E", "version", "", "author"),
                listOf("K", "30023"),
                listOf("P", "author"),
                listOf("a", address, ""),
                listOf("e", "version", "", "author"),
                listOf("k", "30023"),
                listOf("p", "author"),
            ),
            memo.restoreReplyTarget(NoteContext.Timeline)?.tags(),
        )
    }

    @Test
    fun legacyMemoRestoresKind1ReplyButRejectsRootlessNestedReply() {
        val legacy = PostMemoData(
            text = "reply",
            imageUrls = emptyList(),
            replyToId = "parent",
            replyToPubkey = "author",
            noteKind = COMMENT_EVENT_KIND,
            channelId = null,
            updatedAt = 10,
        )
        assertEquals("parent", (legacy.restoreReplyTarget(NoteContext.Timeline))?.parent?.id)
        assertNull(
            legacy.copy(replyParentKind = COMMENT_EVENT_KIND)
                .restoreReplyTarget(NoteContext.Timeline),
        )
    }
}
