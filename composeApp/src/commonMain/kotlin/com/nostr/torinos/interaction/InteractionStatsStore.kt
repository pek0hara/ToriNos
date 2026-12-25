package com.nostr.torinos.interaction

import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.network.LocalSettingsStorage
import com.nostr.torinos.util.SynchronousLock
import com.nostr.torinos.util.interactionTraceLog
import com.nostr.torinos.util.withLock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlin.time.Clock
import kotlin.time.TimeSource

/**
 * [subject]の直近30日のやりとりの集計。[complete]は全リレーが答えたか（時間切れが混ざれば false で、次に取り直す）。
 * [fetchedAtMillis]が 0 のものは取得の途中で、まだ保存していない。
 */
@Serializable
data class InteractionSummary(
    val subject: String,
    val byPerson: Map<String, InteractionStats>,
    val fetchedAtMillis: Long,
    val complete: Boolean,
    /** 取る件数の上限に達していて、それより古いやりとりが抜けているか（つながりマップ用）。 */
    val truncated: Boolean = false,
) {
    val ranked: List<Pair<String, InteractionStats>> by lazy { rankInteractions(byPerson) }

    /** 全員とのやりとりの合計。 */
    val totalInteractions: Int get() = byPerson.values.sumOf { it.total }
}

/** やりとりの取得結果。 */
internal data class InteractionFetchResult(
    val events: List<NostrEvent>,
    val complete: Boolean,
    /** ログ用。リレーごとの結果と件数。 */
    val relaySummary: String = "",
    val truncated: Boolean = false,
)

/** やりとりを取る先。届いたイベントは[onEvent]で1件ずつ渡す。 */
internal interface InteractionSource {
    suspend fun fetch(subject: String, since: Long, onEvent: (NostrEvent) -> Unit): InteractionFetchResult

    /** [ids]のイベントを取り、ID→作者を返す。取れなかったものは含めない。 */
    suspend fun resolveAuthors(ids: Set<String>): Map<String, String>

    /** [subject]と[other]の間でやりとりしたかもしれないイベント（互いに`p`タグで指したもの）を取る。 */
    suspend fun fetchBetween(subject: String, other: String, since: Long): InteractionFetchResult =
        InteractionFetchResult(emptyList(), complete = true)

    /** [people]の間のやりとりかもしれないイベント（互いに`p`タグで指したもの）を、1回の問い合わせで取る。 */
    suspend fun fetchAmong(people: List<String>, since: Long): InteractionFetchResult =
        InteractionFetchResult(emptyList(), complete = true)

    /** [ids]のイベントを取る。取れなかったものは含めない。 */
    suspend fun fetchEvents(ids: Set<String>): List<NostrEvent> = emptyList()
}

/**
 * 人ごとのやりとりの集計の置き場（docs/interaction-ranking-design.md 2章）。
 *
 * やりとりは公開情報なので、アカウントに依らず共有する。ミュートは表示する側で除く。
 * 端末には人ごとに別のキーで保存し、最近使った[maxStoredSubjects]人（[pinnedSubjects]は数えずに必ず残す）まで持つ。
 */
