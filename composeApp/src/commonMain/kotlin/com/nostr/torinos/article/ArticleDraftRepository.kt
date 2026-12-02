package com.nostr.torinos.article

import com.nostr.torinos.account.AccountSigner
import com.nostr.torinos.account.decodeUnlessSignerFails
import com.nostr.torinos.crypto.isValidEvent
import com.nostr.torinos.model.NIP23_ARTICLE_KIND
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.model.matches
import com.nostr.torinos.network.*
import com.nostr.torinos.ui.article.buildArticleTags
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlin.time.Clock
import kotlin.time.TimeSource
import com.nostr.torinos.util.articleDraftTraceLog

internal interface ArticleDraftTransport {
    val loadIssues: List<ArticleDraftLoadIssue> get() = emptyList()
    /** Relays that did not finish the last load; drafts stored only there may be missing or stale. */
    val incompleteRelays: List<String> get() = emptyList()
    /** The part of [incompleteRelays] worth asking again (not those that refused, such as for authentication). */
    val retryableRelays: List<String> get() = emptyList()
    suspend fun load(): List<ArticleDraft>
    /**
     * Asks only [relays] again. The result still holds every draft known from earlier loads, so it replaces the
     * list like [load] does, and the relays that finish leave [incompleteRelays].
     */
    suspend fun loadFrom(relays: Set<String>): List<ArticleDraft> = load()
    /** Like [load], but reports the drafts known so far each time a relay finishes, starting with the first. */
    suspend fun loadProgressively(onProgress: suspend (List<ArticleDraft>) -> Unit): List<ArticleDraft> = load()
    /** `d` of the account's published articles, so drafts without their base version still show as updates. */
    suspend fun loadPublishedIdentifiers(): Set<String> = emptySet()
    suspend fun save(draft: ArticleDraft)
    suspend fun delete(draft: ArticleDraft)
}
@Serializable internal data class ArticleDraftLoadIssue(val identifier: String, val eventId: String, val message: String)

/** NIP-37 unsigned article event. The optional extension preserves structured editing. */
@Serializable internal data class ArticleDraftPayload(
    val pubkey: String,
    @SerialName("created_at") val createdAt: Long,
    val kind: Int = NIP23_ARTICLE_KIND,
    val tags: List<List<String>>,
    val content: String,
    val torinos: ArticleDraft? = null,
    val torinosContentLayout: ArticleDraftContentLayout? = null,
)

