package com.nostr.torinos.model

/** NIP-88 の投票。 */
const val POLL_EVENT_KIND = 1068

/** 投票の、本文（質問）以外の内容。 */
data class PollDetails(
    val options: List<String>,
    val allowsMultiple: Boolean,
    /** 締め切り（epoch 秒）。なければ null。 */
    val endsAt: Long?,
)

fun NostrEvent.pollDetails(): PollDetails? {
    if (kind != POLL_EVENT_KIND) return null
    return PollDetails(
        options = tags.filter { it.firstOrNull() == "option" }.mapNotNull { it.getOrNull(2)?.trim()?.takeIf(String::isNotEmpty) },
        allowsMultiple = tags.any { it.firstOrNull() == "polltype" && it.getOrNull(1) == "multiplechoice" },
        endsAt = tags.firstOrNull { it.firstOrNull() == "endsAt" }?.getOrNull(1)?.toLongOrNull(),
    )
}
