package com.nostr.torinos.emoji

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.model.isEmojiOnlyReactionContent
import com.nostr.torinos.model.toCustomReaction
import com.nostr.torinos.network.NostrRepository
import com.nostr.torinos.network.SubscriptionBehavior
import com.nostr.torinos.network.SubscriptionSession
import com.nostr.torinos.network.SubscriptionSpec
import com.nostr.torinos.util.appLog
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 自分の kind 7 の取得。テストでは差し替える。 */
internal interface RecentReactionTransport {
    suspend fun awaitRelaysLoaded()
    suspend fun fetchOwnReactions(pubkey: String, since: Long?): List<NostrEvent>
}

/**
 * リレーにある自分のリアクション（kind 7）を「最近使った」に混ぜる（docs/recent-emoji-from-reactions-design.md）。
 *
 * - 取得は kind 10030 の同期（[EmojiPreferenceSync]）と同じく、起動時と前面復帰時（前回から
 *   [REFRESH_MIN_INTERVAL_MS] 以上）。処理は別にして、片方の失敗でもう片方を止めない。
 * - 2回目からは前回取れた最新の時刻から [SINCE_MARGIN_SECONDS] 戻して取る。
 * - 取得の失敗や 0 件では端末のリストを変えない（K8）。リレーへは何も送らない（K1）。
 */
class RecentReactionSync internal constructor(
    private val pubkey: String,
    private val repository: CustomEmojiRepository,
    private val scope: CoroutineScope,
    private val transport: RecentReactionTransport,
    private val ensureActive: () -> Unit,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private val mutex = Mutex()
    private var lastRefreshAtMillis: Long? = null
    private var started = false

    internal fun start() {
        if (started) return
        started = true
        scope.launch {
            repository.awaitLoaded()
            transport.awaitRelaysLoaded()
            logFailure("initial fetch") { refresh() }
        }
    }

    /** アプリが前面に戻ったとき。初回取得が済み、前回から一定時間たっていれば取り直す。 */
    internal fun onAppForeground() {
        val last = lastRefreshAtMillis ?: return
        if (now() - last < REFRESH_MIN_INTERVAL_MS) return
        lastRefreshAtMillis = now()
        scope.launch { logFailure("foreground fetch") { refresh() } }
    }

    internal suspend fun refresh() = mutex.withLock {
        ensureActive()
        lastRefreshAtMillis = now()
        val since = repository.preferences.value.reactionsFetchedUntil?.let { (it - SINCE_MARGIN_SECONDS).coerceAtLeast(0) }
        val events = transport.fetchOwnReactions(pubkey, since)
            .filter { it.kind == KIND_REACTION && it.pubkey == pubkey }
        ensureActive()
        val uses = events.mapNotNull { event -> event.toRecentReactionOrNull()?.let { RecentUse(it, event.createdAt) } }
        // 時計のずれた未来のイベントで取得位置が先へ飛ばないよう、今を上限にする。
        val fetchedUntil = events.maxOfOrNull { it.createdAt }?.coerceAtMost(now() / 1_000)
        repository.mergeRemoteReactions(uses, fetchedUntil)
    }

    private suspend fun logFailure(label: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            appLog("[RecentReactionSync] $label failed: ${error.message}")
        }
    }

    internal companion object {
        const val KIND_REACTION = 7
        const val FETCH_LIMIT = 100
        const val SINCE_MARGIN_SECONDS = 600L
        const val REFRESH_MIN_INTERVAL_MS = EmojiPreferenceSync.REFRESH_MIN_INTERVAL_MS
    }
}

/**
 * 自分の kind 7 から「最近使った」に入れるリアクションを読む。
 *
 * いいね（`+`・空）、低評価（`-`）、グループ（`h` タグつき）、画像の分からない `:shortcode:`、
 * 絵文字でない文字は入れない。
 */
internal fun NostrEvent.toRecentReactionOrNull(): RecentReaction? {
    if (kind != RecentReactionSync.KIND_REACTION) return null
    if (tags.any { it.firstOrNull() == "h" }) return null
    toCustomReaction()?.let { custom ->
        return CustomEmoji(custom.shortcode, custom.imageUrl).normalizedOrNull()?.let { RecentReaction.Custom(it) }
    }
    val value = content.trim()
    return if (value.isEmojiOnlyReactionContent()) RecentReaction.Unicode(value) else null
}

/** NostrRepository を使う実装。kind 10030 と同じく接続中のリレーから取る。 */
internal class NostrRecentReactionTransport(
    private val sessionId: String,
    private val relaysLoaded: suspend () -> Unit,
    private val open: suspend (SubscriptionSpec) -> SubscriptionSession = { NostrRepository.openSubscription(it) },
) : RecentReactionTransport {
    private var generation = 0L

    override suspend fun awaitRelaysLoaded() = relaysLoaded()

    override suspend fun fetchOwnReactions(pubkey: String, since: Long?): List<NostrEvent> {
        val filter = NostrFilter(
            kinds = listOf(RecentReactionSync.KIND_REACTION),
            authors = listOf(pubkey),
            since = since,
            limit = RecentReactionSync.FETCH_LIMIT,
        )
        val spec = SubscriptionSpec(
            id = "recent-reactions-${sessionId.takeLast(12)}-${generation++}",
            filters = listOf(filter),
            behavior = SubscriptionBehavior.Fetch(EmojiPreferenceSync.FETCH_TIMEOUT_MS),
        )
        return fetchEventsFromRelays(spec, open) { it.kind == RecentReactionSync.KIND_REACTION && it.pubkey == pubkey }.events
    }
}
