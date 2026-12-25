package com.nostr.torinos.ui.components

import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import com.nostr.torinos.bookmark.BookmarkTapAction
import com.nostr.torinos.model.ReactionOption
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** docs/haptic-feedback-design.md */
class AppHapticsTest {
    private val heart = ReactionOption.Unicode("🔥")

    @Test
    fun cueMapsToFeedbackType() {
        assertEquals(HapticFeedbackType.ToggleOn, HapticCue.ToggleOn.feedbackType())
        assertEquals(HapticFeedbackType.ToggleOff, HapticCue.ToggleOff.feedbackType())
        assertEquals(HapticFeedbackType.Confirm, HapticCue.Confirm.feedbackType())
    }

    @Test
    fun toggleCueFollowsTheNewState() {
        assertEquals(HapticCue.ToggleOn, toggleCue(turningOn = true))
        assertEquals(HapticCue.ToggleOff, toggleCue(turningOn = false))
    }

    @Test
    fun heartSendingIsOnAndUndoingIsOff() {
        assertEquals(HapticCue.ToggleOn, HeartTapAction.Like.hapticCue())
        assertEquals(HapticCue.ToggleOn, HeartTapAction.React(heart).hapticCue())
        assertEquals(HapticCue.ToggleOff, HeartTapAction.Unlike.hapticCue())
        assertEquals(HapticCue.ToggleOff, HeartTapAction.Unreact(heart).hapticCue())
    }

    @Test
    fun heartThatDoesNothingStaysSilent() {
        // H4
        assertNull(HeartTapAction.None.hapticCue())
    }

    @Test
    fun bookmarkCueFollowsTheAction() {
        assertEquals(HapticCue.ToggleOn, BookmarkTapAction.Add.hapticCue())
        assertEquals(HapticCue.ToggleOff, BookmarkTapAction.Remove.hapticCue())
        assertNull((null as BookmarkTapAction?).hapticCue())
    }

    @Test
    fun pickingAnEmojiConfirmsUnlessItUndoes() {
        assertEquals(HapticCue.Confirm, pickedReactionCue(alreadySelected = false))
        assertEquals(HapticCue.ToggleOff, pickedReactionCue(alreadySelected = true))
    }

    @Test
    fun performSkipsNull() {
        val played = mutableListOf<HapticFeedbackType>()
        val haptic = object : HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                played += hapticFeedbackType
            }
        }
        haptic.perform(null)
        haptic.perform(HapticCue.Confirm)
        assertEquals(listOf(HapticFeedbackType.Confirm), played)
    }
}
