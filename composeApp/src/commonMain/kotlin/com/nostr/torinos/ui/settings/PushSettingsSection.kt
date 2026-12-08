package com.nostr.torinos.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nostr.torinos.account.AccountSession
import com.nostr.torinos.push.PushAccountState
import com.nostr.torinos.push.PushEnableResult
import com.nostr.torinos.push.PushNotifications
import com.nostr.torinos.push.PushPrefs
import com.nostr.torinos.push.rememberNotificationPermission
import kotlinx.coroutines.launch

/** アクティブなアカウントのプッシュ通知（docs/push-notification-app-design.md 8章）。 */
@Composable
internal fun PushSettingsSection(session: AccountSession) {
    Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
        Text(
            text = "プッシュ通知",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(bottom = 4.dp),
        )
        if (PushNotifications.platform == null) {
            Note("この版では通知を使えません")
            return@Column
        }
        PushSettingsContent(session)
    }
}

@Composable
private fun PushSettingsContent(session: AccountSession) {
    val registrar = PushNotifications.registrar
    val scope = rememberCoroutineScope()
    val permission = rememberNotificationPermission()
    val state by registrar.state.collectAsState()
    val account = state.accounts[session.pubkey] ?: PushAccountState()
    var permissionGranted by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var showIntro by remember { mutableStateOf(false) }

    LaunchedEffect(session.pubkey) {
        registrar.state(session.pubkey) // 保存値を読んで state に流す
        permissionGranted = permission.isGranted()
    }

    fun turnOn() {
        scope.launch {
            busy = true
            message = null
            try {
                if (!permission.request()) {
                    permissionGranted = false
                    message = "端末の設定で通知が許可されていません"
                    return@launch
                }
                permissionGranted = true
                message = when (registrar.enable(session.signer, PushNotifications.locale())) {
                    PushEnableResult.Registered, PushEnableResult.Pending -> null
                    PushEnableResult.Unavailable -> "この版では通知を使えません"
                    PushEnableResult.TooManyDevices -> "このアカウントで通知を受ける端末が多すぎます"
                    PushEnableResult.SignerUnavailable -> "署名できなかったため、次回の起動で登録し直します"
                    PushEnableResult.Failed -> "登録できなかったため、次回の起動で登録し直します"
                }
            } finally {
                busy = false
            }
        }
    }

    SwitchRow(
        label = "このアカウントの通知を受ける",
        checked = account.enabled,
        enabled = !busy,
        onChange = { on ->
            if (!on) {
                message = null
                scope.launch { registrar.disable(session.pubkey) }
            } else if (account.deviceId == null) {
                showIntro = true
            } else {
                turnOn()
            }
        },
    )
    if (account.enabled) {
        val prefs = account.prefs
        fun set(next: PushPrefs) {
            scope.launch { registrar.setPrefs(session.pubkey, next) }
        }
        SwitchRow("メンション", prefs.mentions, !busy) { set(prefs.copy(mentions = it)) }
        SwitchRow("返信", prefs.replies, !busy) { set(prefs.copy(replies = it)) }
        SwitchRow("リアクション", prefs.reactions, !busy) { set(prefs.copy(reactions = it)) }
        SwitchRow("リポスト", prefs.reposts, !busy) { set(prefs.copy(reposts = it)) }
        if (!permissionGranted) {
            Note("端末の設定で通知が許可されていません")
            TextButton(onClick = permission::openSystemSettings) { Text("端末の設定を開く") }
        }
    }
    message?.let { Note(it) }

    if (showIntro) {
        AlertDialog(
            onDismissRequest = { showIntro = false },
            title = { Text("プッシュ通知") },
            text = {
                Text(
                    "通知のために、ToriNos の通知サーバーとリレー（やぶみ・kojira・wirednet）にこのアカウントの公開鍵を伝えます。" +
                        "通知に投稿の本文や名前は入りません。設定からいつでも止められます。",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showIntro = false
                    turnOn()
                }) { Text("オンにする") }
            },
            dismissButton = { TextButton(onClick = { showIntro = false }) { Text("やめる") } },
        )
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun Note(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = 4.dp),
    )
}
