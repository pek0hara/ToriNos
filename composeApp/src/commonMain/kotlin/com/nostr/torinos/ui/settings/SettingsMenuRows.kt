package com.nostr.torinos.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nostr.torinos.model.NostrProfile
import com.nostr.torinos.ui.components.ProfileNameText
import com.nostr.torinos.ui.profile.AvatarCircle

private fun SettingsMenuTarget.icon(): ImageVector = when (this) {
    is SettingsMenuTarget.Page -> when (page) {
        SettingsPage.Account -> Icons.Default.Edit
        SettingsPage.Display -> Icons.Outlined.Visibility
        SettingsPage.Navigation -> Icons.Default.Menu
        SettingsPage.Posting -> Icons.Default.Edit
        SettingsPage.Notifications -> Icons.Default.Notifications
        SettingsPage.Chat -> Icons.AutoMirrored.Filled.Chat
        SettingsPage.Mute -> Icons.Default.Block
    }
    SettingsMenuTarget.CustomEmoji -> Icons.Default.EmojiEmotions
    SettingsMenuTarget.Relays -> Icons.Outlined.Dns
}

/** 目次の1行。左にアイコン、題と中身の要約、右端に＞。 */
@Composable
internal fun SettingsMenuRow(entry: SettingsMenuEntry, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(
            imageVector = entry.target.icon(),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(text = entry.title, style = MaterialTheme.typography.bodyLarge)
            if (entry.summary != null) {
                Text(
                    text = entry.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        ChevronIcon()
    }
}

/** 目次の先頭のアカウント。押すとアカウント画面（プロフィール・切り替え・鍵・ログアウト）を開く。 */
@Composable
internal fun SettingsAccountHeader(
    pubkey: String,
    npub: String,
    profile: NostrProfile?,
    otherAccountCount: Int,
    onClick: () -> Unit,
) {
    val shortNpub = if (npub.length > 16) npub.take(10) + "…" + npub.takeLast(6) else npub
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        AvatarCircle(
            pubkey = pubkey,
            name = profile?.bestName,
            pictureUrl = profile?.picture,
            size = 52,
        )
        Column(modifier = Modifier.weight(1f)) {
            ProfileNameText(
                profile = profile,
                fallback = pubkey.take(8),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = if (otherAccountCount > 0) "$shortNpub ・ ほか${otherAccountCount}件" else shortNpub,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        ChevronIcon()
    }
}

@Composable
private fun ChevronIcon() {
    Icon(
        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.size(20.dp),
    )
}
