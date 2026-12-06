package com.nostr.torinos.model

import kotlin.test.Test
import kotlin.test.assertEquals

/** kind 1 への返信を kind 1（NIP-10）で出すか kind 1111（NIP-22）で出すか。 */
class TimelineReplyKindTest {
    private val root = ReplyEventReference(id = "root", kind = 1, pubkey = "root-author", relayUrl = "wss://root")
    private val parent = ReplyEventReference(id = "parent", kind = 1, pubkey = "parent-author", relayUrl = "wss://parent")

    @Test
    fun replyToTopLevelNoteAsKind1UsesRootMarker() {
        val target = ReplyTarget.Timeline(root = root, parent = root, replyKind = TimelineReplyKind.Note)

        assertEquals(1, target.eventKind)
        assertEquals(
            listOf(
                listOf("e", "root", "wss://root", "root", "root-author"),
                listOf("p", "root-author"),
            ),
            target.tags(),
        )
    }

    @Test
    fun replyInThreadAsKind1UsesRootAndReplyMarkers() {
        val target = ReplyTarget.Timeline(root = root, parent = parent, replyKind = TimelineReplyKind.Note)

        assertEquals(1, target.eventKind)
        assertEquals(
            listOf(
                listOf("e", "root", "wss://root", "root", "root-author"),
                listOf("e", "parent", "wss://parent", "reply", "parent-author"),
                listOf("p", "parent-author"),
                listOf("p", "root-author"),
            ),
            target.tags(),
        )
    }

    @Test
    fun sameAuthorIsTaggedOnce() {
        val target = ReplyTarget.Timeline(
            root = root,
            parent = parent.copy(pubkey = "root-author"),
            replyKind = TimelineReplyKind.Note,
        )

        assertEquals(1, target.tags().count { it.firstOrNull() == "p" })
    }

    @Test
    fun commentChoiceKeepsKind1111() {
        val target = ReplyTarget.Timeline(root = root, parent = parent, replyKind = TimelineReplyKind.Comment)

        assertEquals(COMMENT_EVENT_KIND, target.eventKind)
        assertEquals("E", target.tags().first().first())
    }

    @Test
    fun replyToCommentStaysKind1111EvenWhenKind1IsChosen() {
        val target = ReplyTarget.Timeline(
            root = root,
            parent = parent.copy(kind = COMMENT_EVENT_KIND),
            replyKind = TimelineReplyKind.Note,
        )

        assertEquals(COMMENT_EVENT_KIND, target.eventKind)
    }

    @Test
    fun articleCommentStaysKind1111EvenWhenKind1IsChosen() {
        val article = ReplyEventReference(id = "article", kind = 30023, pubkey = "author", address = "30023:author:post")
        val target = ReplyTarget.Timeline(root = article, parent = article, replyKind = TimelineReplyKind.Note)

        assertEquals(COMMENT_EVENT_KIND, target.eventKind)
    }

    @Test
    fun withReplyKindChangesOnlyTimelineTargets() {
        val timeline = ReplyTarget.Timeline(root = root, parent = root)
        val channel = ReplyTarget.Channel(channelId = "channel", parent = parent.copy(kind = 42))

        assertEquals(1, timeline.withTimelineReplyKind(TimelineReplyKind.Note).eventKind)
        assertEquals(COMMENT_EVENT_KIND, timeline.withTimelineReplyKind(TimelineReplyKind.Comment).eventKind)
        assertEquals(channel, channel.withTimelineReplyKind(TimelineReplyKind.Note))
    }

    @Test
    fun storageValueRoundTripAndDefaultsToKind1() {
        TimelineReplyKind.entries.forEach { assertEquals(it, TimelineReplyKind.fromStorage(it.storageValue)) }
        assertEquals(TimelineReplyKind.Note, TimelineReplyKind.fromStorage(null))
        assertEquals(TimelineReplyKind.Note, TimelineReplyKind.fromStorage("unknown"))
    }
}
