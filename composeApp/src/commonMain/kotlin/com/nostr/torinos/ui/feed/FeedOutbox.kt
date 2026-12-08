package com.nostr.torinos.ui.feed

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.network.DisplayPreferencesStore
import com.nostr.torinos.network.FollowedRelayDiscovery
import com.nostr.torinos.network.OutboxRelayObservations
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.time.Clock

/**
 * フィード履歴を取る単位。1つのリレーと、そこから取る投稿者の組（docs/feed-outbox-assignment-design.md 4章）。
 *
 * [authors] が null なら、フィルターの投稿者をそのまま使う（割り当てなし）。空なら、このレーンからは取らない。
 * [initialAuthors] があれば、最初のページだけその投稿者で取る（6章の学習のため、全員分を取る）。
 */
internal data class FeedRelayLane(
    val relayUrl: String,
    val authors: List<String>? = null,
    val initialAuthors: List<String>? = null,
)

/**
 * 投稿者ごとに取得先のリレーを選ぶ（3.2）。戻り値は投稿者 → リレー。
 *
 * - write リレーが分からない人、使えるリレーのどれにも書いていない人は、[relays] すべて。
 * - それ以外は `min(redundancy, 候補数)` 本を貪欲法で選び、観測した取得先を別に足す。
 * - 同点は [relays] の順で決める。
 */
internal fun assignAuthorsToRelays(
    authors: Collection<String>,
    writeRelays: Map<String, Set<String>>,
    observedRelays: Map<String, Set<String>>,
    relays: List<String>,
    redundancy: Int,
): Map<String, Set<String>> {
    require(redundancy > 0) { "冗長度は1以上" }
    val usable = relays.toSet()
    val result = linkedMapOf<String, MutableSet<String>>()
    val need = linkedMapOf<String, Int>()
    val candidates = mutableMapOf<String, Set<String>>()
    authors.distinct().forEach { author ->
        val declared = writeRelays[author]?.intersect(usable).orEmpty()
        if (declared.isEmpty()) {
            result[author] = relays.toMutableSet()
        } else {
            result[author] = linkedSetOf()
            candidates[author] = declared
            need[author] = minOf(redundancy, declared.size)
        }
    }
    val remaining = relays.toMutableList()
    while (remaining.isNotEmpty() && need.values.any { it > 0 }) {
        // 同点は先に並んでいるリレー。maxBy は最初の最大値を返す。
        val best = remaining.maxBy { relay ->
            need.count { (author, n) -> n > 0 && relay in candidates.getValue(author) }
        }
        val gainers = need.filter { (author, n) -> n > 0 && best in candidates.getValue(author) }.keys
        if (gainers.isEmpty()) break
        remaining.remove(best)
        gainers.forEach { author ->
            result.getValue(author) += best
            need[author] = need.getValue(author) - 1
        }
    }
    observedRelays.forEach { (author, observed) ->
        result[author]?.addAll(observed.intersect(usable))
    }
    return result
}

/** 取得のレーンの集まり。キーはレーンの識別子（最初のレーンはリレー URL、足したレーンは `URL#番号`）。 */
internal data class OutboxPlan(val lanes: Map<String, FeedRelayLane>) {
    /** [author] を受け持つリレー。 */
    fun relaysOf(author: String): Set<String> =
        lanes.values.filterTo(linkedSetOf()) { lane -> lane.authors?.contains(author) == true }.mapTo(linkedSetOf()) { it.relayUrl }

    /** リレーごとの投稿者（そのリレーのレーンの和）。投稿者のいないリレーは含めない。 */
    fun authorsByRelay(): Map<String, List<String>> {
        val byRelay = linkedMapOf<String, LinkedHashSet<String>>()
        lanes.values.forEach { lane ->
            val authors = lane.authors ?: return@forEach
            if (authors.isEmpty()) return@forEach
            byRelay.getOrPut(lane.relayUrl) { linkedSetOf() }.addAll(authors)
        }
        return byRelay.mapValues { (_, authors) -> authors.sorted() }
    }

