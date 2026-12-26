package com.nostr.torinos.ui.feed

import com.nostr.torinos.model.COMMENT_EVENT_KIND
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.isSupportedTimelineComment
import com.nostr.torinos.model.replyTargetId
import com.nostr.torinos.model.ReactionOption
import com.nostr.torinos.model.isLikeReaction
import com.nostr.torinos.model.toReactionOption
import com.nostr.torinos.network.isFullEventId
import com.nostr.torinos.network.reactionTargetId

/**
 * 反応タブ（docs/reaction-feed-design.md 第2版・第3版 G2）で、フォロー中の人の動きから並べる投稿の ID。
 * 反応先が kind 1 のリアクション（kind 7）・リポスト（kind 6）・返信（kind 1）・コメント（kind 1111）だけを対象にする。
 * グループ（`h`）、反応先が kind 1 でないと分かるもの（`k`）、返信でない投稿、
 * `a` タグだけのもの、ID の形が正しくないものは null。
 */
internal fun NostrEvent.reactionTimelineTargetId(): String? {
    if (tags.any { it.firstOrNull() == "h" }) return null
    val targetId = when (kind) {
        7, 6 -> {
            val targetKind = tags.firstOrNull { it.firstOrNull() == "k" }?.getOrNull(1)
            if (targetKind != null && targetKind != "1") return null
            if (kind == 7) reactionTargetId() else tags.lastOrNull { it.firstOrNull() == "e" }?.getOrNull(1)
        }
        // 記事など（`a`）への返信や、返信先が kind 1 でないと分かる返信は、返信先を添えられないので除く。
        1 -> {
            if (tags.any { it.firstOrNull() == "a" }) return null
            val targetKind = tags.firstOrNull { it.firstOrNull() == "k" }?.getOrNull(1)
            if (targetKind != null && targetKind != "1") return null
            replyTargetId()
        }
        // 親が kind 1 のコメントだけ（親がコメントなら反応先は kind 1 でない）。
        COMMENT_EVENT_KIND -> {
            if (!isSupportedTimelineComment()) return null
            if (tags.firstOrNull { it.firstOrNull() == "k" }?.getOrNull(1) != "1") return null
            replyTargetId()
        }
        else -> null
    }
    return targetId?.takeIf(::isFullEventId)
}

/** 反応タブの見出しに出す、その人の動きの種類（第3版 G4）。返信は見出しにせず、返信そのものをカードにする（G11）。 */
enum class FeedReactorAction { Reaction, Repost }

private fun NostrEvent.feedReactorAction(): FeedReactorAction =
    if (kind == 6) FeedReactorAction.Repost else FeedReactorAction.Reaction

/**
 * 反応タブの見出しで、いちばん新しく動いた人の名前のあとに続ける文言。
 * 「 がリアクション」「 他2人がリポスト」。動詞はいちばん新しく動いた人のもの、「他N人」は動きの種類を問わない人数（G5）。
 * いいね（`+`）も「リアクション」で統一する（通知・ジャーナルと同じ）。
 */
internal fun reactionHeaderSuffix(reactors: List<FeedReactor>): String {
    val others = reactors.size - 1
    val verb = when (reactors.firstOrNull()?.action) {
        FeedReactorAction.Repost -> "リポスト"
        else -> "リアクション"
    }
    // リポストの「りら がリポスト」と同じく、名前のあとに空白を入れる。
    return (if (others > 0) " 他${others}人" else " ") + "が" + verb
}

/**
 * カードの見出しに出す、動いた人と付けた絵文字。`-` やリポストは [reaction] が null。いいねは `+`。
 */
data class FeedReactor(
    val pubkey: String,
    val reaction: ReactionOption?,
    val action: FeedReactorAction = FeedReactorAction.Reaction,
)

/** ある時刻以降に反応した人の数と、そのうち最後の反応の時刻。 */
internal data class ReactorTally(val count: Int, val latestAt: Long)

/**
 * 反応タブの見出しのもと。反応先ごとに、反応した人（1人1つ、いちばん新しい反応）と、最後の反応の時刻を持つ。
 * 上限を超えたら、古く入った反応先から忘れる。
 */
internal class ReactionHeaderBook(private val maxTargets: Int = MAX_TARGETS) {
    private class Entry(val createdAt: Long, val eventId: String, val reactor: FeedReactor)

    private val targets = linkedMapOf<String, LinkedHashMap<String, Entry>>()

    /** 反応を記録する。その反応先の最後の反応時刻が進んだら true。 */
    fun add(targetId: String, reaction: NostrEvent): Boolean {
        val before = latestAt(targetId)
        val people = targets.getOrPut(targetId) { linkedMapOf() }
        val current = people[reaction.pubkey]
        if (current != null && (current.eventId == reaction.id || current.createdAt >= reaction.createdAt)) return false
        people[reaction.pubkey] = Entry(
            reaction.createdAt,
            reaction.id,
            FeedReactor(reaction.pubkey, reaction.headerReaction(), reaction.feedReactorAction()),
        )
        while (targets.size > maxTargets) targets.remove(targets.keys.first())
        return before == null || reaction.createdAt > before
    }

    /** 反応した人。新しく反応した順。 */
    fun reactors(targetId: String): List<FeedReactor> =
        targets[targetId]?.values?.sortedByDescending { it.createdAt }?.map { it.reactor }.orEmpty()

    fun latestAt(targetId: String): Long? = targets[targetId]?.values?.maxOfOrNull { it.createdAt }

    /** [since] 以降に反応した人の数。1人が何度反応しても1人と数える（人気順）。 */
    fun tallySince(targetId: String, since: Long): ReactorTally {
        val recent = targets[targetId]?.values?.filter { it.createdAt >= since }.orEmpty()
        return ReactorTally(count = recent.size, latestAt = recent.maxOfOrNull { it.createdAt } ?: 0L)
    }

    /** 反応のイベントを外す（自分の反応を取り消したとき）。外せたらその反応先を返す。 */
    fun removeEventTarget(eventId: String): String? {
        targets.forEach { (targetId, people) ->
            val pubkey = people.entries.firstOrNull { it.value.eventId == eventId }?.key ?: return@forEach
            people.remove(pubkey)
            return targetId
        }
        return null
    }

    fun removeEvent(eventId: String): Boolean = removeEventTarget(eventId) != null

    fun forget(targetId: String) {
        targets.remove(targetId)
    }

    fun clear() = targets.clear()

    companion object {
        const val MAX_TARGETS = 1_000
    }
}

/** いいね（`+`・空）は `+` にまとめる。`-` は絵文字を出さない。 */
private fun NostrEvent.headerReaction(): ReactionOption? = when {
    kind != 7 -> null
    isLikeReaction() -> ReactionOption.Unicode("+")
    content.trim() == "-" -> null
    else -> toReactionOption()
}
