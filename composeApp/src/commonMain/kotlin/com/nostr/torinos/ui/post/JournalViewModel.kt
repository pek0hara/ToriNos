package com.nostr.torinos.ui.post

import androidx.lifecycle.viewModelScope
import com.nostr.torinos.account.AccountSession
import com.nostr.torinos.journal.JournalActivityKind
import com.nostr.torinos.model.NostrEvent
import com.nostr.torinos.model.ReactionOption
import com.nostr.torinos.ui.SafeViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.datetime.LocalDate

/** Journal画面のFacade。取得・分類・日付索引・削除はJournalControllerが所有する。 */
class JournalViewModel(
    targetPubkey: String? = null,
    accountSession: AccountSession? = null,
    /** プロフィール用。今月が空なら最後に書いた月から開く。 */
    openLatestActiveMonthWhenEmpty: Boolean = false,
) : SafeViewModel() {
    private val controller = JournalController(
        targetPubkey,
        accountSession,
        viewModelScope,
        openLatestActiveMonthWhenEmpty = openLatestActiveMonthWhenEmpty,
    )
    val state: StateFlow<JournalState> = controller.state
    val readRelayUrls: List<String> get() = controller.readRelayUrls

    fun consumeEngagementError() = controller.consumeEngagementError()
    fun setSearchQuery(query: String) = controller.setSearchQuery(query)
    fun setKinds(selected: Set<JournalActivityKind>) = controller.setKinds(selected)
    fun addMember(pubkey: String) = controller.addMember(pubkey)
    fun removeMember(pubkey: String) = controller.removeMember(pubkey)
    fun toggleMemberSelection(pubkey: String) = controller.toggleMemberSelection(pubkey)
    fun loadMemberCandidates() = controller.loadMemberCandidates()
    fun setVisibleNoteIds(noteIds: Set<String>) = controller.setVisibleNoteIds(noteIds)
    fun selectDate(date: LocalDate) = controller.selectDate(date)
    fun toggleDate(date: LocalDate) = controller.toggleDate(date)
    fun previousDate() = controller.previousDate()
    fun nextDate() = controller.nextDate()
    fun goToToday() = controller.goToToday()
    fun toggleDateSelection() = controller.toggleDateSelection()
    fun applyCalendarToggleRequest(request: Int) = controller.applyCalendarToggleRequest(request)
    fun previousMonth() = controller.previousMonth()
    fun nextMonth() = controller.nextMonth()
    fun refresh() = controller.refresh()
    fun catchUp() = controller.catchUp()
    fun setRelayUrl(url: String?) = controller.setRelayUrl(url)
    fun setReadRelays(urls: Set<String>, inbox: Set<String> = emptySet()) = controller.setReadRelays(urls, inbox)
    fun react(eventId: String, eventPubkey: String) = controller.react(eventId, eventPubkey)
    fun unreact(eventId: String) = controller.unreact(eventId)
    fun reactWithEmoji(eventId: String, eventPubkey: String, option: ReactionOption) =
        controller.reactWithEmoji(eventId, eventPubkey, option)
    fun unreactWithEmoji(eventId: String, option: ReactionOption) =
        controller.unreactWithEmoji(eventId, option)
    fun repost(event: NostrEvent) = controller.repost(event)
    fun unrepost(eventId: String) = controller.unrepost(eventId)
    fun showNoteDeleteDialog(event: NostrEvent) = controller.showNoteDeleteDialog(event)
    fun dismissNoteDeleteDialog() = controller.dismissNoteDeleteDialog()
    fun deleteSelectedNote() = controller.deleteSelectedNote()

    override fun onCleared() {
        controller.close()
        super.onCleared()
    }
}
