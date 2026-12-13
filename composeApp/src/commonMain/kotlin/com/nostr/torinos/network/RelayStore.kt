package com.nostr.torinos.network

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

@Serializable
data class RelayEntry(
    val url: String,
    val enabled: Boolean,
    val read: Boolean = true,
    val write: Boolean = true,
)

/**
 * セッションに固定されたリレー設定アクセサ。
 * RelayStoreの現在表示用StateFlowは共有しつつ、バックグラウンド処理が旧セッションから
 * 設定を書き換えることをAccountSessionLeaseで防ぐ。
 */
class AccountRelayStore internal constructor(
    private val session: com.nostr.torinos.account.AccountSession,
) {
    val defaults: List<RelayEntry> get() = RelayStore.defaults
    val isLoaded: StateFlow<Boolean> get() = RelayStore.isLoaded

    fun enabledRelayUrlsSnapshot(): List<String> {
        session.ensureActive()
        return RelayStore.enabledRelayUrlsSnapshot()
    }

    fun writableRelayUrlsSnapshot(): List<String> {
        session.ensureActive()
        return RelayStore.writableRelayUrlsSnapshot()
    }

    suspend fun applyPublishedRelayEntries(entries: List<RelayEntry>) {
        session.ensureActive()
        RelayStore.applyPublishedRelayEntries(entries)
        session.ensureActive()
    }

    suspend fun addDiscoveredRelayUrls(urls: Collection<String>): Int {
        session.ensureActive()
        val count = RelayStore.addDiscoveredRelayUrls(urls)
        session.ensureActive()
        return count
    }
}

object RelayStore {
    private const val ENTRIES_KEY = "relay_entries"
    private const val SELECTED_RELAY_KEY = "selected_relay_url"
    private const val SELECTED_FOLLOWING_RELAY_KEY = "selected_following_relay_url"
    private const val SELECTED_GLOBAL_RELAY_KEY = "selected_global_relay_url"
    private const val SELECTED_CHANNEL_RELAY_KEY = "selected_channel_relay_url"
    private const val SELECTED_STATUS_RELAY_KEY = "selected_status_relay_url"
    private const val SELECTED_ARTICLE_RELAY_KEY = "selected_article_relay_url"
    private const val SELECTED_EMOJI_RELAY_KEY = "selected_emoji_relay_url"
    private const val SELECTED_MEMO_RELAY_KEY = "selected_memo_relay_url"
    private const val ALL_RELAYS_VALUE = "__all_relays__"
    private val removedRelayUrls = setOf("wss://relay.nostr.band")

    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val accountMutex = Mutex()

    val defaults = listOf(
        RelayEntry("wss://yabu.me", enabled = true),
        RelayEntry("wss://relay-jp.nostr.wirednet.jp", enabled = true),
        RelayEntry("wss://r.kojira.io", enabled = true),
        RelayEntry("wss://relay.damus.io", enabled = false),
        RelayEntry("wss://nos.lol", enabled = false),
        RelayEntry("wss://nostr.wine", enabled = false),
        RelayEntry("wss://nostr.compile-error.net", enabled = false),
    )

    private val _entries = MutableStateFlow(defaults)
    private val _selectedFollowingRelayUrl = MutableStateFlow<String?>(null)
    private val _selectedGlobalRelayUrl = MutableStateFlow<String?>(null)
    private val _selectedChannelRelayUrl = MutableStateFlow<String?>(null)
    private val _selectedStatusRelayUrl = MutableStateFlow<String?>(null)
    private val _selectedArticleRelayUrl = MutableStateFlow<String?>(null)
    private val _selectedEmojiRelayUrl = MutableStateFlow<String?>(null)
    private val _selectedMemoRelayUrl = MutableStateFlow<String?>(null)
    private val _isLoaded = MutableStateFlow(false)
    private var activeAccountPubkey: String? = null


    /** 全リレー一覧（UI 用） */
    val entries: StateFlow<List<RelayEntry>> = _entries.asStateFlow()

    /** 有効かつ読み込み可能なリレーの URL 一覧（NostrRepository 用） */
    val relays = _entries.map(::readableRelayUrls)

