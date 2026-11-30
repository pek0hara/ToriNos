package com.nostr.torinos.emoji

internal const val MAX_RECENT_REACTIONS = 24

/** 同一アドレスがあれば置き換え、なければ末尾に登録する。絵文字が1つもないセットは登録しない。 */
internal fun EmojiPreferences.registerSet(set: RegisteredEmojiSet): EmojiPreferences {
    val normalized = set.normalized() ?: return this
    val index = sets.indexOfFirst { it.address == normalized.address }
    val updatedSets = if (index < 0) sets + normalized else sets.toMutableList().also { it[index] = normalized }
    if (updatedSets == sets && normalized.address !in unresolvedSetAddresses) return this
    return copy(
        sets = updatedSets,
        unresolvedSetAddresses = unresolvedSetAddresses - normalized.address,
        revision = revision + 1,
    )
}

/** アドレスが一致するセットだけを外す。他のセットの絵文字には触れない。 */
internal fun EmojiPreferences.unregisterSet(address: EmojiSetAddress): EmojiPreferences {
    if (!isRegistered(address) && address !in unresolvedSetAddresses) return this
    return copy(
        sets = sets.filterNot { it.address == address },
        unresolvedSetAddresses = unresolvedSetAddresses - address,
        revision = revision + 1,
    )
}

internal fun EmojiPreferences.toggleFavorite(emoji: CustomEmoji): EmojiPreferences {
    val normalized = emoji.normalizedOrNull() ?: return this
    val updated = if (isFavorite(normalized)) {
        favorites.filterNot { it.sameEmojiAs(normalized) }
    } else {
        favorites + normalized
    }
    return copy(favorites = updated, revision = revision + 1)
}

/** Unicode 絵文字のお気に入りを付け外しする。端末の中だけなので revision は変えない（E6）。 */
internal fun EmojiPreferences.toggleUnicodeFavorite(value: String): EmojiPreferences {
    val normalized = value.trim().takeIf { it.isNotEmpty() } ?: return this
    val updated = if (normalized in unicodeFavorites) unicodeFavorites - normalized else unicodeFavorites + normalized
    return copy(unicodeFavorites = updated)
}

/** 使ったリアクションを [usedAt]（秒）で記録する。同期対象ではないため revision は変えない。 */
internal fun EmojiPreferences.recordUse(reaction: RecentReaction, usedAt: Long): EmojiPreferences {
    val normalized = reaction.normalized() ?: return this
    return copy(recentUses = orderedRecentUses(listOf(RecentUse(normalized, usedAt)) + recentUses))
}

/**
 * リレーから取れた自分のリアクションを「最近使った」に混ぜる（docs/recent-emoji-from-reactions-design.md）。
 *
 * - 今のデフォルトのリアクションと同じものは入れない（デフォルトで送った分は記録しないため）。
 * - 端末の分は消さない。同じリアクションは新しいほうの時刻を残し、時刻の新しい順に上限まで残す。
 * - [fetchedUntil] は取れた kind 7 の最新の created_at。[EmojiPreferences.reactionsFetchedUntil] は戻さない。
 * - 同期対象ではないため revision は変えない。
 */
internal fun EmojiPreferences.mergeRemoteReactions(remote: List<RecentUse>, fetchedUntil: Long?): EmojiPreferences {
    val defaultKey = defaultReaction?.normalized()?.key
    val accepted = remote.mapNotNull { use ->
        use.reaction.normalized()?.takeIf { it.key != defaultKey }?.let { use.copy(reaction = it) }
    }
    val until = listOfNotNull(reactionsFetchedUntil, fetchedUntil).maxOrNull()
    if (accepted.isEmpty() && until == reactionsFetchedUntil) return this
    val merged = if (accepted.isEmpty()) recentUses else orderedRecentUses(recentUses + accepted)
    return copy(recentUses = merged, reactionsFetchedUntil = until)
}

/** 時刻の新しい順（同じ時刻なら元の並び順）に並べ、同じリアクションは先頭の1件だけを上限まで残す。 */
private fun orderedRecentUses(uses: List<RecentUse>): List<RecentUse> =
    uses.sortedByDescending { it.usedAt }
        .distinctBy { it.reaction.key }
        .take(MAX_RECENT_REACTIONS)

/** ハートボタンのタップで送るリアクションを変える。`null` と正規化できない値はいいね。同期対象ではない。 */
internal fun EmojiPreferences.setDefaultReaction(reaction: RecentReaction?): EmojiPreferences {
    val normalized = reaction?.normalized()
    return if (normalized == defaultReaction) this else copy(defaultReaction = normalized)
}

/**
 * リレーの kind 10030 から得た内容を取り込む。
 *
 * 未送信の変更（[EmojiPreferences.hasUnsyncedChanges]）があるときは端末側を優先して何もしない。
 * 取り込んだ場合は、その時点を送信済みとして扱う。
 */
internal fun EmojiPreferences.applyRemote(
    favorites: List<CustomEmoji>,
    sets: List<RegisteredEmojiSet>,
    unresolved: Set<EmojiSetAddress>,
): EmojiPreferences {
    if (hasUnsyncedChanges) return this
    val normalizedSets = sets.mapNotNull { it.normalized() }.distinctBy { it.address }
    val resolvedAddresses = normalizedSets.map { it.address }.toSet()
    // 取得できたが絵文字が空のセットも、参照は失わないよう未解決として残す。
    val emptyAddresses = sets.map { it.address }.toSet() - resolvedAddresses
    return copy(
        sets = normalizedSets,
        favorites = favorites.mapNotNull { it.normalizedOrNull() }.distinctBy { it.identity },
        unresolvedSetAddresses = (unresolved + emptyAddresses) - resolvedAddresses,
        syncedRevision = revision,
    )
}

/** [sentRevision] 時点の内容をリレーへ送信できた。 */
internal fun EmojiPreferences.markSynced(sentRevision: Long): EmojiPreferences =
    if (sentRevision <= syncedRevision) this else copy(syncedRevision = minOf(sentRevision, revision))

private fun RegisteredEmojiSet.normalized(): RegisteredEmojiSet? {
    val emojis = emojis.mapNotNull { it.normalizedOrNull() }.distinctBy { it.identity }
    if (emojis.isEmpty()) return null
    return copy(title = title.trim().ifBlank { address.identifier }, emojis = emojis)
}

private fun RecentReaction.normalized(): RecentReaction? = when (this) {
    is RecentReaction.Unicode -> value.trim().takeIf { it.isNotBlank() }?.let { RecentReaction.Unicode(it) }
    is RecentReaction.Custom -> emoji.normalizedOrNull()?.let { RecentReaction.Custom(it) }
}
