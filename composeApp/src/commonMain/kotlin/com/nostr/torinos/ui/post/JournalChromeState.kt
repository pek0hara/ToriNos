package com.nostr.torinos.ui.post

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

/**
 * ジャーナルのカレンダー・種類チップ・人の選択・フッターの開閉。
 * 上のバーの開閉ボタンと [JournalBody] の両方から触るので、画面の側で持って渡す。
 */
@Stable
internal class JournalChromeState(
    calendarCollapsedState: MutableState<Boolean>,
    collapsedByScrollState: MutableState<Boolean>,
    showKindFilterState: MutableState<Boolean>,
    showMemberBarState: MutableState<Boolean>,
) {
    /** カレンダーを選択週だけに畳んでいるか。開いた直後も畳んでいる。 */
    var calendarCollapsed by calendarCollapsedState

    /** スクロールで畳んだか。開いた直後の畳んだ状態ではフッターを隠さず、スクロールで畳んだときだけ一緒に隠す。 */
    private var collapsedByScroll by collapsedByScrollState
    private var showKindFilter by showKindFilterState
    private var showMemberBar by showMemberBarState

    val footerHidden: Boolean get() = calendarCollapsed && collapsedByScroll

    /** スクロールで隠している間は、週の行も出さず年月の見出しだけにする。開いた直後は週の行を出しておく。 */
    val isCalendarVisible: Boolean get() = !footerHidden

    // フィルターはスクロールで畳んだときだけカレンダー・フッターと一緒に隠す。開いた直後の畳んだ状態では出しておく。
    val isKindFilterVisible: Boolean get() = showKindFilter && !footerHidden
    val isMemberBarVisible: Boolean get() = showMemberBar && !footerHidden

    /** true ならスクロールで隠し、false なら全部出してカレンダーも広げる。 */
    fun collapseByScroll(collapsed: Boolean) {
        calendarCollapsed = collapsed
        collapsedByScroll = collapsed
    }

    /** スクロールで隠したチップ・フッター・カレンダーの週の行を出し直す。月全体には広げない（プロフィールのヘッダーを広げたとき）。 */
    fun showHiddenByScroll() {
        collapsedByScroll = false
    }

    fun toggleKindFilter() {
        showKindFilter = !isKindFilterVisible
        // スクロールで隠れているときは、隠したのをやめて出す（カレンダーは畳んだまま）。
        if (showKindFilter) collapsedByScroll = false
    }

    fun toggleMemberBar() {
        showMemberBar = !isMemberBarVisible
        if (showMemberBar) collapsedByScroll = false
    }
}

@Composable
internal fun rememberJournalChromeState(vararg keys: Any?): JournalChromeState {
    val calendarCollapsed = rememberSaveable(*keys) { mutableStateOf(true) }
    val collapsedByScroll = rememberSaveable(*keys) { mutableStateOf(false) }
    // 種類のフィルターと人の選択は別々に開閉する。人の選択は使うときだけ開けばよいので、初めは閉じておく。
    val showKindFilter = rememberSaveable(*keys) { mutableStateOf(true) }
    val showMemberBar = rememberSaveable(*keys) { mutableStateOf(false) }
    return remember(calendarCollapsed, collapsedByScroll, showKindFilter, showMemberBar) {
        JournalChromeState(calendarCollapsed, collapsedByScroll, showKindFilter, showMemberBar)
    }
}