    /** フォローフィードで選択中のリレー URL。null は「すべてのリレー」。 */
    val selectedFollowingRelayUrl: StateFlow<String?> = _selectedFollowingRelayUrl.asStateFlow()

    /** グローバルフィードで選択中のリレー URL */
    val selectedGlobalRelayUrl: StateFlow<String?> = _selectedGlobalRelayUrl.asStateFlow()

    /** チャンネル一覧・チャンネル画面で選択中のリレー URL */
    val selectedChannelRelayUrl: StateFlow<String?> = _selectedChannelRelayUrl.asStateFlow()

    /** ステータス画面で選択中のリレー URL */
    val selectedStatusRelayUrl: StateFlow<String?> = _selectedStatusRelayUrl.asStateFlow()

    /** アーティクル画面で選択中のリレー URL */
    val selectedArticleRelayUrl: StateFlow<String?> = _selectedArticleRelayUrl.asStateFlow()

    /** 絵文字探索に使用する単一の閲覧リレー。 */
    val selectedEmojiRelayUrl: StateFlow<String?> = _selectedEmojiRelayUrl.asStateFlow()

    /** ポストメモ画面で選択中のリレー URL */
    val selectedMemoRelayUrl: StateFlow<String?> = _selectedMemoRelayUrl.asStateFlow()

    /** 保存済みリレー設定の読み込み完了状態 */
    val isLoaded: StateFlow<Boolean> = _isLoaded.asStateFlow()

    init {
        scope.launch {
            accountMutex.withLock {
                if (_isLoaded.value) return@withLock
                runCatching {
                    loadSavedState()
                }.onFailure {
                    ensureSelectedRelay()
                }
                _isLoaded.value = true
            }
        }
    }

    suspend fun activateAccount(pubkey: String?): Unit = accountMutex.withLock {
        if (_isLoaded.value && activeAccountPubkey == pubkey) return
        _isLoaded.value = false
        activeAccountPubkey = pubkey
        _entries.value = defaults
        _selectedFollowingRelayUrl.value = null
        _selectedGlobalRelayUrl.value = null
        _selectedChannelRelayUrl.value = null
        _selectedStatusRelayUrl.value = null
        _selectedArticleRelayUrl.value = null
        _selectedEmojiRelayUrl.value = null
        _selectedMemoRelayUrl.value = null
        runCatching { loadSavedState() }.onFailure { ensureSelectedRelay() }
        ensureSelectedRelay()
        _isLoaded.value = true
    }

    fun add(url: String) {
        val trimmed = url.trim()
        if (trimmed.isBlank() || _entries.value.any { it.url == trimmed }) return
        _entries.update { it + RelayEntry(trimmed, enabled = true) }
        ensureSelectedRelay()
        saveEntries()
    }

    fun remove(url: String) {
        _entries.update { it.filter { e -> e.url != url } }
        ensureSelectedRelay()
        saveEntries()
    }

    fun setEnabled(url: String, enabled: Boolean) {
        _entries.update { list -> list.map { if (it.url == url) it.copy(enabled = enabled) else it } }
        ensureSelectedRelay()
        saveEntries()
    }

    /**
     * NIP-65 の公開リレーリストを端末設定へ反映する。
     *
     * 公開リストに含まれるリレーを有効化し、それ以外の保存済みリレーは
     * 再追加しやすいよう無効状態で残す。
     */
    suspend fun applyPublishedRelayEntries(entries: List<RelayEntry>) {
        val nextEntries = mergeRelayEntriesFromPublishedList(_entries.value, entries)
        if (nextEntries.isEmpty() || nextEntries == _entries.value) return
        _entries.value = nextEntries
        ensureSelectedRelay()
        persistEntries()
    }

    /**
     * フォロー先の NIP-65 リレーリストから見つかった URL を無効状態で追加する。
     *
     * 既存リレーの並び順と有効状態は変更しない。
     */
    suspend fun addDiscoveredRelayUrls(urls: Collection<String>): Int {
        val nextEntries = mergeDiscoveredRelayEntries(_entries.value, urls)
        val addedCount = nextEntries.size - _entries.value.size
        if (addedCount <= 0) return 0
        _entries.value = nextEntries
        persistEntries()
        return addedCount
    }

