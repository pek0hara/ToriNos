package com.nostr.torinos.network

import com.nostr.torinos.account.AccountSigner
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.NostrFilter
import com.nostr.torinos.util.appLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.time.Clock

/** あるアカウントのアップロード先の一覧（kind:10063 / 10096）と、端末の設定。 */
@Serializable
data class UploadServerConfig(
    val blossom: List<String> = emptyList(),
    val nip96: List<String> = emptyList(),
    val preferences: UploadPreferences = UploadPreferences(),
    /** 最後に見た（または出した）kind:10063。リレーに届く前でも、次の変更の元にする。 */
    val blossomEvent: NostrEvent? = null,
    /** 最後に見た（または出した）kind:10096。 */
    val nip96Event: NostrEvent? = null,
) {
    val available: List<UploadServer> get() = availableUploadServers(blossom, nip96)

    internal fun eventFor(type: UploadServerType): NostrEvent? = when (type) {
        UploadServerType.Blossom -> blossomEvent
        UploadServerType.Nip96 -> nip96Event
    }

    /** [event] を一覧として採る。手元のものより古ければ何もしない。 */
    internal fun withListEvent(type: UploadServerType, event: NostrEvent): UploadServerConfig {
        val current = eventFor(type)
        if (current != null && current.createdAt >= event.createdAt) return this
        val urls = uploadServerUrlsFromTags(event.tags)
        return when (type) {
            UploadServerType.Blossom -> copy(blossom = urls, blossomEvent = event)
            UploadServerType.Nip96 -> copy(nip96 = urls, nip96Event = event)
        }
    }
}

private fun kindOf(type: UploadServerType): Int = when (type) {
    UploadServerType.Blossom -> BLOSSOM_SERVER_LIST_KIND
    UploadServerType.Nip96 -> NIP96_SERVER_LIST_KIND
}

/** リレーの答えと手元のイベントのうち、新しい方。 */
private fun newer(a: NostrEvent?, b: NostrEvent?): NostrEvent? = when {
    a == null -> b
    b == null -> a
    else -> if (b.createdAt > a.createdAt) b else a
}

/** 一覧のイベントを問い合わせた結果。[answered] はどれか1つのリレーが最後まで答えたか。 */
data class LatestListResult(val answered: Boolean, val event: NostrEvent?)

/**
 * アップロード先の一覧を、リレーと端末の間で持つ。
 *
 * 一覧を変えるときは、そのたびにリレーから最新のイベントを読み直し、`server` 以外のタグを残して出し直す。
 * どのリレーも答えなかったときは「まだ一覧がない」と決めつけず、変更をやめる（他のクライアントで作った一覧を消さないため）。
 */