    /** 最初のページの全員取得をやめたレーン。差分取得など、学習しない取得に使う。担当のないレーンは除く。 */
    fun withoutInitialSampling(): OutboxPlan = OutboxPlan(
        lanes.filterValues { !it.authors.isNullOrEmpty() }.mapValues { (_, lane) -> lane.copy(initialAuthors = null) },
    )

    /** [relayUrl] のレーンだけ。 */
    fun forRelay(relayUrl: String): OutboxPlan = OutboxPlan(lanes.filterValues { it.relayUrl == relayUrl })

    /** 使わなくなったリレーのレーンを閉じる。 */
    fun retainRelays(relays: Set<String>): OutboxPlan = OutboxPlan(lanes.filterValues { it.relayUrl in relays })

    /** ログ用。レーンごとの担当者の数。 */
    fun describe(): String = lanes.entries.joinToString(" ") { (key, lane) ->
        "${key.removePrefix("wss://").removePrefix("ws://")}=${lane.authors?.size ?: "all"}"
    }
}

/**
 * 最初の割り当てからレーンを作る。リレーごとに1本で、キーはリレー URL。
 * [sampleAuthors] を渡すと、最初のページはその全員で取る（6章）。担当がいないリレーも、そのページのためにレーンを持つ。
 */
internal fun initialOutboxPlan(
    assignment: Map<String, Set<String>>,
    relays: List<String>,
    sampleAuthors: List<String>? = null,
): OutboxPlan {
    val lanes = linkedMapOf<String, FeedRelayLane>()
    relays.forEach { relay ->
        val authors = assignment.filterValues { relay in it }.keys.sorted()
        if (authors.isEmpty() && sampleAuthors == null) return@forEach
        lanes[relay] = FeedRelayLane(relayUrl = relay, authors = authors, initialAuthors = sampleAuthors)
    }
    return OutboxPlan(lanes)
}

/**
 * 使えるリレーだけの割り当て [assignment] に足りるよう、レーンを足す（5章・6章）。既存のレーンは変えない。
 *
 * 各人について、使えるリレーの中で受け持っている本数が割り当ての本数に足りなければ、割り当てのうち
 * まだ受け持っていないリレーを足す。観測した取得先は、本数が足りていても足す。
 */
internal fun extendOutboxPlan(
    plan: OutboxPlan,
    assignment: Map<String, Set<String>>,
    observedRelays: Map<String, Set<String>>,
    usableRelays: List<String>,
): OutboxPlan {
    val usable = usableRelays.toSet()
    val order = usableRelays.withIndex().associate { (index, url) -> url to index }
    val additions = linkedMapOf<String, LinkedHashSet<String>>()
    assignment.forEach { (author, target) ->
        val covered = plan.relaysOf(author).intersect(usable)
        val missing = (target - covered).sortedBy { order[it] ?: Int.MAX_VALUE }
        if (missing.isEmpty()) return@forEach
        val forced = missing.filter { it in observedRelays[author].orEmpty() }
        val slots = (target.size - covered.size - forced.size).coerceAtLeast(0)
        (forced + (missing - forced.toSet()).take(slots)).forEach { relay ->
            additions.getOrPut(relay) { linkedSetOf() } += author
        }
    }
    if (additions.isEmpty()) return plan
    val lanes = LinkedHashMap(plan.lanes)
    additions.forEach { (relay, authors) ->
        var index = lanes.values.count { it.relayUrl == relay }
        while ("$relay#$index" in lanes || (index == 0 && relay in lanes)) index++
        val key = if (index == 0) relay else "$relay#$index"
        lanes[key] = FeedRelayLane(relayUrl = relay, authors = authors.sorted())
    }
    return OutboxPlan(lanes)
}

/** 最初のページで1つのリレーから届いた投稿と、そのページの最古の時刻（取りきったなら [Long.MIN_VALUE]）。これより新しい投稿は欠けなく取れている。 */
internal data class InitialPageSample(
    val events: List<NostrEvent>,
    val coveredSince: Long,
)

