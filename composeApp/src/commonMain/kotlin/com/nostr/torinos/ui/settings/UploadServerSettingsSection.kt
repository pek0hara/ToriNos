package com.nostr.torinos.ui.settings

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.nostr.torinos.account.AccountSession
import com.nostr.torinos.network.BLOSSOM_BAND_UPLOAD_SERVER
import com.nostr.torinos.network.BUILTIN_UPLOAD_SERVERS
import com.nostr.torinos.network.HttpMediaUploadTransport
import com.nostr.torinos.network.NOSTR_BUILD_UPLOAD_SERVER
import com.nostr.torinos.network.UploadServer
import com.nostr.torinos.network.UploadServerConfig
import com.nostr.torinos.network.UploadServerDetection
import com.nostr.torinos.network.UploadServerRepository
import com.nostr.torinos.network.UploadServerType
import com.nostr.torinos.network.YABUME_UPLOAD_SERVER
import com.nostr.torinos.network.normalizeUploadServerUrl
import com.nostr.torinos.network.signsSilently
import com.nostr.torinos.network.mirrorAvailable
import com.nostr.torinos.network.uploadPlan
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

private val uploadSettingsScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

/**
 * 画像のアップロード先。メイン・予備・ミラーを選び、Blossom / NIP-96 のサーバーを足す。
 * 一覧は kind:10063 / 10096 として公開し、ほかのクライアントと共有する。ログイン中だけ出す。
 */
@Composable
internal fun UploadServerSettingsSection(session: AccountSession) {
    val repository = UploadServerRepository.shared
    val pubkey = session.pubkey
    val configFlow by produceState<StateFlow<UploadServerConfig>>(MutableStateFlow(UploadServerConfig()), pubkey) {
        value = repository.observe(pubkey)
    }
    val config by configFlow.collectAsState()
    var busy by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var input by remember { mutableStateOf("") }

    LaunchedEffect(pubkey) {
        refreshing = true
        try {
            repository.refresh(pubkey)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            error = "一覧を読み込めませんでした: ${e.message}"
        } finally {
            refreshing = false
        }
    }

    fun run(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        // 画面を離れても、公開と端末への保存は最後まで続ける（途中で止めると、選んだのに残らない）。
        uploadSettingsScope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = e.message ?: "変更できませんでした"
            } finally {
                busy = false
            }
        }
    }

    val available = config.available
    val plan = uploadPlan(available, config.preferences)
    val main = plan.first()
    val backup = plan.getOrNull(1)
    val enoughBlossom = mirrorAvailable(config.blossom, main)
    val canMirror = session.signer.signsSilently && enoughBlossom

    Column(modifier = Modifier.fillMaxWidth().padding(16.dp).animateContentSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "アップロード先",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            if (refreshing || busy) CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
        }
        Text(
            "画像を送る先です。メインで失敗したときだけ予備に送ります",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp, bottom = 8.dp),
        )

        Text("メイン", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 4.dp))
        available.forEach { server ->
            UploadServerRow(
                server = server,
                selected = server == main,
                enabled = !busy,
                onSelect = { run { repository.setMain(session.signer, server) } },
                // 最初から用意したものは、一覧（kind:10063 / 10096）に入っているときだけ消せる（消しても候補には残る）。
                onRemove = if (server in BUILTIN_UPLOAD_SERVERS && server.url !in config.blossom + config.nip96) null else {
                    { run { repository.removeServer(session.signer, server) } }
                },
            )
        }

        BackupSelector(
            options = available.filter { it != main },
            selected = backup,
            enabled = !busy,
            onSelect = { server -> run { repository.setBackup(pubkey, server) } },
        )

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        ) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it; error = null },
                singleLine = true,
                // 枠が狭いので、ラベルは短くして1行に収め、URL の形は入力を始めてから見せる。
                label = { Text("サーバーを追加", maxLines = 1) },
                placeholder = { Text("https://…", maxLines = 1) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = {}),
                modifier = Modifier.weight(1f),
            )
            FilledTonalButton(
                enabled = !busy && input.isNotBlank(),
                onClick = {
                    val url = normalizeUploadServerUrl(input)
                    if (url == null) {
                        error = "https:// で始まるサーバーの URL を入れてください"
                        return@FilledTonalButton
                    }
                    run {
                        when (val found = HttpMediaUploadTransport.detect(url)) {
                            is UploadServerDetection.Found -> {
                                val server = UploadServer(url, found.type)
                                if (server !in available) repository.addServer(session.signer, server)
                                input = ""
                            }
                            UploadServerDetection.NotUploadServer -> error("アップロード先として確認できませんでした")
                            // Web では、CORS のヘッダーを付けないサーバーを確かめられない。送ることもできないので足さない。
                            UploadServerDetection.Unreachable ->
                                error("${url.substringAfter("://")} に接続できませんでした。Web 版からは使えないサーバーもあります")
                        }
                    }
                },
                modifier = Modifier.padding(start = 8.dp),
            ) { Text("追加") }
        }
        Text(
            "Blossom と NIP-96 のどちらかは自動で見分けます",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("ほかの Blossom サーバーにもコピーする", style = MaterialTheme.typography.bodyMedium)
                Text(
                    when {
                        !session.signer.signsSilently -> "署名の確認が増えるため、外部の署名器では使えません"
                        !enoughBlossom -> "追加した Blossom のサーバーが、メインのほかにあるときに使えます"
                        else -> "サーバーが消えても、コピー先から画像を読めるようにします"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = config.preferences.mirror && canMirror,
                enabled = canMirror && !busy,
                onCheckedChange = { checked -> run { repository.setMirror(pubkey, checked) } },
            )
        }

        error?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

private fun UploadServer.label(): String = when (this) {
    NOSTR_BUILD_UPLOAD_SERVER -> "nostr.build"
    YABUME_UPLOAD_SERVER -> "やぶみ（yabu.me）"
    BLOSSOM_BAND_UPLOAD_SERVER -> "blossom.band"
    else -> host
}

private fun UploadServer.typeLabel(): String = when (type) {
    UploadServerType.Blossom -> "Blossom"
    UploadServerType.Nip96 -> "NIP-96"
}

@Composable
private fun UploadServerRow(
    server: UploadServer,
    selected: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
    onRemove: (() -> Unit)?,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, role = Role.RadioButton, onClick = onSelect),
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled, modifier = Modifier.padding(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(server.label(), style = MaterialTheme.typography.bodyMedium)
            Text(
                if (server == NOSTR_BUILD_UPLOAD_SERVER) "${server.typeLabel()}・既定" else server.typeLabel(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (onRemove != null) {
            IconButton(onClick = onRemove, enabled = enabled) {
                Icon(Icons.Outlined.Delete, contentDescription = "${server.label()}を削除")
            }
        }
    }
}

@Composable
private fun BackupSelector(
    options: List<UploadServer>,
    selected: UploadServer?,
    enabled: Boolean,
    onSelect: (UploadServer?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
    ) {
        Text("予備", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Box {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clickable(enabled = enabled) { expanded = true }
                    .padding(vertical = 8.dp, horizontal = 4.dp),
            ) {
                Text(selected?.label() ?: "なし", style = MaterialTheme.typography.bodyMedium)
                Icon(Icons.Filled.ArrowDropDown, contentDescription = "予備を選ぶ")
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                DropdownMenuItem(text = { Text("なし") }, onClick = { expanded = false; onSelect(null) })
                options.forEach { server ->
                    DropdownMenuItem(
                        text = { Text("${server.label()}（${server.typeLabel()}）") },
                        onClick = { expanded = false; onSelect(server) },
                    )
                }
            }
        }
    }
}
