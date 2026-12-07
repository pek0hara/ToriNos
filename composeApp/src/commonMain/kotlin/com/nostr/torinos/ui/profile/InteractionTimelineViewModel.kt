package com.nostr.torinos.ui.profile

import com.nostr.torinos.interaction.InteractionItem
import com.nostr.torinos.interaction.InteractionSource
import com.nostr.torinos.interaction.InteractionStatsStore
import com.nostr.torinos.interaction.NostrInteractionSource
import com.nostr.torinos.interaction.interactionTargetsToResolve
import com.nostr.torinos.interaction.interactionsBetween
import com.nostr.torinos.journal.activityTargetId
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrProfile
import com.nostr.torinos.model.quotedEventIds
import com.nostr.torinos.model.replyTargetId
import com.nostr.torinos.network.ProfileFetchPolicy
import com.nostr.torinos.network.ProfileRepository
import com.nostr.torinos.network.isFullEventId
import com.nostr.torinos.ui.SafeViewModel
import com.nostr.torinos.util.interactionTraceLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.time.Clock

data class InteractionTimelineState(
    val isLoading: Boolean = true,
    val items: List<InteractionItem> = emptyList(),
    /** 返信先・引用先・いいねやリポストの対象。 */
    val referencedEvents: Map<String, NostrEvent> = emptyMap(),
    val profiles: Map<String, NostrProfile> = emptyMap(),
    val failed: Boolean = false,
)

/**
 * [subject]（一覧の持ち主）と[other]のやりとりを時刻順に並べる画面（docs/interaction-ranking-design.md 3.2）。
 * 置き場は件数しか持たないので、2人の間のイベントをこの画面で取り直す。
 */
class InteractionTimelineViewModel internal constructor(
    private val subject: String,
    private val other: String,
    private val source: InteractionSource,
) : SafeViewModel() {
    constructor(subject: String, other: String) : this(subject, other, NostrInteractionSource())

    private val _state = MutableStateFlow(InteractionTimelineState())
    val state: StateFlow<InteractionTimelineState> = _state.asStateFlow()
    private val watched = mutableSetOf(subject, other)

    init {
        _state.update { it.copy(profiles = ProfileRepository.getCached(watched).filterValuesNotNull()) }
        launch {
            ProfileRepository.observeChanges().collect { changed ->
                val affected = if (changed.isEmpty()) watched.toSet() else changed intersect watched
                if (affected.isEmpty()) return@collect
                val cached = ProfileRepository.getCached(affected).filterValuesNotNull()
                if (cached.isNotEmpty()) _state.update { it.copy(profiles = it.profiles + cached) }
            }
        }
        launch { load() }
    }

    private suspend fun load() {
        val since = Clock.System.now().epochSeconds - InteractionStatsStore.LOOKBACK_SECONDS
        try {
            val events = source.fetchBetween(subject, other, since).events
            // 返信先・引用先・反応の対象。表示に使い、作者で2人の間のやりとりかを確かめる。
            val referenceIds = events.flatMapTo(mutableSetOf()) { it.referencedIds() } +
                interactionTargetsToResolve(events, subject)
            val known = events.associateBy { it.id }
            val fetched = (referenceIds - known.keys).takeIf { it.isNotEmpty() }
                ?.let { ids -> runCatching { source.fetchEvents(ids) }.getOrDefault(emptyList()) }
                .orEmpty()
            val referenced = known + fetched.associateBy { it.id }
            val items = interactionsBetween(events, subject, other, referenced.mapValues { it.value.pubkey })
            interactionTraceLog {
                "pair subject=${subject.take(8)} other=${other.take(8)} events=${events.size} " +
                    "refsAsked=${referenceIds.size} refsFetched=${fetched.size} items=${items.size}"
            }
            _state.update { it.copy(isLoading = false, items = items, referencedEvents = referenced) }
            watchProfiles(referenced.values.mapTo(mutableSetOf()) { it.pubkey })
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Throwable) {
            _state.update { it.copy(isLoading = false, failed = true) }
        }
    }

    private fun watchProfiles(pubkeys: Set<String>) {
        val added = pubkeys - watched
        watched += added
        launch {
            ProfileRepository.ensureProfiles(watched.toSet(), policy = ProfileFetchPolicy.CacheFirst(PROFILE_MAX_AGE_MS))
        }
        if (added.isNotEmpty()) {
            _state.update { it.copy(profiles = it.profiles + ProfileRepository.getCached(added).filterValuesNotNull()) }
        }
    }

    private fun NostrEvent.referencedIds(): Set<String> = buildSet {
        replyTargetId()?.let(::add)
        addAll(quotedEventIds(this@referencedIds))
        if (kind in listOf(6, 16, 7)) activityTargetId()?.let(::add)
    }.filterTo(mutableSetOf(), ::isFullEventId)

    private companion object {
        const val PROFILE_MAX_AGE_MS = 15 * 60 * 1_000L
    }
}

private fun <K, V : Any> Map<K, V?>.filterValuesNotNull(): Map<K, V> =
    mapNotNull { (key, value) -> value?.let { key to it } }.toMap()
