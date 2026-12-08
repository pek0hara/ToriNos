package com.nostr.torinos.push

/**
 * 通知のタップ（AppDelegate の didReceive から）。data を預け、ログインの後に開く
 * （docs/push-notification-app-design.md 5.3）。
 */
fun handlePushOpened(data: Map<String, String>) {
    pendingPushOpens.offer(data, kotlin.time.Clock.System.now().toEpochMilliseconds())
}
