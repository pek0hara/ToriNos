package com.nostr.torinos.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/**
 * ヘッダーのアバターを長押ししたときに、アカウント切り替えシートを開く処理。
 * `AppSessionCoordinator` が NavHost の外から渡す。渡していないとき（プレビュー・テストなど）は長押しを受け付けない。
 */
internal val LocalOpenAccountSwitcher = compositionLocalOf<(() -> Unit)?> { null }

/** ヘッダー左端の自分のアバターの大きさ（dp）。投稿カードとユーザーの列のアイコンと同じにする。 */
internal const val HeaderAccountAvatarSize = 42

/**
 * アバターの左端を投稿カードのアイコン（左から16dp）に、続くタイトルをカードの本文（左から68dp）にそろえる余白。
 * トップバー自体の左右4dpの余白と、48dpの押せる範囲の中で中央に置く分（3dp）を引いてある。
 */
internal val HeaderAccountPadding = PaddingValues(start = 9.dp, end = 3.dp)

/** 長押しの読み上げ用の説明。 */
internal const val HeaderAccountLongClickLabel = "アカウント切り替え"

/**
 * 各タブのヘッダー左端に置く、自分のアバターのボタン。タップで [onClick]（プロフィール）、長押しでアカウント切り替えシートを開く。
 * `IconButton` は長押しを受けられないので、見た目と押せる範囲（48dp の円、円い波紋）を `IconButton` に合わせて作る。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun HeaderAccountButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val openAccountSwitcher = LocalOpenAccountSwitcher.current
    val haptic = LocalHapticFeedback.current
    Box(
        modifier = modifier
            .padding(HeaderAccountPadding)
            .minimumInteractiveComponentSize()
            .size(HeaderAccountAvatarSize.dp)
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(bounded = false, radius = (HeaderAccountAvatarSize / 2).dp),
                role = Role.Button,
                onClickLabel = "プロフィール",
                // 長押しの指定が無いと、長押しして離したときもタップとして動く（今の IconButton と同じ）。
                onLongClickLabel = if (openAccountSwitcher != null) HeaderAccountLongClickLabel else null,
                onLongClick = openAccountSwitcher?.let { open ->
                    {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        open()
                    }
                },
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}
