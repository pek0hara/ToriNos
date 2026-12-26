package com.nostr.torinos.ui.settings

import com.nostr.torinos.ui.components.dismissKeyboardOnListTouch
import com.nostr.torinos.model.TimelineReplyKind
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import com.nostr.torinos.model.NostrProfile
import com.nostr.torinos.ui.components.ProfileNameText
import com.nostr.torinos.ui.profile.AvatarCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.nostr.torinos.network.DisplayPreferencesStore
import com.nostr.torinos.ui.components.AppTopBar
import com.nostr.torinos.ui.theme.AppFontScale
import com.nostr.torinos.ui.theme.LocalAppFontScale
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nostr.torinos.crypto.hexToNpub
import com.nostr.torinos.crypto.StoredAccount
import com.nostr.torinos.ui.profile.ProfileDetailField
import com.nostr.torinos.ui.setup.privateKeyStorageLocation
import com.nostr.torinos.ui.setup.storedAccountDeletionMessage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    ownPubkey: String?,
    page: SettingsPage? = null,
    onOpenPage: (SettingsPage) -> Unit = {},
    onBack: () -> Unit = {},
    onAccountChanged: (String?) -> Unit = {},
    onAddAccountClick: () -> Unit = {},
    onMuteListClick: () -> Unit = {},
    onNgWordClick: () -> Unit = {},
    onCustomEmojiClick: () -> Unit = {},
    onRelaySettingsClick: () -> Unit = {},
) {
    val accountViewModel = if (ownPubkey != null) {
        viewModel(key = "settings-account") { SettingsViewModel() }
    } else {
        null
    }
    val state by accountViewModel?.state?.collectAsState()
        ?: remember { mutableStateOf(SettingsState()) }
    var nsec by remember { mutableStateOf<String?>(null) }
    var showLogoutDialog by remember { mutableStateOf(false) }
    var showDeleteAccountDialog by remember { mutableStateOf(false) }
    var pendingDeleteStoredAccount by remember { mutableStateOf<StoredAccount?>(null) }
    val npub = remember(ownPubkey) {
        ownPubkey?.let { pubkey -> runCatching { hexToNpub(pubkey) }.getOrDefault(pubkey) }
    }
    val clipboard = LocalClipboard.current
    var nsecClipboardCopied by remember { mutableStateOf(false) }
    val showImagePreviews by DisplayPreferencesStore.showImagePreviews.collectAsState()
    val showXPreviews by DisplayPreferencesStore.showXPreviews.collectAsState()
    val useFooterComposer by DisplayPreferencesStore.useFooterComposer.collectAsState()
    val fontScale by DisplayPreferencesStore.fontScale.collectAsState()
    val footerConfig by DisplayPreferencesStore.footerConfig.collectAsState()
    val showFooterBar by DisplayPreferencesStore.showFooterBar.collectAsState()
    val timelineReplyKind by DisplayPreferencesStore.timelineReplyKind.collectAsState()
    // プロフィールの詳細は署名できるアカウントのときだけ出す。
    val hasAccountSession = com.nostr.torinos.account.LocalAccountSession.current != null
    val uploadSession = com.nostr.torinos.account.LocalAccountSession.current

    LaunchedEffect(accountViewModel) {
        accountViewModel?.secretKeyEvent?.collect { nsec = it }
    }

    LaunchedEffect(accountViewModel) {
        accountViewModel?.secretKeyClipboardEvent?.collect { key ->
            clipboard.setSensitiveText(key)
            nsecClipboardCopied = true
        }
    }

    LaunchedEffect(nsecClipboardCopied) {
        if (nsecClipboardCopied) {
            delay(2000)
            nsecClipboardCopied = false
        }
    }

    LaunchedEffect(accountViewModel, ownPubkey) {
        accountViewModel?.refreshAccounts()
    }

    LaunchedEffect(state.isSecretKeyVisible) {
        if (!state.isSecretKeyVisible) nsec = null
    }

    val isSignedIn = npub != null && accountViewModel != null
    val canPush = uploadSession != null && !com.nostr.torinos.crypto.isWebPlatform
    val menuEntries = remember(isSignedIn, hasAccountSession, canPush) {
        settingsMenuEntries(
            isSignedIn = isSignedIn,
            canSign = ownPubkey != null && hasAccountSession,
            canPush = canPush,
        )
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            AppTopBar(
                title = { Text(page?.title ?: "設定") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "戻る",
                        )
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .dismissKeyboardOnListTouch(),
        ) {
            when (page) {
                null -> {
                    val account = accountViewModel
                    if (ownPubkey != null && npub != null && account != null) {
                        item(key = "account-header") {
                            SettingsAccountHeader(
                                pubkey = ownPubkey,
                                npub = npub,
                                profile = state.profiles[ownPubkey],
                                otherAccountCount = state.accounts.count { it.pubkeyHex != ownPubkey },
                                onClick = { onOpenPage(SettingsPage.Account) },
                            )
                            HorizontalDivider()
                        }
                    }
                    menuEntries.forEach { entry ->
                        item(key = entry.title) {
                            if (entry.startsGroup) HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                            SettingsMenuRow(
                                entry = entry,
                                onClick = {
                                    when (val target = entry.target) {
                                        is SettingsMenuTarget.Page -> onOpenPage(target.page)
                                        SettingsMenuTarget.CustomEmoji -> onCustomEmojiClick()
                                        SettingsMenuTarget.Relays -> onRelaySettingsClick()
                                    }
                                },
                            )
                        }
                    }
                }
                SettingsPage.Display -> {
                    item {
                        DisplaySection(
                            showImagePreviews = showImagePreviews,
                            showXPreviews = showXPreviews,
                            onShowImagePreviewsChange = DisplayPreferencesStore::setShowImagePreviews,
                            onShowXPreviewsChange = DisplayPreferencesStore::setShowXPreviews,
                            fontScale = fontScale,
                            onFontScaleChange = DisplayPreferencesStore::setFontScale,
                        )
                        HorizontalDivider()
                    }
                    item {
                        ZapSettingsSection(ownPubkey = ownPubkey.takeIf { hasAccountSession })
                    }
                }
                SettingsPage.Navigation -> {
                    item {
                        FooterSettingsSection(
                            config = footerConfig,
                            onConfigChange = DisplayPreferencesStore::setFooterConfig,
                            showFooterBar = showFooterBar,
                            onShowFooterBarChange = DisplayPreferencesStore::setShowFooterBar,
                        )
                    }
                }
                SettingsPage.Posting -> {
                    item {
                        ComposeSettingsSection(
                            useFooterComposer = useFooterComposer,
                            onUseFooterComposerChange = DisplayPreferencesStore::setUseFooterComposer,
                            replyAsComment = timelineReplyKind == TimelineReplyKind.Comment,
                            onReplyAsCommentChange = { asComment ->
                                DisplayPreferencesStore.setTimelineReplyKind(
                                    if (asComment) TimelineReplyKind.Comment else TimelineReplyKind.Note,
                                )
                            },
                        )
                    }
                    if (hasAccountSession) {
                        item {
                            HorizontalDivider()
                            DefaultReactionSettingsSection()
                        }
                    }
                    if (uploadSession != null) {
                        item(key = "upload-servers-${uploadSession.pubkey}") {
                            HorizontalDivider()
                            UploadServerSettingsSection(session = uploadSession)
                        }
                    }
                }
                SettingsPage.Notifications -> {
                    if (canPush) {
                        item(key = "push-${uploadSession.pubkey}") {
                            PushSettingsSection(session = uploadSession)
                        }
                    }
                }
                SettingsPage.Chat -> {
                    if (ownPubkey != null && hasAccountSession) {
                        item {
                            ChatSettingsSection(ownPubkey = ownPubkey)
                        }
                    }
                }
                SettingsPage.Mute -> {
                    item {
                        FilterSection(
                            onMuteListClick = onMuteListClick,
                            onNgWordClick = onNgWordClick,
                        )
                    }
                }
                SettingsPage.Account -> {
                    val account = accountViewModel
                    if (ownPubkey != null && hasAccountSession) {
                        item {
                            ProfileDetailsSection(ownPubkey = ownPubkey)
                            HorizontalDivider()
                        }
                    }
                    if (npub != null && account != null) {
                        item {
                            AccountSwitcherSection(
                                accounts = state.accounts,
                                profiles = state.profiles,
                                activePubkey = ownPubkey,
                                isProcessing = state.isAccountActionProcessing,
                                onSwitch = { pubkey -> account.switchAccount(pubkey, onAccountChanged) },
                                onDeleteStoredAccount = {
                                    account.clearAccountActionError()
                                    pendingDeleteStoredAccount = it
                                },
                                onAddAccountClick = onAddAccountClick,
                            )
                            HorizontalDivider()
                        }
                        item {
                            KeySection(
                                signerMethod = com.nostr.torinos.account.LocalAccountSession.current?.signer?.method
                                    ?: com.nostr.torinos.account.SignerMethod.PrivateKey,
                                npub = npub,
                                nsec = nsec,
                                isSecretVisible = state.isSecretKeyVisible,
                                nsecClipboardCopied = nsecClipboardCopied,
                                error = state.keyError,
                                onShowSecret = account::showSecretKey,
                                onHideSecret = account::hideSecretKey,
                                onCopySecret = account::copySecretKey,
                            )
                            HorizontalDivider()
                        }
                        item {
                            AccountSection(
                                isProcessing = state.isAccountActionProcessing,
                                error = state.accountActionError,
                                onLogoutClick = {
                                    account.clearAccountActionError()
                                    showLogoutDialog = true
                                },
                                onDeleteAccountClick = {
                                    account.clearAccountActionError()
                                    showDeleteAccountDialog = true
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showLogoutDialog) {
        ConfirmAccountDialog(
            title = "ログアウト",
            text = "現在のアカウントだけをログアウトします。保存済みの秘密鍵は${privateKeyStorageLocation}に残ります。ほかにログイン中のアカウントがある場合は、そのアカウントへ切り替わります。",
            confirmText = "ログアウト",
            isProcessing = state.isAccountActionProcessing,
            onDismiss = { showLogoutDialog = false },
            onConfirm = {
                accountViewModel?.clearAccount {
                    showLogoutDialog = false
                    onAccountChanged(it)
                }
            },
        )
    }

    pendingDeleteStoredAccount?.let { storedAccount ->
        val shortNpub = storedAccount.npub.let {
            if (it.length > 24) it.take(14) + "..." + it.takeLast(8) else it
        }
        ConfirmAccountDialog(
            title = "保存済みアカウントを削除",
            text = storedAccountDeletionMessage(shortNpub),
            confirmText = "削除",
            isProcessing = state.isAccountActionProcessing,
            error = state.accountActionError,
            onDismiss = { pendingDeleteStoredAccount = null },
            destructive = true,
            onConfirm = {
                accountViewModel?.deleteStoredAccount(storedAccount.pubkeyHex) {
                    pendingDeleteStoredAccount = null
                }
            },
        )
    }

    if (showDeleteAccountDialog) {
        ConfirmAccountDialog(
            title = "アカウントを完全に削除",
            text = "プロフィールを削除済みの状態に更新してから、${privateKeyStorageLocation}に保存されている秘密鍵を削除します。この操作は取り消せません。Nostr上の投稿や、リレー・他のクライアントに保存されたデータが完全に消えることは保証されません。",
            confirmText = "削除する",
            isProcessing = state.isAccountActionProcessing,
            error = state.accountActionError,
            onDismiss = { showDeleteAccountDialog = false },
            destructive = true,
            onConfirm = {
                accountViewModel?.deleteAccount {
                    showDeleteAccountDialog = false
                    onAccountChanged(it)
                }
            },
        )
    }
}

@Composable
private fun AccountSwitcherSection(
    accounts: List<StoredAccount>,
    profiles: Map<String, NostrProfile>,
    activePubkey: String?,
    isProcessing: Boolean,
    onSwitch: (String) -> Unit,
    onDeleteStoredAccount: (StoredAccount) -> Unit,
    onAddAccountClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "アカウント",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
        )
        accounts.forEach { account ->
            val profile = profiles[account.pubkeyHex]
            val shortNpub = account.npub.let {
                if (it.length > 16) it.take(10) + "..." + it.takeLast(6) else it
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = !isProcessing && account.pubkeyHex != activePubkey) {
                        onSwitch(account.pubkeyHex)
                    }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AvatarCircle(
                    pubkey = account.pubkeyHex,
                    name = profile?.bestName,
                    pictureUrl = profile?.picture,
                    size = 36,
                )
                Column(modifier = Modifier.weight(1f)) {
                    ProfileNameText(
                        profile = profile,
                        fallback = account.pubkeyHex.take(8),
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                    Text(
                        text = shortNpub,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (account.isLoggedOut) {
                        Text(
                            text = "ログアウト済み・タップしてログイン",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.tertiary,
                        )
                    }
                }
                // 削除アイコンはチェックマークと同じ位置に出す(ログアウト済みの非アクティブ行のみ)。
                if (account.isLoggedOut && account.pubkeyHex != activePubkey) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "${profile?.bestName ?: shortNpub} の保存情報を削除",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .size(20.dp)
                            .clickable(enabled = !isProcessing) { onDeleteStoredAccount(account) },
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = null,
                        tint = if (account.pubkeyHex == activePubkey) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.surface
                        },
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
        OutlinedButton(
            onClick = onAddAccountClick,
            enabled = !isProcessing,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(
                Icons.Default.Add,
                contentDescription = null,
                modifier = Modifier.padding(end = 8.dp),
            )
            Text("アカウントを追加")
        }
    }
}

@Composable
private fun KeySection(
    signerMethod: com.nostr.torinos.account.SignerMethod,
    npub: String,
    nsec: String?,
    isSecretVisible: Boolean,
    nsecClipboardCopied: Boolean,
    error: String?,
    onShowSecret: () -> Unit,
    onHideSecret: () -> Unit,
    onCopySecret: () -> Unit,
) {
    val clipboard = LocalClipboard.current
    val coroutineScope = rememberCoroutineScope()
    var npubCopied by remember { mutableStateOf(false) }
    var nsecDirectCopied by remember { mutableStateOf(false) }
    val nsecCopied = nsecClipboardCopied || nsecDirectCopied

    LaunchedEffect(npubCopied) {
        if (npubCopied) {
            delay(2000)
            npubCopied = false
        }
    }
    LaunchedEffect(nsecDirectCopied) {
        if (nsecDirectCopied) {
            delay(2000)
            nsecDirectCopied = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "鍵",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
        )
        Text(
            text = "公開鍵",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SelectionContainer(modifier = Modifier.weight(1f)) {
                Text(
                    text = npub,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(
                onClick = {
                    coroutineScope.launch {
                        clipboard.setPlainText(npub)
                        npubCopied = true
                    }
                },
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    imageVector = if (npubCopied) Icons.Default.Check else Icons.Default.ContentCopy,
                    contentDescription = "コピー",
                    modifier = Modifier.size(18.dp),
                    tint = if (npubCopied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        signerMethodDescription(signerMethod)?.let { description ->
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // 拡張機能・リモート署名のアカウントは、このアプリに秘密鍵がない。
        if (signerMethod == com.nostr.torinos.account.SignerMethod.PrivateKey ||
            signerMethod == com.nostr.torinos.account.SignerMethod.Passkey
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "秘密鍵",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                TextButton(
                    onClick = if (isSecretVisible) onHideSecret else onShowSecret,
                ) {
                    Text(if (isSecretVisible) "隠す" else "表示")
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (isSecretVisible && nsec != null) {
                    SelectionContainer(modifier = Modifier.weight(1f)) {
                        Text(
                            text = nsec,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                } else {
                    Text(
                        text = "●".repeat(24),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        // 伏せ字は文字数に意味がないので、文字を大きくしても折り返さず1行で切る。
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Clip,
                        softWrap = false,
                        modifier = Modifier.weight(1f),
                    )
                }
                IconButton(
                    onClick = {
                        if (isSecretVisible && nsec != null) {
                            coroutineScope.launch {
                                clipboard.setSensitiveText(nsec)
                                nsecDirectCopied = true
                            }
                        } else {
                            onCopySecret()
                        }
                    },
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        imageVector = if (nsecCopied) Icons.Default.Check else Icons.Default.ContentCopy,
                        contentDescription = "コピー",
                        modifier = Modifier.size(18.dp),
                        tint = if (nsecCopied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    )
                }
            }
        }

        if (error != null) {
            Text(
                text = error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun AccountSection(
    isProcessing: Boolean,
    error: String?,
    onLogoutClick: () -> Unit,
    onDeleteAccountClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "アカウントの操作",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
        )
        Text(
            text = "現在のアカウントの秘密鍵を管理します。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (error != null) {
            Text(
                text = error,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        OutlinedButton(
            onClick = onLogoutClick,
            enabled = !isProcessing,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (isProcessing) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .padding(end = 8.dp)
                        .size(18.dp),
                    strokeWidth = 2.dp,
                )
            } else {
                Icon(
                    Icons.AutoMirrored.Filled.ExitToApp,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 8.dp),
                )
            }
            Text("ログアウト")
        }
        OutlinedButton(
            onClick = onDeleteAccountClick,
            enabled = !isProcessing,
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = MaterialTheme.colorScheme.error,
            ),
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (isProcessing) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .padding(end = 8.dp)
                        .size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.error,
                )
            } else {
                Icon(
                    Icons.Default.Delete,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 8.dp),
                )
            }
            Text("アカウント削除")
        }
    }
}

@Composable
private fun ConfirmAccountDialog(
    title: String,
    text: String,
    confirmText: String,
    isProcessing: Boolean,
    error: String? = null,
    destructive: Boolean = false,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!isProcessing) onDismiss() },
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(text)
                if (error != null) {
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = !isProcessing,
                colors = if (destructive) {
                    ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                } else {
                    ButtonDefaults.textButtonColors()
                },
            ) {
                if (isProcessing) {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .padding(end = 8.dp)
                            .size(16.dp),
                        strokeWidth = 2.dp,
                    )
                }
                Text(confirmText)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isProcessing,
            ) {
                Text("キャンセル")
            }
        },
    )
}

@Composable
private fun DisplaySection(
    showImagePreviews: Boolean,
    showXPreviews: Boolean,
    onShowImagePreviewsChange: (Boolean) -> Unit,
    onShowXPreviewsChange: (Boolean) -> Unit,
    fontScale: AppFontScale,
    onFontScaleChange: (AppFontScale) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
    ) {
        // よく触る文字サイズを先頭に置く。画面の題が「表示」なので、節の見出しは付けない。
        FontScaleRow(selected = fontScale, onSelect = onFontScaleChange)
        DisplayToggleRow(
            label = "画像プレビュー",
            checked = showImagePreviews,
            onCheckedChange = onShowImagePreviewsChange,
        )
        DisplayToggleRow(
            label = "X投稿プレビュー",
            checked = showXPreviews,
            onCheckedChange = onShowXPreviewsChange,
        )
    }
}

/** 投稿画面の先頭の「書くとき」。入力欄の開き方と、返信の kind。 */
@Composable
private fun ComposeSettingsSection(
    useFooterComposer: Boolean,
    onUseFooterComposerChange: (Boolean) -> Unit,
    replyAsComment: Boolean,
    onReplyAsCommentChange: (Boolean) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
    ) {
        Text(
            text = "書くとき",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(bottom = 4.dp),
        )
        // スイッチの名前だけでは何が変わるか伝わりにくいので、＋を押したときの違いを添える。
        DisplayToggleRow(
            label = "画面下の入力欄で投稿",
            description = "＋を押したとき、全画面ではなく画面下に入力欄を開きます",
            checked = useFooterComposer,
            onCheckedChange = onUseFooterComposerChange,
        )
        // kind 1111 を読まないクライアントでは返信が見えなくなるので、既定はオフ（kind 1）にしている。
        DisplayToggleRow(
            label = "返信を kind 1111 で送る",
            description = "オフのときは kind 1 で返信します。kind 1111 に対応していないクライアントでは、返信が表示されません",
            checked = replyAsComment,
            onCheckedChange = onReplyAsCommentChange,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FontScaleRow(
    selected: AppFontScale,
    onSelect: (AppFontScale) -> Unit,
) {
    // 選択肢の文字も設定に合わせて大きくなるので、ラベルとは別の行に全幅で並べる。
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "文字サイズ",
            style = MaterialTheme.typography.bodyMedium,
        )
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            AppFontScale.entries.forEachIndexed { index, scale ->
                SegmentedButton(
                    selected = scale == selected,
                    onClick = { onSelect(scale) },
                    shape = SegmentedButtonDefaults.itemShape(index, AppFontScale.entries.size),
                    // 「小」「大」だけでは読み上げで何の設定か分からないので、項目名を添える。
                    modifier = Modifier.semantics { contentDescription = "文字サイズ ${scale.label}" },
                    label = { Text(scale.label, maxLines = 1) },
                )
            }
        }
        // OS側の文字サイズがすでに大きいと、崩れを防ぐため拡大を抑えている。選んでも変わらない理由を伝える。
        if (LocalAppFontScale.current < selected.factor) {
            Text(
                text = "端末の文字サイズが大きいため、これ以上は大きくなりません。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ZapSettingsSection(ownPubkey: String?) {
    val enabled by com.nostr.torinos.zap.ZapSettingsStore.enabled.collectAsState()
    val amounts by com.nostr.torinos.zap.ZapSettingsStore.amounts.collectAsState()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
    ) {
        Text(
            text = "Zap",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(bottom = 4.dp),
        )
        DisplayToggleRow(
            label = "⚡を表示する",
            description = "投稿の⚡と、受け取った Zap の合計を出します。支払いはウォレットのアプリで行います",
            checked = enabled,
            onCheckedChange = com.nostr.torinos.zap.ZapSettingsStore::setEnabled,
        )
        // 受け取り先はプロフィール（kind 0）の lud16。⚡を出さない設定でも受け取りはできるので、常に出す。
        if (ownPubkey != null) {
            ProfileDetailRows(ownPubkey = ownPubkey, fields = listOf(ProfileDetailField.Lud16))
        }
        if (enabled) {
            com.nostr.torinos.ui.zap.ZapAmountEditor(
                amounts = amounts,
                onAmountsChange = com.nostr.torinos.zap.ZapSettingsStore::setAmounts,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

@Composable
internal fun DisplayToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    description: String? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
            )
            if (description != null) {
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun FilterSection(
    onMuteListClick: () -> Unit,
    onNgWordClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        FilterNavRow(label = "ミュートリスト", onClick = onMuteListClick)
        FilterNavRow(label = "NGワード", onClick = onNgWordClick)
    }
}

@Composable
private fun FilterNavRow(label: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
        )
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}

private fun signerMethodDescription(method: com.nostr.torinos.account.SignerMethod): String? = when (method) {
    com.nostr.torinos.account.SignerMethod.PrivateKey -> null
    com.nostr.torinos.account.SignerMethod.Passkey ->
        "秘密鍵はパスキーで暗号化して、このブラウザに保存しています。表示するには解錠してください。"
    com.nostr.torinos.account.SignerMethod.Nip07 ->
        "ブラウザ拡張（NIP-07）でログインしています。秘密鍵はこのアプリに保存していません。"
    com.nostr.torinos.account.SignerMethod.Nip46 ->
        "リモート署名（NIP-46）でログインしています。秘密鍵はこのアプリに保存していません。"
}
