package com.nostr.torinos.network.outbox

import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.network.DisplayPreferencesStore
import com.nostr.torinos.network.FollowedRelayDiscovery
import com.nostr.torinos.network.OutboxRelayObservations
import com.nostr.torinos.network.trustedWriteRelayUrlsOf
import com.nostr.torinos.network.trustedWriteRelays
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlin.time.Clock

/** 投稿者ごとの振り分けに使う情報（docs/relay-selection-outbox-design.md 4.2）。 */
internal interface AuthorRelaySource {
    /** 投稿者ごとに読む本数。null なら振り分けない（全リレー）。 */
    suspend fun redundancy(): Int?

    /** 手元にある write リレー。分からない人はキーなし（全リレー扱い）。分からない・古い人は裏で取り直す。 */
    suspend fun writeRelays(pubkeys: Collection<String>): Map<String, Set<String>>

    /** 手元にある read リレー（`#p` の振り分け用、4.4）。分からない人はキーなし。 */
    suspend fun readRelays(pubkeys: Collection<String>): Map<String, Set<String>>

    /** フォロー中フィードが学んだ、宣言とずれた取得先。 */
    suspend fun observedRelays(): Map<String, Set<String>>
}

/**
 * フォロー先は [FollowedRelayDiscovery] のキャッシュ、それ以外は [RelayListFetcher] から引く。
 *
 * フォロー先のキャッシュは取り直すと渡した人以外を消すので、ここからはフォロー全員を渡して取り直す（4.2.1）。
 */
internal class AuthorRelayDirectory(
    private val followed: () -> Set<String>,
    private val followedWriteRelays: suspend () -> Map<String, Set<String>>,
    private val refreshFollowed: suspend (Set<String>) -> Unit,
    private val relayLists: RelayListFetcher,
    private val scope: CoroutineScope,
    private val redundancySetting: suspend () -> Int?,
    private val observed: suspend () -> Map<String, Set<String>>,
) : AuthorRelaySource {
    override suspend fun redundancy(): Int? = redundancySetting()

    override suspend fun writeRelays(pubkeys: Collection<String>): Map<String, Set<String>> {
        val wanted = pubkeys.distinct()
        val follows = followed()
        // クライアントの既定のままの宣言は信じない（docs/author-relay-evidence-design.md 4.1）。
        val fromFollows = followedWriteRelays()
            .filterKeys { it in wanted && it in follows }
            .mapValues { (_, urls) -> trustedWriteRelays(urls) }
        val rest = wanted.filter { it !in fromFollows }
        val known = relayLists.known(rest)
        val missingFollowed = rest.filter { it in follows && it !in known }
        if (missingFollowed.isNotEmpty()) scope.launch { refreshFollowed(follows) }
        val others = rest.filter { it !in follows }
        if (others.isNotEmpty()) scope.launch { relayLists.fetchMissing(others) }
        val result = linkedMapOf<String, Set<String>>()
        wanted.forEach { pubkey ->
            fromFollows[pubkey]?.let { result[pubkey] = it; return@forEach }
            if (pubkey in known) result[pubkey] = known[pubkey]?.let(::trustedWriteRelayUrlsOf)?.toSet().orEmpty()
        }
        return result
    }

    override suspend fun readRelays(pubkeys: Collection<String>): Map<String, Set<String>> {
        val wanted = pubkeys.distinct()
        val known = relayLists.known(wanted)
        if (wanted.any { it !in known }) scope.launch { relayLists.fetchMissing(wanted) }
        return known.mapValues { (_, event) -> event?.let(::readRelayUrlsOf)?.toSet().orEmpty() }
    }

    override suspend fun observedRelays(): Map<String, Set<String>> = observed()

    companion object {
        /** 端末の設定とキャッシュを使う。[ownPubkey] が null（ゲスト）ならフォロー先は無い。 */
        fun forAccount(
            ownPubkey: String?,
            followed: () -> Set<String>,
            scope: CoroutineScope,
            relayLists: RelayListFetcher = SharedRelayListFetcher,
        ): AuthorRelayDirectory = AuthorRelayDirectory(
            followed = { if (ownPubkey == null) emptySet() else followed() - ownPubkey },
            followedWriteRelays = { ownPubkey?.let { FollowedRelayDiscovery.writeRelays(it) }.orEmpty() },
            refreshFollowed = { follows -> ownPubkey?.let { FollowedRelayDiscovery.refreshWriteRelays(it, follows) } },
            relayLists = relayLists,
            scope = scope,
            redundancySetting = {
                DisplayPreferencesStore.awaitLoaded()
                DisplayPreferencesStore.feedRelayRedundancy.value.relays
            },
            observed = {
                ownPubkey?.let { OutboxRelayObservations.observed(it, Clock.System.now().epochSeconds) }.orEmpty()
            },
        )
    }
}

/** アプリ全体で1つ。取得中の人の待ち合わせと、この起動で確かめた人を共有する。 */
internal val SharedRelayListFetcher: RelayListFetcher by lazy { RelayListFetcher() }

/**
 * [filters] を [relays] へ振り分ける。本数が「すべて」なら振り分けない。
 * `authors` は write リレー（＋観測した取得先）、`#p` は read リレーで割り当てる。
 * 落ちたリレーを除くときは、[relays] から外して呼ぶ（4.6）。
 */
internal suspend fun AuthorRelaySource.route(filters: List<NostrFilter>, relays: List<String>): RoutedFilters {
    val redundancy = redundancy() ?: return RoutedFilters.unrouted(filters, relays)
    val authors = filters.flatMap { it.authors.orEmpty() }.distinct()
    val recipients = filters.filter { it.authors == null }.flatMap { it.pTags.orEmpty() }.distinct()
    val authorRelays = if (authors.isEmpty()) emptyMap() else {
        assignAuthorsToRelays(authors, writeRelays(authors), observedRelays(), relays, redundancy)
    }
    val recipientRelays = if (recipients.isEmpty()) emptyMap() else {
        assignAuthorsToRelays(recipients, readRelays(recipients), emptyMap(), relays, redundancy)
    }
    return routeFilters(filters, relays, authorRelays, recipientRelays)
}
