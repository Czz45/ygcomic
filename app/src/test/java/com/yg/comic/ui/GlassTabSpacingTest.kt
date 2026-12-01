package com.yg.comic.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class GlassTabSpacingTest {
    @Test fun gestureAreaKeepsTheSameFloatingMarginInImmersiveMode() {
        assertEquals(36f, glassTabBottomMarginDp(navigationBarDp = 24f, captionBarDp = 0f), 0f)
    }

    @Test fun smallOrAbsentSystemBarsLeaveTheFloatingGap() {
        assertEquals(20f, glassTabBottomMarginDp(0f, 0f), 0f)
        assertEquals(20f, glassTabBottomMarginDp(16f, 0f), 0f)
    }

    @Test fun largeNavigationOrCaptionBarIsFullyReserved() {
        assertEquals(28f, glassTabBottomMarginDp(28f, 0f), 0f)
        assertEquals(48f, glassTabBottomMarginDp(24f, 48f), 0f)
    }
}
