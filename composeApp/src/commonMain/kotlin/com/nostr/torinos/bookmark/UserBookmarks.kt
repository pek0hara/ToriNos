package com.nostr.torinos.bookmark

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.network.RelayListEventCache
import com.nostr.torinos.network.RelayStore
import com.nostr.torinos.network.RelayTarget
import com.nostr.torinos.network.SubscriptionBehavior
import com.nostr.torinos.network.SubscriptionSpec
import com.nostr.torinos.network.fetchFiniteEvents
import com.nostr.torinos.network.relayEntriesFromTags
import com.nostr.torinos.util.TraceStopwatch
import com.nostr.torinos.util.bookmarkTraceLog
import kotlin.random.Random
import kotlin.time.Clock

/**
 * ほかの人の kind 10003 / 30003 を取る（docs/bookmark-design.md「ほかの人のリスト」）。
 * 届いたものから [onEvent] で渡し、全部のリレーが答えたかを返す。
 */
internal fun interface BookmarkListFetcher {
    suspend fun fetch(authors: List<String>, onEvent: (NostrEvent) -> Unit): Boolean
}

/** 1回の問い合わせに入れる人数。 */
internal const val BOOKMARK_AUTHORS_PER_FILTER = 200

/** 1つのフィルターで受け取るリストの数。1人が多くのフォルダを持つことがあるので上限を付ける。 */
internal const val BOOKMARK_LISTS_PER_FILTER = 1_000

internal fun bookmarkListFilters(authors: List<String>): List<NostrFilter> =
    authors.distinct().chunked(BOOKMARK_AUTHORS_PER_FILTER).map { chunk ->
        NostrFilter(kinds = listOf(KIND_BOOKMARKS, KIND_BOOKMARK_SETS), authors = chunk, limit = BOOKMARK_LISTS_PER_FILTER)
    }

/**
 * 答えたリレーの最後の EOSE からこれだけ待って打ち切る。応答しないリレーの時間切れ（10 秒）を待たない
 * （2026-12-03 実機：ほかの人のリストが毎回 10 秒、フォロー中 136 人が 25 秒かかっていた）。
 */
internal const val BOOKMARK_LIST_SETTLE_MS = 1_500L

/** その人の書き込みリレーを調べるのに待つ上限。端末の控えを読むだけだが、混んでいると数秒待たされた。 */
private const val OWNER_RELAY_LOOKUP_MS = 300L

internal val RelayBookmarkListFetcher = BookmarkListFetcher { authors, onEvent ->
    if (authors.isEmpty()) return@BookmarkListFetcher true
    // 1人分なら、その人の書き込みリレー（kind 10002）にも聞く。控えがすぐ読めなければ、自分のリレーだけで聞く。
    val lookup = TraceStopwatch()
    val target = if (authors.size == 1) {
        val relayList = kotlinx.coroutines.withTimeoutOrNull(OWNER_RELAY_LOOKUP_MS) { RelayListEventCache.getOrLoad(authors.single()) }
            ?: RelayListEventCache.get(authors.single())
        val own = relayList?.tags.orEmpty()
            .let(::relayEntriesFromTags).filter { it.write }.map { it.url }.toSet()
        if (own.isEmpty()) RelayTarget.AllEnabled else RelayTarget.Explicit(own + RelayStore.enabledRelayUrlsSnapshot())
    } else {
        RelayTarget.AllEnabled
    }
    val lookupMs = lookup.ms
    val started = Clock.System.now().toEpochMilliseconds()
    var received = 0
    val result = fetchFiniteEvents(
        spec = SubscriptionSpec(
            id = "bm-" + Random.nextLong().toULong().toString(36),
            filters = bookmarkListFilters(authors),
            target = target,
            behavior = SubscriptionBehavior.Fetch(timeoutMillis = 10_000),
        ),
        settleAfterEoseMillis = BOOKMARK_LIST_SETTLE_MS,
    ) { _, event ->
        if (event.kind == KIND_BOOKMARKS || event.kind == KIND_BOOKMARK_SETS) {
            received++
            onEvent(event)
        }
    }
    bookmarkTraceLog {
        "lists.fetch users=${authors.size} lists=$received relayLookup=${lookupMs}ms " +
            "ms=${Clock.System.now().toEpochMilliseconds() - started} relays=${result.relays.count { it.value.outcome == com.nostr.torinos.network.RelayOutcome.Eose }}/${result.expectedRelays.size} stop=${result.stopReason}"
    }
    result.allAnswered
}
