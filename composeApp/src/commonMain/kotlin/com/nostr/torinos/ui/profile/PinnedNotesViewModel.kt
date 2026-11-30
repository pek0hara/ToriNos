package com.nostr.torinos.ui.profile

import com.nostr.torinos.account.AccountSession
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrProfile
import com.nostr.torinos.network.EventByIdFetcher
import com.nostr.torinos.network.RelayStore
import com.nostr.torinos.network.TargetEventFetcher
import com.nostr.torinos.network.TargetLoadState
import com.nostr.torinos.pin.PinChange
import com.nostr.torinos.pin.PinnedNotesCache
import com.nostr.torinos.pin.cachedPinnedNotesOf
import com.nostr.torinos.pin.parsePinnedNoteIds
import com.nostr.torinos.pin.pinnedNotesForDisplay
import com.nostr.torinos.pin.resolvePinnedNotes
import com.nostr.torinos.pin.streamNewestPinList
import com.nostr.torinos.ui.SafeViewModel
import com.nostr.torinos.ui.search.RepositorySearchGateway
import com.nostr.torinos.ui.search.SearchConfig
import com.nostr.torinos.ui.search.SearchEngagement
import com.nostr.torinos.ui.search.SearchResultEnricher
import androidx.lifecycle.viewModelScope
import kotlin.time.Clock
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

internal data class PinnedNotesUiState(
    /** 表示順（最後に固定したものが先）。 */
    val events: List<NostrEvent> = emptyList(),
    val profiles: Map<String, NostrProfile> = emptyMap(),
    val engagements: Map<String, SearchEngagement> = emptyMap(),
    /** 出せないと分かった固定（自分のプロフィールで解除を出す）。 */
    val unusableIds: List<String> = emptyList(),
)

/**
 * プロフィールの「投稿」タブの先頭に出す固定した投稿（docs/pinned-notes-design.md「プロフィール」）。
 *
 * 自分のプロフィールは [com.nostr.torinos.pin.PinnedNotesStore] の値を、ほかの人はその人の kind 10001 を使う。
 * 投稿本体は id でまとめて取り、返信数・リアクションは検索結果と同じ仕組みで取る。
 */
