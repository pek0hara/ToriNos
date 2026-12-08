package com.nostr.torinos.push

import androidx.compose.runtime.Composable

/** OS の通知の許可。設定で通知をオンにしたときに求める（起動時には求めない）。 */
interface NotificationPermission {
    /** 許可されているか。 */
    suspend fun isGranted(): Boolean

    /** 許可を求める。すでに許可・拒否が決まっていればダイアログは出ずに結果だけ返る。 */
    suspend fun request(): Boolean

    /** 拒否された後に、OS の設定画面のこのアプリの通知の欄を開く。 */
    fun openSystemSettings()
}

@Composable
expect fun rememberNotificationPermission(): NotificationPermission
