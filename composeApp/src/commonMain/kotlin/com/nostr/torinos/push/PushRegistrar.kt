package com.nostr.torinos.push

import com.nostr.torinos.account.AccountSigner
import com.nostr.torinos.account.SignerException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class PushEnableResult {
    Registered,
    /** オンにした。FCM のトークンが届いたら登録する。 */
    Pending,
    /** この版・この端末では通知を使えない。 */
    Unavailable,
    TooManyDevices,
    /** 署名器が使えない。オンのまま、次のセッション開始で登録し直す。 */
    SignerUnavailable,
    /** 通信などの失敗。オンのまま、次のセッション開始で登録し直す。 */
    Failed,
}

/**
 * 通知の登録をまとめて行う（docs/push-notification-app-design.md 5.2）。操作は1つずつ順に行う。
 *
 * 新しい登録だけアクティブなアカウントの署名器で NIP-98 に署名する。トークンの差し替え・解除・種類の変更は
 * 登録済みのトークンで認証するので、使っていないアカウントの分も行える。
 */
class PushRegistrar(
    private val store: PushStateStore,
    private val api: PushApi,
    /** `android` / `ios`。通知を使えない版では null。 */
    private val platform: String?,
    private val currentToken: () -> String?,
    private val now: () -> Long,
    private val newDeviceId: () -> String,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    private val mutex = Mutex()
    private val _state = MutableStateFlow(PushState())

    /** 設定画面に出すための今の状態。最初の操作で保存値を読むまでは空。 */
    val state: StateFlow<PushState> = _state.asStateFlow()

    /** トークンが後から届いたときに登録に使う、アクティブなアカウントの署名器。 */
    private var session: Pair<AccountSigner, String>? = null

    val isAvailable: Boolean get() = platform != null

    suspend fun state(pubkey: String): PushAccountState = mutex.withLock { load().accounts[pubkey] ?: PushAccountState() }

    /** アカウントのセッションが始まった。必要なら登録し直し、解除し残しを片付ける。 */
    suspend fun onSessionStarted(signer: AccountSigner, locale: String) = mutex.withLock {
        session = signer to locale
        retryPendingLocked()
        val account = load().accounts[signer.pubkey] ?: return@withLock
        if (needsRegistration(account)) registerLocked(signer, locale)
    }

    fun onSessionEnded() {
        session = null
    }

    /** 設定で通知をオンにした。OS の通知の許可は呼び出し側で先に求めておく。 */
    suspend fun enable(signer: AccountSigner, locale: String): PushEnableResult = mutex.withLock {
        if (platform == null) return@withLock PushEnableResult.Unavailable
        session = signer to locale
        update(signer.pubkey) { it.copy(enabled = true, deviceId = it.deviceId ?: newDeviceId()) }
        if (currentToken() == null) return@withLock PushEnableResult.Pending
        registerLocked(signer, locale)
    }

    /** 設定で通知をオフにした。端末 ID と種類のスイッチは次にオンにしたときのために残す。 */
    suspend fun disable(pubkey: String) = mutex.withLock {
        val account = load().accounts[pubkey] ?: return@withLock
        update(pubkey) { it.copy(enabled = false, registeredToken = null, registeredAtMillis = 0) }
        unregisterLocked(account)
    }

    /** ログアウト・アカウントの削除。このアカウントの記録を消す。 */
    suspend fun onAccountRemoved(pubkey: String) = mutex.withLock {
        val state = load()
        val account = state.accounts[pubkey] ?: return@withLock
        save(state.copy(accounts = state.accounts - pubkey))
        unregisterLocked(account)
    }

    suspend fun setPrefs(pubkey: String, prefs: PushPrefs) = mutex.withLock {
        val account = update(pubkey) { it.copy(prefs = prefs) }
        val deviceId = account.deviceId
        val token = account.registeredToken
        if (!account.enabled || deviceId == null || token == null) return@withLock
        when (api.updatePrefs(deviceId, token, prefs)) {
            PushApiResult.Ok -> Unit
            PushApiResult.NotFound -> update(pubkey) { it.copy(registeredToken = null, registeredAtMillis = 0) }
            // 送れなかったら、次のセッション開始で登録し直す（登録の本文にスイッチが入る）。
            else -> update(pubkey) { it.copy(registeredAtMillis = 0) }
        }
    }

    /** FCM のトークンが分かった・変わった。起動のたびに呼んでよい。 */
    suspend fun onToken(token: String) = mutex.withLock {
        for ((pubkey, account) in load().accounts) {
            val deviceId = account.deviceId ?: continue
            val old = account.registeredToken
            if (!account.enabled || old == null || old == token) continue
            when (api.updateToken(deviceId, old, token)) {
                PushApiResult.Ok -> update(pubkey) { it.copy(registeredToken = token) }
                PushApiResult.NotFound -> update(pubkey) { it.copy(registeredToken = null, registeredAtMillis = 0) }
                else -> Unit // 次の起動でもう一度
            }
        }
        retryPendingLocked()
        // オンにしたのにトークンを待っていたアクティブなアカウント。
        val (signer, locale) = session ?: return@withLock
        val active = load().accounts[signer.pubkey] ?: return@withLock
        if (needsRegistration(active)) registerLocked(signer, locale)
    }

    // ---------------------------------------------------------------- 内部

    private fun needsRegistration(account: PushAccountState): Boolean {
        if (!account.enabled || platform == null) return false
        val token = currentToken() ?: return false
        return account.registeredToken != token || now() - account.registeredAtMillis >= ReRegisterIntervalMillis
    }

    private suspend fun registerLocked(signer: AccountSigner, locale: String): PushEnableResult {
        val platform = platform ?: return PushEnableResult.Unavailable
        val token = currentToken() ?: return PushEnableResult.Pending
        val account = update(signer.pubkey) { it.copy(deviceId = it.deviceId ?: newDeviceId()) }
        val registration = PushRegistration(account.deviceId!!, platform, token, locale, account.prefs)
        var result = registerOnce(signer, registration)
        if (result == PushApiResult.Replay) {
            // 署名し直すと created_at が変わり、別のイベントになる。
            pause(ReplayRetryDelayMillis)
            result = registerOnce(signer, registration)
        }
        return when (result) {
            PushApiResult.Ok -> {
                update(signer.pubkey) { it.copy(registeredToken = token, registeredAtMillis = now()) }
                PushEnableResult.Registered
            }
            PushApiResult.TooManyDevices -> {
                update(signer.pubkey) { it.copy(enabled = false) }
                PushEnableResult.TooManyDevices
            }
            null -> PushEnableResult.SignerUnavailable
            else -> PushEnableResult.Failed
        }
    }

    /** 署名器が使えなければ null。 */
    private suspend fun registerOnce(signer: AccountSigner, registration: PushRegistration): PushApiResult? = try {
        api.register(signer, registration)
    } catch (e: SignerException) {
        null
    }

    private suspend fun unregisterLocked(account: PushAccountState) {
        val deviceId = account.deviceId ?: return
        val token = account.registeredToken ?: return
        when (api.unregister(deviceId, token)) {
            PushApiResult.Ok, PushApiResult.NotFound -> Unit
            else -> {
                val state = load()
                save(state.copy(pendingUnregisters = state.pendingUnregisters + PendingUnregister(deviceId, token, now())))
            }
        }
    }

    private suspend fun retryPendingLocked() {
        val pending = load().pendingUnregisters
        if (pending.isEmpty()) return
        val keep = pending.filter { item ->
            if (now() - item.addedAtMillis > PendingUnregisterTtlMillis) return@filter false
            when (api.unregister(item.deviceId, item.pushToken)) {
                PushApiResult.Ok, PushApiResult.NotFound -> false
                else -> true
            }
        }
        save(load().copy(pendingUnregisters = keep))
    }

    private suspend fun load(): PushState = store.load().also { _state.value = it }

    private suspend fun save(state: PushState) {
        store.save(state)
        _state.value = state
    }

    private suspend fun update(pubkey: String, change: (PushAccountState) -> PushAccountState): PushAccountState {
        val state = load()
        val next = change(state.accounts[pubkey] ?: PushAccountState())
        save(state.copy(accounts = state.accounts + (pubkey to next)))
        return next
    }

    private companion object {
        /** サーバーは90日使われていない端末を消す。NIP-46 に毎回承認を求めないよう、毎回の起動では送らない。 */
        const val ReRegisterIntervalMillis = 7L * 24 * 60 * 60 * 1000
        const val ReplayRetryDelayMillis = 1_100L
        const val PendingUnregisterTtlMillis = 30L * 24 * 60 * 60 * 1000
    }
}
