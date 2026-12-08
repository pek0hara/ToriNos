package com.nostr.torinos.push

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class PushType(val wire: String) {
    Mention("mention"),
    Reply("reply"),
    Reaction("reaction"),
    Repost("repost"),
    ;

    companion object {
        fun fromWire(value: String?): PushType? = entries.firstOrNull { it.wire == value }
    }
}

/** 通知をタップしたときの、開く先を決めるのに要る値だけ。 */
data class PushOpenRequest(
    val type: PushType,
    val eventId: String,
    val target: String,
    /** 宛先のアカウントへ切り替えるために預け直したもの。切り替えに失敗していたら、もう切り替えない。 */
    val afterSwitch: Boolean = false,
)

sealed interface PushDestination {
    data class Thread(val eventId: String) : PushDestination
    data object Notifications : PushDestination
    /** 使っていないアカウント宛て。切り替えてから [then] を開く。 */
    data class SwitchAccount(val pubkey: String, val then: PushDestination) : PushDestination
    /** ログアウト済みのアカウント宛てなど。何もしない。 */
    data object Ignore : PushDestination
}

private val Hex64 = Regex("^[0-9a-f]{64}$")

/**
 * OS から渡された通知のタップを預け、ログインの後に取り出す（`pendingInvites` と同じ形。
 * docs/push-notification-app-design.md 5.3）。
 */
class PendingPushOpen {
    private data class Held(val request: PushOpenRequest, val receivedAtMillis: Long)

    private val held = MutableStateFlow<Held?>(null)
    val hasPending: StateFlow<Boolean> get() = _hasPending.asStateFlow()
    private val _hasPending = MutableStateFlow(false)

    /** 通知の `data` を預かる。ToriNos の通知の形でなければ預からずに false。 */
    fun offer(data: Map<String, String>, nowMillis: Long): Boolean {
        val type = PushType.fromWire(data["type"]) ?: return false
        val eventId = data["eventId"]?.takeIf { Hex64.matches(it) } ?: return false
        val target = data["target"]?.takeIf { Hex64.matches(it) } ?: return false
        held.value = Held(PushOpenRequest(type, eventId, target), nowMillis)
        _hasPending.value = true
        return true
    }

    /** 宛先のアカウントへ切り替える前に預け直す。切り替え後の画面が取り出して開く。 */
    fun putBackForSwitch(request: PushOpenRequest, nowMillis: Long) {
        held.value = Held(request.copy(afterSwitch = true), nowMillis)
        _hasPending.value = true
    }

    /**
     * 期限内なら取り出して預かりを消す。切り替え待ちのものは、宛先のアカウントの画面（[activePubkey]）にだけ渡す。
     * 切り替え前の画面が先に取り出して捨てないようにするため。
     */
    fun take(nowMillis: Long, activePubkey: String? = null): PushOpenRequest? {
        val current = held.value ?: return null
        if (current.request.afterSwitch && activePubkey != null && current.request.target != activePubkey) return null
        held.value = null
        _hasPending.value = false
        return current.request.takeIf { nowMillis - current.receivedAtMillis <= TtlMillis }
    }

    private companion object {
        const val TtlMillis = 10L * 60 * 1000
    }
}

val pendingPushOpens = PendingPushOpen()

/**
 * 開く先を決める。メンション・返信はスレッドを、リアクション・リポストは通知タブを開く
 * （`eventId` はリアクションのイベントで、対象の投稿は通知タブが解決するため）。
 */
fun pushOpenDestination(request: PushOpenRequest, activePubkey: String?, savedPubkeys: Set<String>): PushDestination {
    val screen = when (request.type) {
        PushType.Mention, PushType.Reply -> PushDestination.Thread(request.eventId)
        PushType.Reaction, PushType.Repost -> PushDestination.Notifications
    }
    return when (request.target) {
        activePubkey -> screen
        in savedPubkeys -> if (request.afterSwitch) PushDestination.Ignore else PushDestination.SwitchAccount(request.target, screen)
        else -> PushDestination.Ignore
    }
}
