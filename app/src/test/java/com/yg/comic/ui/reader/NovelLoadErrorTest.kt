package com.yg.comic.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 小说阅读器加载失败兜底：
 * 目录拉取失败后虽然 loaded=true、pages 为空，也必须显示失败原因（不能继续只显示骨架屏）。
 */
class NovelLoadErrorTest {

    @Test
    fun loadedWithEmptyPages_showsLoadError() {
        assertEquals(
            "目录加载失败：timed out",
            novelReaderLoadErrorText(
                loadError = "目录加载失败：timed out",
                netStatus = "目录加载失败：timed out",
                loaded = true,
                hasPages = false,
            ),
        )
    }

    @Test
    fun loadedWithEmptyPagesAndLegacyStatus_stillShowsFailure() {
        assertEquals(
            "目录加载失败：连接失败",
            novelReaderLoadErrorText(
                loadError = "",
                netStatus = "目录加载失败：连接失败",
                loaded = true,
                hasPages = false,
            ),
        )
    }

    @Test
    fun loadingWithoutError_staysInSkeletonState() {
        assertEquals(
            "",
            novelReaderLoadErrorText(
                loadError = "",
                netStatus = "正在获取目录…",
                loaded = false,
                hasPages = false,
            ),
        )
    }

    @Test
    fun loadedEmptyBook_showsNoTextMessage() {
        assertEquals(
            "这本书没有可显示的文本",
            novelReaderLoadErrorText(
                loadError = "",
                netStatus = "",
                loaded = true,
                hasPages = false,
            ),
        )
    }

    @Test
    fun loadErrorIsShownEvenWhenStalePagesExist() {
        assertEquals(
            "目录为空：书源可能已失效，或源站暂时异常",
            novelReaderLoadErrorText(
                loadError = "目录为空：书源可能已失效，或源站暂时异常",
                netStatus = "",
                loaded = false,
                hasPages = true,
            ),
        )
    }
}