    /** UIで確定された差分だけを一括反映し、編集中に外部追加されたリレーは保持する。 */
    suspend fun applyEntryChanges(
        changedUrls: Set<String>,
        draftEntries: List<RelayEntry>,
    ): List<RelayEntry> {
        if (changedUrls.isEmpty()) return _entries.value
        val draftByUrl = draftEntries.associateBy { it.url }
        val currentUrls = _entries.value.mapTo(hashSetOf()) { it.url }
        val nextEntries = buildList {
            _entries.value.forEach { current ->
                if (current.url in changedUrls) {
                    draftByUrl[current.url]?.let(::add)
                } else {
                    add(current)
                }
            }
            draftEntries.forEach { draft ->
                if (draft.url in changedUrls && draft.url !in currentUrls) {
                    add(draft)
                }
            }
        }.distinctBy { it.url }
        _entries.value = nextEntries
        ensureSelectedRelay()
        persistEntries()
        return nextEntries
    }

    fun enabledRelayUrlsSnapshot(): List<String> =
        enabledRelayUrls()

    fun writableRelayUrlsSnapshot(): List<String> =
        writableRelayUrls(_entries.value)

    internal fun allowsWritingTo(url: String): Boolean =
        relayAllowsWriting(_entries.value, url)

    fun setSelectedFollowingRelayUrl(url: String?) {
        setSelectedRelayUrl(
            state = _selectedFollowingRelayUrl,
            url = url,
            allowAll = true,
            save = ::saveSelectedFollowingRelay,
        )
    }

    fun setSelectedGlobalRelayUrl(url: String?) {
        setSelectedRelayUrl(
            state = _selectedGlobalRelayUrl,
            url = url,
            allowAll = false,
            save = ::saveSelectedGlobalRelay,
        )
    }

    fun setSelectedChannelRelayUrl(url: String?) {
        setSelectedRelayUrl(
            state = _selectedChannelRelayUrl,
            url = url,
            allowAll = false,
            save = ::saveSelectedChannelRelay,
        )
    }

    fun setSelectedStatusRelayUrl(url: String?) {
        setSelectedRelayUrl(
            state = _selectedStatusRelayUrl,
            url = url,
            allowAll = false,
            save = ::saveSelectedStatusRelay,
        )
    }

    fun setSelectedArticleRelayUrl(url: String?) {
        setSelectedRelayUrl(
            state = _selectedArticleRelayUrl,
            url = url,
            allowAll = false,
            save = ::saveSelectedArticleRelay,
        )
    }

    fun setSelectedEmojiRelayUrl(url: String?) {
        setSelectedRelayUrl(_selectedEmojiRelayUrl, url, allowAll = false, save = ::saveSelectedEmojiRelay)
    }

    fun setSelectedMemoRelayUrl(url: String?) {
        setSelectedRelayUrl(
            state = _selectedMemoRelayUrl,
            url = url,
            allowAll = false,
            save = ::saveSelectedMemoRelay,
        )
    }

