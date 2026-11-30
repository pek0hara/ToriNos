package com.nostr.torinos.pin

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.network.isFullEventId

/** NIP-51 Pinned notes。 */
internal const val KIND_PINNED_NOTES = 10001

/** 固定できる件数、表示する件数（docs/pinned-notes-design.md P4）。 */
internal const val MAX_PINNED_NOTES = 5

/** タグから固定した投稿の id を古い順で返す。64桁の小文字16進でないもの・重複は除く。 */
internal fun parsePinnedNoteIds(tags: List<List<String>>): List<String> =
    tags.mapNotNull { tag -> tag.getOrNull(1)?.takeIf { tag.firstOrNull() == "e" && isFullEventId(it) } }.distinct()

/**
 * [previousTags] の `e` を [ids] の順で置き換える。`e` 以外のタグは順番ごと前に残し、`e` は末尾に並べる。
 * 残る id は元のタグ（リレーヒント付き）をそのまま使う。
 */
internal fun buildPinnedNoteTags(previousTags: List<List<String>>, ids: List<String>): List<List<String>> {
    val previousEventTags = previousTags
        .filter { it.firstOrNull() == "e" && it.size >= 2 }
        .associateBy { it[1] }
    return previousTags.filterNot { it.firstOrNull() == "e" } +
        ids.map { id -> previousEventTags[id] ?: listOf("e", id) }
}

internal sealed interface PinChange {
    data class Pin(val id: String) : PinChange
    data class Unpin(val ids: Set<String>) : PinChange
}

internal sealed interface PinChangeResult {
    data class Updated(val ids: List<String>) : PinChangeResult

    /** すでに固定済み、またはすでに外れている。 */
    data object Unchanged : PinChangeResult

    /** 固定が上限に達している（P4）。 */
    data object LimitReached : PinChangeResult
}

/** 古い順の id 一覧に変更を当てる。固定は末尾に足す（NIP-51 の「古い順に追加」）。 */
internal fun List<String>.applyPinChange(change: PinChange, limit: Int = MAX_PINNED_NOTES): PinChangeResult = when (change) {
    is PinChange.Pin -> when {
        change.id in this -> PinChangeResult.Unchanged
        size >= limit -> PinChangeResult.LimitReached
        else -> PinChangeResult.Updated(this + change.id)
    }
    is PinChange.Unpin -> {
        val remaining = filterNot { it in change.ids }
        if (remaining.size == size) PinChangeResult.Unchanged else PinChangeResult.Updated(remaining)
    }
}

/** 表示の並び。最後に固定したものを先にし、上限まで。 */
internal fun pinnedNotesForDisplay(ids: List<String>, limit: Int = MAX_PINNED_NOTES): List<String> =
    ids.asReversed().take(limit)

/** プロフィールに出す固定した投稿。[unusableIds] は出せない（無い・作者が違う・kind 1 でない）と分かった id。 */
internal data class PinnedNotesResolution(
    val events: List<NostrEvent>,
    val unusableIds: List<String>,
)

/**
 * [displayIds] の順で、[author] の kind 1 だけを出す（P7・P8）。
 * どのリレーにも無いと確かめられた id（[confirmedMissing]）と、作者や kind が違う id は出せないものとして数える。
 * 答えのないリレーがあっただけの id は、出せないとは決めない。
 */
internal fun resolvePinnedNotes(
    displayIds: List<String>,
    found: Map<String, NostrEvent>,
    confirmedMissing: Set<String>,
    author: String,
): PinnedNotesResolution {
    val events = mutableListOf<NostrEvent>()
    val unusable = mutableListOf<String>()
    displayIds.forEach { id ->
        val event = found[id]
        when {
            event != null && event.pubkey == author && event.kind == 1 -> events += event
            event != null -> unusable += id
            id in confirmedMissing -> unusable += id
        }
    }
    return PinnedNotesResolution(events, unusable)
}
