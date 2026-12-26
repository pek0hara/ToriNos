package com.nostr.torinos.network.outbox

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.network.LocalSettingsStorage
import com.nostr.torinos.network.RelayListEventCache
import com.nostr.torinos.network.RelayOutcome
import com.nostr.torinos.network.RelayTarget
import com.nostr.torinos.network.SubscriptionBehavior
import com.nostr.torinos.network.SubscriptionSpec
import com.nostr.torinos.network.fetchFiniteEvents
import com.nostr.torinos.network.normalizeRelayUrl
import com.nostr.torinos.util.appLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.random.Random
import kotlin.time.Clock

/** kind:10002 の保存先。 */
internal interface RelayListStore {
    suspend fun load(pubkey: String): NostrEvent?

    /** 手元より新しければ置き換える。「無い」の記録は消す。 */
    suspend fun save(event: NostrEvent)

    /** 「リストを出していない」と分かった時刻。 */
    suspend fun absentSince(pubkey: String): Long?

    suspend fun markAbsent(pubkey: String, at: Long)
}

/** 1回の問い合わせの結果。[conclusive] は、届かなかった人を「無い」と決めてよいか。 */
internal data class RelayListBatch(
    val events: List<NostrEvent>,
    val conclusive: Boolean,
)

/**
 * 任意の人のリレーリスト（kind:10002）を、手元に無い分だけまとめて取る（docs/relay-selection-outbox-design.md 4.2.2）。
 *
 * - 手元にある人も、この起動でまだ確かめていなければ1回取り直す（保存分には取った時刻が無いため）。
 * - 「無い」は、答えがそろったとき（[RelayListBatch.conclusive]）だけ記録し、[ttlSeconds] の間は取り直さない。
 * - 同じ人を同時に2回取らない。1つの問い合わせが失敗しても、ほかは続ける。
 */
internal class RelayListFetcher(
    private val store: RelayListStore = PersistentRelayListStore,
    private val fetchBatch: suspend (List<String>) -> RelayListBatch = ::fetchRelayListBatch,
    private val now: () -> Long = { Clock.System.now().epochSeconds },
    private val batchSize: Int = BATCH_SIZE,
    private val ttlSeconds: Long = TTL_SECONDS,
) {
    private val mutex = Mutex()
    private val checkedAt = mutableMapOf<String, Long>()
    private val inFlight = mutableMapOf<String, CompletableDeferred<Unit>>()

    /** 手元の分。リストがあれば値はそのイベント、「無い」と分かっていれば null。分からない人はキーが無い。 */
    suspend fun known(pubkeys: Collection<String>): Map<String, NostrEvent?> {
        val result = linkedMapOf<String, NostrEvent?>()
        pubkeys.distinct().forEach { pubkey ->
            val event = store.load(pubkey)
            when {
                event != null -> result[pubkey] = event
                isFresh(store.absentSince(pubkey)) -> result[pubkey] = null
            }
        }
        return result
    }

    /** [pubkeys] のうち、確かめていない・古い人のリストを取る。取得中の人は、その取得が終わるのを待つ。 */
    suspend fun fetchMissing(pubkeys: Collection<String>) {
        val waits = mutableListOf<CompletableDeferred<Unit>>()
        val targets = mutableListOf<String>()
        val distinct = pubkeys.distinct()
        val absentFresh = distinct.filter { isFresh(store.absentSince(it)) }.toSet()
        mutex.withLock {
            distinct.forEach { pubkey ->
                val running = inFlight[pubkey]
                when {
                    running != null -> waits += running
                    isFresh(checkedAt[pubkey]) || pubkey in absentFresh -> Unit
                    else -> targets += pubkey
                }
            }
            targets.forEach { inFlight[it] = CompletableDeferred() }
        }
        val unreleased = targets.toMutableSet()
        try {
            targets.chunked(batchSize).forEach { chunk ->
                try {
                    fetchChunk(chunk)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    appLog("[RelayListFetcher] fetch failed (${chunk.size}): ${error.message}")
                }
                release(chunk)
                unreleased -= chunk.toSet()
            }
        } finally {
            // 途中でやめたら、まだ始めていない分も「取得中」から外す。残すと、この起動の間は取り直せない。
            if (unreleased.isNotEmpty()) withContext(NonCancellable) { release(unreleased) }
        }
        waits.forEach { it.await() }
    }

    private suspend fun fetchChunk(chunk: List<String>) {
        val requested = chunk.toSet()
        val batch = fetchBatch(chunk)
        val newest = linkedMapOf<String, NostrEvent>()
        batch.events.forEach { event ->
            if (event.kind != RELAY_LIST_KIND || event.pubkey !in requested) return@forEach
            val current = newest[event.pubkey]
            if (current == null || event.createdAt > current.createdAt ||
                (event.createdAt == current.createdAt && event.id < current.id)
            ) newest[event.pubkey] = event
        }
        newest.values.forEach { store.save(it) }
        val at = now()
        val checked = mutableListOf<String>()
        chunk.forEach { pubkey ->
            when {
                pubkey in newest -> checked += pubkey
                batch.conclusive -> {
                    // 前に取ったリストがあれば残す（届かなかっただけかもしれない）。
                    if (store.load(pubkey) == null) store.markAbsent(pubkey, at)
                    checked += pubkey
                }
            }
        }
        mutex.withLock { checked.forEach { checkedAt[it] = at } }
    }

    private suspend fun release(pubkeys: Collection<String>) {
        mutex.withLock { pubkeys.forEach { inFlight.remove(it)?.complete(Unit) } }
    }

    private fun isFresh(at: Long?): Boolean = at != null && now() - at < ttlSeconds

    private companion object {
        const val BATCH_SIZE = 100
        const val TTL_SECONDS = 24 * 60 * 60L
    }
}

