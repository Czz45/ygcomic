package com.yg.comic.anime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 308 播放器：纯逻辑单测（手势/倍速/跳片头片尾/连播都要能算对，不靠真机碰运气）。 */
class AnimePlayerExtrasTest {

    @Test
    fun speedCyclesForwardAndBackward() {
        assertEquals(0.75f, nextAnimeSpeed(1f, forward = false), 0.001f)
        assertEquals(1.25f, nextAnimeSpeed(1f, forward = true), 0.001f)
        assertEquals(0.5f, nextAnimeSpeed(2f, forward = true), 0.001f)
        assertEquals(2f, nextAnimeSpeed(0.5f, forward = false), 0.001f)
        // 不认识的档位按 1x 起算
        assertEquals(1.25f, nextAnimeSpeed(0.9f, forward = true), 0.001f)
    }

    @Test
    fun speedLabelDropsTrailingZero() {
        assertEquals("1x", formatAnimeSpeed(1f))
        assertEquals("1.25x", formatAnimeSpeed(1.25f))
        assertEquals("0.75x", formatAnimeSpeed(0.75f))
        assertEquals("2x", formatAnimeSpeed(2f))
    }

    @Test
    fun skipTargetHitsIntroAndOutroOnly() {
        val settings = AnimePlayerSettings(skipIntroEnabled = true, introMs = 90_000L, skipOutroEnabled = true, outroMs = 60_000L)
        assertEquals(90_000L, animeSkipTarget(5_000L, 1_400_000L, settings))
        assertNull(animeSkipTarget(120_000L, 1_400_000L, settings))
        assertEquals(1_400_000L, animeSkipTarget(1_350_000L, 1_400_000L, settings))
        assertNull(animeSkipTarget(1_100_000L, 1_400_000L, settings))
    }

    @Test
    fun skipTargetIgnoredWhenDisabledOrUnknownDuration() {
        val settings = AnimePlayerSettings(skipIntroEnabled = false, introMs = 90_000L, skipOutroEnabled = true, outroMs = 60_000L)
        assertNull(animeSkipTarget(5_000L, 1_400_000L, settings))
        // 时长还没拿到（0）时不能误跳
        assertNull(animeSkipTarget(5_000L, 0L, settings.copy(skipIntroEnabled = true)))
        // 片尾比视频一半还长，说明数据不可信，不跳
        assertNull(animeSkipTarget(1_000L, 100_000L, settings.copy(skipIntroEnabled = false)))
    }

    @Test
    fun gestureRatiosClampAndSplitSides() {
        assertEquals(1f, animeGestureVolume(0.9f, 0.5f), 0.001f)
        assertEquals(0f, animeGestureVolume(0.1f, -0.5f), 0.001f)
        assertEquals(0.05f, animeGestureBrightness(0.05f, -0.5f), 0.001f)
        assertEquals(true, animeIsLeftSide(10f, 100f))
        assertEquals(false, animeIsLeftSide(60f, 100f))
        // 宽度异常时默认当左边，避免崩
        assertEquals(true, animeIsLeftSide(10f, 0f))
    }

    @Test
    fun nextEpisodeIndexStopsAtEnd() {
        assertEquals(1, animeNextEpisodeIndex(0, 3))
        assertNull(animeNextEpisodeIndex(2, 3))
        assertNull(animeNextEpisodeIndex(0, 0))
    }

    @Test
    fun horizontalSeekMapsFullWidthToTwoMinutes() {
        assertEquals(0L, animeSeekDeltaMs(0f))
        assertEquals(60_000L, animeSeekDeltaMs(0.5f))
        assertEquals(-120_000L, animeSeekDeltaMs(-1f))
    }
}
