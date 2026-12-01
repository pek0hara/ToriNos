package com.nostr.torinos.ui.profile

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ProfileHeaderCollapseTest {
    // ---- 下へ読み進める（deltaY < 0）

    @Test
    fun scrollingDownCollapsesHeaderBeforeList() {
        // 広げた状態で -30 動かすと、ヘッダーが全部使う。
        assertEquals(-30f, ProfileHeaderCollapseMath.preScroll(offset = 0f, range = 100f, deltaY = -30f, listAtTop = true))
    }

    @Test
    fun scrollingDownPassesRestToListOnceCollapsed() {
        // 残り 20 だけ使い、残りの -10 は一覧へ渡す。
        assertEquals(-20f, ProfileHeaderCollapseMath.preScroll(offset = 80f, range = 100f, deltaY = -30f, listAtTop = false))
        assertEquals(0f, ProfileHeaderCollapseMath.preScroll(offset = 100f, range = 100f, deltaY = -30f, listAtTop = false))
    }

    // ---- 上へ戻す（deltaY > 0）

    @Test
    fun pullingAtTopExpandsHeaderFirst() {
        assertEquals(30f, ProfileHeaderCollapseMath.preScroll(offset = 100f, range = 100f, deltaY = 30f, listAtTop = true))
        // 広げ切るまでの 10 だけ使い、残りはカレンダー・プルで更新へ渡す。
        assertEquals(10f, ProfileHeaderCollapseMath.preScroll(offset = 10f, range = 100f, deltaY = 30f, listAtTop = true))
    }

    @Test
    fun scrollingUpInMiddleOfListLeavesHeaderCollapsed() {
        assertEquals(0f, ProfileHeaderCollapseMath.preScroll(offset = 100f, range = 100f, deltaY = 30f, listAtTop = false))
    }

    @Test
    fun leftoverAfterListReachesTopExpandsHeader() {
        // 慣性で一覧が先頭に着き、余った量。
        assertEquals(40f, ProfileHeaderCollapseMath.postScroll(offset = 100f, availableY = 40f))
        assertEquals(15f, ProfileHeaderCollapseMath.postScroll(offset = 15f, availableY = 40f))
        assertEquals(0f, ProfileHeaderCollapseMath.postScroll(offset = 50f, availableY = -40f))
    }

    @Test
    fun noRangeConsumesNothing() {
        assertEquals(0f, ProfileHeaderCollapseMath.preScroll(offset = 0f, range = 0f, deltaY = -30f, listAtTop = true))
    }

    // ---- 指を離したとき

    @Test
    fun settlesToNearestEnd() {
        assertEquals(0f, ProfileHeaderCollapseMath.settleTarget(offset = 40f, range = 100f))
        assertEquals(100f, ProfileHeaderCollapseMath.settleTarget(offset = 50f, range = 100f))
        assertNull(ProfileHeaderCollapseMath.settleTarget(offset = 0f, range = 100f))
        assertNull(ProfileHeaderCollapseMath.settleTarget(offset = 100f, range = 100f))
    }

    // ---- 状態

    @Test
    fun collapsedHeaderStaysCollapsedWhenItGrows() {
        // 畳んでいる間に固定した投稿が読み込まれてヘッダーが伸びても、畳んだまま。
        val state = ProfileHeaderCollapseState()
        state.updateRange(100f)
        state.applyOffset(100f)
        state.updateRange(250f)
        assertEquals(250f, state.offsetPx)
        assertEquals(1f, state.fraction)
    }

    @Test
    fun offsetIsClampedWhenHeaderShrinks() {
        val state = ProfileHeaderCollapseState()
        state.updateRange(100f)
        state.applyOffset(150f)
        assertEquals(100f, state.offsetPx)
        state.applyOffset(-5f)
        assertEquals(0f, state.offsetPx)
    }

    @Test
    fun restoredFractionAppliesOnceRangeIsKnown() {
        // 戻ったとき、高さを測る前は 0。測ってから畳んだ位置に戻す。
        val state = ProfileHeaderCollapseState(initialFraction = 1f)
        assertEquals(0f, state.offsetPx)
        state.updateRange(120f)
        assertEquals(120f, state.offsetPx)
    }

    @Test
    fun toggleSwitchesBetweenEnds() {
        val state = ProfileHeaderCollapseState()
        state.updateRange(100f)
        assertEquals(100f, state.toggleTarget())
        state.applyOffset(100f)
        assertEquals(0f, state.toggleTarget())
        state.applyOffset(30f)
        assertEquals(0f, state.toggleTarget())
    }
}
