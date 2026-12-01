package com.yg.comic.ui.anime

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

/** 312：播放页封面背景/放大过渡的纯函数回归。 */
internal class AnimeWatchCoverTest {

    @Test
    fun blurSampleSize_keepsAspectAndCapsLongestEdge() {
        assertEquals(10 to 18, blurSampleSize(1080, 1920, 18))
        assertEquals(18 to 9, blurSampleSize(100, 50, 18))
    }

    @Test
    fun blurSampleSize_invalidFallsBackToOne() {
        assertEquals(1 to 1, blurSampleSize(0, 0, 18))
        assertEquals(1 to 1, blurSampleSize(-5, 10, 18))
    }

    @Test
    fun coverIntroScale_mapsEndpoints() {
        assertEquals(0.72f, coverIntroScale(0f), 0f)
        assertEquals(0.86f, coverIntroScale(0.5f), 0.0001f)
        assertEquals(1.0f, coverIntroScale(1f), 0f)
        // 越界钳制
        assertEquals(0.72f, coverIntroScale(-1f), 0f)
        assertEquals(1.0f, coverIntroScale(2f), 0f)
    }

    @Test
    fun coverIntroAlpha_holdsThenFades() {
        assertEquals(1f, coverIntroAlpha(0f), 0f)
        assertEquals(1f, coverIntroAlpha(0.55f), 0f)
        assertEquals(0.5f, coverIntroAlpha(0.775f), 0.0001f)
        assertEquals(0f, coverIntroAlpha(1f), 0f)
    }

    @Test
    fun coverFlightLerp_mapsEndpointsAndClamps() {
        // 315：封面飞行单轴插值——起点、终点、中点、越界钳制。
        assertEquals(10f, coverFlightLerp(10f, 110f, 0f), 0f)
        assertEquals(110f, coverFlightLerp(10f, 110f, 1f), 0f)
        assertEquals(60f, coverFlightLerp(10f, 110f, 0.5f), 0.0001f)
        assertEquals(10f, coverFlightLerp(10f, 110f, -0.3f), 0f)
        assertEquals(110f, coverFlightLerp(10f, 110f, 1.7f), 0f)
    }

    @Test
    fun pageShellScale_startsAtCardWidthEndsAtFull() {
        // 317：整页展开——起点缩放=卡片宽/整屏宽，终点铺满 1.0。
        assertEquals(0.25f, pageShellScale(100f, 400f, 0f), 0.0001f)
        assertEquals(1f, pageShellScale(100f, 400f, 1f), 0.0001f)
        assertEquals(0.625f, pageShellScale(100f, 400f, 0.5f), 0.0001f)
        // 越界钳制
        assertEquals(0.25f, pageShellScale(100f, 400f, -1f), 0.0001f)
        assertEquals(1f, pageShellScale(100f, 400f, 2f), 0.0001f)
        // 非法整屏宽退化为 1（不缩放）
        assertEquals(1f, pageShellScale(100f, 0f, 0.5f), 0f)
    }

    @Test
    fun pageShellTranslation_reclaimsToZero() {
        // 317：整页位移——从卡片左上偏移回收到 0（p=1 时贴齐整屏）。
        assertEquals(60f, pageShellTranslation(60f, 0f), 0f)
        assertEquals(0f, pageShellTranslation(60f, 1f), 0f)
        assertEquals(30f, pageShellTranslation(60f, 0.5f), 0.0001f)
        assertEquals(0f, pageShellTranslation(60f, 2f), 0f)
    }

    @Test
    fun fallbackShellScale_zoomsFromSlightDownToFull() {
        // 317：找不到卡片时的降级——从 0.92 倍轻微放大到 1.0。
        assertEquals(0.92f, fallbackShellScale(0f), 0.0001f)
        assertEquals(1f, fallbackShellScale(1f), 0f)
        assertEquals(0.96f, fallbackShellScale(0.5f), 0.0001f)
    }

    @Test
    fun shellCornerRadius_interpolatesCardCornerToZero() {
        // 319：整页壳圆角——p=0 时=卡片圆角，p=1 铺满时=0，退出反向。
        assertEquals(12f, shellCornerRadius(12.dp, 0f).value, 0.0001f)
        assertEquals(6f, shellCornerRadius(12.dp, 0.5f).value, 0.0001f)
        assertEquals(0f, shellCornerRadius(12.dp, 1f).value, 0.0001f)
        // 越界钳制
        assertEquals(12f, shellCornerRadius(12.dp, -1f).value, 0.0001f)
        assertEquals(0f, shellCornerRadius(12.dp, 2f).value, 0.0001f)
    }
}
