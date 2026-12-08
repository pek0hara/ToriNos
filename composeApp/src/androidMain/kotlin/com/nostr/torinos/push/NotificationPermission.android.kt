package com.nostr.torinos.push

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CompletableDeferred

private class AndroidNotificationPermission(
    private val context: Context,
    private val launch: (CompletableDeferred<Boolean>) -> Unit,
) : NotificationPermission {
    override suspend fun isGranted(): Boolean {
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        if (manager?.areNotificationsEnabled() == false) return false
        // Android 12 以前は実行時の許可がない。
        if (Build.VERSION.SDK_INT < 33) return true
        return context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }

    override suspend fun request(): Boolean {
        if (isGranted()) return true
        if (Build.VERSION.SDK_INT < 33) return false // アプリの通知が OS の設定で切られている
        val result = CompletableDeferred<Boolean>()
        launch(result)
        return result.await() && isGranted()
    }

    override fun openSystemSettings() {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }
}

@Composable
actual fun rememberNotificationPermission(): NotificationPermission {
    val context = LocalContext.current
    val pending = remember { arrayOfNulls<CompletableDeferred<Boolean>>(1) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        pending[0]?.complete(granted)
        pending[0] = null
    }
    return remember(context, launcher) {
        AndroidNotificationPermission(context) { deferred ->
            pending[0] = deferred
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}
