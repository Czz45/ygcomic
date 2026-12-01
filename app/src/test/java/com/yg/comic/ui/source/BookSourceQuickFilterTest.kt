package com.yg.comic.ui.source

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 312：书源顶部快速筛选（全部/可用/失效）纯函数回归。 */
internal class BookSourceQuickFilterTest {

    @Test
    fun allFilterAlwaysMatches() {
        assertTrue(quickFilterMatches(null, 0))
        assertTrue(quickFilterMatches(1, 0))
        assertTrue(quickFilterMatches(2, 0))
        assertTrue(quickFilterMatches(3, 0))
    }

    @Test
    fun availableFilterOnlyPassesOk() {
        assertTrue(quickFilterMatches(1, 1))
        assertFalse(quickFilterMatches(2, 1))
        assertFalse(quickFilterMatches(null, 1))
        assertFalse(quickFilterMatches(3, 1))
    }

    @Test
    fun failedFilterOnlyPassesBad() {
        assertTrue(quickFilterMatches(2, 2))
        assertFalse(quickFilterMatches(1, 2))
        assertFalse(quickFilterMatches(null, 2))
        assertFalse(quickFilterMatches(3, 2))
    }
}
