package com.nostr.torinos.ui.profile

import com.nostr.torinos.interaction.InteractionItem
import com.nostr.torinos.interaction.InteractionSource
import com.nostr.torinos.interaction.InteractionStatsStore
import com.nostr.torinos.interaction.NostrInteractionSource
import com.nostr.torinos.interaction.loadPairInteractions
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrProfile
import com.nostr.torinos.model.extractMentionedPubkeys
import com.nostr.torinos.network.ProfileFetchPolicy
import com.nostr.torinos.network.ProfileRepository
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
            val loaded = source.loadPairInteractions(subject, other, since)
            val items = loaded.items
            val referenced = loaded.referenced
            interactionTraceLog {
                "pair subject=${subject.take(8)} other=${other.take(8)} " +
                    "refs=${referenced.size} items=${items.size} answered=${loaded.answered}"
            }
            _state.update { it.copy(isLoading = false, items = items, referencedEvents = referenced) }
            // 本文でメンションされた人も取る。取らないと名前の代わりに公開鍵が出る。
            watchProfiles(referenced.values.flatMapTo(mutableSetOf()) { extractMentionedPubkeys(it.content) + it.pubkey })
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

    private companion object {
        const val PROFILE_MAX_AGE_MS = 15 * 60 * 1_000L
    }
}

private fun <K, V : Any> Map<K, V?>.filterValuesNotNull(): Map<K, V> =
    mapNotNull { (key, value) -> value?.let { key to it } }.toMap()
