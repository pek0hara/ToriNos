package com.nostr.torinos.ui.profile

import com.nostr.torinos.journal.activityTargetId
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.ui.post.localDate
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

/** やりとりの一覧の1行。[mergedRepost] は、リアクション [event] と1行にまとめたリポスト。 */
internal data class InteractionRowItem(val event: NostrEvent, val mergedRepost: NostrEvent? = null)

/**
 * 同じ人が同じ日に同じポストへしたリアクションとリポストを、1組ずつ1行にまとめる。[events] は新しい順。
 * 行は新しいほうの位置に置く。絵文字の違うリアクションどうしはまとめない。
 */
internal fun interactionRows(
    events: List<NostrEvent>,
    timeZone: TimeZone = TimeZone.currentSystemDefault(),
): List<InteractionRowItem> {
    data class Key(val actor: String, val target: String, val date: LocalDate)

    val rows = mutableListOf<InteractionRowItem>()
    // まだ相手の見つかっていない行の位置。
    val waitingReactions = mutableMapOf<Key, ArrayDeque<Int>>()
    val waitingReposts = mutableMapOf<Key, ArrayDeque<Int>>()
    events.forEach { event ->
        val isReaction = event.kind == 7
        val target = if (isReaction || event.kind in listOf(6, 16)) event.activityTargetId() else null
        if (target == null) {
            rows += InteractionRowItem(event)
            return@forEach
        }
        val key = Key(event.pubkey, target, event.localDate(timeZone))
        val partner = (if (isReaction) waitingReposts else waitingReactions)[key]?.removeFirstOrNull()
        if (partner != null) {
            val other = rows[partner].event
            rows[partner] = if (isReaction) InteractionRowItem(event, other) else InteractionRowItem(other, event)
        } else {
            (if (isReaction) waitingReactions else waitingReposts).getOrPut(key) { ArrayDeque() } += rows.size
            rows += InteractionRowItem(event)
        }
    }
    return rows
}
