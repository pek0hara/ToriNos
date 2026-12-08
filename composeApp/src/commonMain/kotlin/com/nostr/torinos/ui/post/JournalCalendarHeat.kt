package com.nostr.torinos.ui.post

/**
 * カレンダーの濃さの基準。投稿のあった日の件数の中央値。
 * 件数を固定で区切ると、少ない人は全部薄く、多い人は全部濃くなるため、その人の「ふつうの日」に合わせる。
 * 少ない人でも段階が分かれるよう、[CalendarHeatMinBaseline]より小さくしない。
 */
internal fun calendarHeatBaseline(counts: Iterable<Int>): Float {
    val sorted = counts.filter { it > 0 }.sorted()
    if (sorted.isEmpty()) return CalendarHeatMinBaseline
    val mid = sorted.size / 2
    val median = if (sorted.size % 2 == 1) {
        sorted[mid].toFloat()
    } else {
        (sorted[mid - 1] + sorted[mid]) / 2f
    }
    return median.coerceAtLeast(CalendarHeatMinBaseline)
}

/**
 * [count]件の日の濃さの段階。0 は投稿なし、1〜[CalendarHeatMaxLevel]は基準の何倍かで決める。
 * ふつうの日どうしの小さな差を塗り分けないよう、2段目は基準を少し超えるところまで含める。
 */
internal fun calendarHeatLevel(count: Int, baseline: Float): Int {
    if (count <= 0) return 0
    val ratio = count / baseline
    return when {
        ratio <= 0.5f -> 1
        ratio <= 1.25f -> 2
        ratio <= 2.5f -> 3
        else -> CalendarHeatMaxLevel
    }
}

internal const val CalendarHeatMaxLevel = 4
private const val CalendarHeatMinBaseline = 2f
