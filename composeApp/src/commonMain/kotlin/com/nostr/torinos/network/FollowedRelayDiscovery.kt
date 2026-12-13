package com.nostr.torinos.network

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.util.appLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.time.Clock

sealed interface FollowedRelayDiscoveryResult {
    data class Completed(val addedCount: Int) : FollowedRelayDiscoveryResult
    data object NothingToFetch : FollowedRelayDiscoveryResult
}

/**
 * フォロー先が公開している NIP-65 リレーリストを取得し、
 * 未登録の URL をリレー設定へ無効状態で追加する。
 */
object FollowedRelayDiscovery {
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }
    private var generation = 0L

    suspend fun discover(
        ownPubkey: String?,
        followRepository: FollowRepository,
        relayStore: AccountRelayStore,
        forceRefresh: Boolean = false,
    ): FollowedRelayDiscoveryResult =
        mutex.withLock {
            relayStore.isLoaded.first { it }
            check(withTimeoutOrNull(FOLLOW_LOAD_TIMEOUT_MS) {
                followRepository.loaded.first { it }
            } != null) {
                "フォロー一覧を取得できませんでした"
            }

            ownPubkey ?: return@withLock FollowedRelayDiscoveryResult.NothingToFetch
            val followedPubkeys = followRepository.followedPubkeys.value
            if (followedPubkeys.isEmpty()) {
                return@withLock FollowedRelayDiscoveryResult.NothingToFetch
            }

            val fetchResult = refreshLocked(ownPubkey, followedPubkeys, forceRefresh)
                ?: return@withLock FollowedRelayDiscoveryResult.NothingToFetch
            val addedCount = relayStore.addDiscoveredRelayUrls(fetchResult.discoveredRelayUrls)
            FollowedRelayDiscoveryResult.Completed(addedCount)
        }

    /**
     * フォロー中フィードの割り当て（docs/feed-outbox-assignment-design.md 7章）のため、[pubkeys] のうち
     * キャッシュに無いか古い人のリレーリストを取り直す。見つけたリレーはリレー設定へ足さない。失敗は無視する。
     */
    suspend fun refreshWriteRelays(ownPubkey: String, pubkeys: Set<String>) {
        if (pubkeys.isEmpty()) return
        mutex.withLock {
            try {
                refreshLocked(ownPubkey, pubkeys, forceRefresh = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                appLog("[FollowedRelayDiscovery] refreshWriteRelays failed: ${error.message}")
            }
        }
    }

    /**
     * キャッシュ済みの write リレー（kind:10002 の marker なしか `write`）。取得済みで持っていない人は空集合、
     * まだ取っていない人はキーが無い。クライアントの既定のままの宣言は空にする（[trustedWriteRelays]）。
     */
    suspend fun writeRelays(ownPubkey: String): Map<String, Set<String>> =
        loadCache(ownPubkey).writeRelayUrlsByPubkey.mapValues { (_, urls) -> trustedWriteRelays(urls.toSet()) }

    /** [followedPubkeys] のうちキャッシュに無いか古い人を取り直し、キャッシュを更新する。取る人がいなければ null。 */
    private suspend fun refreshLocked(
        ownPubkey: String,
        followedPubkeys: Set<String>,
        forceRefresh: Boolean,
    ): FetchResult? {
        val now = Clock.System.now().epochSeconds
        val cache = loadCache(ownPubkey)
        val targets = if (forceRefresh) {
            followedPubkeys
        } else {
            followedPubkeys.filterTo(linkedSetOf()) { pubkey ->
                // 利用人数の集計・割り当てに使うリレー一覧を持たない旧キャッシュは取り直す。
                if (pubkey !in cache.relayUrlsByPubkey || pubkey !in cache.writeRelayUrlsByPubkey) return@filterTo true
                val lastFetchedAt = cache.fetchedAtByPubkey[pubkey] ?: return@filterTo true
                now - lastFetchedAt >= CACHE_TTL_SECONDS
            }
        }
        if (targets.isEmpty()) return null

        val relayUrls = NostrRepository.targetRelayUrls(RelayTarget.AllEnabled)
        check(relayUrls.isNotEmpty()) {
            "有効なリレーがありません"
        }

        val fetchResult = fetchRelayLists(
            pubkeys = targets.sorted(),
            expectedRelayUrls = relayUrls,
        )
        check(fetchResult.completedPubkeys.isNotEmpty()) {
            "フォロー先のリレー情報を取得できませんでした"
        }

        fun <V> Map<String, V>.updated(fetched: (String) -> V): Map<String, V> =
            filterKeys { it in followedPubkeys }
                .toMutableMap()
                .apply { fetchResult.completedPubkeys.forEach { pubkey -> put(pubkey, fetched(pubkey)) } }

        saveCache(
            ownPubkey,
            DiscoveryCache(
                fetchedAtByPubkey = cache.fetchedAtByPubkey.updated { now },
                relayUrlsByPubkey = cache.relayUrlsByPubkey.updated { fetchResult.relayUrlsByPubkey[it].orEmpty() },
                writeRelayUrlsByPubkey = cache.writeRelayUrlsByPubkey.updated {
                    fetchResult.writeRelayUrlsByPubkey[it].orEmpty()
                },
            ),
        )
        return fetchResult
    }

    /** キャッシュ済みのフォロー先リレーリストを、リレーごとの利用者一覧に逆引きする。 */
    suspend fun relayUsers(
        ownPubkey: String?,
        followedPubkeys: Set<String>,
    ): Map<String, List<String>> {
        ownPubkey ?: return emptyMap()
        return relayUsersByUrl(
            relayUrlsByPubkey = loadCache(ownPubkey).relayUrlsByPubkey,
            followedPubkeys = followedPubkeys,
        )
    }

    private suspend fun fetchRelayLists(
        pubkeys: List<String>,
        expectedRelayUrls: Set<String>,
    ): FetchResult = coroutineScope {
        val requestGeneration = ++generation
        val batches = pubkeys.chunked(AUTHOR_BATCH_SIZE)
        val expectedPubkeys = pubkeys.toSet()
        val subscriptionIds = batches.indices.map { index ->
            "followed-relays-$requestGeneration-$index"
        }
        val latestEvents = mutableMapOf<String, NostrEvent>()
        val completedRelays = subscriptionIds.associateWith { mutableSetOf<String>() }.toMutableMap()
        val stateMutex = Mutex()
        val enoughResponses = CompletableDeferred<Unit>()

        val eventJobs = subscriptionIds.map { subscriptionId ->
            launch(start = CoroutineStart.UNDISPATCHED) {
                NostrRepository.events(subscriptionId).collect { event ->
                    if (event.kind != RELAY_LIST_KIND || event.pubkey !in expectedPubkeys) return@collect
                    stateMutex.withLock {
                        val current = latestEvents[event.pubkey]
                        if (current == null ||
                            event.createdAt > current.createdAt ||
                            (event.createdAt == current.createdAt && event.id > current.id)
                        ) {
                            latestEvents[event.pubkey] = event
                        }
                        if (shouldCompleteFollowedRelayFetch(
                                completedRelaysByBatch = completedRelays.values,
                                expectedRelayUrls = expectedRelayUrls,
                            )
                        ) {
                            enoughResponses.complete(Unit)
                        }
                    }
                }
            }
        }
        val eoseJobs = subscriptionIds.map { subscriptionId ->
            launch(start = CoroutineStart.UNDISPATCHED) {
                NostrRepository.eoseRelays(subscriptionId).collect { relayUrl ->
                    stateMutex.withLock {
                        completedRelays.getValue(subscriptionId) += relayUrl
                        if (shouldCompleteFollowedRelayFetch(
                                completedRelaysByBatch = completedRelays.values,
                                expectedRelayUrls = expectedRelayUrls,
                            )
                        ) {
                            enoughResponses.complete(Unit)
                        }
                    }
                }
            }
        }

        try {
            batches.forEachIndexed { index, authors ->
                NostrRepository.subscribe(
                    subscriptionId = subscriptionIds[index],
                    filter = NostrFilter(
                        kinds = listOf(RELAY_LIST_KIND),
                        authors = authors,
                        limit = authors.size,
                    ),
                )
            }
            withTimeoutOrNull(FETCH_TIMEOUT_MS) { enoughResponses.await() }
        } finally {
            eventJobs.forEach { it.cancel() }
            eoseJobs.forEach { it.cancel() }
            subscriptionIds.forEach { NostrRepository.closeSuspending(it) }
        }

        val (completedPubkeys, relayUrlsByPubkey, writeRelayUrlsByPubkey) = stateMutex.withLock {
            val completedSubscriptionIds = completedRelays
                .filterValues { it.containsAll(expectedRelayUrls) }
                .keys
            val completed = buildSet {
                addAll(latestEvents.keys)
                addAll(
                    batches.filterIndexed { index, _ -> subscriptionIds[index] in completedSubscriptionIds }
                        .flatten(),
                )
            }
            val relayUrls = latestEvents.mapValues { (_, event) ->
                event.tags.mapNotNull { tag ->
                    tag.takeIf { it.size >= 2 && it[0] == "r" }
                        ?.get(1)
                        ?.let(::normalizeRelayUrl)
                }.distinct()
            }
            Triple(completed, relayUrls, latestEvents.mapValues { (_, event) -> writeRelayUrlsOf(event) })
        }
        FetchResult(
            completedPubkeys = completedPubkeys,
            relayUrlsByPubkey = relayUrlsByPubkey,
            writeRelayUrlsByPubkey = writeRelayUrlsByPubkey,
        )
    }

    private suspend fun loadCache(ownPubkey: String): DiscoveryCache =
        runCatching {
            LocalSettingsStorage.getString(cacheKey(ownPubkey))
                ?.let { json.decodeFromString<DiscoveryCache>(it) }
        }.getOrNull() ?: DiscoveryCache()

    private suspend fun saveCache(ownPubkey: String, cache: DiscoveryCache) {
        LocalSettingsStorage.putString(cacheKey(ownPubkey), json.encodeToString(cache))
    }

    private fun cacheKey(ownPubkey: String): String = "$CACHE_KEY_PREFIX$ownPubkey"

    @Serializable
    private data class DiscoveryCache(
        val fetchedAtByPubkey: Map<String, Long> = emptyMap(),
        val relayUrlsByPubkey: Map<String, List<String>> = emptyMap(),
        val writeRelayUrlsByPubkey: Map<String, List<String>> = emptyMap(),
    )

    private data class FetchResult(
        val completedPubkeys: Set<String>,
        val relayUrlsByPubkey: Map<String, List<String>>,
        val writeRelayUrlsByPubkey: Map<String, List<String>>,
    ) {
        val discoveredRelayUrls: List<String>
            get() = relayUrlsByPubkey.values.flatten().distinct()
    }

    private const val RELAY_LIST_KIND = 10002
    private const val AUTHOR_BATCH_SIZE = 100
    private const val FETCH_TIMEOUT_MS = 10_000L
    private const val FOLLOW_LOAD_TIMEOUT_MS = 15_000L
    private const val CACHE_TTL_SECONDS = 24 * 60 * 60L
    private const val CACHE_KEY_PREFIX = "followed_relay_discovery_"
}

