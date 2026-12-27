package com.yg.comic.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsNavTransitionTest {
    private val screen = Size(1080f, 2400f)
    private val buttonCenter = Offset(930f, 2220f)

    @Test fun revealRadiusStartsAtFloatingButtonRightEdge() {
        val r = revealRadius(screen, buttonCenter, 105f, 0f)
        assertEquals(105f, r, 0.001f)
    }

    @Test fun revealRadiusCoversEveryCornerAtEnd() {
        val end = revealRadius(screen, buttonCenter, 105f, 1f)
        val corners = listOf(
            Offset(0f, 0f), Offset(screen.width, 0f),
            Offset(0f, screen.height), Offset(screen.width, screen.height),
        )
        corners.forEach { corner ->
            assertTrue("未覆盖角 $corner", end >= (corner - buttonCenter).getDistance())
        }
    }

    @Test fun revealRadiusInterpolatesMonotonically() {
        val quarter = revealRadius(screen, buttonCenter, 105f, 0.25f)
        val half = revealRadius(screen, buttonCenter, 105f, 0.5f)
        val end = revealRadius(screen, buttonCenter, 105f, 1f)
        assertTrue(105f < quarter && quarter < half && half < end)
    }

    @Test fun maxRevealRadiusUsesFarthestCorner() {
        val farthest = maxRevealRadius(screen, buttonCenter)
        val expected = (Offset(0f, 0f) - buttonCenter).getDistance()
        assertEquals(expected, farthest, 0.5f)
    }

    @Test fun revealRadiusClampsProgressAndNeverShrinksBelowButton() {
        assertEquals(105f, revealRadius(screen, buttonCenter, 105f, -1f), 0.001f)
        assertEquals(revealRadius(screen, buttonCenter, 105f, 1f), revealRadius(screen, buttonCenter, 105f, 9f), 0.001f)
        val tiny = revealRadius(Size(10f, 10f), Offset(5f, 5f), 500f, 0.2f)
        assertTrue(tiny >= 500f)
    }

    @Test fun shellStartsVisibleWithNoPageThenPageTakesOverAtEnd() {
        assertEquals(1f, shellVisualAlpha(0f), 0.001f)
        assertEquals(0f, shellContentAlpha(0f), 0.001f)
        val midShell = shellVisualAlpha(0.5f)
        val midContent = shellContentAlpha(0.5f)
        assertTrue(midShell > 0f && midShell < 1f)
        assertTrue(midContent > 0f && midContent < 1f)
        assertEquals(0f, shellVisualAlpha(1f), 0.001f)
        assertEquals(1f, shellContentAlpha(1f), 0.001f)
    }
}
