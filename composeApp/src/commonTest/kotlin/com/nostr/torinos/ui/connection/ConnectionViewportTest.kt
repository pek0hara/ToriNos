package com.nostr.torinos.ui.connection

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ConnectionViewportTest {
    private fun fit(vararg points: Pair<Float, Float>, width: Float = 400f, height: Float = 700f) =
        fitConnectionViewport(
            positions = points.map { (x, y) -> LayoutPoint(x, y) },
            widthDp = width,
            heightDp = height,
            marginX = 50f,
            marginTop = 40f,
            marginBottom = 60f,
            minZoom = 0.3f,
            maxZoom = 1.5f,
        )

    /** 図の点を画面（左上が原点、dp）へ写す。画面の toScreen と同じ式。 */
    private fun ViewportFit.toScreen(p: Pair<Float, Float>, width: Float = 400f, height: Float = 700f) =
        Pair(width / 2 + panX + p.first * zoom, height / 2 + panY + p.second * zoom)

    private fun near(expected: Float, actual: Float) = assertTrue(abs(expected - actual) < 0.01f, "expected $expected but was $actual")

    @Test
    fun wholeMapFitsInsideTheMargins() {
        val points = arrayOf(-300f to -100f, 200f to 400f, 0f to 0f)
        val fit = fit(*points)
        points.forEach { p ->
            val (x, y) = fit.toScreen(p)
            assertTrue(x >= 50f - 0.01f && x <= 350f + 0.01f, "x=$x")
            assertTrue(y >= 40f - 0.01f && y <= 640f + 0.01f, "y=$y")
        }
    }

    @Test
    fun tighterSideDecidesTheZoomAndTheMapIsCentered() {
        // 横幅 500dp を 300dp に収める → 0.6 倍。縦は 500dp × 0.6 = 300dp で 600dp に余裕がある。
        val fit = fit(-300f to -100f, 200f to 400f)
        near(0.6f, fit.zoom)
        val (left, top) = fit.toScreen(-300f to -100f)
        val (right, bottom) = fit.toScreen(200f to 400f)
        near(50f, left)
        near(350f, right)
        // 縦は余白を除いた範囲（40〜640）の真ん中に置く。
        near(340f, (top + bottom) / 2)
    }

    @Test
    fun aSinglePersonUsesTheLargestZoom() {
        val fit = fit(0f to 0f)
        near(1.5f, fit.zoom)
        val (x, y) = fit.toScreen(0f to 0f)
        near(200f, x)
        near(340f, y)
    }

    @Test
    fun smallMapStopsAtTheLargestZoom() {
        near(1.5f, fit(-10f to -10f, 10f to 10f).zoom)
    }

    @Test
    fun hugeMapStopsAtTheSmallestZoom() {
        near(0.3f, fit(-5_000f to 0f, 5_000f to 0f).zoom)
    }

    @Test
    fun emptyMapKeepsTheDefault() {
        val fit = fitConnectionViewport(emptyList(), 400f, 700f)
        assertEquals(ViewportFit(1f, 0f, 0f), fit)
    }
}