    private suspend fun loadSavedState() {
        readSetting(ENTRIES_KEY)
            ?.let { saved ->
                runCatching {
                    json.decodeFromString(ListSerializer(RelayEntry.serializer()), saved)
                }.getOrNull()
            }
            ?.takeIf { it.isNotEmpty() }
            ?.let { savedEntries ->
                val sanitizedEntries = savedEntries
                    .filterNot { it.url in removedRelayUrls }
                    .takeIf { it.isNotEmpty() }
                    ?: defaults
                _entries.value = sanitizedEntries
                if (sanitizedEntries != savedEntries) {
                    saveEntries()
                }
            }

        val legacySelectedRelayUrl = readSetting(SELECTED_RELAY_KEY)
            ?.takeIf { it in enabledRelayUrls() }

        val savedFollowingRelayUrl = readSetting(SELECTED_FOLLOWING_RELAY_KEY)
        _selectedFollowingRelayUrl.value = when {
            savedFollowingRelayUrl == ALL_RELAYS_VALUE -> null
            savedFollowingRelayUrl in enabledRelayUrls() -> savedFollowingRelayUrl
            else -> legacySelectedRelayUrl
        }

        _selectedGlobalRelayUrl.value = readSetting(SELECTED_GLOBAL_RELAY_KEY)
            ?.takeIf { it in enabledRelayUrls() }
            ?: legacySelectedRelayUrl
            ?: enabledRelayUrls().firstOrNull()

        _selectedChannelRelayUrl.value = readSetting(SELECTED_CHANNEL_RELAY_KEY)
            ?.takeIf { it in enabledRelayUrls() }
            ?: legacySelectedRelayUrl
            ?: enabledRelayUrls().firstOrNull()

        _selectedStatusRelayUrl.value = readSetting(SELECTED_STATUS_RELAY_KEY)
            ?.takeIf { it in enabledRelayUrls() }
            ?: legacySelectedRelayUrl
            ?: enabledRelayUrls().firstOrNull()

        _selectedArticleRelayUrl.value = readSetting(SELECTED_ARTICLE_RELAY_KEY)
            ?.takeIf { it in enabledRelayUrls() }
            ?: legacySelectedRelayUrl
            ?: enabledRelayUrls().firstOrNull()

        _selectedEmojiRelayUrl.value = readSetting(SELECTED_EMOJI_RELAY_KEY)
            ?.takeIf { it in enabledRelayUrls() }
            ?: enabledRelayUrls().firstOrNull()

        _selectedMemoRelayUrl.value = readSetting(SELECTED_MEMO_RELAY_KEY)
            ?.takeIf { it in enabledRelayUrls() }
            ?: legacySelectedRelayUrl
            ?: enabledRelayUrls().firstOrNull()
    }

    private fun ensureSelectedRelay() {
        val enabledUrls = enabledRelayUrls()
        if (_selectedFollowingRelayUrl.value != null && _selectedFollowingRelayUrl.value !in enabledUrls) {
            _selectedFollowingRelayUrl.value = null
            saveSelectedFollowingRelay()
        }
        if (_selectedGlobalRelayUrl.value !in enabledUrls) {
            _selectedGlobalRelayUrl.value = enabledUrls.firstOrNull()
            saveSelectedGlobalRelay()
        }
        if (_selectedChannelRelayUrl.value !in enabledUrls) {
            _selectedChannelRelayUrl.value = enabledUrls.firstOrNull()
            saveSelectedChannelRelay()
        }
        if (_selectedStatusRelayUrl.value !in enabledUrls) {
            _selectedStatusRelayUrl.value = enabledUrls.firstOrNull()
            saveSelectedStatusRelay()
        }
        if (_selectedArticleRelayUrl.value !in enabledUrls) {
            _selectedArticleRelayUrl.value = enabledUrls.firstOrNull()
            saveSelectedArticleRelay()
        }
        if (_selectedEmojiRelayUrl.value !in enabledUrls) {
            _selectedEmojiRelayUrl.value = enabledUrls.firstOrNull()
            saveSelectedEmojiRelay()
        }
        if (_selectedMemoRelayUrl.value !in enabledUrls) {
            _selectedMemoRelayUrl.value = enabledUrls.firstOrNull()
            saveSelectedMemoRelay()
        }
    }

    private fun enabledRelayUrls(): List<String> =
        readableRelayUrls(_entries.value)

    private fun saveEntries() {
        val value = json.encodeToString(ListSerializer(RelayEntry.serializer()), _entries.value)
        val key = storageKey(ENTRIES_KEY)
        scope.launch {
            LocalSettingsStorage.putString(key, value)
        }
    }

    private suspend fun persistEntries() {
        val value = json.encodeToString(ListSerializer(RelayEntry.serializer()), _entries.value)
        LocalSettingsStorage.putString(storageKey(ENTRIES_KEY), value)
    }

    private fun setSelectedRelayUrl(
        state: MutableStateFlow<String?>,
        url: String?,
        allowAll: Boolean,
        save: () -> Unit,
    ) {
        val normalized = url?.trim()?.takeIf { it.isNotBlank() }
        val enabledUrls = enabledRelayUrls()
        val selected = when {
            normalized == null && allowAll -> null
            normalized in enabledUrls -> normalized
            else -> enabledUrls.firstOrNull()
        }
        if (state.value == selected) return
        state.value = selected
        save()
    }

