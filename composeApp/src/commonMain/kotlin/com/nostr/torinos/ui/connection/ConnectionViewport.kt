package com.nostr.torinos.ui.connection

/**
 * 図を画面に収める拡大と位置（docs/connection-map-design.md C18）。
 * 画面上の位置は「画面の中心 + ([panX], [panY]) + 図の位置 × [zoom]」（どれも dp）。
 */
internal data class ViewportFit(val zoom: Float, val panX: Float, val panY: Float)

/**
 * [positions]の全員が、幅[widthDp]・高さ[heightDp]の画面の余白の内側に収まる拡大と位置。
 * 点と名前は拡大しても大きさが変わらないので、その分は余白（[marginX]・[marginTop]・[marginBottom]）でとる。
 * 拡大は[minZoom]〜[maxZoom]に収める。1人だけなら[maxZoom]。
 */
internal fun fitConnectionViewport(
    positions: Collection<LayoutPoint>,
    widthDp: Float,
    heightDp: Float,
    marginX: Float = 48f,
    marginTop: Float = 40f,
    marginBottom: Float = 64f,
    minZoom: Float = 0.3f,
    maxZoom: Float = 1.5f,
): ViewportFit {
    if (positions.isEmpty()) return ViewportFit(1f, 0f, 0f)
    val minX = positions.minOf { it.x }
    val maxX = positions.maxOf { it.x }
    val minY = positions.minOf { it.y }
    val maxY = positions.maxOf { it.y }
    val availableWidth = (widthDp - 2 * marginX).coerceAtLeast(1f)
    val availableHeight = (heightDp - marginTop - marginBottom).coerceAtLeast(1f)
    val spanX = maxX - minX
    val spanY = maxY - minY
    val zoomX = if (spanX > 0f) availableWidth / spanX else Float.POSITIVE_INFINITY
    val zoomY = if (spanY > 0f) availableHeight / spanY else Float.POSITIVE_INFINITY
    val zoom = minOf(zoomX, zoomY).coerceIn(minZoom, maxZoom)
    // 図の真ん中を、余白を除いた範囲の真ん中へ。
    val targetX = marginX + availableWidth / 2f
    val targetY = marginTop + availableHeight / 2f
    return ViewportFit(
        zoom = zoom,
        panX = targetX - widthDp / 2f - (minX + maxX) / 2f * zoom,
        panY = targetY - heightDp / 2f - (minY + maxY) / 2f * zoom,
    )
}
