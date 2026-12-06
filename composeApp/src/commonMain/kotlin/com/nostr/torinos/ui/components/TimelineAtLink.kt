package com.nostr.torinos.ui.components

import androidx.compose.runtime.compositionLocalOf
import com.nostr.torinos.model.NostrEvent

/**
 * 投稿の「⋯」から、その投稿が出たころのフォローのタイムラインを開く処理（docs/timeline-at-post-design.md T8）。
 * `AppSessionCoordinator` が NavHost の外から渡す。渡していないとき（プレビュー・テストなど）は項目を出さない。
 */
internal val LocalOpenTimelineAt = compositionLocalOf<((NostrEvent) -> Unit)?> { null }