    private fun saveSelectedFollowingRelay() {
        val value = _selectedFollowingRelayUrl.value ?: ALL_RELAYS_VALUE
        val key = storageKey(SELECTED_FOLLOWING_RELAY_KEY)
        scope.launch {
            LocalSettingsStorage.putString(key, value)
        }
    }

    private fun saveSelectedGlobalRelay() {
        val value = _selectedGlobalRelayUrl.value
        val key = storageKey(SELECTED_GLOBAL_RELAY_KEY)
        scope.launch {
            LocalSettingsStorage.putString(key, value)
        }
    }

    private fun saveSelectedChannelRelay() {
        val value = _selectedChannelRelayUrl.value
        val key = storageKey(SELECTED_CHANNEL_RELAY_KEY)
        scope.launch {
            LocalSettingsStorage.putString(key, value)
        }
    }

    private fun saveSelectedStatusRelay() {
        val value = _selectedStatusRelayUrl.value
        val key = storageKey(SELECTED_STATUS_RELAY_KEY)
        scope.launch {
            LocalSettingsStorage.putString(key, value)
        }
    }

    private fun saveSelectedArticleRelay() {
        val value = _selectedArticleRelayUrl.value
        val key = storageKey(SELECTED_ARTICLE_RELAY_KEY)
        scope.launch {
            LocalSettingsStorage.putString(key, value)
        }
    }

    private fun saveSelectedEmojiRelay() {
        val value = _selectedEmojiRelayUrl.value
        val key = storageKey(SELECTED_EMOJI_RELAY_KEY)
        scope.launch { LocalSettingsStorage.putString(key, value) }
    }

    private fun saveSelectedMemoRelay() {
        val value = _selectedMemoRelayUrl.value
        val key = storageKey(SELECTED_MEMO_RELAY_KEY)
        scope.launch {
            LocalSettingsStorage.putString(key, value)
        }
    }

    private fun storageKey(base: String): String =
        relaySettingStorageKey(base, activeAccountPubkey)

    private suspend fun readSetting(base: String): String? =
        readRelaySetting({ LocalSettingsStorage.getString(it) }, base, activeAccountPubkey)
}

internal fun relaySettingStorageKey(base: String, accountPubkey: String?): String =
    accountPubkey?.let { "$base-$it" } ?: base

/**
 * 未ログイン(公開鍵なし)とアカウントは別のキーを読む。公開鍵なしの値は未ログイン用の匿名設定なので、
 * ログイン後もアカウント領域へ移動・複製しない。書き込み手段を受け取らないことで、移行が起きないことを保証する。
 */
internal suspend fun readRelaySetting(
    getString: suspend (String) -> String?,
    base: String,
    accountPubkey: String?,
): String? = getString(relaySettingStorageKey(base, accountPubkey))

internal fun mergeRelayEntriesFromPublishedList(
    currentEntries: List<RelayEntry>,
    publishedEntries: List<RelayEntry>,
): List<RelayEntry> {
    val normalizedPublishedEntries = linkedMapOf<String, RelayEntry>()
    publishedEntries.forEach { entry ->
        val url = normalizeRelayUrl(entry.url) ?: return@forEach
        if (!entry.read && !entry.write) return@forEach
        val existing = normalizedPublishedEntries[url]
        normalizedPublishedEntries[url] = entry.copy(
            url = url,
            enabled = true,
            read = entry.read || existing?.read == true,
            write = entry.write || existing?.write == true,
        )
    }
    if (normalizedPublishedEntries.isEmpty()) return currentEntries
    // クライアントの既定のままの宣言では、今有効なリレーを無効にしない（docs/author-relay-evidence-design.md 4.3）。
    val keepCurrentEnabled = isClientDefaultRelayList(normalizedPublishedEntries.keys)

    val existingByUrl = currentEntries
        .mapNotNull { entry -> normalizeRelayUrl(entry.url)?.let { it to entry } }
        .toMap()

    return buildList {
        normalizedPublishedEntries.forEach { (url, published) ->
            add(
                existingByUrl[url]?.copy(
                    url = url,
                    enabled = true,
                    read = published.read,
                    write = published.write,
                ) ?: published,
            )
        }
        currentEntries.forEach { entry ->
            val normalizedUrl = normalizeRelayUrl(entry.url) ?: return@forEach
            if (normalizedUrl !in normalizedPublishedEntries) {
                add(entry.copy(url = normalizedUrl, enabled = keepCurrentEnabled && entry.enabled))
            }
        }
    }.distinctBy { it.url }
}

