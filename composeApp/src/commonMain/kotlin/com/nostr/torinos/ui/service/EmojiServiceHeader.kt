package com.nostr.torinos.ui.service

import com.nostr.torinos.ui.components.HeaderAccountAvatarSize
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.Composable
import com.nostr.torinos.model.NostrProfile
import com.nostr.torinos.ui.components.AppTopBar
import com.nostr.torinos.ui.components.GuestAccountButton
import com.nostr.torinos.ui.profile.AvatarCircle

/** 他サービスと同じ構成のヘッダー。公開セットは有効な全リレーから取るので、リレーは選ばない。 */
@Composable
fun EmojiServiceHeader(
    ownPubkey: String?,
    ownProfile: NostrProfile?,
    onOpenProfile: () -> Unit,
    onOpenSettings: () -> Unit,
    onLogin: () -> Unit,
    onOpenRelaySettings: () -> Unit,
) {
    Column {
        AppTopBar(
            navigationIcon = {
                if (ownPubkey != null) {
                    com.nostr.torinos.ui.components.HeaderAccountButton(onClick = onOpenProfile) {
                        AvatarCircle(
                            pubkey = ownPubkey,
                            name = ownProfile?.bestName,
                            pictureUrl = ownProfile?.picture,
                            size = HeaderAccountAvatarSize,
                        )
                    }
                } else {
                    GuestAccountButton(onLogin = onLogin, onOpenSettings = onOpenSettings)
                }
            },
            title = { Text("絵文字", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        )
        ServiceHeaderDivider()
    }
}
