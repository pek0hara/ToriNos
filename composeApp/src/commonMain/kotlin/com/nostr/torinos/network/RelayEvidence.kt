package com.nostr.torinos.network

import com.nostr.torinos.model.NostrEvent

/*
 * その人の投稿がどこにあるかの手がかり（docs/author-relay-evidence-design.md）。
 * 宣言（kind:10002）・観測（OutboxRelayObservations）・おすすめ（ここ）の3つで選ぶ。
 */

/**
 * クライアントが既定のまま公開する kind:10002 のリレーの組。ソースで確かめたものだけを入れる。
 * - Damus の全体向けの既定。日本向けの既定（wirednet・yabu.me・kojira）で投稿しながら、こちらを公開したままのアカウントがある。
 */
internal val CLIENT_DEFAULT_RELAY_LISTS: List<Set<String>> = listOf(
    setOf("wss://relay.damus.io", "wss://nostr.land", "wss://nostr.wine", "wss://nos.lol"),
)

/** [urls] がどれかのクライアントの既定と同じ組か。順と末尾の `/` は問わない。1本でも違えば本人が手を入れたものとみなす。 */
internal fun isClientDefaultRelayList(urls: Collection<String>): Boolean {
    val normalized = urls.mapNotNullTo(HashSet(), ::normalizeRelayUrl)
    return normalized.isNotEmpty() && CLIENT_DEFAULT_RELAY_LISTS.any { it == normalized }
}

/** 振り分けに使う write リレー。既定のままの宣言なら空（分からない＝使用中の全リレーから読む）。 */
internal fun trustedWriteRelays(writeRelayUrls: Set<String>): Set<String> =
    if (isClientDefaultRelayList(writeRelayUrls)) emptySet() else writeRelayUrls

/** [writeRelayUrlsOf] のうち、振り分けに使ってよいもの（[trustedWriteRelays]）。 */
internal fun trustedWriteRelayUrlsOf(event: NostrEvent): List<String> =
    writeRelayUrlsOf(event).takeUnless(::isClientDefaultRelayList).orEmpty()

/** 宣言の外を探すときに足すリレー。ToriNos の既定のリレー（日本のリレーを含む）。 */
internal fun recommendedRelayUrls(): List<String> = RelayStore.defaults.map { it.url }

/** kind 0/3/10002 を集めている索引リレー。 */
internal val INDEXER_RELAYS = listOf("wss://purplepag.es", "wss://directory.yabu.me")
