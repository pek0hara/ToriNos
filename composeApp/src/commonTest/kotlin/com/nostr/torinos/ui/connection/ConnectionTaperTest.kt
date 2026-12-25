package com.nostr.torinos.ui.connection

import androidx.compose.ui.geometry.Offset
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ConnectionTaperTest {
    private fun near(expected: Offset, actual: Offset) =
        assertTrue(abs(expected.x - actual.x) < 0.001f && abs(expected.y - actual.y) < 0.001f, "expected $expected but was $actual")

    @Test
    fun cornersSpreadHalfTheWidthOnEachSideOfAHorizontalLine() {
        val corners = taperedEdgeCorners(start = Offset(0f, 0f), end = Offset(10f, 0f), startWidth = 4f, endWidth = 2f)
        assertEquals(4, corners.size)
        near(Offset(0f, 2f), corners[0])
        near(Offset(10f, 1f), corners[1])
        near(Offset(10f, -1f), corners[2])
        near(Offset(0f, -2f), corners[3])
    }

    @Test
    fun cornersFollowAVerticalLine() {
        val corners = taperedEdgeCorners(start = Offset(0f, 0f), end = Offset(0f, 10f), startWidth = 2f, endWidth = 6f)
        near(Offset(-1f, 0f), corners[0])
        near(Offset(-3f, 10f), corners[1])
        near(Offset(3f, 10f), corners[2])
        near(Offset(1f, 0f), corners[3])
    }

    @Test
    fun samePointGivesNoShape() {
        assertTrue(taperedEdgeCorners(Offset(5f, 5f), Offset(5f, 5f), 3f, 3f).isEmpty())
    }
}
