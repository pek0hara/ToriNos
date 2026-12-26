package com.nostr.torinos.ui.feed

import com.nostr.torinos.model.*

import androidx.lifecycle.viewModelScope
import com.nostr.torinos.account.AccountSession
import com.nostr.torinos.engagement.EngagementRequest
import com.nostr.torinos.engagement.EngagementSlot
import com.nostr.torinos.engagement.PendingEngagementOperation
import com.nostr.torinos.engagement.displayOwnEmojiReactionEventIds
import com.nostr.torinos.engagement.isRepostedByMe
import com.nostr.torinos.model.CustomReaction
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrProfile
import com.nostr.torinos.model.ReactionOption
import com.nostr.torinos.model.UnicodeReaction
import com.nostr.torinos.ui.SafeViewModel
import com.nostr.torinos.model.ParsedNoteContent
import kotlinx.coroutines.flow.StateFlow
import kotlin.time.Clock

/** Feed画面のFacade。履歴・ライブ・gap fill・集約の所有者はFeedController。 */
class FeedViewModel(
    accountSession: AccountSession? = null,
    authorPubkey: String? = null,
    authorPubkeys: List<String>? = authorPubkey?.let { listOf(it) },
    relayUrl: String? = null,
    autoStart: Boolean = true,
    includeRepostsInFeed: Boolean = false,
    includeRepliesInFeed: Boolean = false,
    hashtag: String? = null,
    filterMutedUsers: Boolean = true,
    feedEventKinds: Set<Int> = setOf(1),
    /** 起動からの表示時間を計るときの名前。ホームのフィードだけに付ける。 */
    startupTraceName: String? = null,
    /** 反応タブ（docs/reaction-feed-design.md 第2版）。 */
    reactionTimeline: Boolean = false,
    /** 当時のタイムライン（docs/timeline-at-post-design.md）。この時刻から過去へ読み、新着は取らない。 */
    historyUntil: Long? = null,
    /** 当時のタイムラインで、[historyUntil] からこの時刻までを別に取って上に足す（FeedController 参照）。 */
    historyNewerUntil: Long? = null,
    /** 投稿者ごとに取得先のリレーを割り当てる（docs/feed-outbox-assignment-design.md）。フォロー中フィードだけ。 */
    outboxRouting: Boolean = false,
    /**
     * 返信を反応タブと受け渡す（docs/reaction-feed-design.md 第3版 G10）。フォロー中フィードは渡し、反応タブは受ける。
     */
    shareFollowedReplies: Boolean = false,
) : SafeViewModel() {
    enum class InitialFeedState {
        Loading,
        ContentReady,
        Empty,
        Slow,
        Failed,
    }

    data class UiState(
        val events: List<NostrEvent> = emptyList(),
        val parsedContents: Map<String, ParsedNoteContent> = emptyMap(),
        val profiles: Map<String, NostrProfile> = emptyMap(),
        val reactionCounts: Map<String, Int> = emptyMap(),
        val likeReactionCounts: Map<String, Int> = emptyMap(),
        val customReactions: Map<String, List<CustomReaction>> = emptyMap(),
        val unicodeReactions: Map<String, List<UnicodeReaction>> = emptyMap(),
        val reactionEvents: Map<String, List<NostrEvent>> = emptyMap(),
        val replyCounts: Map<String, Int> = emptyMap(),
        val replies: Map<String, List<NostrEvent>> = emptyMap(),
        val repostCounts: Map<String, Int> = emptyMap(),
        val repostPubkeys: Map<String, List<String>> = emptyMap(),
        /** 数え済みのリポスト。重複排除と取り消し時の差し引きに使う。 */
        val repostEvents: Map<String, List<NostrEvent>> = emptyMap(),
        val quoteRepostEvents: Map<String, List<NostrEvent>> = emptyMap(),
        val quotedEvents: Map<String, NostrEvent> = emptyMap(),
        val repostedByPubkeys: Map<String, String> = emptyMap(),
        /** 反応タブで、投稿ごとの反応した人（新しい順）。docs/reaction-feed-design.md 第2版 F6。 */
        val reactedBy: Map<String, List<FeedReactor>> = emptyMap(),
        val likedReactions: Map<String, String> = emptyMap(),
        val ownEmojiReactionEventIds: Map<String, Map<String, String>> = emptyMap(),
        val repostedEvents: Map<String, String> = emptyMap(),
        val pendingEngagementOperations: Map<String, Map<EngagementSlot, PendingEngagementOperation>> = emptyMap(),
        val engagementError: String? = null,
        val pendingGapCount: Int = 0,
        val coverageGapCount: Int = 0,
        val stalledRelayCount: Int = 0,
        val awaitingAuthRelayCount: Int = 0,
        val storageFailure: Boolean = false,
        val localHistoryLimitReached: Boolean = false,
        val requiresExplicitLoadMore: Boolean = false,
        val hasOlderStoredEvents: Boolean = false,
        val hasNewerStoredEvents: Boolean = false,
        val canLoadMore: Boolean = false,
        val isLoadingMore: Boolean = false,
        val isInitialLoad: Boolean = true,
        val initialFeedState: InitialFeedState = InitialFeedState.Loading,
        val isRefreshing: Boolean = false,
        val historyRequestGeneration: Int = 0,
        /** 過去への取得で、一覧に出せるところまでそろった時刻。まだそろっていなければ null。 */
        val historyRevealedThrough: Long? = null,
        val newPostCount: Int = 0,
    ) {
        fun isLiked(eventId: String): Boolean = likedReactions.containsKey(eventId) ||
            pendingEngagementOperations[eventId]?.get(EngagementSlot.Reaction)?.request is EngagementRequest.AddLike
        fun displayOwnEmojiReactionEventIds(eventId: String): Map<String, String> =
            noteEngagement(eventId).displayOwnEmojiReactionEventIds
        fun isReposted(eventId: String): Boolean = noteEngagement(eventId).isRepostedByMe
    }

    private val controller = FeedController(
        accountSession = accountSession,
        authorPubkey = authorPubkey,
        authorPubkeys = authorPubkeys,
        relayUrl = relayUrl,
        autoStart = autoStart,
        includeRepostsInFeed = includeRepostsInFeed,
        includeRepliesInFeed = includeRepliesInFeed,
        hashtag = hashtag,
        filterMutedUsers = filterMutedUsers,
        scope = viewModelScope,
        feedEventKinds = feedEventKinds,
        startupTraceName = startupTraceName,
        reactionTimeline = reactionTimeline,
        historyUntil = historyUntil,
        historyNewerUntil = historyNewerUntil,
        followedReplyShare = accountSession?.followedReplies?.takeIf { shareFollowedReplies },
        outboxSource = accountSession?.pubkey
            ?.takeIf { outboxRouting }
            ?.let { ownPubkey -> RepositoryFeedOutboxSource(ownPubkey, viewModelScope) },
    )
    val state: StateFlow<UiState> = controller.state

    /** 反応タブの人気順（docs/reaction-feed-design.md 第4版）。[startPopularRanking] を呼ぶまで動かない。 */
    private val popularRanker = ReactionPopularRanker(
        scope = viewModelScope,
        state = controller.state,
        rank = controller::rankByReactorsSince,
        isIncomplete = controller::isRankingIncomplete,
        loadThrough = controller::loadThrough,
        nowSeconds = { Clock.System.now().epochSeconds },
    )
    internal val popularRanking: StateFlow<ReactionRanking?> = popularRanker.ranking
    fun startPopularRanking() = popularRanker.start()
    fun stopPopularRanking() = popularRanker.stop()
    fun setPopularAtTop(value: Boolean) = popularRanker.setAtTop(value)

    fun injectProfile(pubkey: String, profile: NostrProfile) = controller.injectProfile(pubkey, profile)
    fun deleteEvent(eventId: String) = controller.deleteEvent(eventId)
    fun consumeEngagementError() = controller.consumeEngagementError()
    fun react(eventId: String, eventPubkey: String) = controller.react(eventId, eventPubkey)
    fun unreact(eventId: String) = controller.unreact(eventId)
    fun reactWithEmoji(eventId: String, eventPubkey: String, option: ReactionOption) =
        controller.reactWithEmoji(eventId, eventPubkey, option)
    fun unreactWithEmoji(eventId: String, option: ReactionOption) =
        controller.unreactWithEmoji(eventId, option)
    fun repost(event: NostrEvent) = controller.repost(event)
    fun unrepost(eventId: String) = controller.unrepost(eventId)
    fun reportEvent(event: NostrEvent, reason: String, detail: String) =
        controller.reportEvent(event, reason, detail)
    fun loadMore() = controller.loadMore(explicit = false)
    fun loadMoreExplicitly() = controller.loadMore(explicit = true)
    fun loadNewerStored() = controller.loadNewerStored()
    fun retryHistory() = controller.retryHistory()
    fun resetHistory() = controller.resetHistory()
    fun refresh() {
        popularRanker.invalidate()
        controller.refresh()
    }
    fun refreshReactions(eventId: String) = controller.refreshReactions(eventId)
    fun resetToLatest(request: Int): Boolean = controller.resetToLatest(request)
    fun updateAuthors(authors: List<String>?): Boolean = controller.updateAuthors(authors)
    fun hasAuthors(authors: List<String>?): Boolean = controller.hasAuthors(authors)
    fun setAtTop(value: Boolean) = controller.setAtTop(value)
    fun startSubscriptions() = controller.startSubscriptions()
    fun stopSubscriptions(clearRefreshing: Boolean = true) = controller.stopSubscriptions(clearRefreshing)

    override fun onCleared() {
        controller.close()
        super.onCleared()
    }
}
