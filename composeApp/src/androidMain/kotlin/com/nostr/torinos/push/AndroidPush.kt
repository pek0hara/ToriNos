package com.nostr.torinos.push

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.nostr.torinos.util.logException

/** Android でのプッシュ通知の準備と受け取り（docs/push-notification-app-design.md 6章）。 */
object AndroidPush {
    private val channels = listOf(
        PushType.Mention to "メンション",
        PushType.Reply to "返信",
        PushType.Reaction to "リアクション",
        PushType.Repost to "リポスト",
    )

    fun channelId(type: PushType) = "push_${type.wire}"

    /** Application の作成時に呼ぶ。Firebase の設定ファイルがない版では何もしない。 */
    fun initialize(context: Context) {
        if (FirebaseApp.getApps(context).isEmpty()) return
        PushPlatform.setAvailable("android")
        createChannels(context)
        FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
            if (task.isSuccessful) {
                task.result?.let(PushPlatform::updateToken)
            } else {
                task.exception?.let { logException("AndroidPush", it, "Failed to get FCM token") }
            }
        }
    }

    private fun createChannels(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannels(
            channels.map { (type, name) -> NotificationChannel(channelId(type), name, NotificationManager.IMPORTANCE_DEFAULT) },
        )
    }

    /**
     * 通知をタップして開いた Intent から、通知の `data` を預ける。預けたら extras から消す
     * （履歴から開き直したときに同じ通知をもう一度開かないため）。
     */
    fun receiveTap(intent: Intent?, nowMillis: Long): Boolean {
        val extras = intent?.extras ?: return false
        if (extras.getString("eventId") == null) return false
        val data = PushDataKeys.mapNotNull { key -> extras.getString(key)?.let { key to it } }.toMap()
        PushDataKeys.forEach(intent::removeExtra)
        return pendingPushOpens.offer(data, nowMillis)
    }

    /** アプリが前面にあるときに届いた通知を、自分で出す（背面では OS が出す）。 */
    internal fun showForeground(context: Context, message: RemoteMessage) {
        val notification = message.notification ?: return
        val type = PushType.fromWire(message.data["type"]) ?: return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
        launch.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        launch.putExtras(Bundle().apply { message.data.forEach { (k, v) -> if (k in PushDataKeys) putString(k, v) } })
        val eventId = message.data["eventId"].orEmpty()
        val tap = PendingIntent.getActivity(
            context,
            eventId.hashCode(),
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        @Suppress("DEPRECATION")
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            android.app.Notification.Builder(context, channelId(type))
        } else {
            android.app.Notification.Builder(context)
        }
        val built = builder
            .setSmallIcon(com.nostr.torinos.shared.R.drawable.ic_stat_notification)
            .setContentTitle(notification.title)
            .setContentText(notification.body)
            .setContentIntent(tap)
            .setAutoCancel(true)
            .build()
        // 同じイベントの通知は1つにまとめる（サーバーの collapse_key と同じ考え）。
        manager.notify(eventId, 0, built)
    }

    private val PushDataKeys = listOf("type", "eventId", "author", "target", "relay")
}

class ToriNosMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        PushPlatform.updateToken(token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        AndroidPush.showForeground(applicationContext, message)
    }
}