/** Article drafts use the existing self-encrypted relay draft mechanism, without a device DB. */
internal class ArticleDraftRepository(
    private val signer: AccountSigner,
    private val readRelays: () -> Set<String>,
    private val writableRelays: () -> List<String>,
    private val ensureActive: () -> Unit = {},
    private val openSession: suspend (SubscriptionSpec) -> SubscriptionSession = NostrRepository::openSubscription,
    private val send: suspend (NostrEvent, Collection<String>) -> RelayPublishResult = { event, urls ->
        // Like reactions: done once one relay accepts, while the rest finish in the repository's scope.
        NostrRepository.publishToRelaysUntilFirstSuccess(event, urls, awaitAcceptance = true)
    },
    private val validate: (NostrEvent) -> Boolean = ::isValidEvent,
    private val nowSeconds: () -> Long = { Clock.System.now().epochSeconds },
    /** Like the feed history: once a relay finishes, the others get this long before they are not waited for. */
    private val settleMillis: Long = ARTICLE_DRAFT_SETTLE_MS,
) : ArticleDraftTransport {
    override var loadIssues: List<ArticleDraftLoadIssue> = emptyList()
        private set
    override var incompleteRelays: List<String> = emptyList()
        private set
    override var retryableRelays: List<String> = emptyList()
        private set
    // Decrypting is the costly part (a round trip per draft with a remote signer), and a retry re-reads every draft.
    private val decoded = mutableMapOf<String, ArticleDraft?>()
    private val latestEvents = mutableMapOf<String, NostrEvent>()
    private val lastAttemptedAt = mutableMapOf<String, Long>()
    override suspend fun load(): List<ArticleDraft> = loadProgressively {}
    override suspend fun loadProgressively(onProgress: suspend (List<ArticleDraft>) -> Unit): List<ArticleDraft> =
        loadFromRelays(null, onProgress)
    override suspend fun loadFrom(relays: Set<String>): List<ArticleDraft> = loadFromRelays(relays) {}
    private suspend fun loadFromRelays(only: Set<String>?, onProgress: suspend (List<ArticleDraft>) -> Unit): List<ArticleDraft> = coroutineScope {
        ensureActive()
        val relays = only ?: readRelays()
        check(relays.isNotEmpty()) { "記事下書きを取得するリレーがありません" }
        val filter = NostrFilter(kinds = listOf(ARTICLE_DRAFT_KIND), authors = listOf(signer.pubkey),
            parentKindTags = listOf(NIP23_ARTICLE_KIND.toString()), limit = 1000)
        val started = TimeSource.Monotonic.markNow()
        val subscriptionId = "article-drafts-${articleLocalId()}"
        articleDraftTraceLog { "load start sub=$subscriptionId relays=${only?.joinToString() ?: relays.size} signer=${signer.method}" }
        val session = openSession(SubscriptionSpec(subscriptionId, listOf(filter),
            RelayTarget.Explicit(relays), SubscriptionBehavior.Fetch(10_000), deduplicateEvents = false))
        articleDraftTraceLog { "load opened sub=$subscriptionId in ${started.elapsedNow().inWholeMilliseconds}ms" }
        val events = mutableListOf<NostrEvent>()
        val eventsPerRelay = mutableMapOf<String, Int>()
        var decodeMillis = 0L
        var decodeCount = 0
        fun snapshot(): Pair<Map<String, NostrEvent>, List<NostrEvent>> {
            // Include our accepted writes, so a relay's delayed indexing cannot revert a just-saved draft.
            val latest = (events + latestEvents.values).groupBy { it.tags.tagValue("d") }.mapNotNull { (id, versions) ->
                if (id == null) null else id to versions.sortedWith(compareByDescending<NostrEvent> { it.createdAt }.thenBy { it.id }).first()
            }.toMap()
            return latest to latest.values.filter { it.content.isNotEmpty() }
        }
        suspend fun decode(event: NostrEvent) = decoded.getOrPut(event.id) {
            val mark = TimeSource.Monotonic.markNow()
            decodeArticleDraft(event, signer).also { draft ->
                val ms = mark.elapsedNow().inWholeMilliseconds
                decodeMillis += ms
                decodeCount++
                articleDraftTraceLog { "decode d=${event.tags.tagValue("d")} id=${event.id.take(8)} bytes=${event.content.length} " +
                    "${ms}ms ok=${draft != null}" }
            }
        }
        var outcomes: Map<String, RelayOutcome>? = null
        var settleJob: Job? = null
        try {
            session.signals.untilFetchCompleted().collect { signal -> when (signal) {
                is SubscriptionSignal.Event -> if (filter.matches(signal.event) && validate(signal.event)) {
                    events += signal.event
                    eventsPerRelay[signal.relayUrl] = (eventsPerRelay[signal.relayUrl] ?: 0) + 1
                }
                is SubscriptionSignal.Eose -> {
                    ensureActive()
                    // Relays still loading a second after the first one finished are not waited for; they are retried.
                    if (settleJob == null) settleJob = launch {
                        delay(settleMillis)
                        articleDraftTraceLog { "load settle at ${started.elapsedNow().inWholeMilliseconds}ms" }
                        session.finishPendingRelays()
                    }
                    articleDraftTraceLog { "load eose ${signal.relayUrl} at ${started.elapsedNow().inWholeMilliseconds}ms " +
                        "events=${eventsPerRelay[signal.relayUrl] ?: 0}" }
                    val mark = TimeSource.Monotonic.markNow()
                    val partial = snapshot().second.mapNotNull { decode(it) }
                    val decodedAt = mark.elapsedNow().inWholeMilliseconds
                    onProgress(partial)
                    articleDraftTraceLog { "load progress drafts=${partial.size} decode=${decodedAt}ms " +
                        "apply=${mark.elapsedNow().inWholeMilliseconds - decodedAt}ms" }
                }
                is SubscriptionSignal.Closed -> articleDraftTraceLog { "load closed ${signal.relayUrl} " +
                    "at ${started.elapsedNow().inWholeMilliseconds}ms reason=${signal.reason}" }
                is SubscriptionSignal.FetchCompleted -> {
                    outcomes = signal.outcomes
                    articleDraftTraceLog { "load completed at ${started.elapsedNow().inWholeMilliseconds}ms " +
                        signal.outcomes.entries.joinToString { (url, outcome) -> "$url=$outcome" } }
                }
                else -> Unit
            } }
        } finally { settleJob?.cancel(); withContext(NonCancellable) { session.close() } }
        articleDraftTraceLog { "load done total=${started.elapsedNow().inWholeMilliseconds}ms events=${events.size} " +
            "decoded=$decodeCount decodeTotal=${decodeMillis}ms" }
        ensureActive()
        // One unreachable relay must not hide every draft; only a fetch with no completed relay is a failure.
        val completed = outcomes.orEmpty().filterValues { it == RelayOutcome.Eose }.keys
        check(completed.isNotEmpty()) { "記事下書きの取得を完了できませんでした。再取得してください" }
        val (latest, present) = snapshot()
        val issues = mutableListOf<ArticleDraftLoadIssue>()
        val drafts = present.mapNotNull { event ->
            decode(event).also { draft ->
                if (draft == null) issues += ArticleDraftLoadIssue(event.tags.tagValue("d").orEmpty(), event.id,
                    "この下書きを読み込めませんでした。元データは削除されていません")
            }
        }
        latestEvents.putAll(latest)
        loadIssues = issues
        val summary = RelayFetchSummary(outcomes.orEmpty())
        val earlierIncomplete = if (only == null) emptyList() else incompleteRelays.filterNot { it in relays }
        val earlierRetryable = if (only == null) emptyList() else retryableRelays.filterNot { it in relays }
        incompleteRelays = (earlierIncomplete + summary.failed.keys).distinct().sorted()
        retryableRelays = (earlierRetryable + summary.retryable).distinct().sorted()
        drafts
    }
    override suspend fun loadPublishedIdentifiers(): Set<String> = coroutineScope {
        ensureActive()
        val relays = readRelays()
        if (relays.isEmpty()) return@coroutineScope emptySet()
        val filter = NostrFilter(kinds = listOf(NIP23_ARTICLE_KIND), authors = listOf(signer.pubkey), limit = 1000)
        val session = openSession(SubscriptionSpec("article-published-${articleLocalId()}", listOf(filter),
            RelayTarget.Explicit(relays), SubscriptionBehavior.Fetch(10_000)))
        val identifiers = mutableSetOf<String>()
        val started = TimeSource.Monotonic.markNow()
        var settleJob: Job? = null
        try {
            session.signals.untilFetchCompleted().collect { signal ->
                if (signal is SubscriptionSignal.Event && filter.matches(signal.event) && validate(signal.event))
                    signal.event.tags.tagValue("d")?.let(identifiers::add)
                // Only marks drafts as updates, so like the draft list it does not wait for a silent relay.
                if (signal is SubscriptionSignal.Eose && settleJob == null) settleJob = launch {
                    delay(settleMillis)
                    session.finishPendingRelays()
                }
                if (signal is SubscriptionSignal.FetchCompleted) articleDraftTraceLog {
                    "published completed at ${started.elapsedNow().inWholeMilliseconds}ms count=${identifiers.size} " +
                        signal.outcomes.entries.joinToString { (url, outcome) -> "$url=$outcome" }
                }
            }
        } finally { settleJob?.cancel(); withContext(NonCancellable) { session.close() } }
        identifiers
    }
    override suspend fun save(draft: ArticleDraft) {
        require(draft.ownerPubkey == signer.pubkey)
        val tags = buildArticleTags(draft.articleIdentifier, draft.title, draft.summary, draft.coverImageUrl,
            draft.topicsInput, draft.originalPublishedAt ?: draft.createdAt, draft.hasMatometrTag)
        val serialized = serializeArticleWithLayout(draft)
        val metadata = draft.copy(bodyMarkdown = "", references = draft.references.map { it.copy(commentaryMarkdown = "") })
        val payload = ArticleDraftPayload(signer.pubkey, draft.updatedAt, tags = tags, content = serialized.content,
            torinos = metadata, torinosContentLayout = serialized.layout)
        val plaintext = articleJson.encodeToString(payload)
        check(plaintext.encodeToByteArray().size <= 65_535) { "下書きの保存データが暗号化上限を超えています。本文・説明・設定を短くしてください" }
        val mark = TimeSource.Monotonic.markNow()
        val encrypted = signer.encryptToSelf(plaintext)
        articleDraftTraceLog { "save encrypt draft=${draft.draftId} plain=${plaintext.length} " +
            "${mark.elapsedNow().inWholeMilliseconds}ms signer=${signer.method}" }
        write(draft, encrypted)
    }
    override suspend fun delete(draft: ArticleDraft) { write(draft, "") }
    private suspend fun write(draft: ArticleDraft, content: String) {
        ensureActive()
        val urls = writableRelays().distinct()
        check(urls.isNotEmpty()) { "記事下書きの保存先リレーを設定してください" }
        val identifier = draft.relayDraftIdentifier ?: "article-${draft.draftId}"
        val minimum = maxOf(latestEvents[identifier]?.createdAt ?: 0, lastAttemptedAt[identifier] ?: 0) + 1
        check(minimum <= nowSeconds() + 5) { "下書きの時刻を確認してから再試行してください" }
        val waitMark = TimeSource.Monotonic.markNow()
        withTimeout(6_000) { while (nowSeconds() < minimum) delay(100) }
        val waited = waitMark.elapsedNow().inWholeMilliseconds
        ensureActive()
        val signMark = TimeSource.Monotonic.markNow()
        val event = signer.sign(content, ARTICLE_DRAFT_KIND, listOf(listOf("d", identifier),
            listOf("k", NIP23_ARTICLE_KIND.toString()), listOf("client", "ToriNos")), nowSeconds())
        val signed = signMark.elapsedNow().inWholeMilliseconds
        lastAttemptedAt[identifier] = event.createdAt
        val sendMark = TimeSource.Monotonic.markNow()
        val result = send(event, urls)
        articleDraftTraceLog { "write ${if (content.isEmpty()) "delete" else "save"} d=$identifier timestampWait=${waited}ms " +
            "sign=${signed}ms send=${sendMark.elapsedNow().inWholeMilliseconds}ms relays=${urls.size} " +
            "ok=${result.succeededRelays.size} failed=${result.failedRelays.entries.joinToString { (url, reason) -> "$url($reason)" }}" }
        ensureActive()
        check(result.succeededRelays.isNotEmpty()) { "記事下書きをリレーに保存できませんでした。入力を保持しています" }
        latestEvents[identifier] = event
    }
}