class UploadServerRepository(
    private val readStored: suspend (key: String) -> String?,
    private val writeStored: suspend (key: String, value: String?) -> Unit,
    private val fetchLatest: suspend (pubkey: String, kind: Int) -> LatestListResult,
    private val publish: suspend (NostrEvent) -> Unit,
    private val now: () -> Long = { Clock.System.now().epochSeconds },
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val states = mutableMapOf<String, MutableStateFlow<UploadServerConfig>>()
    private val loaded = mutableSetOf<String>()
    private val statesMutex = Mutex()
    /** 一覧（kind:10063 / 10096）の読み直しと変更を順番にする。端末だけの設定はこれを待たない。 */
    private val editMutex = Mutex()
    private val persistMutex = Mutex()

    private suspend fun flowFor(pubkey: String): MutableStateFlow<UploadServerConfig> {
        val flow = statesMutex.withLock { states.getOrPut(pubkey) { MutableStateFlow(UploadServerConfig()) } }
        val firstLoad = statesMutex.withLock { loaded.add(pubkey) }
        if (firstLoad) {
            readStored(storageKey(pubkey))
                ?.let { runCatching { json.decodeFromString(UploadServerConfig.serializer(), it) }.getOrNull() }
                ?.let { stored -> flow.value = stored }
        }
        return flow
    }

    /** 画面で見る用。最初に呼んだときに端末の保存分を読む。 */
    suspend fun observe(pubkey: String): StateFlow<UploadServerConfig> = flowFor(pubkey).asStateFlow()

    /** 今の設定（端末に保存した分）。アップロードのたびに使うので、リレーには問い合わせない。 */
    suspend fun current(pubkey: String): UploadServerConfig = flowFor(pubkey).value

    /**
     * リレーから一覧を読み直す。手元のものより新しいときだけ採る。
     * どのリレーも「ない」と答え、手元にもイベントがないときは、空の一覧にする。
     */
    suspend fun refresh(pubkey: String) {
        val flow = flowFor(pubkey)
        // 変更と重ならないよう、読み直しの間は変更を待たせる（古い一覧で上書きしないため）。
        editMutex.withLock {
            for (type in UploadServerType.entries) {
                val latest = fetchLatest(pubkey, kindOf(type))
                if (!latest.answered) continue
                val event = latest.event
                flow.update { config ->
                    when {
                        event != null -> config.withListEvent(type, event)
                        config.eventFor(type) != null -> config
                        type == UploadServerType.Blossom -> config.copy(blossom = emptyList())
                        else -> config.copy(nip96 = emptyList())
                    }
                }
            }
            persist(pubkey)
        }
    }

    suspend fun addServer(signer: AccountSigner, server: UploadServer) {
        if (server in BUILTIN_UPLOAD_SERVERS) return
        editList(signer, server.type) { tags -> updatedUploadServerTags(tags, add = server.url) }
    }

    suspend fun removeServer(signer: AccountSigner, server: UploadServer) {
        editList(signer, server.type) { tags -> updatedUploadServerTags(tags, remove = server.url) }
        updatePreferences(signer.pubkey) { prefs ->
            prefs.copy(
                main = prefs.main?.takeIf { it != server },
                backup = prefs.backup?.takeIf { it != server },
            )
        }
    }

    /**
     * メインを選ぶ。一覧に入っているサーバーなら、その一覧の先頭に並べ替えて出し直す（ほかのクライアントもそれを使う）。
     * 最初から用意したもので一覧にないもの（nostr.build など）は、端末の設定だけを変える。
     */
    suspend fun setMain(signer: AccountSigner, server: UploadServer) {
        val config = current(signer.pubkey)
        val listed = when (server.type) {
            UploadServerType.Blossom -> server.url in config.blossom
            UploadServerType.Nip96 -> server.url in config.nip96
        }
        if (listed) editList(signer, server.type) { tags -> updatedUploadServerTags(tags, first = server.url) }
        updatePreferences(signer.pubkey) { prefs ->
            prefs.copy(main = server, backup = prefs.backup?.takeIf { it != server })
        }
    }

    suspend fun setBackup(pubkey: String, server: UploadServer?) {
        updatePreferences(pubkey) { prefs -> prefs.copy(backup = server?.takeIf { it != prefs.main }) }
    }

    suspend fun setMirror(pubkey: String, enabled: Boolean) {
        updatePreferences(pubkey) { it.copy(mirror = enabled) }
    }

    private suspend fun updatePreferences(pubkey: String, change: (UploadPreferences) -> UploadPreferences) {
        // 一覧の読み直し（リレーの答えを待つ）とは別に、すぐ反映する。
        flowFor(pubkey).update { it.copy(preferences = change(it.preferences)) }
        persist(pubkey)
    }

    private suspend fun editList(
        signer: AccountSigner,
        type: UploadServerType,
        change: (List<List<String>>) -> List<List<String>>,
    ) {
        val pubkey = signer.pubkey
        val flow = flowFor(pubkey)
        val kind = kindOf(type)
        editMutex.withLock {
            val latest = fetchLatest(pubkey, kind)
            check(latest.answered) { "リレーから今の一覧を読めなかったため、変更をやめました" }
            // 直前に出したものがまだリレーに届いていない（答えたリレーが受け取っていない）こともあるので、
            // 手元に持っている最後のイベントと比べて新しい方を元にする。
            val previous = newer(flow.value.eventFor(type), latest.event)
            val tags = change(previous?.tags.orEmpty())
            if (previous != null && tags == previous.tags) {
                // 変わらないなら出し直さない（並び順がすでに同じときなど）。
                flow.update { it.withListEvent(type, previous) }
                persist(pubkey)
                return@withLock
            }
            val event = signer.sign(
                content = previous?.content.orEmpty(),
                kind = kind,
                tags = tags,
                createdAt = maxOf(now(), (previous?.createdAt ?: -1L) + 1L),
            )
            check(event.pubkey == pubkey) { "アカウントが切り替わったため、変更をやめました" }
            publish(event)
            flow.update { it.withListEvent(type, event) }
            persist(pubkey)
        }
    }

    /** 端末に保存する。書くときの最新の値を書くので、重なっても古い値で上書きしない。 */
    private suspend fun persist(pubkey: String) {
        val flow = flowFor(pubkey)
        try {
            persistMutex.withLock {
                writeStored(storageKey(pubkey), json.encodeToString(UploadServerConfig.serializer(), flow.value))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            appLog("[UploadServerRepository] persist failed: ${e.message}")
        }
    }

    private fun storageKey(pubkey: String) = "upload.servers.v1.$pubkey"

    companion object {
        val shared: UploadServerRepository by lazy {
            UploadServerRepository(
                readStored = { LocalSettingsStorage.getString(it) },
                writeStored = { key, value -> LocalSettingsStorage.putString(key, value) },
                fetchLatest = ::fetchLatestListFromRelays,
                publish = ::publishListToRelays,
            )
        }
    }
}

private fun listRelayUrls(writable: Boolean): List<String> =
    (
        (if (writable) RelayStore.writableRelayUrlsSnapshot() else RelayStore.enabledRelayUrlsSnapshot()) +
            RelayStore.defaults.map { it.url }
        )
        .mapNotNull(::normalizeRelayUrl)
        .distinct()

private suspend fun fetchLatestListFromRelays(pubkey: String, kind: Int): LatestListResult {
    val urls = listRelayUrls(writable = false)
    if (urls.isEmpty()) return LatestListResult(answered = false, event = null)
    val result = fetchFiniteEvents(
        SubscriptionSpec(
            id = "upload-servers-$kind-${pubkey.take(8)}-${kotlin.random.Random.nextInt(1_000_000)}",
            filters = listOf(NostrFilter(kinds = listOf(kind), authors = listOf(pubkey), limit = 1)),
            target = RelayTarget.Explicit(urls.toSet()),
            behavior = SubscriptionBehavior.Fetch(timeoutMillis = 8_000L),
        ),
        settleAfterEoseMillis = 1_500L,
    )
    val latest = result.events
        .filter { it.kind == kind && it.pubkey == pubkey }
        .maxByOrNull { it.createdAt }
    return LatestListResult(answered = result.anyAnswered || latest != null, event = latest)
}

private suspend fun publishListToRelays(event: NostrEvent) {
    val urls = listRelayUrls(writable = true)
    check(urls.isNotEmpty()) { "送信先リレーがありません" }
    val result = NostrRepository.publishToRelaysUntilFirstSuccess(
        event = event,
        relayUrls = urls,
        respectRelayWritePolicy = false,
    )
    check(result.succeededRelays.isNotEmpty()) { "すべてのリレーへの送信に失敗しました" }
}
