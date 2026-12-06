package com.nostr.torinos.interaction

import com.nostr.torinos.crypto.hexToNpub
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.encodeNevent
import kotlin.test.Test
import kotlin.test.assertEquals

class InteractionCountingTest {
    private val me = hex(1)
    private val alice = hex(2)
    private val bob = hex(3)
    private val carol = hex(4)

    private val myPost = event(id = hex(100), pubkey = me, kind = 1, createdAt = 10)
    private val alicePost = event(id = hex(101), pubkey = alice, kind = 1, createdAt = 10)

    @Test
    fun likeCountsTheLastPTagEvenWhenOtherPeopleAreTagged() {
        val events = listOf(
            // 自分のいいね。全員の p を写すクライアントでも、反応先の作者は最後の p（NIP-25）。
            event(hex(10), me, 7, tags = listOf(e(alicePost.id), p(bob), p(alice)), content = "+"),
            // 相手からのいいね。最後の p が自分なら自分宛て。
            event(hex(11), bob, 7, tags = listOf(e(myPost.id), p(alice), p(me)), content = "❤"),
            // 最後の p が自分でなければ、p に入っていても自分宛てではない。
            event(hex(12), carol, 7, tags = listOf(e(alicePost.id), p(me), p(alice)), content = "+"),
        )

        val stats = countInteractions(events, me)

        assertEquals(InteractionCount(outgoing = 1), stats.getValue(alice).count(InteractionType.Like))
        assertEquals(InteractionCount(incoming = 1), stats.getValue(bob).count(InteractionType.Like))
        assertEquals(setOf(alice, bob), stats.keys)
    }

    @Test
    fun dislikesSelfAndMutedAreNotCounted() {
        val events = listOf(
            event(hex(10), alice, 7, tags = listOf(e(myPost.id), p(me)), content = "-"),
            event(hex(11), me, 7, tags = listOf(e(myPost.id), p(me)), content = "+"),
            event(hex(12), carol, 7, tags = listOf(e(myPost.id), p(me)), content = "+"),
        )

        assertEquals(emptyMap(), countInteractions(events, me, muted = setOf(carol)))
    }

    @Test
    fun sameEventTwiceCountsOnce() {
        val like = event(hex(10), alice, 7, tags = listOf(e(myPost.id), p(me)), content = "+")

        assertEquals(1, countInteractions(listOf(like, like), me).getValue(alice).total)
    }

    @Test
    fun repostUsesTheEmbeddedAuthor() {
        val embedded = """{"id":"${myPost.id}","pubkey":"$me","created_at":10,"kind":1,"tags":[],"content":"hi","sig":"s"}"""
        val events = listOf(
            event(hex(10), alice, 6, tags = listOf(e(myPost.id), p(bob)), content = embedded),
            event(hex(11), me, 16, tags = listOf(e(alicePost.id), p(alice))),
        )

        val stats = countInteractions(events, me)

        // alice が自分の投稿をリポスト（p の bob ではなく中身の作者で判定）、自分が alice の投稿をリポスト。
        assertEquals(InteractionCount(outgoing = 1, incoming = 1), stats.getValue(alice).count(InteractionType.Repost))
        assertEquals(setOf(alice), stats.keys)
    }

    @Test
    fun replyInAThreadCountsOnlyTheAuthorOfTheRepliedPost() {
        val events = listOf(
            myPost,
            // alice が自分の投稿に返信。スレッドの参加者 bob も p に入っている。
            event(hex(10), alice, 1, tags = listOf(e(myPost.id, "root"), p(me), p(bob))),
            // carol が alice の投稿に返信。自分は p に入っているだけ。
            event(hex(11), carol, 1, tags = listOf(e(myPost.id, "root"), e(alicePost.id, "reply"), p(me), p(alice))),
            // 自分が alice の投稿に返信。bob も p に入っている。
            event(hex(12), me, 1, tags = listOf(e(alicePost.id, "reply"), p(alice), p(bob))),
        )

        val stats = countInteractions(events, me, targetAuthors = mapOf(alicePost.id to alice))

        assertEquals(InteractionCount(outgoing = 1, incoming = 1), stats.getValue(alice).count(InteractionType.Reply))
        assertEquals(setOf(alice), stats.keys)
    }

    @Test
    fun replyWhoseTargetAuthorIsUnknownIsNotCountedAndIsAskedFor() {
        val unknownTarget = hex(200)
        val events = listOf(
            event(hex(10), me, 1, tags = listOf(e(unknownTarget, "reply"), p(alice))),
            event(hex(11), bob, 1, tags = listOf(e(hex(201), "reply"), p(me))),
        )

        assertEquals(emptyMap(), countInteractions(events, me))
        assertEquals(setOf(unknownTarget, hex(201)), interactionTargetsToResolve(events, me))
        assertEquals(setOf(hex(201)), interactionTargetsToResolve(events, me, targetAuthors = mapOf(unknownTarget to alice)))
    }

