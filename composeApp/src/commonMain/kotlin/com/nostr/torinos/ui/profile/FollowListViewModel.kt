package com.nostr.torinos.ui.profile

import com.nostr.torinos.interaction.InteractionStats
import com.nostr.torinos.interaction.InteractionStatsStore
import com.nostr.torinos.interaction.InteractionSummary
import com.nostr.torinos.ui.SafeViewModel
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.model.NostrProfile
import com.nostr.torinos.network.NostrRepository
import com.nostr.torinos.network.ProfileFetchPolicy
import com.nostr.torinos.network.ProfileRepository
import com.nostr.torinos.network.ownFollowListRelayTarget
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

enum class FollowListMode { FOLLOWING, FOLLOWERS }

/** 一覧の1行。[interactions]は一覧の持ち主との直近30日のやりとり（なければ null）。 */
data class FollowListEntry(
    val pubkey: String,
    val profile: NostrProfile?,
    val interactions: InteractionStats?,
)

data class FollowListState(
    val entries: List<FollowListEntry> = emptyList(),
    val isLoading: Boolean = true,
    /** やりとりを集計中で、まだ結果がない。 */
    val isCountingInteractions: Boolean = false,
    /** 並びを保っているため、やりとりの順になっていない。「並び順を更新」を出す。 */
    val pendingReorder: Boolean = false,
)

/**
 * [ownPubkey]は一覧の持ち主（自分とは限らない）。[accountPubkey]はログイン中のアカウント。
 * 並びは docs/interaction-ranking-design.md 3章。
 */