internal fun normalizeRelayUrl(url: String): String? {
    val trimmed = url.trim()
    if (trimmed.isBlank()) return null
    val match = RELAY_URL_PATTERN.matchEntire(trimmed) ?: return null
    val scheme = match.groupValues[1].lowercase()
    val authority = match.groupValues[2]
    val suffix = match.groupValues[3]
    if (authority.isBlank() || authority.any(Char::isWhitespace) || '@' in authority) return null
    if ('?' in suffix) return null

    val normalizedAuthority = normalizeRelayAuthority(authority, scheme) ?: return null
    val normalizedSuffix = suffix.takeUnless { it == "/" }.orEmpty()
    return "$scheme://$normalizedAuthority$normalizedSuffix"
}

internal fun normalizeRelayUrls(
    urls: Iterable<String>,
    limit: Int = MAX_NORMALIZED_RELAY_URLS,
): List<String> {
    if (limit <= 0) return emptyList()
    val normalized = linkedSetOf<String>()
    for (url in urls) {
        normalizeRelayUrl(url)?.let(normalized::add)
        if (normalized.size >= limit) break
    }
    return normalized.toList()
}

private fun normalizeRelayAuthority(authority: String, scheme: String): String? {
    if (authority.startsWith("[")) {
        val closing = authority.indexOf(']')
        if (closing <= 1) return null
        val host = authority.substring(0, closing + 1).lowercase()
        val port = authority.substring(closing + 1)
        if (port.isNotEmpty() && !port.matches(RELAY_PORT_PATTERN)) return null
        return host + port.omitIfDefaultPort(scheme)
    }

    if (authority.count { it == ':' } > 1) return null
    val separator = authority.lastIndexOf(':')
    val host = if (separator >= 0) authority.substring(0, separator) else authority
    val port = if (separator >= 0) authority.substring(separator) else ""
    if (host.isBlank() || host.any { it.isWhitespace() || it == '[' || it == ']' }) return null
    if (port.isNotEmpty() && !port.matches(RELAY_PORT_PATTERN)) return null
    return host.lowercase() + port.omitIfDefaultPort(scheme)
}

/** FR-01: 既定ポート ws:80 / wss:443 は同一リレーとして扱うため省略する。 */
private fun String.omitIfDefaultPort(scheme: String): String {
    if (isEmpty()) return this
    val defaultPort = if (scheme == "wss") ":443" else ":80"
    return if (this == defaultPort) "" else this
}

private const val MAX_NORMALIZED_RELAY_URLS = 10
private val RELAY_URL_PATTERN = Regex("(?i)^(wss?)://([^/?#]+)([^#]*)$")
private val RELAY_PORT_PATTERN = Regex(":[0-9]{1,5}")

internal fun readableRelayUrls(entries: List<RelayEntry>): List<String> =
    entries.filter { it.enabled && it.read }.map { it.url }

internal fun writableRelayUrls(entries: List<RelayEntry>): List<String> =
    entries.filter { it.enabled && it.write }.map { it.url }

/** 未登録の明示的なリレーは許可し、NIP-65でread専用と判明しているリレーだけを拒否する。 */
internal fun relayAllowsWriting(entries: List<RelayEntry>, url: String): Boolean =
    entries.firstOrNull { it.url == url }?.write != false

internal fun mergeDiscoveredRelayEntries(
    currentEntries: List<RelayEntry>,
    discoveredUrls: Collection<String>,
): List<RelayEntry> {
    val existingUrls = currentEntries.mapNotNull { normalizeRelayUrl(it.url) }.toSet()
    val additions = discoveredUrls
        .mapNotNull(::normalizeRelayUrl)
        .distinct()
        .filterNot { it in existingUrls }
        .map { RelayEntry(url = it, enabled = false) }
    return currentEntries + additions
}
