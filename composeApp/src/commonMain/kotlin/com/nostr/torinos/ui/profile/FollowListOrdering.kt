package com.nostr.torinos.ui.profile

import com.nostr.torinos.interaction.InteractionSummary

/**
 * フォロー一覧・フォロワー一覧の並び（docs/interaction-ranking-design.md 3.1）。
 *
 * 先にやりとりのある人を多い順、その後ろにやりとりのない人を新しくフォローした順で並べる。
 * [members]は一覧の人で、フォロー一覧なら kind 3 の`p`タグの順（後ろほど新しくフォローした人）。
 * [followedAt]（pubkey→秒）があればそれを新しい順に使う（フォロワー一覧では相手の kind 3 の時刻）。
 */
internal fun desiredFollowOrder(
    members: List<String>,
    followedAt: Map<String, Long>?,
    summary: InteractionSummary?,
): List<String> {
    val memberSet = members.toSet()
    val interacting = summary?.ranked.orEmpty().map { it.first }.filter { it in memberSet }
    val interactingSet = interacting.toSet()
    val others = members.filterNot { it in interactingSet }
    val newestFirst = if (followedAt != null) {
        others.withIndex()
            .sortedWith(compareByDescending<IndexedValue<String>> { followedAt[it.value] ?: Long.MIN_VALUE }.thenBy { it.index })
            .map { it.value }
    } else {
        others.asReversed()
    }
    return interacting + newestFirst
}

/** [order]が表示する並び。[pendingReorder]は、並びを保ったために[desiredFollowOrder]と違っていること。 */
internal data class ReconciledFollowOrder(val order: List<String>, val pendingReorder: Boolean)

/**
 * 表示中の並び[current]を、新しい並び[desired]に合わせる（3.3）。
 * [allowReorder]（一覧の一番上にいる）なら並べ替える。そうでなければ、表示中の人の並びを保ち、
 * いなくなった人を除き、新しく加わった人を後ろに足して、並べ替えを待つ印を付ける。
 */
internal fun reconcileFollowOrder(
    current: List<String>,
    desired: List<String>,
    allowReorder: Boolean,
): ReconciledFollowOrder {
    if (allowReorder || current.isEmpty()) return ReconciledFollowOrder(desired, pendingReorder = false)
    val desiredSet = desired.toSet()
    val kept = current.filter { it in desiredSet }
    val keptSet = kept.toSet()
    val order = kept + desired.filterNot { it in keptSet }
    return ReconciledFollowOrder(order, pendingReorder = order != desired)
}
