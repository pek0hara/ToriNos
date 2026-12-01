package com.nostr.torinos.ui.feed

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.ReactionOption
import com.nostr.torinos.model.isLikeReaction
import com.nostr.torinos.model.toReactionOption
import com.nostr.torinos.network.isFullEventId
import com.nostr.torinos.network.reactionTargetId

/**
 * 反応タブ（docs/reaction-feed-design.md 第2版）で、反応から並べる投稿の ID。
 * kind 1 への反応だけを対象にする。グループ（`h`）、反応先が kind 1 でないと分かるもの（`k`）、
 * `a` タグだけのもの、ID の形が正しくないものは null。
 */
internal fun NostrEvent.reactionTimelineTargetId(): String? {
    if (kind != 7) return null
    if (tags.any { it.firstOrNull() == "h" }) return null
    val targetKind = tags.firstOrNull { it.firstOrNull() == "k" }?.getOrNull(1)
    if (targetKind != null && targetKind != "1") return null
    return reactionTargetId()?.takeIf(::isFullEventId)
}

/**
 * 反応タブの見出しで、いちばん新しく反応した人の名前のあとに続ける文言。
 * 「 がリアクション」「 他2人がリアクション」。全員がいいねなら「リアクション」を「いいね」にする。
 */
internal fun reactionHeaderSuffix(reactors: List<FeedReactor>): String {
    val others = reactors.size - 1
    val verb = if (reactors.isNotEmpty() && reactors.all { it.reaction == LIKE_REACTION }) "いいね" else "リアクション"
    // リポストの「りら がリポスト」と同じく、名前のあとに空白を入れる。
    return (if (others > 0) " 他${others}人" else " ") + "が$verb"
}

private val LIKE_REACTION = ReactionOption.Unicode("+")

/** カードの見出しに出す、反応した人と付けた絵文字。`-` などは [reaction] が null。いいねは `+`。 */
data class FeedReactor(
    val pubkey: String,
    val reaction: ReactionOption?,
)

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
        people[reaction.pubkey] = Entry(reaction.createdAt, reaction.id, FeedReactor(reaction.pubkey, reaction.headerReaction()))
        while (targets.size > maxTargets) targets.remove(targets.keys.first())
        return before == null || reaction.createdAt > before
    }

    /** 反応した人。新しく反応した順。 */
    fun reactors(targetId: String): List<FeedReactor> =
        targets[targetId]?.values?.sortedByDescending { it.createdAt }?.map { it.reactor }.orEmpty()

    fun latestAt(targetId: String): Long? = targets[targetId]?.values?.maxOfOrNull { it.createdAt }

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
    isLikeReaction() -> ReactionOption.Unicode("+")
    content.trim() == "-" -> null
    else -> toReactionOption()
}
