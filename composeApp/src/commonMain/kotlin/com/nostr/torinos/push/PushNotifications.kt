package com.nostr.torinos.push

import com.nostr.torinos.account.AccountSessionState
import com.nostr.torinos.account.AccountSessions
import com.nostr.torinos.util.logException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.time.Clock
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * 各 OS から通知の準備ができたことを知らせてもらう入口（docs/push-notification-app-design.md 6・7章）。
 * Android は Application の作成時、iOS は AppDelegate の起動時に、画面より先に [setAvailable] を呼ぶ。
 */
object PushPlatform {
    private val _name = MutableStateFlow<String?>(null)
    private val _token = MutableStateFlow<String?>(null)

    /** `android` / `ios`。Firebase の設定ファイルがない版では null のまま。 */
    val name: StateFlow<String?> = _name.asStateFlow()
    val token: StateFlow<String?> = _token.asStateFlow()

    fun setAvailable(platformName: String) {
        _name.value = platformName
    }

    /** FCM のトークンが分かった・変わった。 */
    fun updateToken(token: String) {
        if (_token.value == token) return
        _token.value = token
        PushNotifications.onToken(token)
    }
}

/** 通知の登録をアプリ全体で1つだけ持つ。 */
object PushNotifications {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var started = false

    /** サーバーの URL と OS の準備がそろっているときだけ通知を使える。 */
    val platform: String? get() = PushPlatform.name.value.takeIf { PushServerConfig.baseUrl.isNotBlank() }

    @OptIn(ExperimentalUuidApi::class)
    val registrar: PushRegistrar by lazy {
        PushRegistrar(
            store = LocalPushStateStore,
            api = KtorPushApi(PushServerConfig.baseUrl),
            platform = platform,
            currentToken = { PushPlatform.token.value },
            now = { Clock.System.now().toEpochMilliseconds() },
            newDeviceId = { Uuid.random().toString() },
        )
    }

    /** 端末の言語。サーバーが通知の文の言語を選ぶのに使う。 */
    fun locale(): String = androidx.compose.ui.text.intl.Locale.current.toLanguageTag()

    /** アプリの起動時に一度だけ呼ぶ。アカウントのセッションの始まり・終わりと、ログアウト・削除を見張る。 */
    fun start() {
        if (started) return
        started = true
        val manager = AccountSessions.manager
        scope.launch {
            manager.state
                .map { (it as? AccountSessionState.Active)?.session }
                .distinctUntilChanged { a, b -> a?.sessionId == b?.sessionId }
                .collect { session ->
                    if (session != null) {
                        guarded("session start") { registrar.onSessionStarted(session.signer, locale()) }
                    } else {
                        registrar.onSessionEnded()
                    }
                }
        }
        scope.launch {
            manager.removedAccounts.collect { pubkey -> guarded("account removed") { registrar.onAccountRemoved(pubkey) } }
        }
    }

    internal fun onToken(token: String) {
        scope.launch { guarded("token") { registrar.onToken(token) } }
    }

    private suspend fun guarded(what: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            logException("PushNotifications", e, "Failed: $what")
        }
    }
}
