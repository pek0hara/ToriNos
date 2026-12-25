package com.nostr.torinos.ui.connection

/** 2人のやりとりの画面（InteractionTimelineScreen）で開く2人。[subject]が自分なら「〇〇 とのやりとり」と出る。 */
internal data class InteractionPair(val subject: String, val other: String)

/**
 * カードの「やりとり」で開く2人（docs/connection-map-design.md C6・C13）。
 * 中心以外の人なら中心とその人。中心の人なら、自分とその人（自分のマップの中心では何もない）。
 * 自分が入る組は、自分を[InteractionPair.subject]にする。
 */
internal fun connectionInteractionPair(selected: String, root: String, account: String?): InteractionPair? = when {
    selected != root && selected == account -> InteractionPair(subject = selected, other = root)
    selected != root -> InteractionPair(subject = root, other = selected)
    account != null && account != root -> InteractionPair(subject = account, other = root)
    else -> null
}
