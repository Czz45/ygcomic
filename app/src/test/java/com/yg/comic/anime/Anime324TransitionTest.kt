package com.yg.comic.anime

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Anime324TransitionTest {
    // 播放页全屏铺满：不吃系统栏 inset（edge-to-edge）
    @Test
    fun playEntryIsFullBleed_noInset() {
        assertFalse(animeEntryConsumesSystemBarsInset(isPlayEntry = true))
    }

    // 目录/剧集/加载内容吃系统栏 inset，保证首页不被状态栏/导航栏遮挡且和退出落点一致
    @Test
    fun catalogEntryConsumesInset() {
        assertTrue(animeEntryConsumesSystemBarsInset(isPlayEntry = false))
    }
}
