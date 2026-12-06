package com.nostr.torinos

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** 年齢確認の直後に出す「はじめよう」案内の種類（docs/guest-onboarding-design.md）。 */
internal enum class GuestWelcomeKind { Start, WelcomeBack }

/**
 * 「はじめよう」案内を出すかどうか。年齢確認で「13歳以上です」を押したその場だけ立てる。
 * 保存済みの答えを読み込んだだけでは立てない（2 回目以降の起動や、更新しただけの既存利用者には出さない）。
 * アカウントごとの画面ツリーが作り直されても失わないよう、アプリ共通の状態として持つ。
 */
internal class GuestWelcomeRequest {
    private var requested by mutableStateOf(false)

    fun onAgeVerificationAnswered(value: String?) {
        requested = value == AgeVerificationAccepted
    }

    fun kindToShow(ownPubkey: String?, hasPendingInvite: Boolean, hasSavedAccounts: Boolean): GuestWelcomeKind? = when {
        !requested || ownPubkey != null || hasPendingInvite -> null
        hasSavedAccounts -> GuestWelcomeKind.WelcomeBack
        else -> GuestWelcomeKind.Start
    }

    /** 閉じた・ボタンを押した・ログインした・招待の流れに入ったときに呼ぶ。以後は出さない。 */
    fun consume() {
        requested = false
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GuestWelcomeSheet(
    kind: GuestWelcomeKind,
    onCreateAccount: () -> Unit,
    onUseExistingKey: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = when (kind) {
                    GuestWelcomeKind.Start -> "Nostr をはじめよう"
                    GuestWelcomeKind.WelcomeBack -> "おかえりなさい"
                },
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                text = "アカウントを作ると、投稿・リアクション・フォローができます",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            when (kind) {
                GuestWelcomeKind.Start -> {
                    Button(onClick = onCreateAccount, modifier = Modifier.fillMaxWidth()) {
                        Text("アカウントを作る")
                    }
                    OutlinedButton(onClick = onUseExistingKey, modifier = Modifier.fillMaxWidth()) {
                        Text("すでに鍵を持っている")
                    }
                }
                // 鍵設定画面の先頭に保存済みアカウントの一覧が出る。新規作成も同じ画面からできる。
                GuestWelcomeKind.WelcomeBack -> Button(onClick = onCreateAccount, modifier = Modifier.fillMaxWidth()) {
                    Text("アカウントを選ぶ")
                }
            }
            TextButton(onClick = onDismiss) {
                Text("まずは見てみる")
            }
        }
    }
}
