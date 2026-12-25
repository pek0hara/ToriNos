package com.nostr.torinos.ui.components

/**
 * アニメーション画像の、経過時間から表示するコマを決める。docs/gif-support-design.md §3.4。
 *
 * @param frameDurationsMillis 各コマの表示時間。10ms 以下はブラウザと同じく 100ms として扱う（0 の GIF が多い）
 * @param repetitionCount Skia の `Codec.repetitionCount` と同じ意味。-1 は無限、n は最初の 1 回の後に n 回（合計 n+1 回）
 */
internal class AnimationTimeline(
    frameDurationsMillis: List<Int>,
    val repetitionCount: Int,
) {
    val durationsMillis: List<Long> = frameDurationsMillis.map { if (it <= 10) 100L else it.toLong() }
    private val loopMillis = durationsMillis.sum()

    /** @property millisUntilNext 次のコマまでの時間。これ以上進まないときは null */
    data class Position(val index: Int, val millisUntilNext: Long?)

    fun frameAt(elapsedMillis: Long): Position {
        val last = durationsMillis.lastIndex
        if (last <= 0) return Position(index = 0, millisUntilNext = null)
        val elapsed = elapsedMillis.coerceAtLeast(0)
        if (repetitionCount >= 0 && elapsed >= loopMillis * (repetitionCount + 1L)) {
            return Position(index = last, millisUntilNext = null)
        }
        var inLoop = elapsed % loopMillis
        durationsMillis.forEachIndexed { index, duration ->
            if (inLoop < duration) return Position(index = index, millisUntilNext = duration - inLoop)
            inLoop -= duration
        }
        return Position(index = last, millisUntilNext = null) // 到達しない
    }
}
