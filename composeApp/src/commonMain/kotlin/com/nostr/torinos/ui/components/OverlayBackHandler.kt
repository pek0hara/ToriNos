package com.nostr.torinos.ui.components

import androidx.compose.runtime.Composable

/**
 * 画面の中で開いた検索や一覧を、戻る操作でその分だけ閉じる。Android のシステムBackに加えて、iOS の画面端スワイプでも効く
 * （[DrawerBackHandler]は iOS では何もしないので、画面ごと閉じてしまう）。Web では何もしない。
 */
@Composable
expect fun OverlayBackHandler(enabled: Boolean = true, onBack: () -> Unit)