/** 有効な全リレーへ、[pubkeys] の kind:10002 を1回問い合わせる。時間切れのリレーがなければ「無い」と決めてよい。 */
internal suspend fun fetchRelayListBatch(pubkeys: List<String>): RelayListBatch {
    val result = fetchFiniteEvents(
        spec = SubscriptionSpec(
            id = "rl-${Random.nextLong().toULong().toString(36)}",
            filters = listOf(NostrFilter(kinds = listOf(RELAY_LIST_KIND), authors = pubkeys, limit = pubkeys.size)),
            target = RelayTarget.AllEnabled,
            behavior = SubscriptionBehavior.Fetch(FETCH_TIMEOUT_MS),
        ),
        settleAfterEoseMillis = SETTLE_MS,
    )
    // 落ちているリレー（つながらない・断られた）は待っても答えないので数えない。数えると、その間ずっと取り直す。
    val outcomes = result.expectedRelays.map { result.relays[it]?.outcome }
    return RelayListBatch(
        events = result.events,
        conclusive = result.anyAnswered && outcomes.none { it == null || it == RelayOutcome.TimedOut },
    )
}

/** kind:10002 の読む側のリレー（marker なしか `read`）。 */
internal fun readRelayUrlsOf(event: NostrEvent): List<String> =
    event.tags.mapNotNull { tag ->
        tag.takeIf { it.size >= 2 && it[0] == "r" && it.getOrNull(2).let { marker -> marker.isNullOrBlank() || marker == "read" } }
            ?.get(1)
            ?.let(::normalizeRelayUrl)
    }.distinct()

/** [RelayListEventCache] と端末の設定に保存する [RelayListStore]。 */
internal object PersistentRelayListStore : RelayListStore {
    override suspend fun load(pubkey: String): NostrEvent? = RelayListEventCache.getOrLoad(pubkey)

    override suspend fun save(event: NostrEvent) {
        RelayListEventCache.putEventAndPersist(event)
        LocalSettingsStorage.putString(absentKey(event.pubkey), null)
    }

    override suspend fun absentSince(pubkey: String): Long? =
        LocalSettingsStorage.getString(absentKey(pubkey))?.toLongOrNull()

    override suspend fun markAbsent(pubkey: String, at: Long) {
        LocalSettingsStorage.putString(absentKey(pubkey), at.toString())
    }

    private fun absentKey(pubkey: String) = "relay_list_absent_$pubkey"
}

private const val RELAY_LIST_KIND = 10002
private const val FETCH_TIMEOUT_MS = 10_000L
private const val SETTLE_MS = 1_500L
