package com.nostr.torinos.ui.feed

import com.nostr.torinos.emoji.fetchEventsFromRelays
import com.nostr.torinos.emoji.newestOrNull
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.network.NostrRepository
import com.nostr.torinos.network.SubscriptionBehavior
import com.nostr.torinos.network.SubscriptionSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** NIP-51 のフォローセット。 */
internal const val FEED_USER_LIST_KIND = 30000
internal const val FEED_USER_LIST_D_TAG = "torinos-favorites"

/** 列に固定した人のタグ。`p` にすると、ほかのクライアントでお気に入りと混ざるので分ける。 */
private const val PINNED_TAG = "pinned"

/** [answered] はどれかのリレーが答えたか、[complete] は全リレーが答えたか。 */
internal data class FeedUserListFetch(val event: NostrEvent?, val answered: Boolean, val complete: Boolean)

/** リストの取得と送信。テストでは差し替える。 */
internal interface FeedUserListTransport {
    suspend fun awaitRelaysLoaded()
    suspend fun fetchLatest(pubkey: String): FeedUserListFetch
    fun writableRelays(): List<String>

    /** 受け付けたリレーの URL を返す。 */
    suspend fun publish(event: NostrEvent, relayUrls: List<String>): Set<String>
}

internal class NostrFeedUserListTransport(
    private val sessionId: String,
    private val relaysLoaded: suspend () -> Unit,
    private val writableRelayUrls: () -> List<String>,
) : FeedUserListTransport {
    private var generation = 0L

    override suspend fun awaitRelaysLoaded() = relaysLoaded()

    override suspend fun fetchLatest(pubkey: String): FeedUserListFetch {
        val result = fetchEventsFromRelays(
            SubscriptionSpec(
                id = "feed-users-${sessionId.takeLast(12)}-${generation++}",
                filters = listOf(
                    NostrFilter(
                        kinds = listOf(FEED_USER_LIST_KIND),
                        authors = listOf(pubkey),
                        dTags = listOf(FEED_USER_LIST_D_TAG),
                        limit = 1,
                    ),
                ),
                behavior = SubscriptionBehavior.Fetch(FETCH_TIMEOUT_MS),
            ),
            { NostrRepository.openSubscription(it) },
        ) { event ->
            event.kind == FEED_USER_LIST_KIND && event.pubkey == pubkey &&
                event.tags.any { it.getOrNull(0) == "d" && it.getOrNull(1) == FEED_USER_LIST_D_TAG }
        }
        return FeedUserListFetch(result.events.newestOrNull(), result.answered, result.complete)
    }

    override fun writableRelays(): List<String> = writableRelayUrls()

    override suspend fun publish(event: NostrEvent, relayUrls: List<String>): Set<String> =
        NostrRepository.publishToRelaysWithResult(event, relayUrls, awaitAcceptance = true).succeededRelays.toSet()

    private companion object {
        const val FETCH_TIMEOUT_MS = 8_000L
    }
}

/** 暗号化する前の中身。NIP-51 の非公開項目と同じ、タグの配列にする。 */
internal fun encodeFeedUserTags(lists: FeedUserLists): String {
    fun tag(name: String, value: String) = JsonArray(listOf(JsonPrimitive(name), JsonPrimitive(value)))
    return JsonArray(lists.favorites.map { tag("p", it) } + lists.pinned.map { tag(PINNED_TAG, it) }).toString()
}

/** タグの配列として読めなければ null。公開鍵でない値と重複は捨てる。 */
internal fun parseFeedUserTags(plaintext: String): FeedUserLists? {
    val tags = runCatching { Json.parseToJsonElement(plaintext) as JsonArray }.getOrNull() ?: return null
    fun values(name: String): List<String> = tags.mapNotNull { element ->
        val tag = element as? JsonArray ?: return@mapNotNull null
        fun text(index: Int) = (tag.getOrNull(index) as? JsonPrimitive)?.contentOrNull
        text(1)?.lowercase()?.takeIf { value ->
            text(0) == name && value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }
        }
    }.distinct()
    return FeedUserLists(pinned = values(PINNED_TAG)).withFavorites(values("p"))
}

internal fun FeedUserLists.sameContentAs(other: FeedUserLists): Boolean =
    favorites == other.favorites && pinned == other.pinned

/**
 * この端末の変更（[base] → [local]）と、ほかの端末の変更（[base] → [remote]）を合わせる。
 * [base] は最後にそろえた内容。初めてそろえるときは空で、両方の人をすべて残す。
 */
internal fun mergeFeedUserLists(base: FeedUserLists, local: FeedUserLists, remote: FeedUserLists): FeedUserLists =
    local.copy(pinned = mergeUsers(base.pinned, local.pinned, remote.pinned))
        .withFavorites(mergeUsers(base.favorites, local.favorites, remote.favorites))

private fun mergeUsers(base: List<String>, local: List<String>, remote: List<String>): List<String> {
    if (local == base) return remote
    if (remote == base) return local
    val baseSet = base.toSet()
    val localSet = local.toSet()
    val remoteSet = remote.toSet()
    // 並びはこの端末のものを使い、ほかの端末で外した人を除いて、増えた人を後ろに足す。
    return local.filter { it in remoteSet || it !in baseSet } + remote.filter { it !in localSet && it !in baseSet }
}
