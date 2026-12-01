package com.yg.comic.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 330：宽屏判定阈值。 */
class AdaptiveLayoutTest {

    @Test
    fun phonePortrait_isNotWide() {
        assertFalse(isWideLayout(411))
        assertFalse(isWideLayout(599))
    }

    @Test
    fun tabletAndLandscape_isWide() {
        assertTrue(isWideLayout(600))
        assertTrue(isWideLayout(800))
        assertTrue(isWideLayout(1280))
    }
}