internal suspend fun decodeArticleDraft(event: NostrEvent, signer: AccountSigner): ArticleDraft? {
    if (event.kind != ARTICLE_DRAFT_KIND || event.pubkey != signer.pubkey ||
        event.tags.tagValue("k") != NIP23_ARTICLE_KIND.toString() || event.content.isEmpty()) return null
    val plaintext = decodeUnlessSignerFails { signer.decrypt(event.content, signer.pubkey) } ?: return null
    return try {
        val identifier = event.tags.tagValue("d") ?: return null
        val payload = articleJson.decodeFromString<ArticleDraftPayload>(plaintext)
        if (payload.pubkey != signer.pubkey || payload.kind != NIP23_ARTICLE_KIND) return null
        val extension = payload.torinos?.let { draft ->
            payload.torinosContentLayout?.restore(draft, payload.content) ?: draft
        }?.takeIf { draft -> draft.schemaVersion == 1 && draft.ownerPubkey == signer.pubkey &&
            draft.references.all { it.hasValidIds() } && draft.content == payload.content &&
            buildArticleTags(draft.articleIdentifier, draft.title, draft.summary, draft.coverImageUrl, draft.topicsInput,
                draft.originalPublishedAt ?: draft.createdAt, draft.hasMatometrTag) == payload.tags }
        (extension ?: ArticleDraft(draftId = identifier, ownerPubkey = signer.pubkey,
            articleIdentifier = payload.tags.tagValue("d") ?: "torinos-${articleLocalId()}",
            originalPublishedAt = payload.tags.tagValue("published_at")?.toLongOrNull(),
            title = payload.tags.tagValue("title").orEmpty(), summary = payload.tags.tagValue("summary").orEmpty(),
            bodyMarkdown = payload.content, coverImageUrl = payload.tags.tagValue("image").orEmpty(),
            topicsInput = payload.tags.filter { it.firstOrNull() == "t" }.mapNotNull { it.getOrNull(1) }.joinToString(" "),
            mode = if (payload.tags.any { it == listOf("t", "matometr") }) ArticleDraftMode.MatometrMarkdown else ArticleDraftMode.Regular,
            createdAt = event.createdAt, updatedAt = event.createdAt, revision = 1))
            .copy(relayDraftIdentifier = identifier, revision = (extension?.revision ?: 1).coerceAtLeast(1))
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) { null }
}
private fun List<List<String>>.tagValue(name: String) = firstOrNull { it.firstOrNull() == name }?.getOrNull(1)
internal const val ARTICLE_DRAFT_KIND = 31234
/** Same as the feed history (`HISTORY_RELAY_SETTLE_DELAY_MS`) and the journal. */
internal const val ARTICLE_DRAFT_SETTLE_MS = 1_000L
/** Ends with [SubscriptionSignal.FetchCompleted] instead of waiting for the session to close its stream. */
private fun Flow<SubscriptionSignal>.untilFetchCompleted() = transformWhile { signal ->
    emit(signal)
    signal !is SubscriptionSignal.FetchCompleted
}