internal class InteractionStatsStore(
    private val source: InteractionSource,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val readStorage: suspend (String) -> String? = LocalSettingsStorage::getString,
    private val writeStorage: suspend (String, String?) -> Unit = LocalSettingsStorage::putString,
    private val nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val maxStoredSubjects: Int = MAX_STORED_SUBJECTS,
    private val partialIntervalMillis: Long = PARTIAL_INTERVAL_MS,
    /** 端末に保存するキーの頭。取り方の違う置き場どうしが混ざらないよう分ける。 */
    private val keyPrefix: String = STATS_KEY_PREFIX,
    /** そろわなかった取得の結果（2つ目）より、前の結果（1つ目）を残すか。 */
    private val keepPrevious: (InteractionSummary, InteractionSummary) -> Boolean =
        { previous, next -> next.totalInteractions < previous.totalInteractions },
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val indexKey = "${keyPrefix}_index"

    private fun keyFor(subject: String) = "${keyPrefix}_$subject"
    private val mutex = Mutex()
    private val mutableSummaries = MutableStateFlow<Map<String, InteractionSummary>>(emptyMap())
    private val mutableLoading = MutableStateFlow<Set<String>>(emptySet())
    private val jobs = mutableMapOf<String, Job>()
    private val loadedSubjects = mutableSetOf<String>()
    private var storedOrder: MutableList<String>? = null
    /** 返信先・引用先の作者。取り直しのたびに同じ ID を取りに行かないよう、覚えておく。 */
    private val knownAuthors = LinkedHashMap<String, String>()

    /** 保存の上限に数えず、必ず残す人（ログイン中のアカウント）。 */
    var pinnedSubjects: Set<String> = emptySet()

    val summaries: StateFlow<Map<String, InteractionSummary>> = mutableSummaries.asStateFlow()

    /** 取得中の人。 */
    val loading: StateFlow<Set<String>> = mutableLoading.asStateFlow()

    fun observe(subject: String): Flow<InteractionSummary?> =
        summaries.map { it[subject] }.distinctUntilChanged()

    /**
     * 保存した結果を読み、[STALE_MS]より古ければ取り直す。全リレーがそろわなかった結果も同じ。
     * 同じ人の取得が走っている間は、新しく始めない。[force]なら新しくても取り直す。
     */
    fun request(subject: String, force: Boolean = false) {
        scope.launch {
            mutex.withLock { loadLocked(subject) }
            val current = mutableSummaries.value[subject]
            // そろわなかった結果も、そろった結果と同じ間は取り直さない。答えないリレーがあると毎回そろわないので、
            // 早く取り直すと実質その間隔で取り続けることになる（落ちたリレーがあっても動くこと）。
            val fresh = current != null && current.fetchedAtMillis > 0 && nowMillis() - current.fetchedAtMillis < STALE_MS
            if (fresh && !force) return@launch
            startFetch(subject)
        }
    }

    /** 保存した結果があれば読むだけ。古くても取り直さない（並びの参考に使う画面向け）。 */
    fun loadSaved(subject: String) {
        scope.launch { mutex.withLock { loadLocked(subject) } }
    }

    private suspend fun startFetch(subject: String) {
        mutex.withLock {
            if (jobs[subject]?.isActive == true) return
            mutableLoading.update { it + subject }
            jobs[subject] = scope.launch {
                try {
                    fetch(subject)
                } finally {
                    mutableLoading.update { it - subject }
                }
            }
        }
    }

    private suspend fun fetch(subject: String) {
        val started = TimeSource.Monotonic.markNow()
        val since = nowMillis() / 1_000 - LOOKBACK_SECONDS
        val received = MutableStateFlow<List<NostrEvent>>(emptyList())
        val hadSaved = mutableSummaries.value[subject]?.fetchedAtMillis?.let { it > 0 } == true
        // 保存した結果がないときだけ、届いた分で途中の並びを出す。あるときは並びが動かないよう、終わるまで置き換えない。
        val partialJob = if (hadSaved) null else scope.launch {
            var last: List<NostrEvent> = emptyList()
            while (true) {
                delay(partialIntervalMillis)
                val events = received.value
                if (events.size == last.size) continue
                last = events
                val counted = countInteractions(events, subject, authorsSnapshot())
                mutableSummaries.update { it + (subject to InteractionSummary(subject, counted, 0, complete = false)) }
            }
        }
        try {
            val result = source.fetch(subject, since) { event -> received.update { it + event } }
            val missing = interactionTargetsToResolve(result.events, subject, authorsSnapshot())
            val resolved = if (missing.isEmpty()) emptyMap() else runCatching { source.resolveAuthors(missing) }.getOrDefault(emptyMap())
            rememberAuthors(resolved)
            val authors = authorsSnapshot()
            val counted = countInteractions(result.events, subject, authors)
            val summary = InteractionSummary(
                subject = subject,
                byPerson = trimmed(counted),
                fetchedAtMillis = nowMillis(),
                complete = result.complete,
                truncated = result.truncated,
            )
            partialJob?.cancel()
            val previous = mutableSummaries.value[subject]?.takeIf { it.fetchedAtMillis > 0 }
            if (!result.complete && previous != null && keepPrevious(previous, summary)) {
                // そろわなかった取得（リレーが答えなかった・時間切れ）で、前に取った結果より少ないなら（[keepPrevious]）、
                // 無いと決めつけず前の結果を残す。取得の時刻も進めないので、次に開いたときにまた取りに行く。
                mutableSummaries.update { it + (subject to previous) }
            } else {
                mutableSummaries.update { it + (subject to summary) }
                mutex.withLock { saveLocked(summary) }
            }
            interactionTraceLog {
                // 確かめられなかった数は、ログを出すときだけ数える。
                val unresolved = interactionTargetsToResolve(result.events, subject, authors).size
                "subject=${subject.take(8)} events=${result.events.size} people=${counted.size} " +
                    "resolveAsked=${missing.size} resolved=${resolved.size} unresolved=$unresolved " +
                    "complete=${result.complete} elapsedMs=${started.elapsedNow().inWholeMilliseconds} relays=[${result.relaySummary}]"
            }
        } finally {
            partialJob?.cancel()
        }
    }

    private fun authorsSnapshot(): Map<String, String> = synchronizedAuthors { HashMap(knownAuthors) }

    private fun rememberAuthors(authors: Map<String, String>) = synchronizedAuthors {
        authors.forEach { (id, author) ->
            knownAuthors.remove(id)
            knownAuthors[id] = author
        }
        while (knownAuthors.size > MAX_KNOWN_AUTHORS) knownAuthors.remove(knownAuthors.keys.first())
    }

    private val authorsLock = SynchronousLock()

    private inline fun <T> synchronizedAuthors(block: () -> T): T = authorsLock.withLock(block)

    /** 保存する量を抑えるため、多い順に[MAX_PEOPLE_PER_SUBJECT]人まで残す。 */
    private fun trimmed(stats: Map<String, InteractionStats>): Map<String, InteractionStats> =
        if (stats.size <= MAX_PEOPLE_PER_SUBJECT) stats
        else rankInteractions(stats).take(MAX_PEOPLE_PER_SUBJECT).toMap()

    private suspend fun loadLocked(subject: String) {
        val order = orderLocked()
        if (!loadedSubjects.add(subject)) return
        if (subject !in order) return
        val saved = readStorage(keyFor(subject)) ?: return
        val summary = runCatching { json.decodeFromString(InteractionSummary.serializer(), saved) }.getOrNull() ?: return
        // 取得のほうが先に終わっていれば、それを残す。
        mutableSummaries.update { if (subject in it) it else it + (subject to summary) }
    }

    private suspend fun orderLocked(): MutableList<String> {
        storedOrder?.let { return it }
        val saved = readStorage(indexKey)
        val order = saved?.let {
            runCatching { json.decodeFromString(ListSerializer(String.serializer()), it) }.getOrNull()
        }.orEmpty().toMutableList()
        storedOrder = order
        return order
    }

    private suspend fun saveLocked(summary: InteractionSummary) {
        val order = orderLocked()
        order.remove(summary.subject)
        order.add(summary.subject)
        writeStorage(keyFor(summary.subject), json.encodeToString(InteractionSummary.serializer(), summary))
        val pinned = pinnedSubjects
        while (order.count { it !in pinned } > maxStoredSubjects) {
            val oldest = order.first { it !in pinned }
            order.remove(oldest)
            writeStorage(keyFor(oldest), null)
        }
        writeStorage(indexKey, json.encodeToString(ListSerializer(String.serializer()), order))
    }

    companion object {
        /** 集計する期間。 */
        const val LOOKBACK_SECONDS = 30 * 24 * 60 * 60L
        /** これより新しい結果は取り直さない。 */
        const val STALE_MS = 10 * 60 * 1_000L
        const val MAX_STORED_SUBJECTS = 50
        const val MAX_PEOPLE_PER_SUBJECT = 500
        private const val MAX_KNOWN_AUTHORS = 5_000
        private const val PARTIAL_INTERVAL_MS = 200L
        private const val STATS_KEY_PREFIX = "interaction_stats_v1"
        /** v2 で種類ごとに500件ずつに変えた（v1 は全種類で500件）。 */
        private const val CONNECTION_KEY_PREFIX = "connection_window_v2"

        val shared: InteractionStatsStore by lazy { InteractionStatsStore(NostrInteractionSource()) }

        /**
         * つながりマップ用（docs/connection-map-design.md C17）。その人が出した分を、種類ごとに直近500件ずつ取って数える。
         * 「やりとり順」の並び（[shared]）とは取り方が違うので、別に持つ。
         */
        val connections: InteractionStatsStore by lazy {
            InteractionStatsStore(
                NostrInteractionSource.connectionWindow(),
                keyPrefix = CONNECTION_KEY_PREFIX,
                keepPrevious = ::keepPreviousConnectionWindow,
            )
        }
    }
}

/**
 * つながりマップで、そろわなかった取得の結果[next]より前の結果[previous]を残すか（docs/connection-map-design.md C17）。
 * 直近の件数で区切るので、新しいやりとりが入ると合計は少し減ることがある。少し減っただけで捨てると古い集計のままに
 * なるので、前より新しいやりとりが入っていれば、合計が半分を切らない限り新しいほうを使う。
 */
internal fun keepPreviousConnectionWindow(previous: InteractionSummary, next: InteractionSummary): Boolean {
    if (next.totalInteractions >= previous.totalInteractions) return false
    fun InteractionSummary.newest() = byPerson.values.maxOfOrNull { it.lastAt } ?: 0L
    return next.newest() <= previous.newest() || next.totalInteractions * 2 < previous.totalInteractions
}
