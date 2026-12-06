package com.nostr.torinos.journal

import com.nostr.torinos.chat.BuzzLocalQuery
import com.nostr.torinos.chat.buzzLocalMatchRank
import com.nostr.torinos.chat.buzzNormalize
import com.nostr.torinos.chat.parseBuzzLocalQuery
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrProfile

/**
 * ジャーナルの手元検索の入力。取得済みのアクティビティだけを対象にし、リレーへは問い合わせない。
 * 語の分け方・正規化（大文字小文字・全角半角・カタカナとひらがな）・`-語` の除外は Buzz の手元検索と同じ。
 */
internal class JournalSearchQuery private constructor(private val parsed: BuzzLocalQuery) {
    /** [normalizedText]は[journalSearchNormalize]済みの文字列。 */
    fun matches(normalizedText: String): Boolean = buzzLocalMatchRank(normalizedText, parsed) != null

    companion object {
        /** 含むべき語が無ければ（空白だけなど）null。検索していない扱いにする。 */
        fun parse(raw: String): JournalSearchQuery? = parseBuzzLocalQuery(raw)?.let(::JournalSearchQuery)
    }
}

internal fun journalSearchNormalize(text: String): String = buzzNormalize(text)

/**
 * 行の検索対象の文字列（正規化済み）。本文、リポスト・いいねの対象の本文、行の人と対象の人の名前。
 * リポストの本文は埋め込みの JSON なので、そのままは使わず埋め込まれた投稿の本文にする。
 * 対象がまだ届いていなければ、その分は含めない（届いたら作り直す）。
 */
internal fun JournalActivity.journalSearchText(
    referencedEvents: Map<String, NostrEvent>,
    profiles: Map<String, NostrProfile>,
): String {
    val parts = mutableListOf<String>()
    fun addProfile(pubkey: String) {
        profiles[pubkey]?.let { profile ->
            profile.displayName?.let(parts::add)
            profile.name?.let(parts::add)
        }
    }
    val isRepost = event.kind == 6 || event.kind == 16
    if (!isRepost) parts += event.content
    addProfile(event.pubkey)
    if (isRepost || event.kind == 7) {
        val target = event.activityTargetId()?.let(referencedEvents::get) ?: event.embeddedRepostTarget()
        if (target != null) {
            parts += target.content
            addProfile(target.pubkey)
        }
    }
    return journalSearchNormalize(parts.joinToString("\n"))
}

/** 取得済みの全期間から、[members]の[kinds]に当たり[query]に一致する行。古い順。 */
internal fun JournalTimeline.search(
    query: JournalSearchQuery,
    kinds: Set<JournalActivityKind>,
    members: Set<String>?,
    referencedEvents: Map<String, NostrEvent>,
    profiles: Map<String, NostrProfile>,
): List<JournalActivity> =
    allEntries(kinds, members).filter { query.matches(it.journalSearchText(referencedEvents, profiles)) }