    @Test
    fun commentUsesTheLowercaseParentAuthor() {
        val events = listOf(
            event(hex(10), alice, 1111, tags = listOf(listOf("E", myPost.id), listOf("P", me), e(hex(300)), p(me))),
            event(hex(11), bob, 1111, tags = listOf(listOf("E", myPost.id), listOf("P", me), e(hex(301)), p(carol))),
        )

        val stats = countInteractions(events, me)

        assertEquals(InteractionCount(incoming = 1), stats.getValue(alice).count(InteractionType.Reply))
        assertEquals(setOf(alice), stats.keys)
    }

    @Test
    fun mentionWithoutReplyTargetCountsAsReplyToThePeopleNamedInTheText() {
        val events = listOf(
            event(hex(10), me, 1, tags = listOf(p(alice)), content = "nostr:${hexToNpub(alice)} おはよう"),
            event(hex(11), bob, 1, tags = listOf(p(me)), content = "nostr:${hexToNpub(me)} ありがとう"),
            // p だけで本文に名前がないものは数えない。
            event(hex(12), carol, 1, tags = listOf(p(me)), content = "こんにちは"),
        )

        val stats = countInteractions(events, me)

        assertEquals(InteractionCount(outgoing = 1), stats.getValue(alice).count(InteractionType.Reply))
        assertEquals(InteractionCount(incoming = 1), stats.getValue(bob).count(InteractionType.Reply))
        assertEquals(setOf(alice, bob), stats.keys)
    }

    @Test
    fun quoteUsesTheAuthorInTheQTagOrNevent() {
        val events = listOf(
            event(hex(10), me, 1, tags = listOf(listOf("q", alicePost.id, "", alice))),
            event(hex(11), bob, 1, content = "nostr:${encodeNevent(myPost.id, authorPubkey = me)}"),
            // 作者の書いていない引用は、引用先が手元にあればその作者。
            event(hex(12), carol, 1, tags = listOf(listOf("q", myPost.id))),
            myPost,
        )

        val stats = countInteractions(events, me)

        assertEquals(InteractionCount(outgoing = 1), stats.getValue(alice).count(InteractionType.Quote))
        assertEquals(InteractionCount(incoming = 1), stats.getValue(bob).count(InteractionType.Quote))
        assertEquals(InteractionCount(incoming = 1), stats.getValue(carol).count(InteractionType.Quote))
    }

    @Test
    fun rankingIsByTotalThenLatestThenPubkey() {
        val events = listOf(
            event(hex(10), alice, 7, tags = listOf(e(myPost.id), p(me)), createdAt = 100),
            event(hex(11), alice, 7, tags = listOf(e(myPost.id), p(me)), createdAt = 101),
            event(hex(12), bob, 7, tags = listOf(e(myPost.id), p(me)), createdAt = 300),
            event(hex(13), carol, 7, tags = listOf(e(myPost.id), p(me)), createdAt = 200),
        )

        val ranked = rankInteractions(countInteractions(events, me))

        assertEquals(listOf(alice, bob, carol), ranked.map { it.first })
        assertEquals(101, ranked.first().second.lastAt)
    }

    @Test
    fun interactionsBetweenKeepOnlyTheTwoPeopleNewestFirst() {
        val events = listOf(
            myPost,
            // alice → 自分の投稿へ返信（bob も p に並ぶ）
            event(hex(10), alice, 1, tags = listOf(e(myPost.id, "root"), p(me), p(bob)), createdAt = 100),
            // 自分 → alice の投稿にいいね
            event(hex(11), me, 7, tags = listOf(e(alicePost.id), p(alice)), content = "+", createdAt = 300),
            // bob → 自分の投稿にいいね（alice とは関係ない）
            event(hex(12), bob, 7, tags = listOf(e(myPost.id), p(me)), content = "+", createdAt = 200),
            // carol → alice の投稿へ返信。自分は p に並んでいるだけ
            event(hex(13), carol, 1, tags = listOf(e(alicePost.id, "reply"), p(me), p(alice)), createdAt = 400),
        )

        val items = interactionsBetween(events, me, alice, targetAuthors = mapOf(alicePost.id to alice))

        assertEquals(listOf(hex(11), hex(10)), items.map { it.event.id })
        assertEquals(listOf(InteractionType.Like, InteractionType.Reply), items.map { it.type })
        assertEquals(listOf(true, false), items.map { it.outgoing })
    }

    private fun hex(n: Int): String = n.toString(16).padStart(64, '0')
    private fun e(id: String, marker: String? = null) = listOfNotNull("e", id, if (marker != null) "" else null, marker)
    private fun p(pubkey: String) = listOf("p", pubkey)
    private fun event(
        id: String,
        pubkey: String,
        kind: Int,
        tags: List<List<String>> = emptyList(),
        content: String = "",
        createdAt: Long = 50,
    ) = NostrEvent(id = id, pubkey = pubkey, createdAt = createdAt, kind = kind, tags = tags, content = content, sig = "")
}