/**
 * 受け持つリレーに無かった投稿から、宣言とずれた取得先を見つける（6章）。戻り値は投稿者 → リレー。
 *
 * 投稿者を受け持つリレーがすべて最初のページを返し、その投稿の時刻まで遡っていて、それでもどれにも無かったときだけ数える。
 * 届いたリレーが複数あれば [relayOrder] の順で最初のもの。
 */
internal fun findUndeclaredRelays(
    samples: Map<String, InitialPageSample>,
    plan: OutboxPlan,
    relayOrder: List<String>,
): Map<String, String> {
    val order = relayOrder.withIndex().associate { (index, url) -> url to index }
    val foundOn = linkedMapOf<String, MutableSet<String>>()
    val eventsById = linkedMapOf<String, NostrEvent>()
    samples.forEach { (relay, sample) ->
        sample.events.forEach { event ->
            eventsById.getOrPut(event.id) { event }
            foundOn.getOrPut(event.id) { linkedSetOf() } += relay
        }
    }
    val coverageCache = mutableMapOf<String, Set<String>>()
    val result = linkedMapOf<String, String>()
    eventsById.values.sortedByDescending { it.createdAt }.forEach { event ->
        if (event.pubkey in result) return@forEach
        val assigned = coverageCache.getOrPut(event.pubkey) { plan.relaysOf(event.pubkey) }
        if (assigned.isEmpty()) return@forEach
        val relays = foundOn.getValue(event.id)
        if (relays.any { it in assigned }) return@forEach
        val everyAssignedLooked = assigned.all { relay ->
            val sample = samples[relay] ?: return@all false
            // 最古の秒は、同じ秒の投稿を取りきれていないことがある。それより新しい投稿だけを数える。
            sample.coveredSince < event.createdAt
        }
        if (!everyAssignedLooked) return@forEach
        result[event.pubkey] = relays.minBy { order[it] ?: Int.MAX_VALUE }
    }
    return result
}

/** フォロー中フィードの割り当てに使う情報（docs/feed-outbox-assignment-design.md）。 */
internal interface FeedOutboxSource {
    /** 投稿者ごとに読むリレーの本数。null なら割り当てず、全リレーから読む。 */
    suspend fun redundancy(): Int?

    /** キャッシュ済みの write リレー。キャッシュに無いか古い人は、裏で取り直しを始める。 */
    suspend fun writeRelays(authors: List<String>): Map<String, Set<String>>

    /** 宣言とずれて投稿があった取得先（6章）。 */
    suspend fun observedRelays(): Map<String, Set<String>>

    fun rememberObserved(observations: Map<String, String>)

    /** 本数の設定が変わるたびに流れる。読み込み済みの値では流れない。 */
    val redundancyChanges: Flow<Unit> get() = emptyFlow()
}

/** 端末の設定とキャッシュを使う [FeedOutboxSource]。 */
internal class RepositoryFeedOutboxSource(
    private val ownPubkey: String,
    private val scope: CoroutineScope,
) : FeedOutboxSource {
    override suspend fun redundancy(): Int? {
        DisplayPreferencesStore.awaitLoaded()
        return DisplayPreferencesStore.feedRelayRedundancy.value.relays
    }

    override suspend fun writeRelays(authors: List<String>): Map<String, Set<String>> {
        val followed = authors.toSet() - ownPubkey
        scope.launch { FollowedRelayDiscovery.refreshWriteRelays(ownPubkey, followed) }
        return FollowedRelayDiscovery.writeRelays(ownPubkey)
    }

    override suspend fun observedRelays(): Map<String, Set<String>> =
        OutboxRelayObservations.observed(ownPubkey, Clock.System.now().epochSeconds)

    override val redundancyChanges: Flow<Unit> = flow {
        DisplayPreferencesStore.awaitLoaded()
        emitAll(DisplayPreferencesStore.feedRelayRedundancy.drop(1).map { })
    }

    override fun rememberObserved(observations: Map<String, String>) {
        scope.launch {
            OutboxRelayObservations.remember(
                ownPubkey,
                observations,
                Clock.System.now().epochSeconds,
            )
        }
    }
}