/** kind:10002 の write リレー。marker なしは読み書き両方、`read` だけのものは除く。 */
internal fun writeRelayUrlsOf(event: NostrEvent): List<String> =
    event.tags.mapNotNull { tag ->
        tag.takeIf { it.size >= 2 && it[0] == "r" && it.getOrNull(2).let { marker -> marker.isNullOrBlank() || marker == "write" } }
            ?.get(1)
            ?.let(::normalizeRelayUrl)
    }.distinct()

internal fun shouldCompleteFollowedRelayFetch(
    completedRelaysByBatch: Collection<Set<String>>,
    expectedRelayUrls: Set<String>,
): Boolean = expectedRelayUrls.isNotEmpty() &&
    completedRelaysByBatch.isNotEmpty() &&
    completedRelaysByBatch.all { it.containsAll(expectedRelayUrls) }

internal fun relayUsersByUrl(
    relayUrlsByPubkey: Map<String, List<String>>,
    followedPubkeys: Set<String>,
): Map<String, List<String>> {
    val users = mutableMapOf<String, MutableList<String>>()
    relayUrlsByPubkey.forEach { (pubkey, urls) ->
        if (pubkey !in followedPubkeys) return@forEach
        urls.toSet().forEach { url -> users.getOrPut(url) { mutableListOf() } += pubkey }
    }
    return users
}