class FollowListViewModel(
    private val mode: FollowListMode,
    private val ownPubkey: String,
    private val accountPubkey: String? = null,
) : SafeViewModel() {
    private val followerCountStore = FollowerCountStore.shared
    private val interactionStore = InteractionStatsStore.shared
    private var interactionSummary: InteractionSummary? = null
    /** フォロワーごとの、相手の kind 3 の時刻（フォローした日時の代わり）。 */
    private val followedAt = mutableMapOf<String, Long>()
    private var displayOrder: List<String> = emptyList()
    private var atTop = true

    private val _state = MutableStateFlow(FollowListState())
    val state: StateFlow<FollowListState> = _state.asStateFlow()

    private val followerSubId = "fl-followers-${ownPubkey.take(8)}"
    private val followingListSubId = "fl-kind3-${ownPubkey.take(16)}"
    private val collectorJobs = mutableListOf<Job>()
    private val queuedProfilePubkeys = linkedSetOf<String>()
    private val requestedProfilePubkeys = mutableSetOf<String>()

    // pubkey → profile
    private val profileMap = mutableMapOf<String, NostrProfile?>()
    // 取得済みpubkeyセット
    private val knownPubkeys = linkedSetOf<String>()
    private var pendingProfileSubscriptions = 0
    private var profileBatchJob: Job? = null
    private var publishJob: Job? = null

    init {
        collectorJobs += launch {
            ProfileRepository.observeChanges().collect { changedPubkeys ->
                var changed = false
                val affected = if (changedPubkeys.isEmpty()) knownPubkeys else changedPubkeys.intersect(knownPubkeys)
                val cachedProfiles = ProfileRepository.getCached(affected)
                affected.forEach { pubkey ->
                    val profile = cachedProfiles[pubkey]
                    if (profile != null && profileMap[pubkey] != profile) {
                        profileMap[pubkey] = profile
                        changed = true
                    }
                }
                if (changed) schedulePublishEntries()
            }
        }
        if (ownPubkey == accountPubkey) interactionStore.pinnedSubjects = interactionStore.pinnedSubjects + ownPubkey
        interactionStore.request(ownPubkey)
        collectorJobs += launch {
            combine(interactionStore.observe(ownPubkey), interactionStore.loading) { summary, loading ->
                summary to (ownPubkey in loading)
            }.distinctUntilChanged().collect { (summary, loading) ->
                interactionSummary = summary
                _state.update { it.copy(isCountingInteractions = loading && summary == null) }
                publishEntries()
            }
        }
        launch { start() }
    }

    /** 一覧の一番上（検索欄が見えている）かどうか。並べ替えてよいかの判断に使う。 */
    fun setAtTop(value: Boolean) {
        atTop = value
    }

    /** 「並び順を更新」。やりとりの順に並べ直す。 */
    fun applyReorder() {
        publishEntries(forceReorder = true)
    }

    private suspend fun start() {
        when (mode) {
            FollowListMode.FOLLOWING -> loadFollowing()
            FollowListMode.FOLLOWERS -> loadFollowers()
        }
    }

    private suspend fun loadFollowing() {
        var latestAt = -1L
        var latestPubkeys: List<String> = emptyList()
        // kind:3 は設定中のリレーに無いことがある（ほかのクライアントで作ったアカウントなど）ため広く聞く。
        val target = ownFollowListRelayTarget()
        val targetRelayUrls = NostrRepository.targetRelayUrls(target)
        val completedRelayUrls = mutableSetOf<String>()
        val allRelaysComplete = CompletableDeferred<Unit>()

        collectorJobs += launch(start = CoroutineStart.UNDISPATCHED) {
            NostrRepository.events(followingListSubId).collect { event ->
                if (event.kind != 3) return@collect
                if (event.createdAt > latestAt) {
                    latestAt = event.createdAt
                    latestPubkeys = event.tags
                        .filter { it.size >= 2 && it[0] == "p" }
                        .map { it[1] }
                        .distinct()
                    replaceFollowingPubkeys(latestPubkeys)
                }
            }
        }

        val eoseJob = launch(start = CoroutineStart.UNDISPATCHED) {
            NostrRepository.eoseRelays(followingListSubId).collect { relayUrl ->
                completedRelayUrls.add(relayUrl)
                // 空結果でも最初のリレー完了で表示待機を解除し、残りはバックグラウンドで収集する。
                if (hasCompletedAnyFollowRelay(completedRelayUrls)) {
                    _state.update { it.copy(isLoading = false) }
                }
                if (hasCompletedAllFollowRelays(targetRelayUrls, completedRelayUrls)) {
                    allRelaysComplete.complete(Unit)
                }
            }
        }
        collectorJobs += eoseJob

        try {
            NostrRepository.subscribe(
                followingListSubId,
                NostrFilter(kinds = listOf(3), authors = listOf(ownPubkey), limit = 1),
                target,
            )
            withTimeoutOrNull(FOLLOWING_LIST_TIMEOUT_MS) {
                allRelaysComplete.await()
            }
        } finally {
            eoseJob.cancel()
            NostrRepository.close(followingListSubId)
        }

        if (latestAt < 0L || latestPubkeys.isEmpty()) {
            _state.update { it.copy(isLoading = false) }
        }
    }

    private suspend fun loadFollowers() {
        val relayCompletion = CompletableDeferred<Unit>()
        val followerEventIds = hashSetOf<String>()
        collectorJobs += launch(start = CoroutineStart.UNDISPATCHED) {
            NostrRepository.events(followerSubId).collect { event ->
                if (event.kind != 3) return@collect
                followerEventIds.add(event.id)
                val pubkey = event.pubkey
                if (event.createdAt > (followedAt[pubkey] ?: Long.MIN_VALUE)) followedAt[pubkey] = event.createdAt
                if (knownPubkeys.add(pubkey)) {
                    profileMap[pubkey] = ProfileRepository.getCached(pubkey)
                    schedulePublishEntries()
                    queueProfileRequests(listOf(pubkey))
                }
            }
        }

        // 購読開始前から監視し、接続直後の EOSE/CLOSED を取り逃がさない。
        collectorJobs += launch(start = CoroutineStart.UNDISPATCHED) {
            NostrRepository.eose(followerSubId).collect {
                relayCompletion.complete(Unit)
            }
        }

        try {
            NostrRepository.subscribe(
                followerSubId,
                NostrFilter(kinds = listOf(3), pTags = listOf(ownPubkey), limit = FOLLOWERS_LIST_LIMIT),
            )
            awaitFollowerRelayCompletion(relayCompletion, FOLLOWERS_LIST_TIMEOUT_MS)
            // 画面を閉じて中断したときはここに来ない。数えた結果をプロフィールのフォロワー数にも使う。
            if (shouldRecordFollowerCount(cancelled = false, count = knownPubkeys.size)) {
                followerCountStore.record(
                    pubkey = ownPubkey,
                    count = knownPubkeys.size,
                    limited = isFollowerCountLimited(followerEventIds.size, FOLLOWERS_LIST_LIMIT),
                    followers = knownPubkeys.toSet(),
                )
            }
        } finally {
            _state.update { it.copy(isLoading = false) }
        }
    }

    private fun initPubkeys(pubkeys: List<String>) {
        val cachedProfiles = ProfileRepository.getCached(pubkeys)
        pubkeys.forEach { pk ->
            knownPubkeys.add(pk)
            if (pk !in profileMap) {
                profileMap[pk] = cachedProfiles[pk]
            }
        }
        schedulePublishEntries()
    }

    private fun replaceFollowingPubkeys(pubkeys: List<String>) {
        val pubkeySet = pubkeys.toSet()
        profileMap.keys.retainAll(pubkeySet)
        queuedProfilePubkeys.retainAll(pubkeySet)
        requestedProfilePubkeys.retainAll(pubkeySet)

        knownPubkeys.clear()
        initPubkeys(pubkeys)
        queueProfileRequests(pubkeys)

        if (pubkeys.isEmpty()) {
            _state.update { it.copy(isLoading = false) }
        }
    }

    private fun queueProfileRequests(pubkeys: List<String>) {
        val newPubkeys = pubkeys.filter { pk ->
            pk in knownPubkeys && requestedProfilePubkeys.add(pk)
        }
        if (newPubkeys.isEmpty()) return

        queuedProfilePubkeys.addAll(newPubkeys)
        scheduleProfileBatch()
    }

    private fun scheduleProfileBatch() {
        if (profileBatchJob?.isActive == true) return

        profileBatchJob = launch {
            try {
                delay(PROFILE_BATCH_DELAY_MS)
                flushProfileBatches()
            } finally {
                profileBatchJob = null
                if (queuedProfilePubkeys.isNotEmpty()) {
                    scheduleProfileBatch()
                }
            }
        }
    }

    private suspend fun flushProfileBatches() {
        while (queuedProfilePubkeys.isNotEmpty()) {
            val batch = queuedProfilePubkeys.take(PROFILE_BATCH_SIZE)
            queuedProfilePubkeys.removeAll(batch.toSet())
            subscribeProfileBatch(batch)
        }
    }

    private suspend fun subscribeProfileBatch(pubkeys: List<String>) {
        pendingProfileSubscriptions++
        try {
            ProfileRepository.ensureProfiles(
                pubkeys.toSet(),
                policy = ProfileFetchPolicy.CacheFirst(PROFILE_MAX_AGE_MS),
            )
        } finally {
            pendingProfileSubscriptions--
            if (mode == FollowListMode.FOLLOWING && pendingProfileSubscriptions == 0) {
                _state.update { it.copy(isLoading = false) }
            }
        }
    }

    private fun schedulePublishEntries() {
        if (publishJob?.isActive == true) return

        publishJob = launch {
            delay(PUBLISH_DELAY_MS)
            publishEntries()
        }
    }

    private fun publishEntries(forceReorder: Boolean = false) {
        val summary = interactionSummary
        val desired = desiredFollowOrder(
            members = knownPubkeys.toList(),
            followedAt = if (mode == FollowListMode.FOLLOWERS) followedAt else null,
            summary = summary,
        )
        val allowReorder = forceReorder || atTop
        val reconciled = reconcileFollowOrder(displayOrder, desired, allowReorder)
        displayOrder = reconciled.order
        val entries = reconciled.order.map { pk ->
            FollowListEntry(pk, profileMap[pk], summary?.byPerson?.get(pk)?.takeIf { it.total > 0 })
        }
        _state.update { it.copy(entries = entries, pendingReorder = reconciled.pendingReorder) }
    }

    override fun onCleared() {
        super.onCleared()
        profileBatchJob?.cancel()
        publishJob?.cancel()
        collectorJobs.forEach { it.cancel() }
        NostrRepository.close(followerSubId)
        NostrRepository.close(followingListSubId)
    }

    companion object {
        private const val PROFILE_BATCH_SIZE = 100
        private const val PROFILE_BATCH_DELAY_MS = 120L
        private const val PUBLISH_DELAY_MS = 180L
        private const val FOLLOWING_LIST_TIMEOUT_MS = 10_000L
        private const val FOLLOWERS_LIST_TIMEOUT_MS = 10_000L
        private const val FOLLOWERS_LIST_LIMIT = 1000
        private const val PROFILE_MAX_AGE_MS = 15 * 60 * 1_000L
    }
}

internal fun hasCompletedAllFollowRelays(
    targetRelayUrls: Set<String>,
    completedRelayUrls: Set<String>,
): Boolean = targetRelayUrls.isEmpty() || completedRelayUrls.containsAll(targetRelayUrls)

internal fun hasCompletedAnyFollowRelay(completedRelayUrls: Set<String>): Boolean =
    completedRelayUrls.isNotEmpty()

internal suspend fun awaitFollowerRelayCompletion(
    completion: CompletableDeferred<Unit>,
    timeoutMillis: Long,
): Boolean = withTimeoutOrNull(timeoutMillis) {
    completion.await()
    true
} == true
