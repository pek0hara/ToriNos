package com.nostr.torinos.ui.profile

import kotlin.test.Test
import kotlin.test.assertEquals

/** フォロー一覧で、やりとりの箱の幅をそろえる桁数。 */
class InteractionCountDigitsTest {
    @Test
    fun widestCountDecidesTheDigits() {
        assertEquals(2, interactionCountDigits(listOf(9, 40, 3)))
        assertEquals(3, interactionCountDigits(listOf(197, 48, 9)))
    }

    @Test
    fun anEmptyListUsesOneDigit() {
        assertEquals(1, interactionCountDigits(emptyList()))
        assertEquals(1, interactionCountDigits(listOf(0)))
    }
}
