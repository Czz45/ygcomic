package com.yg.comic.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ReadingActivityLogicTest {
    @Test fun formatsLongDurationForHistoryAndRanking() {
        assertEquals("0 分钟", formatActivityDuration(0L))
        assertEquals("1 秒", formatActivityDuration(1L))
        assertEquals("59 秒", formatActivityDuration(59_999L))
        assertEquals("1 分钟", formatActivityDuration(60_000L))
        assertEquals("59 分钟", formatActivityDuration(3_599_999L))
        assertEquals("1 小时", formatActivityDuration(3_600_000L))
        assertEquals("1 小时 30 分", formatActivityDuration(5_400_000L))
    }

    @Test fun formatsShortDurationForBarsAndHeatmap() {
        assertEquals("0s", formatActivityDurationShort(0L))
        assertEquals("1s", formatActivityDurationShort(1L))
        assertEquals("59s", formatActivityDurationShort(59_999L))
        assertEquals("1m", formatActivityDurationShort(60_000L))
        assertEquals("1h", formatActivityDurationShort(3_600_000L))
        assertEquals("1h30m", formatActivityDurationShort(5_400_000L))
    }

    @Test fun heatmapLevelUsesAtLeastOneMinuteScaleAndFourBuckets() {
        assertEquals(0, heatmapLevel(0L, maxMs = 4 * 60_000L))
        assertEquals(1, heatmapLevel(30_000L, maxMs = 4 * 60_000L))
        assertEquals(4, heatmapLevel(60_000L, maxMs = 0L))
        assertEquals(2, heatmapLevel(2 * 60_000L, maxMs = 4 * 60_000L))
        assertEquals(3, heatmapLevel(3 * 60_000L, maxMs = 4 * 60_000L))
        assertEquals(4, heatmapLevel(4 * 60_000L, maxMs = 4 * 60_000L))
    }
}