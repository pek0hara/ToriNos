package com.nostr.torinos.ui.connection

import com.nostr.torinos.interaction.InteractionSummary
import com.nostr.torinos.util.connectionMapTraceLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.TimeSource

/** 画面に一度だけ出すお知らせ。 */
internal enum class ConnectionMapNotice { NoConnections, FetchFailed, LimitReached }

/** 図のこの人まで動かして光らせる。同じ人を続けて選んでも動くよう、[serial]で区別する。 */
internal data class ConnectionFocus(val pubkey: String, val serial: Int)

internal data class ConnectionMapState(
    val graph: ConnectionGraph,
    /** 集計を待っている人（C8）。 */
    val loading: Set<String> = emptySet(),
    val notice: ConnectionMapNotice? = null,
    /** 中心の人とやりとりのある人（多い順）。検索の候補に使う（C15）。 */
    val rootRanked: List<Pair<String, Int>> = emptyList(),
    val focus: ConnectionFocus? = null,
    val query: String = "",
    /** リレーで探した結果（[query]に対するもの）。 */
    val searchResults: List<String> = emptyList(),
    val isSearching: Boolean = false,
)

/**
 * つながりマップの状態（docs/connection-map-design.md）。やりとりの置き場の集計を見て、タップで広げる・閉じる。
 * [observe]と[request]は置き場（`InteractionStatsStore`）の同名の関数。[searchUsers]はリレーでのユーザー検索。
 */
