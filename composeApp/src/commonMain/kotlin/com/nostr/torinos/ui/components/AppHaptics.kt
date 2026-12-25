package com.nostr.torinos.ui.components

import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import com.nostr.torinos.bookmark.BookmarkTapAction
import com.nostr.torinos.ui.chat.GroupReactionResult

/**
 * タップで返す触覚の合図（docs/haptic-feedback-design.md H1）。
 * 呼ぶ側は意味で指定し、どの [HapticFeedbackType] にするかはここで決める。
 * 端末の設定で触覚を切っていれば鳴らない（H2：アプリ内の設定は置かない）。
 */
internal enum class HapticCue { ToggleOn, ToggleOff, Confirm }

internal fun HapticCue.feedbackType(): HapticFeedbackType = when (this) {
    HapticCue.ToggleOn -> HapticFeedbackType.ToggleOn
    HapticCue.ToggleOff -> HapticFeedbackType.ToggleOff
    HapticCue.Confirm -> HapticFeedbackType.Confirm
}

/** [cue] が `null`（何も起きないタップ）なら鳴らさない（H4）。 */
internal fun HapticFeedback.perform(cue: HapticCue?) {
    if (cue != null) performHapticFeedback(cue.feedbackType())
}

/** リポスト・フォロー・ミュートなどの切り替え。[turningOn] は押したあとの状態。 */
internal fun toggleCue(turningOn: Boolean): HapticCue =
    if (turningOn) HapticCue.ToggleOn else HapticCue.ToggleOff

internal fun HeartTapAction.hapticCue(): HapticCue? = when (this) {
    HeartTapAction.Like, is HeartTapAction.React -> HapticCue.ToggleOn
    HeartTapAction.Unlike, is HeartTapAction.Unreact -> HapticCue.ToggleOff
    HeartTapAction.None -> null
}

/** `null` は送信中で無視されたタップ。 */
internal fun BookmarkTapAction?.hapticCue(): HapticCue? = when (this) {
    BookmarkTapAction.Add -> HapticCue.ToggleOn
    BookmarkTapAction.Remove -> HapticCue.ToggleOff
    null -> null
}

/** チャットのリアクション。チップも長押しメニューも同じ入口（付ける／外す）を通る。 */
internal fun GroupReactionResult.hapticCue(): HapticCue? = when (this) {
    GroupReactionResult.Added -> HapticCue.ToggleOn
    GroupReactionResult.Removed -> HapticCue.ToggleOff
    GroupReactionResult.Ignored -> null
}

/** 長押しメニュー・絵文字シートで絵文字を選んだとき。付いている絵文字を選ぶと外れる。 */
internal fun pickedReactionCue(alreadySelected: Boolean): HapticCue =
    if (alreadySelected) HapticCue.ToggleOff else HapticCue.Confirm
