package com.nostr.torinos.ui.post

import kotlinx.datetime.LocalDate

internal sealed interface JournalCalendarAction {
    /** 日を選び、その日の一覧に切り替える。 */
    data class SelectDate(val date: LocalDate) : JournalCalendarAction
    /** 日を選んだ一覧（true）と月の一覧（false）を切り替える。選んでいた日はカーソルとして残す。 */
    data class SetDateSelected(val selected: Boolean) : JournalCalendarAction
}

/** 日付選択と表示モードをRepositoryやClockから独立させる純粋Reducer。 */
internal object JournalCalendarReducer {
    fun reduce(state: JournalState, action: JournalCalendarAction): JournalState = when (action) {
        is JournalCalendarAction.SelectDate -> state.copy(selectedDate = action.date, isDateSelected = true)
        is JournalCalendarAction.SetDateSelected -> state.copy(isDateSelected = action.selected)
    }
}