internal class PinnedNotesViewModel(
    private val pubkey: String,
    private val accountSession: AccountSession?,
    private val fetchEvents: TargetEventFetcher = EventByIdFetcher(),
    private val cache: PinnedNotesCache = PinnedNotesCache.shared,
) : SafeViewModel() {
    private val _state = MutableStateFlow(PinnedNotesUiState())
    val state: StateFlow<PinnedNotesUiState> = _state.asStateFlow()

    private val isOwn = accountSession?.pubkey == pubkey
    private val found = mutableMapOf<String, NostrEvent>()
    private val confirmedMissing = mutableSetOf<String>()
    private var displayIds: List<String> = emptyList()

    /** いま使っている固定リスト（古い順）。キャッシュに保存する。 */
    private var listIds: List<String> = emptyList()

    /** リレーから最新のリストを受け取ったか。受け取る前は、キャッシュのリストで出しておく。 */
    private var listFromRelay = false
    private var serial = 0

    private val enricher = SearchResultEnricher(
        scope = viewModelScope,
        gateway = RepositorySearchGateway,
        config = SearchConfig(),
        nowEpochSeconds = { Clock.System.now().epochSeconds },
        nextSubscriptionId = { "pin-${pubkey.take(8)}-${++serial}" },
        onChanged = ::publish,
        sessionId = accountSession?.sessionId,
        ownPubkey = accountSession?.pubkey,
    )

    /** 取得中に届いた投稿。受け取りは別スレッドから来るので、画面のスレッドで1件ずつ取り込む。 */
    private val arrivals = Channel<Arrival>(Channel.UNLIMITED)

    private sealed interface Arrival {
        class Note(val event: NostrEvent) : Arrival

        /** 全部のリレーが答え終わり、[ids] のうち届かなかったものは無いと確かめられた。 */
        class NotFound(val ids: List<String>) : Arrival
    }

    init {
        launch {
            // 開いた瞬間はキャッシュを出す。リレーから取れたものはキャッシュより優先する。
            val cached = cache.load(pubkey)
            if (cached != null) {
                cached.events.forEach { event ->
                    if (event.pubkey != pubkey || event.kind != 1 || event.id in found) return@forEach
                    found[event.id] = event
                    enricher.onPostAdded(event)
                }
                // リストはリレーから取れていなければキャッシュの版を使う。自分のリストはストアが端末に持っている。
                if (!isOwn && !listFromRelay) applyList(cached.ids)
                enricher.resume()
                publish()
            }
            for (arrival in arrivals) accept(arrival)
        }
        launch {
            // 新しいリストが届いたら、取得中の分を待たずに取り直す（届いた投稿はそのまま残る）。
            pinnedIds().distinctUntilChanged().collectLatest { ids ->
                listFromRelay = true
                applyList(ids)
                publish()
                saveCache()
                load(displayIds.filterNot { it in found || it in confirmedMissing })
            }
        }
    }

    private fun applyList(ids: List<String>) {
        listIds = ids
        displayIds = pinnedNotesForDisplay(ids)
    }

    /** 自分のプロフィールで、出せない固定をまとめて外す。 */
    fun unpinUnusable() {
        val store = accountSession?.pinnedNotes ?: return
        val ids = _state.value.unusableIds.toSet()
        if (!isOwn || ids.isEmpty()) return
        launch { store.change(PinChange.Unpin(ids)) }
    }

    fun onVisible() = enricher.resume()

    fun onHidden() = enricher.stop()

    private fun pinnedIds(): Flow<List<String>> {
        val store = accountSession?.pinnedNotes
        if (isOwn && store != null) return store.pinnedIds
        // 全部のリレーを待たずに、届いた版から出す。より新しい版が届いたら差し替える。
        return flow {
            RelayStore.isLoaded.first { it }
            emitAll(streamNewestPinList(pubkey, "pin-list-${pubkey.take(12)}-${++serial}").map { parsePinnedNoteIds(it.tags) })
        }
    }

    /** 投稿は届いたものから出す（[accept]）。全部のリレーが答え終わったら、無いと確かめられた分を数える。 */
    private suspend fun load(ids: List<String>) {
        if (ids.isEmpty()) return
        val requested = ids.toSet()
        val result = fetchEvents.fetch(requested) { event -> if (event.id in requested) arrivals.trySend(Arrival.Note(event)) }
        if (result.missingState is TargetLoadState.NotFoundInQueriedRelays) {
            // 同じ順番待ちに並べ、届いた投稿を取り込んだあとで数える。
            arrivals.send(Arrival.NotFound(ids))
        }
    }

    private fun accept(arrival: Arrival) {
        val event = when (arrival) {
            is Arrival.NotFound -> {
                confirmedMissing += arrival.ids.filterNot { it in found }
                publish()
                return
            }
            is Arrival.Note -> arrival.event
        }
        if (event.id !in found) found[event.id] = event
        if (event.pubkey == pubkey && event.kind == 1) {
            // キャッシュから出した投稿も、ここで返信数・リアクションを取り始める（重ねて頼んでも1回だけ）。
            enricher.onPostAdded(event)
            enricher.resume()
        }
        publish()
        saveCache()
    }

    /** リレーから取ったリストだけを保存する（キャッシュから読んだだけの状態で上書きしない）。 */
    private fun saveCache() {
        if (!listFromRelay) return
        val entry = cachedPinnedNotesOf(listIds, found, pubkey)
        launch { cache.save(pubkey, entry, keep = isOwn) }
    }

    private fun publish() {
        val resolution = resolvePinnedNotes(displayIds, found, confirmedMissing, pubkey)
        _state.value = PinnedNotesUiState(
            events = resolution.events,
            profiles = enricher.currentProfiles,
            engagements = enricher.engagementSnapshot(),
            unusableIds = if (isOwn) resolution.unusableIds else emptyList(),
        )
    }

    override fun onCleared() {
        enricher.stop()
        super.onCleared()
    }
}
