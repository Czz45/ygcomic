package com.yg.comic.ui.anime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 331：番剧播放页宽屏左右两栏的断点与权重。 */
class Anime331WideTest {

    @Test
    fun phonePortrait_isNotWideTwoColumn() {
        assertFalse(animeUsesWideTwoColumn(411, isLandscape = false))
        assertFalse(animeUsesWideTwoColumn(411, isLandscape = true))
        assertFalse(animeUsesWideTwoColumn(599, isLandscape = true))
    }

    @Test
    fun tabletLandscape_isWideTwoColumn() {
        assertTrue(animeUsesWideTwoColumn(600, isLandscape = true))
        assertTrue(animeUsesWideTwoColumn(1280, isLandscape = true))
    }

    @Test
    fun tabletPortrait_isNotWideTwoColumn() {
        assertFalse(animeUsesWideTwoColumn(600, isLandscape = false))
        assertFalse(animeUsesWideTwoColumn(800, isLandscape = false))
    }

    @Test
    fun orientation_usesWidthAgainstHeight() {
        assertTrue(animeIsLandscape(1280, 800))
        assertFalse(animeIsLandscape(800, 1280))
        assertFalse(animeIsLandscape(800, 800))
    }

    /** 左播放器 0.6 / 右信息 0.4，两栏权重和为 1，保证撑满整宽不留缝。 */
    @Test
    fun weights_splitFullWidth() {
        assertEquals(0.6f, ANIME_WIDE_PLAYER_WEIGHT, 0.0001f)
        assertEquals(0.4f, ANIME_WIDE_CONTENT_WEIGHT, 0.0001f)
        assertEquals(1.0f, ANIME_WIDE_PLAYER_WEIGHT + ANIME_WIDE_CONTENT_WEIGHT, 0.0001f)
    }

    @Test
    fun breakpointMatchesGlobalWide() {
        assertEquals(600, ANIME_WIDE_MIN_DP)
    }
}
