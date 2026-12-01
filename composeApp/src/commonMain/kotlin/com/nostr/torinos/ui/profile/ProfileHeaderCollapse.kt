package com.nostr.torinos.ui.profile

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity

/**
 * プロフィールのヘッダーを畳む量の計算（docs/profile-journal-design.md「畳み方」）。
 * offset は 0（広げた）〜 range（畳み切った）。range は広げた高さと畳んだ高さの差。
 * deltaY・availableY は nested scroll と同じ向きで、負なら下へ読み進めた。返り値はヘッダーが使った量。
 */
internal object ProfileHeaderCollapseMath {
    /**
     * 一覧より先にヘッダーが受ける量。下へ読み進めるときは畳み切るまで使う。
     * 上へ戻すときは、一覧が先頭にあるときだけ広げるのに使う（プルで更新・カレンダーより先）。
     */
    fun preScroll(offset: Float, range: Float, deltaY: Float, listAtTop: Boolean): Float = when {
        range <= 0f -> 0f
        deltaY < 0f -> if (offset >= range) 0f else deltaY.coerceAtLeast(offset - range)
        deltaY > 0f && listAtTop -> deltaY.coerceAtMost(offset.coerceAtLeast(0f))
        else -> 0f
    }

    /** 一覧が先頭に着いて余った量（慣性など）を、広げるのに使う。 */
    fun postScroll(offset: Float, availableY: Float): Float =
        if (availableY > 0f) availableY.coerceAtMost(offset.coerceAtLeast(0f)) else 0f

    /** 指を離したときに寄せる先。途中でなければ null。 */
    fun settleTarget(offset: Float, range: Float): Float? = when {
        range <= 0f || offset <= 0f || offset >= range -> null
        offset < range / 2f -> 0f
        else -> range
    }
}

/**
 * ヘッダーの畳み具合。畳んだ割合（[fraction]）を基準に持ち、ヘッダーの高さが変わっても割合を保つ。
 * 畳んでいる間に固定した投稿が読み込まれてヘッダーが伸びても、畳んだままにする。
 */
@Stable
internal class ProfileHeaderCollapseState(initialFraction: Float = 0f) {
    var rangePx by mutableFloatStateOf(0f)
        private set
    var offsetPx by mutableFloatStateOf(0f)
        private set
    var fraction by mutableFloatStateOf(initialFraction.coerceIn(0f, 1f))
        private set

    fun updateRange(range: Float) {
        rangePx = range.coerceAtLeast(0f)
        offsetPx = fraction * rangePx
    }

    fun applyOffset(offset: Float) {
        offsetPx = offset.coerceIn(0f, rangePx)
        if (rangePx > 0f) fraction = offsetPx / rangePx
    }

    /** 畳んだバーなどを押したときの行き先。少しでも畳んでいれば広げ、広げ切っていれば畳む。 */
    fun toggleTarget(): Float = if (offsetPx > 0f) 0f else rangePx

    suspend fun animateTo(target: Float) {
        animate(offsetPx, target.coerceIn(0f, rangePx), animationSpec = spring()) { value, _ -> applyOffset(value) }
    }

    companion object {
        val Saver: Saver<ProfileHeaderCollapseState, Float> = Saver(
            save = { it.fraction },
            restore = { ProfileHeaderCollapseState(it) },
        )
    }
}

@Composable
internal fun rememberProfileHeaderCollapseState(vararg keys: Any?): ProfileHeaderCollapseState =
    rememberSaveable(*keys, saver = ProfileHeaderCollapseState.Saver) { ProfileHeaderCollapseState() }

/**
 * ヘッダーを畳む nested scroll。ジャーナルのカレンダー用（JournalCalendarCollapseConnection）より外側に付ける。
 * onPreScroll は外側から先に呼ばれるので、下へは「ヘッダー → 一覧」、先頭での引っ張りは
 * 「ヘッダー → カレンダー → プルで更新」の順に使われる。
 */
internal class ProfileHeaderCollapseConnection(
    private val state: ProfileHeaderCollapseState,
    /** 今出ている一覧。日・月の切り替えや取得中のスケルトンで入れ替わるため、毎回たずねる。 */
    private val listAtTop: () -> Boolean,
) : NestedScrollConnection {
    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        val used = ProfileHeaderCollapseMath.preScroll(
            offset = state.offsetPx,
            range = state.rangePx,
            // offset が増えると畳む。nested scroll の負（下へ読み進める）が畳む向き。
            deltaY = available.y,
            listAtTop = listAtTop(),
        )
        if (used == 0f) return Offset.Zero
        state.applyOffset(state.offsetPx - used)
        return Offset(0f, used)
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        val used = ProfileHeaderCollapseMath.postScroll(state.offsetPx, available.y)
        if (used == 0f) return Offset.Zero
        state.applyOffset(state.offsetPx - used)
        return Offset(0f, used)
    }

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
        ProfileHeaderCollapseMath.settleTarget(state.offsetPx, state.rangePx)?.let { state.animateTo(it) }
        return Velocity.Zero
    }
}
