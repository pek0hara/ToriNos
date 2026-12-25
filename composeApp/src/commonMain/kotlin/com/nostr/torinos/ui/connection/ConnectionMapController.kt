package com.nostr.torinos.ui.connection

import com.nostr.torinos.interaction.DirectedPair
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
    /** タップで選んだ人。下にカードを出す（C6）。図から消えたら null に戻す。 */
    val selected: String? = null,
    val notice: ConnectionMapNotice? = null,
    /** 中心の人が送った相手（多い順）と件数。検索の候補に使う（C15）。 */
    val rootRanked: List<Pair<String, Int>> = emptyList(),
    /** 広げた人ごとの「その人が出した直近500件」の集計。2人の件数と最後のやりとりに使う（C12）。 */
    val windows: Map<String, InteractionSummary> = emptyMap(),
    /** 広げた人ごとの、「もっと広げる」でまだ出せる人数（C24）。 */
    val remaining: Map<String, Int> = emptyMap(),
    /** 図の人どうしの、向きのある件数（C23）。 */
    val links: Map<DirectedPair, Int> = emptyMap(),
    val focus: ConnectionFocus? = null,
    val query: String = "",
    /** リレーで探した結果（[query]に対するもの）。 */
    val searchResults: List<String> = emptyList(),
    val isSearching: Boolean = false,
)

/**
 * つながりマップの状態（docs/connection-map-design.md）。やりとりの置き場の集計を見て、タップで選んで広げ、
 * カードの操作で閉じる・広げる・外す。
 * [observe]と[request]は置き場（`InteractionStatsStore`）の同名の関数。[searchUsers]はリレーでのユーザー検索。
 */
