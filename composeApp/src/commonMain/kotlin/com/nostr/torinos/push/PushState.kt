package com.nostr.torinos.push

import com.nostr.torinos.network.LocalSettingsStorage
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 通知の種類ごとのスイッチ。サーバーの `notifications` と同じ名前（docs/push-notification-app-design.md 5.1）。 */
@Serializable
data class PushPrefs(
    val mentions: Boolean = true,
    val replies: Boolean = true,
    val reactions: Boolean = true,
    val reposts: Boolean = true,
)

/** アカウント（pubkey）ごとの、この端末での通知の登録状態。秘密の値は持たない。 */
@Serializable
data class PushAccountState(
    /** 利用者がこのアカウントで通知をオンにしたか。 */
    val enabled: Boolean = false,
    /** このインストール×このアカウントの ID。最初にオンにしたときに作り、オフにしても使い続ける。 */
    val deviceId: String? = null,
    val prefs: PushPrefs = PushPrefs(),
    /** サーバーに登録済みの FCM トークン。未登録なら null。 */
    val registeredToken: String? = null,
    /** 最後に登録（POST）が成功した時刻。0 なら次のセッション開始で登録し直す。 */
    val registeredAtMillis: Long = 0,
)

/** ログアウトやオフにした後、まだサーバーから消せていない登録。トークンで解除する。 */
@Serializable
data class PendingUnregister(val deviceId: String, val pushToken: String, val addedAtMillis: Long)

@Serializable
data class PushState(
    val accounts: Map<String, PushAccountState> = emptyMap(),
    val pendingUnregisters: List<PendingUnregister> = emptyList(),
) {
    fun encode(): String = json.encodeToString(serializer(), this)

    companion object {
        private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

        /** 読めない値は空として扱う（壊れた保存値で通知の設定画面を開けなくしない）。 */
        fun decode(text: String?): PushState =
            text?.let { runCatching { json.decodeFromString(serializer(), it) }.getOrNull() } ?: PushState()
    }
}

interface PushStateStore {
    suspend fun load(): PushState
    suspend fun save(state: PushState)
}

/** 端末単位の設定として保存する。アカウントの切り替えやログアウトでは消さない。 */
object LocalPushStateStore : PushStateStore {
    private const val Key = "push_registrations_v1"

    override suspend fun load(): PushState = PushState.decode(LocalSettingsStorage.getString(Key))

    override suspend fun save(state: PushState) = LocalSettingsStorage.putString(Key, state.encode())
}
