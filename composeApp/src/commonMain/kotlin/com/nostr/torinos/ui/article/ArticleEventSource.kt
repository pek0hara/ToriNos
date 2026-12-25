package com.nostr.torinos.ui.article

import com.nostr.torinos.article.articleSubscriptionId
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.network.FiniteFetchResult
import com.nostr.torinos.network.NostrRepository
import com.nostr.torinos.network.RelayLimits
import com.nostr.torinos.network.RelayOutcome
import com.nostr.torinos.network.RelayTarget
import com.nostr.torinos.journal.journalPageThreshold
import com.nostr.torinos.network.outbox.RoutedFilters
import com.nostr.torinos.network.outbox.applyTo
import com.nostr.torinos.network.SubscriptionBehavior
import com.nostr.torinos.network.SubscriptionSession
import com.nostr.torinos.network.SubscriptionSpec
import com.nostr.torinos.network.fetchFiniteEvents

internal suspend fun fetchArticleEventPage(
    filter: NostrFilter,
    relayUrl: String? = null,
    open: suspend (SubscriptionSpec) -> SubscriptionSession = NostrRepository::openSubscription,
): FiniteFetchResult = fetchArticleEventPage(filter, relayUrl?.let(RelayTarget::Single) ?: RelayTarget.AllEnabled, open)

internal suspend fun fetchArticleEventPage(
    filter: NostrFilter,
    target: RelayTarget,
    open: suspend (SubscriptionSpec) -> SubscriptionSession = NostrRepository::openSubscription,
): FiniteFetchResult = fetchFiniteEvents(
    spec = SubscriptionSpec(
        id = articleSubscriptionId("article"),
        filters = listOf(filter),
        target = target,
        behavior = SubscriptionBehavior.Fetch(8_000),
    ),
    open = open,
)

/** 振り分けたフィルター（[articlePageRoute]）で1ページ取る。 */
internal suspend fun fetchArticleEventPage(
    routed: RoutedFilters,
    open: suspend (SubscriptionSpec) -> SubscriptionSession = NostrRepository::openSubscription,
): FiniteFetchResult = fetchFiniteEvents(
    spec = routed.applyTo(
        SubscriptionSpec(
            id = articleSubscriptionId("article"),
            filters = routed.filters,
            behavior = SubscriptionBehavior.Fetch(8_000),
        ),
    ),
    open = open,
    // 振り分けると多くのリレーに聞き、たいていどれかは黙ったままになる。全部を期限まで待たず、
    // 答えたリレーが出そろってから少し待って打ち切る（ジャーナルと同じ）。打ち切った分は [articleNextUntil] で拾い直す。
    settleAfterEoseMillis = ARTICLE_SETTLE_MS,
)

/** 最後に答えたリレーから、残りを待つ時間。 */
internal const val ARTICLE_SETTLE_MS = 1_000L

/**
 * 1ページの問い合わせ先（docs/relay-selection-outbox-design.md 5.3）。
 * リレーを選んでいれば（「すべて」）そのリレーだけ、選んでいなければ投稿者を振り分ける。投稿者の指定が無ければ全リレー。
 */
internal suspend fun articlePageRoute(
    filter: NostrFilter,
    relayUrl: String?,
    route: suspend (List<NostrFilter>) -> RoutedFilters,
): RoutedFilters = when {
    relayUrl != null -> RoutedFilters(listOf(filter), RelayTarget.Single(relayUrl), emptyMap())
    filter.authors != null -> route(listOf(filter))
    else -> RoutedFilters(listOf(filter), RelayTarget.AllEnabled, emptyMap())
}

/**
 * 次のページの `until`。件数の上限まで返したリレーのうち、最古の時刻がいちばん新しいもの。それより新しい分は全リレーで取り切れている。
 * 一番古い投稿から続けると、上限で打ち切られたリレーのその間の投稿を飛ばす。どのリレーも取り切ったなら null。
 * 打ち切りの判定はジャーナル・フィードと同じ（[journalPageThreshold]）。少ししか持たないリレーは境界にしない。
 * 答え終わる前に打ち切ったリレー（[ARTICLE_SETTLE_MS]）は、受け取った分の最古を境界にする。
 */
internal fun articleNextUntil(
    page: FiniteFetchResult,
    requested: Int,
    maxLimit: (relayUrl: String) -> Int? = RelayLimits::maxLimit,
): Long? = page.relays
    .filter { (url, relay) ->
        // 答え終わる前に打ち切ったリレーは、件数が少なくてもまだ先を持っているかもしれない。
        relay.outcome != RelayOutcome.Eose || relay.receivedIds.size >= journalPageThreshold(maxLimit(url), requested)
    }
    .values.mapNotNull { it.oldestCreatedAt }.maxOrNull()

/** 完全な空ページと、同秒境界から進めない部分ページを区別する。 */
internal data class ArticlePaginationDecision(val canLoadMore: Boolean, val incomplete: Boolean)

internal fun articlePaginationDecision(
    page: FiniteFetchResult?, existingIds: Set<String>, append: Boolean,
): ArticlePaginationDecision {
    if (page == null || page.rangeComplete) return ArticlePaginationDecision(false, false)
    // 振り分けると多くのリレーに聞くので、1本でも答えれば進める。答えなかったリレーの分は次のページや更新で取る
    // （docs/relay-selection-outbox-design.md 5.3、落ちたリレーがあっても動くこと）。
    if (!page.anyAnswered) return ArticlePaginationDecision(false, true)
    val progressed = page.eventsById.keys.any { it !in existingIds }
    return if (append && !progressed) ArticlePaginationDecision(false, true)
    else ArticlePaginationDecision(true, false)
}