internal class ConnectionMapController(
    private val root: String,
    private val scope: CoroutineScope,
    private val observe: (String) -> Flow<InteractionSummary?>,
    private val request: (String) -> Unit,
    private val muted: StateFlow<Set<String>>,
    private val searchUsers: suspend (String) -> List<String> = { emptyList() },
    /** 渡した人のうち Bot（プロフィールの `bot`）の人。分からない人は含めない（C2）。 */
    private val findBots: suspend (Collection<String>) -> Set<String> = { emptySet() },
    /** 渡した人どうしが送った件数（C23）。 */
    private val fetchLinks: suspend (List<String>) -> Map<DirectedPair, Int> = { emptyMap() },
) {
    private val mutableState = MutableStateFlow(ConnectionMapState(ConnectionGraph.start(root)))
    val state: StateFlow<ConnectionMapState> = mutableState.asStateFlow()
    private val jobs = mutableMapOf<String, Job>()
    private var searchJob: Job? = null
    /** 広げた人ごとの、送った件数の多い順の相手（Bot を除く）と、そこから伸ばした人数（C24）。 */
    private val rankedPeople = mutableMapOf<String, List<Pair<String, Int>>>()
    private val reach = mutableMapOf<String, Int>()
    private var started = false
    private var focusSerial = 0

    fun start() {
        if (started) return
        started = true
        connectionMapTraceLog { "start root=${root.take(8)}" }
        open(root)
    }

    /** その人を選ぶ。まだ広げていなければ同時に広げる（C6）。集計を待っている間は選ぶだけ。 */
    fun tap(pubkey: String) {
        val current = mutableState.value
        if (pubkey !in current.graph.nodes) return
        select(pubkey)
        when {
            pubkey in current.loading -> connectionMapTraceLog { "tap while loading ${pubkey.take(8)}" }
            pubkey in current.graph.expanded -> connectionMapTraceLog { "select ${pubkey.take(8)}" }
            else -> open(pubkey)
        }
    }

    /** カードの「閉じる／広げる」。広げた人なら閉じ、まだなら広げる。集計を待っている間は何もしない。 */
    fun toggle(pubkey: String) {
        val current = mutableState.value
        when {
            pubkey !in current.graph.nodes -> Unit
            pubkey in current.loading -> connectionMapTraceLog { "toggle ignored (loading) ${pubkey.take(8)}" }
            pubkey in current.graph.expanded -> {
                mutableState.update { it.withGraph(it.graph.collapse(pubkey)) }
                val graph = mutableState.value.graph
                connectionMapTraceLog { "collapse ${pubkey.take(8)} nodes=${graph.nodes.size} edges=${graph.edges.size}" }
            }
            else -> open(pubkey)
        }
    }

    fun clearSelection() = mutableState.update { it.copy(selected = null) }

    /** 検索から選んだ人（C15）。図にいればそこへ動かすだけ。いなければ線なしで離して置き、その人の5人を広げる。 */
    fun add(pubkey: String) {
        val current = mutableState.value
        if (pubkey in current.graph.nodes) {
            connectionMapTraceLog { "add: already on map ${pubkey.take(8)}" }
            select(pubkey)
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
        select(pubkey)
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
        mutableState.update { it.withGraph(it.graph.removePerson(pubkey)).copy(loading = it.loading - pubkey) }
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

    private fun select(pubkey: String) = mutableState.update { it.copy(selected = pubkey) }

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
            // 送った件数の多い順（C1・C2）。Bot は除き、空いた枠は次の人で埋める。上位[BOT_CHECK_POOL]人だけ確かめる。
            val ranked = summary?.let { found ->
                val all = sentPartners(found.byPerson)
                val pool = all.asSequence()
                    .map { it.first }
                    .filter { it != pubkey && it !in muted.value }
                    .take(BOT_CHECK_POOL)
                    .toList()
                val bots = botsAmong(pool)
                if (bots.isNotEmpty()) connectionMapTraceLog { "bots left out ${bots.size} for ${pubkey.take(8)}" }
                all.filterNot { it.first in bots }
            }.orEmpty()
            rankedPeople[pubkey] = ranked
            reach[pubkey] = CONNECTIONS_PER_PERSON
            val available = ranked.count { it.first != pubkey && it.first !in muted.value }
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
                    windows = state.windows + (pubkey to summary),
                    remaining = state.remaining + (pubkey to (available - CONNECTIONS_PER_PERSON).coerceAtLeast(0)),
                )
            }
            connectionMapTraceLog { log }
            if (summary != null && pubkey == root) scope.launch { linkPeopleAround(root) }
            if (summary != null) followRefresh(pubkey)
        }
    }

    /** カードの「もっと広げる」（C24）。次の[CONNECTIONS_PER_PERSON]人へ糸を伸ばし、その人のまわりの人どうしも線で結ぶ。 */
    fun expandMore(pubkey: String) {
        val current = mutableState.value
        if (pubkey !in current.graph.expanded || pubkey in current.loading) return
        if ((current.remaining[pubkey] ?: 0) <= 0) return
        mutableState.update { it.copy(loading = it.loading + pubkey) }
        jobs[pubkey]?.cancel()
        jobs[pubkey] = scope.launch {
            val shown = reach[pubkey] ?: CONNECTIONS_PER_PERSON
            val people = rankedPeople[pubkey].orEmpty().filter { it.first != pubkey && it.first !in muted.value }
            // Bot を確かめたのは上位だけなので、次に出す人たちも確かめる。空いた枠は次の人で埋める。
            val bots = botsAmong(people.drop(shown).take(BOT_CHECK_POOL).map { it.first })
            val ranked = people.filterNot { it.first in bots }
            rankedPeople[pubkey] = ranked
            val nextReach = shown + CONNECTIONS_PER_PERSON
            reach[pubkey] = nextReach
            mutableState.update { state ->
                if (pubkey !in state.graph.expanded) return@update state.copy(loading = state.loading - pubkey)
                val result = state.graph.expand(pubkey, ranked, muted.value, perPerson = nextReach)
                state.copy(
                    graph = result.graph,
                    loading = state.loading - pubkey,
                    remaining = state.remaining + (pubkey to (ranked.size - nextReach).coerceAtLeast(0)),
                    notice = if (result.limitReached) ConnectionMapNotice.LimitReached else state.notice,
                )
            }
            connectionMapTraceLog { "expand more ${pubkey.take(8)} reach=$nextReach nodes=${mutableState.value.graph.nodes.size}" }
            scope.launch { linkPeopleAround(pubkey) }
            followRefresh(pubkey)
        }
    }

    private suspend fun botsAmong(pubkeys: List<String>): Set<String> = try {
        if (pubkeys.isEmpty()) emptySet() else findBots(pubkeys)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        emptySet()
    }

    /** [center]から伸びた人どうしの仲を取り、よくやりとりする組を線で結ぶ（C23）。取れなければ線を足さないだけにする。 */
    private suspend fun linkPeopleAround(center: String) {
        val people = mutableState.value.graph.edges.filter { it.from == center && !it.link }.map { it.to }
        if (people.size < 2) return
        val started = TimeSource.Monotonic.markNow()
        val counts = try {
            fetchLinks(people)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            connectionMapTraceLog { "links failed error=${e::class.simpleName}" }
            return
        }
        mutableState.update { it.copy(graph = it.graph.linkPeople(counts), links = it.links + counts) }
        connectionMapTraceLog {
            "links people=${people.size} pairs=${counts.size} lines=${mutableState.value.graph.edges.count { it.link }} " +
                "elapsedMs=${started.elapsedNow().inWholeMilliseconds}"
        }
    }

    /** 裏で取り直した集計が届いたら、件数と線の太さに使う窓だけを差し替える。図の人と線は変えない（C3）。 */
    private suspend fun followRefresh(pubkey: String) {
        observe(pubkey).collect { latest ->
            if (latest == null || latest.fetchedAtMillis <= 0) return@collect
            val shown = mutableState.value.windows[pubkey] ?: return@collect
            if (latest == shown) return@collect
            mutableState.update { it.copy(windows = it.windows + (pubkey to latest)) }
            connectionMapTraceLog { "window refreshed ${pubkey.take(8)} complete=${latest.complete}" }
        }
    }

    /** 図を差し替える。選んだ人が図から消えていたら選ぶのをやめる。 */
    private fun ConnectionMapState.withGraph(next: ConnectionGraph): ConnectionMapState =
        copy(graph = next, selected = selected?.takeIf { it in next.nodes })

    private fun currentMillis(): Long = kotlin.time.Clock.System.now().toEpochMilliseconds()

    companion object {
        const val FETCH_TIMEOUT_MS = 20_000L
        const val SEARCH_DEBOUNCE_MS = 400L
        /** Bot かどうかを確かめる人数。5人に Bot が何人か混ざっても埋まるよう、少し多めに。 */
        const val BOT_CHECK_POOL = 15
    }
}
