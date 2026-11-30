package com.nostr.torinos.emoji

/** 同一性は (shortcode, imageUrl)。 */
internal val CustomEmoji.identity: Pair<String, String> get() = normalizeShortcode(shortcode) to imageUrl.trim()

internal fun CustomEmoji.sameEmojiAs(other: CustomEmoji): Boolean = identity == other.identity

internal fun CustomEmoji.normalizedOrNull(): CustomEmoji? {
    val shortcode = normalizeShortcode(shortcode)
    val imageUrl = imageUrl.trim()
    return if (shortcode.isBlank() || imageUrl.isBlank()) null else CustomEmoji(shortcode, imageUrl)
}

/** 登録済みの kind 30030 絵文字セット。 */
data class RegisteredEmojiSet(
    val address: EmojiSetAddress,
    val title: String,
    val emojis: List<CustomEmoji>,
)

/**
 * 最近使ったリアクション。端末内だけに保存し、リレーへは送らない（決定事項 D4）。
 * リレーにある自分の kind 7 から取り込んだ分も混ざる（docs/recent-emoji-from-reactions-design.md）。
 */
sealed interface RecentReaction {
    val key: String

    data class Unicode(val value: String) : RecentReaction {
        override val key: String get() = "unicode:$value"
    }

    data class Custom(val emoji: CustomEmoji) : RecentReaction {
        override val key: String get() = "custom:${emoji.shortcode}:${emoji.imageUrl}"
    }
}

/** 「最近使った」の1件。[usedAt] は使った時刻（秒）。時刻が分からない旧データは 0。 */
data class RecentUse(val reaction: RecentReaction, val usedAt: Long)

/**
 * アカウントごとのカスタム絵文字設定。
 *
 * [revision] は端末で同期対象（セット・お気に入り）を変更するたびに増え、[syncedRevision] はリレーへ
 * 送信済み、またはリレーの内容を取り込んだ時点の値。`revision > syncedRevision` なら未送信の変更がある。
 *
 * [defaultReaction] はハートボタンのタップで送るリアクション。`null` はいいね（`+`）。
 * 端末内だけに保存し、同期しない。
 *
 * [recentUses] は時刻の新しい順。[reactionsFetchedUntil] はリレーから取れた自分の kind 7 の最新の
 * created_at（秒）で、次の取得の `since` に使う。
 */
data class EmojiPreferences(
    val sets: List<RegisteredEmojiSet> = emptyList(),
    val favorites: List<CustomEmoji> = emptyList(),
    val unresolvedSetAddresses: Set<EmojiSetAddress> = emptySet(),
    val recentUses: List<RecentUse> = emptyList(),
    val defaultReaction: RecentReaction? = null,
    val revision: Long = 0,
    val syncedRevision: Long = 0,
    val reactionsFetchedUntil: Long? = null,
    /**
     * お気に入りの Unicode 絵文字（追加した順）。kind 10030 にはカスタム絵文字しか入れられないので、端末の中だけに保存し、
     * 同期しない（docs/emoji-picker-sheet-update-design.md E6）。
     */
    val unicodeFavorites: List<String> = emptyList(),
) {
    /** 最近使ったリアクション（新しい順）。 */
    val recent: List<RecentReaction> get() = recentUses.map { it.reaction }

    /** 使える絵文字。優先順（お気に入り → セットの登録順）で、(shortcode, imageUrl) の重複を除く。 */
    val available: List<CustomEmoji> by lazy {
        (favorites + sets.flatMap { it.emojis }).distinctBy { it.identity }
    }

    val hasUnsyncedChanges: Boolean get() = revision > syncedRevision

    /** shortcode の既定解決。同じ shortcode が複数あれば [available] の先頭を使う。 */
    fun resolve(shortcode: String): CustomEmoji? {
        val normalized = normalizeShortcode(shortcode)
        return available.firstOrNull { it.shortcode == normalized }
    }

    fun isRegistered(address: EmojiSetAddress): Boolean = sets.any { it.address == address }

    /** 絵文字が含まれる登録済みセットのアドレス（登録順で最初のもの）。送信タグの4要素目に使う。 */
    fun setAddressOf(emoji: CustomEmoji): EmojiSetAddress? =
        sets.firstOrNull { set -> set.emojis.any { it.sameEmojiAs(emoji) } }?.address

    fun isFavorite(emoji: CustomEmoji): Boolean = favorites.any { it.sameEmojiAs(emoji) }

    fun isUnicodeFavorite(value: String): Boolean = value.trim() in unicodeFavorites
}