internal class ConnectionMapController(
    private val root: String,
    private val scope: CoroutineScope,
    private val observe: (String) -> Flow<InteractionSummary?>,
    private val request: (String) -> Unit,
    private val muted: StateFlow<Set<String>>,
    private val searchUsers: suspend (String) -> List<String> = { emptyList() },
) {
    private val mutableState = MutableStateFlow(ConnectionMapState(ConnectionGraph.start(root)))
    val state: StateFlow<ConnectionMapState> = mutableState.asStateFlow()
    private val jobs = mutableMapOf<String, Job>()
    private var searchJob: Job? = null
    private var started = false
    private var focusSerial = 0

    fun start() {
        if (started) return
        started = true
        connectionMapTraceLog { "start root=${root.take(8)}" }
        open(root)
    }

    /** 広げた人なら閉じ、まだなら広げる。集計を待っている間は何もしない。 */
    fun tap(pubkey: String) {
        val current = mutableState.value
        when {
            pubkey !in current.graph.nodes -> Unit
            pubkey in current.loading -> connectionMapTraceLog { "tap ignored (loading) ${pubkey.take(8)}" }
            pubkey in current.graph.expanded -> {
                mutableState.update { it.copy(graph = it.graph.collapse(pubkey)) }
                val graph = mutableState.value.graph
                connectionMapTraceLog { "collapse ${pubkey.take(8)} nodes=${graph.nodes.size} edges=${graph.edges.size}" }
            }
            else -> open(pubkey)
        }
    }

    /** 検索から選んだ人（C15）。図にいればそこへ動かすだけ。いなければ線なしで離して置き、その人の5人を広げる。 */
    fun add(pubkey: String) {
        val current = mutableState.value
        if (pubkey in current.graph.nodes) {
            connectionMapTraceLog { "add: already on map ${pubkey.take(8)}" }
            focus(pubkey)
            return
        }
        val next = current.graph.addPerson(pubkey)
        if (next == null) {
            connectionMapTraceLog { "add refused (limit) ${pubkey.take(8)}" }
            mutableState.update { it.copy(notice = ConnectionMapNotice.LimitReached) }
            return
        }
        mutableState.update { it.copy(graph = next) }
        connectionMapTraceLog {
            val weight = current.rootRanked.firstOrNull { it.first == pubkey }?.second
            "add ${pubkey.take(8)} interactionsWithRoot=${weight ?: 0} nodes=${next.nodes.size} pinned=${next.pinned.size}"
        }
        focus(pubkey)
        open(pubkey)
    }

    /** 手で足した人を外す。 */
    fun remove(pubkey: String) {
        if (pubkey !in mutableState.value.graph.pinned) return
        jobs.remove(pubkey)?.cancel()
        mutableState.update { it.copy(graph = it.graph.removePerson(pubkey), loading = it.loading - pubkey) }
        val graph = mutableState.value.graph
        connectionMapTraceLog { "remove ${pubkey.take(8)} nodes=${graph.nodes.size} edges=${graph.edges.size}" }
    }

    /** 検索語。手元の候補はすぐ、リレーの検索は打ち終えて[SEARCH_DEBOUNCE_MS]たってから。 */
    fun setQuery(query: String) {
        mutableState.update { it.copy(query = query) }
        searchJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            mutableState.update { it.copy(searchResults = emptyList(), isSearching = false) }
            return
        }
        searchJob = scope.launch {
            delay(SEARCH_DEBOUNCE_MS)
            mutableState.update { it.copy(isSearching = true) }
            val started = TimeSource.Monotonic.markNow()
            val found = try {
                searchUsers(trimmed)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                connectionMapTraceLog { "search failed queryLength=${trimmed.length} error=${e::class.simpleName}" }
                emptyList()
            }
            connectionMapTraceLog {
                "search queryLength=${trimmed.length} results=${found.size} elapsedMs=${started.elapsedNow().inWholeMilliseconds}"
            }
            mutableState.update {
                if (it.query.trim() != trimmed) it else it.copy(searchResults = found, isSearching = false)
            }
        }
    }

    fun consumeNotice() = mutableState.update { it.copy(notice = null) }

    private fun focus(pubkey: String) {
        focusSerial++
        mutableState.update { it.copy(focus = ConnectionFocus(pubkey, focusSerial)) }
    }

    private fun open(pubkey: String) {
        mutableState.update { it.copy(loading = it.loading + pubkey) }
        request(pubkey)
        jobs[pubkey]?.cancel()
        jobs[pubkey] = scope.launch {
            val started = TimeSource.Monotonic.markNow()
            // 取得の途中（fetchedAtMillis = 0）の集計では広げない。保存済みなら古くてもすぐ使う（C3）。
            val summary = withTimeoutOrNull(FETCH_TIMEOUT_MS) {
                observe(pubkey).first { it != null && it.fetchedAtMillis > 0 }
            }
            val elapsed = started.elapsedNow().inWholeMilliseconds
            var log = ""
            mutableState.update { state ->
                val loading = state.loading - pubkey
                // 待っている間に閉じられて図から消えていたら、広げない。
                if (pubkey !in state.graph.nodes) {
                    log = "expand dropped (removed while loading) ${pubkey.take(8)} elapsedMs=$elapsed"
                    return@update state.copy(loading = loading)
                }
                if (summary == null) {
                    log = "expand timeout ${pubkey.take(8)} elapsedMs=$elapsed"
                    return@update state.copy(loading = loading, notice = ConnectionMapNotice.FetchFailed)
                }
                val ranked = summary.ranked.map { (other, stats) -> other to stats.total }
                val result = state.graph.expand(pubkey, ranked, muted.value)
                val notice = when {
                    result.limitReached -> ConnectionMapNotice.LimitReached
                    result.added == 0 && ranked.none { (other, _) -> other != pubkey && other !in muted.value } ->
                        ConnectionMapNotice.NoConnections
                    else -> state.notice
                }
                val ageSec = (summary.fetchedAtMillis.let { at -> (currentMillis() - at) / 1_000 }).coerceAtLeast(0)
                log = "expand ${pubkey.take(8)} elapsedMs=$elapsed people=${ranked.size} added=${result.added} " +
                    "complete=${summary.complete} summaryAgeSec=$ageSec nodes=${result.graph.nodes.size} " +
                    "edges=${result.graph.edges.size} " +
                    "limit=${result.limitReached}"
                state.copy(
                    graph = result.graph,
                    loading = loading,
                    notice = notice,
                    rootRanked = if (pubkey == root) ranked else state.rootRanked,
                )
            }
            connectionMapTraceLog { log }
        }
    }

    private fun currentMillis(): Long = kotlin.time.Clock.System.now().toEpochMilliseconds()

    companion object {
        const val FETCH_TIMEOUT_MS = 20_000L
        const val SEARCH_DEBOUNCE_MS = 400L
    }
}
