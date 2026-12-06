package com.nostr.torinos.journal

import com.nostr.torinos.model.COMMENT_EVENT_KIND
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.isSupportedTimelineComment
import com.nostr.torinos.model.replyTargetId
import com.nostr.torinos.network.ReactionEventStore

/**
 * ジャーナルに並ぶアクティビティの種類。宣言順がフィルターの並び順になる。
 * 前の4つはメンバーがしたこと、後ろの3つはメンバーがもらったこと（docs/interaction-ranking-design.md 5章）。
 */
enum class JournalActivityKind {
    Post,
    Reply,
    Repost,
    Like,
    ReceivedReply,
    ReceivedRepost,
    ReceivedLike,
}

/** もらった種類。書いた人がメンバーではないので、`#p`で別に取る。 */
internal val ReceivedJournalKinds: Set<JournalActivityKind> =
    setOf(JournalActivityKind.ReceivedReply, JournalActivityKind.ReceivedRepost, JournalActivityKind.ReceivedLike)

internal val JournalActivityKind.isReceived: Boolean get() = this in ReceivedJournalKinds

/**
 * ジャーナルに載せる人。自分のジャーナルでは自分と追加したメンバー、他人のジャーナルではその人だけ。
 * 種類の判定は人ごとに行う（AがBの投稿にいいねすれば、Aの「したいいね」でBの「もらったいいね」）。
 */
data class JournalMembers(val pubkeys: Set<String>) {
    constructor(vararg pubkeys: String) : this(pubkeys.toSet())
}

internal fun availableJournalKinds(): Set<JournalActivityKind> = JournalActivityKind.entries.toSet()

internal fun defaultJournalKinds(): Set<JournalActivityKind> =
    setOf(JournalActivityKind.Post, JournalActivityKind.Repost, JournalActivityKind.Reply)

/** 何も選んでいなければ既定の種類にする。 */
internal fun effectiveJournalKinds(selected: Set<JournalActivityKind>): Set<JournalActivityKind> =
    (selected intersect availableJournalKinds()).ifEmpty { defaultJournalKinds() }

/** 取得・表示・件数・日付移動が共有する唯一の種類判定。メンバーごとの種類を返し、該当しないメンバーは含めない。 */
internal object JournalActivityClassifier {
    fun classify(
        event: NostrEvent,
        members: JournalMembers,
        isAddressedTo: (NostrEvent, String) -> Boolean = ReactionEventStore::isAddressedTo,
        knownAuthorOf: (String) -> String? = ReactionEventStore::knownAuthorOf,
    ): Map<String, Set<JournalActivityKind>> {
        val result = mutableMapOf<String, MutableSet<JournalActivityKind>>()
        fun add(pubkey: String, kind: JournalActivityKind) {
            result.getOrPut(pubkey) { mutableSetOf() } += kind
        }
        val author = event.pubkey.takeIf { it in members.pubkeys }
        when (event.kind) {
            1 -> {
                if (author != null) {
                    add(author, if (event.replyTargetId() != null) JournalActivityKind.Reply else JournalActivityKind.Post)
                }
                members.pubkeys
                    .filter { it != event.pubkey && event.isReplyTo(it, knownAuthorOf) }
                    .forEach { add(it, JournalActivityKind.ReceivedReply) }
            }
            COMMENT_EVENT_KIND -> if (event.isSupportedTimelineComment()) {
                if (author != null) add(author, JournalActivityKind.Reply)
                // コメントの小文字の`p`は親の作者（NIP-22）。
                event.lastPTag()?.takeIf { it != event.pubkey && it in members.pubkeys }
                    ?.let { add(it, JournalActivityKind.ReceivedReply) }
            }
            6, 16 -> {
                if (author != null) add(author, JournalActivityKind.Repost)
                (event.embeddedRepostTarget()?.pubkey ?: event.lastPTag())
                    ?.takeIf { it != event.pubkey && it in members.pubkeys }
                    ?.let { add(it, JournalActivityKind.ReceivedRepost) }
            }
            7 -> {
                if (author != null) add(author, JournalActivityKind.Like)
                members.pubkeys
                    .filter { event.isReceivedLikeFor(it, isAddressedTo) }
                    .forEach { add(it, JournalActivityKind.ReceivedLike) }
            }
        }
        return result
    }
}

/**
 * [pubkey]の投稿への返信か。返信先の作者が分かればそれで決める。まだ分からなければ`p`タグに[pubkey]がいれば返信とみなし、
 * 返信先を取ったあと（[JournalActivityClassifier]で分類し直したとき）に確かめる。
 */
private fun NostrEvent.isReplyTo(pubkey: String, knownAuthorOf: (String) -> String?): Boolean {
    val target = replyTargetId() ?: return false
    knownAuthorOf(target)?.let { return it == pubkey }
    return tags.any { it.firstOrNull() == "p" && it.getOrNull(1) == pubkey }
}

private fun NostrEvent.lastPTag(): String? = tags.lastOrNull { it.firstOrNull() == "p" }?.getOrNull(1)

/** もらったいいね。`-`（よくないね）は含めない。 */
internal fun NostrEvent.isReceivedLikeForJournal(pubkey: String): Boolean =
    isReceivedLikeFor(pubkey, ReactionEventStore::isAddressedTo)

private fun NostrEvent.isReceivedLikeFor(
    pubkey: String,
    isAddressedTo: (NostrEvent, String) -> Boolean,
): Boolean = kind == 7 && content.trim() != "-" && isAddressedTo(this, pubkey)
