package com.nostr.torinos.ui.feed

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.ui.profile.reconcileFollowOrder

/** フォローフィードの絞り込み（docs/feed-user-bar-design.md「状態」）。 */
internal sealed interface FollowingFilter {
    data object All : FollowingFilter

    /** [fromMenu] は「フォロー ▾」から選んだこと。列を隠しても続ける（U13 の例外）。 */
    data class Favorites(val fromMenu: Boolean) : FollowingFilter

    /** [within] は、お気に入りの中から選んだときの元の絞り込み。解除するとここへ戻る。 */
    data class Person(val pubkey: String, val within: Favorites? = null) : FollowingFilter
}

/** 列に出す人。[pinned] は固定した順、[recent] は最新の投稿が新しい順。 */
internal data class FeedUserBarOrder(val pinned: List<String>, val recent: List<String>)

internal const val FEED_USER_BAR_RECENT_LIMIT = 30

/**
 * 列の中身を決める（U2・U3・U10）。[eligible] はフォロー中でミュートしていない、自分以外の人。
 * [selected]（絞り込み中の人）は、上限からあふれても解除できるように残す。
 */
internal fun feedUserBarOrder(
    pinned: List<String>,
    latestPostAt: Map<String, Long>,
    eligible: Set<String>,
    selected: String? = null,
    limit: Int = FEED_USER_BAR_RECENT_LIMIT,
): FeedUserBarOrder {
    val shownPinned = pinned.filter { it in eligible }.distinct()
    val pinnedSet = shownPinned.toSet()
    val sorted = latestPostAt.entries
        .filter { it.key in eligible && it.key !in pinnedSet }
        .sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key })
        .map { it.key }
    val recent = sorted.take(limit)
    val overflow = selected?.takeIf { it in eligible && it !in pinnedSet && it !in recent }
    return FeedUserBarOrder(shownPinned, if (overflow == null) recent else recent + overflow)
}

/**
 * 投稿から、人ごとの最新の投稿時刻を足し込む。リポストは元の投稿がその作者の投稿として届くので、
 * リポストした人の時刻は進まない（U3）。変わらなければ [current] をそのまま返す。
 */
internal fun mergeLatestPostAt(current: Map<String, Long>, events: List<NostrEvent>): Map<String, Long> {
    var updated: MutableMap<String, Long>? = null
    events.forEach { event ->
        val known = (updated ?: current)[event.pubkey]
        if (known == null || event.createdAt > known) {
            val target = updated ?: current.toMutableMap().also { updated = it }
            target[event.pubkey] = event.createdAt
        }
    }
    return updated ?: current
}

/** 出せなくなった絞り込み（フォローを外した・お気に入りが空になった）は全員に戻す。 */
internal fun FollowingFilter.normalized(favorites: List<String>, eligible: Set<String>): FollowingFilter = when (this) {
    FollowingFilter.All -> this
    is FollowingFilter.Favorites -> if (favorites.any { it in eligible }) this else FollowingFilter.All
    is FollowingFilter.Person -> when {
        within == null -> if (pubkey in eligible) this else FollowingFilter.All
        pubkey in favorites && pubkey in eligible -> this
        else -> within.normalized(favorites, eligible)
    }
}

/** 列を隠したあとの絞り込み（U13）。 */
internal fun FollowingFilter.afterBarHidden(): FollowingFilter =
    favoritesScope?.takeIf { it.fromMenu } ?: FollowingFilter.All

/** お気に入りを見ている間（その中の1人に絞り込んでいるときも）の、お気に入りの絞り込み。列をお気に入りだけにする。 */
internal val FollowingFilter.favoritesScope: FollowingFilter.Favorites?
    get() = when (this) {
        FollowingFilter.All -> null
        is FollowingFilter.Favorites -> this
        is FollowingFilter.Person -> within
    }

/** 列の状態。スレッドなどを開いて戻っても残し、アプリを起動し直すと全員から始める（U17）。 */
internal class FeedUserBarViewModel : ViewModel() {
    var filter by mutableStateOf<FollowingFilter>(FollowingFilter.All)
        private set
    var latestPostAt by mutableStateOf<Map<String, Long>>(emptyMap())
        private set

    /** 表示中の投稿順の並び。触っている間は [feedUserBarOrder] と違うことがある（U4）。 */
    var shownRecent by mutableStateOf<List<String>>(emptyList())
        private set

    val favoritesListState = LazyListState()

    /** 1人用の一覧の位置。人を変えたら先頭から始める。 */
    var personListState by mutableStateOf(LazyListState())
        private set
    private var lastPerson: String? = null

    fun select(next: FollowingFilter) {
        if (next is FollowingFilter.Person && next.pubkey != lastPerson) {
            lastPerson = next.pubkey
            personListState = LazyListState()
        }
        filter = next
    }

    /** ★を押した。お気に入り全員を見ているときは全員に戻す（U5）。 */
    fun toggleFavorites() {
        val current = filter
        select(
            if (current is FollowingFilter.Favorites) FollowingFilter.All
            else current.favoritesScope ?: FollowingFilter.Favorites(fromMenu = false),
        )
    }

    /** 人を押した。選択中の人なら、元（全員かお気に入り）に戻す（U5・U21）。 */
    fun togglePerson(pubkey: String) {
        val current = filter
        val scope = current.favoritesScope
        val isSelected = current is FollowingFilter.Person && current.pubkey == pubkey
        select(if (isSelected) scope ?: FollowingFilter.All else FollowingFilter.Person(pubkey, within = scope))
    }

    fun onEvents(events: List<NostrEvent>) {
        latestPostAt = mergeLatestPostAt(latestPostAt, events)
    }

    fun updateRecent(desired: List<String>, allowReorder: Boolean) {
        shownRecent = reconcileFollowOrder(shownRecent, desired, allowReorder).order
    }
}

/**
 * 絞り込んだフィードが届くまでの間、全員用のフィードが持っている投稿で作る仮の表示。該当する投稿がなければ null。
 * リポストは、元の作者ではなくリポストした人の投稿として扱う（絞り込んだフィードと同じ）。
 */
internal fun FeedViewModel.UiState.seedFor(authors: Set<String>): FeedViewModel.UiState? {
    val matching = events.filter { (repostedByPubkeys[it.id] ?: it.pubkey) in authors }
    if (matching.isEmpty()) return null
    return copy(
        events = matching,
        isInitialLoad = false,
        initialFeedState = FeedViewModel.InitialFeedState.ContentReady,
        // 続きは絞り込んだフィードが読む。読み込み中の表示だけを出す。
        canLoadMore = false,
        isLoadingMore = true,
        requiresExplicitLoadMore = false,
        hasOlderStoredEvents = false,
        hasNewerStoredEvents = false,
        isRefreshing = false,
        newPostCount = 0,
    )
}
