package com.nostr.torinos.model

/** NIP-88 の投票。 */
const val POLL_EVENT_KIND = 1068

/** NIP-88 の票。 */
const val POLL_RESPONSE_KIND = 1018

data class PollOption(val id: String, val label: String)

/** 投票の、本文（質問）以外の内容（docs/poll-design.md）。 */
data class PollDetails(
    val options: List<PollOption>,
    val allowsMultiple: Boolean,
    /** 締め切り（epoch 秒）。なければ null。 */
    val endsAt: Long?,
    /** 票を集めるリレー。書かれたまま。 */
    val relays: List<String> = emptyList(),
)

fun NostrEvent.pollDetails(): PollDetails? {
    if (kind != POLL_EVENT_KIND) return null
    return PollDetails(
        options = tags.filter { it.firstOrNull() == "option" }.mapNotNull { tag ->
            val id = tag.getOrNull(1)?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            val label = tag.getOrNull(2)?.trim()?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
            PollOption(id, label)
        }.distinctBy { it.id },
        allowsMultiple = tags.any { it.firstOrNull() == "polltype" && it.getOrNull(1) == "multiplechoice" },
        endsAt = tags.firstOrNull { it.firstOrNull() == "endsAt" }?.getOrNull(1)?.toLongOrNull(),
        relays = tags.filter { it.firstOrNull() == "relay" }.mapNotNull { it.getOrNull(1) },
    )
}

/** 集計の結果。[choices] は投票した人 → 選んだ選択肢の ID。票の新しい順。 */
data class PollTally(val choices: Map<String, List<String>>) {
    val voterCount: Int get() = choices.size
    private val counts = choices.values.flatten().groupingBy { it }.eachCount()

    fun votesFor(optionId: String): Int = counts[optionId] ?: 0

    /** 投票した人数に対する割合（0〜1）。複数選択では合計が1を超える。 */
    fun shareOf(optionId: String): Float = if (voterCount == 0) 0f else votesFor(optionId).toFloat() / voterCount
}

/** 1人1票にして数える。締め切りまでの票のうち一番新しいものを使う（同時刻は ID が小さい方）。 */
fun tallyPoll(pollId: String, poll: PollDetails, responses: Collection<NostrEvent>): PollTally {
    val known = poll.options.mapTo(hashSetOf()) { it.id }
    val latest = responses
        .filter { event ->
            event.kind == POLL_RESPONSE_KIND &&
                event.tags.any { it.firstOrNull() == "e" && it.getOrNull(1) == pollId } &&
                (poll.endsAt == null || event.createdAt <= poll.endsAt)
        }
        .sortedByDescending { it.createdAt }
        .groupBy { it.pubkey }
        .mapValues { (_, events) -> events.minWith(compareByDescending<NostrEvent> { it.createdAt }.thenBy { it.id }) }
    return PollTally(
        latest.mapValues { (_, event) ->
            val selected = event.tags.filter { it.firstOrNull() == "response" }.mapNotNull { it.getOrNull(1) }
            (if (poll.allowsMultiple) selected.distinct() else selected.take(1)).filter { it in known }
        }.filterValues { it.isNotEmpty() },
    )
}

/** 投票のイベントのタグ。[optionIds] は選んだ順。 */
fun pollVoteTags(pollId: String, optionIds: List<String>): List<List<String>> =
    listOf(listOf("e", pollId)) + optionIds.map { listOf("response", it) } + listOf(listOf("client", "ToriNos"))
