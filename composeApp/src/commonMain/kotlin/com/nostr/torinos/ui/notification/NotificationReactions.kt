package com.nostr.torinos.ui.notification

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.isLikeReaction
import com.nostr.torinos.model.toCustomReaction
import com.nostr.torinos.yo.isYo

/** 通知の見出しで、その人のアバターに重ねるリアクション。 */
internal sealed interface ActorReaction {
    data object Like : ActorReaction
    /** nostr-yo の Yo。送り手の選んだ絵文字画像は読み込まない（nostr-yo の仕様）。 */
    data object Yo : ActorReaction
    data class Custom(val shortcode: String, val imageUrl: String) : ActorReaction
    /** Unicode 絵文字のほか、NIP-25 の低評価や絵文字以外の文字列もそのまま出す。 */
    data class Text(val content: String) : ActorReaction
}

/**
 * 通知グループの各人が送ったリアクション。[items] は新しい順なので、同じ人が何度か送っていたら最新を使う。
 */
internal fun actorReactions(items: List<NotificationItem>): Map<String, ActorReaction> {
    val result = LinkedHashMap<String, ActorReaction>()
    items.forEach { item ->
        val event = item.event?.takeIf { it.kind == 7 } ?: return@forEach
        if (item.actorPubkey in result) return@forEach
        result[item.actorPubkey] = event.toActorReaction(toProfile = item.type == NotificationType.Yo)
    }
    return result
}

/** kind 7 の中身。[toProfile] はプロフィールへのリアクションで、そのときだけ Yo とみなす。 */
internal fun NostrEvent.toActorReaction(toProfile: Boolean): ActorReaction {
    val custom = toCustomReaction()
    return when {
        toProfile && isYo() -> ActorReaction.Yo
        isLikeReaction() -> ActorReaction.Like
        custom != null -> ActorReaction.Custom(custom.shortcode, custom.imageUrl)
        else -> ActorReaction.Text(content.trim().let { if (it == "-") "👎" else it })
    }
}
