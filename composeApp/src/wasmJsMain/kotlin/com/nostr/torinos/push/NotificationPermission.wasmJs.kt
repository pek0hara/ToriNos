package com.nostr.torinos.push

import androidx.compose.runtime.Composable

private object NoNotificationPermission : NotificationPermission {
    override suspend fun isGranted() = false
    override suspend fun request() = false
    override fun openSystemSettings() = Unit
}

/** Web 版はプッシュ通知の対象外。 */
@Composable
actual fun rememberNotificationPermission(): NotificationPermission = NoNotificationPermission
