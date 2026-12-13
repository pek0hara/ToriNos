package com.nostr.torinos.network

import com.nostr.torinos.model.NostrEvent

internal data class FollowEventEdit(
    val content: String,
    val tags: List<List<String>>,
)

/** Damus と同様に、既存の kind:3 の対象 p タグだけを変更する。 */
internal fun editFollowEvent(
    event: NostrEvent,
    pubkey: String,
    shouldFollow: Boolean,
): FollowEventEdit? {
    require(event.kind == 3) { "kind:3 以外はフォロー更新に使用できません" }

    val matchingTag: (List<String>) -> Boolean = { tag ->
        tag.size >= 2 && tag[0] == "p" && tag[1] == pubkey
    }
    val updatedTags = if (shouldFollow) {
        if (event.tags.any(matchingTag)) return null
        event.tags + listOf(listOf("p", pubkey))
    } else {
        event.tags.filterNot(matchingTag)
    }

    if (updatedTags == event.tags) return null
    return FollowEventEdit(content = event.content, tags = updatedTags)
}

internal fun NostrEvent.followedPubkeys(): Set<String> = tags.followedPubkeys()

internal fun List<List<String>>.followedPubkeys(): Set<String> =
    asSequence()
        .filter { it.size >= 2 && it[0] == "p" }
        .map { it[1] }
        .toSet()

internal fun NostrEvent.isNewerThan(other: NostrEvent?): Boolean =
    other == null || createdAt > other.createdAt || (createdAt == other.createdAt && id < other.id)

internal fun NostrEvent.isNewerThan(other: NostrEvent?, fallbackCreatedAt: Long): Boolean =
    if (other != null) isNewerThan(other) else createdAt >= fallbackCreatedAt

/**
 * 自分の kind:3 を問い合わせるリレー。設定中のリレーに、おすすめ（既定のリレー）と索引リレーを足す
 * （docs/author-relay-evidence-design.md 4.4）。
 * ほかのクライアント（Damus など）で作ったアカウントは、kind:10002 の書き込みリレーに kind:3 が無く、
 * よそのリレーにだけ残っていることがある。設定中のリレーだけに聞くと見つからず、
 * 全部が EOSE を返すと「無い」と決めて空から作り、既存のフォローを消してしまう。
 */
internal fun ownFollowListQueryRelayUrls(
    enabledRelayUrls: Collection<String>,
    defaultRelayUrls: Collection<String>,
): Set<String> =
    (enabledRelayUrls + defaultRelayUrls + INDEXER_RELAYS)
        .mapNotNullTo(LinkedHashSet(), ::normalizeRelayUrl)

/** 自分の kind:3 を読むときの購読先（[ownFollowListQueryRelayUrls]）。 */
internal suspend fun ownFollowListRelayTarget(): RelayTarget = RelayTarget.Explicit(
    ownFollowListQueryRelayUrls(
        enabledRelayUrls = NostrRepository.targetRelayUrls(RelayTarget.AllEnabled),
        defaultRelayUrls = recommendedRelayUrls(),
    ),
)

/** フォロー更新の元にする kind:3。 */
internal sealed interface FollowListBase {
    data class Existing(val event: NostrEvent) : FollowListBase

    /** 全リレーが EOSE を返し、どこにも kind:3 が無いと確かめられた。 */
    data object ConfirmedEmpty : FollowListBase

    /** 既存の kind:3 があるかもしれない。空から作ると既存のフォローを消すおそれがある。 */
    data object Unknown : FollowListBase
}

/**
 * 既存の kind:3 が無いときに空から作ってよいかを決める。
 * CLOSED や時間切れは「無い」の根拠にしない。全リレーが EOSE を返したときだけ空とみなす。
 */
internal fun resolveFollowListBase(
    accountPubkey: String,
    loadedEvent: NostrEvent?,
    knownFollows: Set<String>,
    targetRelayUrls: Set<String>,
    storedEndRelayUrls: Set<String>,
): FollowListBase {
    loadedEvent?.takeIf { it.kind == 3 && it.pubkey == accountPubkey }
        ?.let { return FollowListBase.Existing(it) }
    if (knownFollows.isNotEmpty()) return FollowListBase.Unknown
    if (targetRelayUrls.isEmpty() || !storedEndRelayUrls.containsAll(targetRelayUrls)) {
        return FollowListBase.Unknown
    }
    return FollowListBase.ConfirmedEmpty
}

/** 初めての kind:3 を作るときの編集元（署名前の空のリスト）。 */
internal fun emptyFollowListTemplate(accountPubkey: String): NostrEvent = NostrEvent(
    id = "",
    pubkey = accountPubkey,
    createdAt = 0L,
    kind = 3,
    tags = emptyList(),
    content = "",
    sig = "",
)

/** 既存のフォロー一覧があるか確かめられず、ユーザーに「はじめてか」を聞く必要がある。 */
class FollowListNotFoundException :
    Exception("応答のないリレーがあり既存のフォロー一覧を確認できないため、更新を中止しました")

/**
 * フォロー更新の編集元を決める。
 * 確かめられないときは、ユーザーが「はじめてのフォロー」と答えた場合だけ空から作る。
 * 手元にフォローが見えているなら、答えにかかわらず空からは作らない（それが消えるため）。
 */
internal fun followEditBaseEvent(
    accountPubkey: String,
    base: FollowListBase,
    allowStartingNewList: Boolean,
    knownFollows: Set<String>,
): NostrEvent = when (base) {
    is FollowListBase.Existing -> base.event
    FollowListBase.ConfirmedEmpty -> emptyFollowListTemplate(accountPubkey)
    FollowListBase.Unknown ->
        if (allowStartingNewList && knownFollows.isEmpty()) {
            emptyFollowListTemplate(accountPubkey)
        } else {
            throw FollowListNotFoundException()
        }
}
