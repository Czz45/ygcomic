package com.yg.comic.anime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 补齐"原版有、我们移植漏掉"的两套解析器脚本的回归:
 *  - 新解析器(useLegacyParser=false):除了 video 标签,还 hook XHR/fetch 的响应体,
 *    只要以 #EXTM3U 开头就把该 URL 以 hls 格式回传 —— iframe 内 hls.js 动态请求的关键。
 *  - legacy 解析器(useLegacyParser=true):MutationObserver 盯所有 iframe src + 定时轮询,
 *    回传 iframe 地址。
 * 两套都必须沿用 [KazumiSniff.parse] 的 requestId 绑定、public https 与格式白名单,
 * 不能因为 hook 放宽就把安全校验删掉。
 */
class KazumiSniffParserTest {
    private fun assertCode(expected: String, block: () -> Unit) {
        val error = runCatching(block).exceptionOrNull()
        if (error !is AnimeEngineException) fail("expected AnimeEngineException($expected), got ${error ?: "no exception"}")
        assertEquals(expected, (error as AnimeEngineException).code)
    }

    @Test
    fun modernParserHooksXhrFetchResponseTextAndSkipsBlob() {
        val js = KazumiSniff.injectionJs(7L, useLegacyParser = false)
        assertTrue(js.contains("XMLHttpRequest"))
        assertTrue(js.contains("Response"))
        assertTrue(js.contains("fetch"))
        assertTrue(js.contains("text"))
        assertTrue(js.contains("#EXTM3U"))
        // blob: 不是可用直链,必须显式跳过
        assertTrue(js.contains("blob:"))
        // 原有 video 标签 hook 不能丢
        assertTrue(js.contains("HTMLMediaElement"))
        assertTrue(js.contains("setAttribute"))
        assertTrue(js.contains(KazumiSniff.BRIDGE_NAME))
    }

    @Test
    fun legacyParserWatchesIframeSrcWithMutationObserverAndPolling() {
        val js = KazumiSniff.injectionJs(7L, useLegacyParser = true)
        assertTrue(js.contains("MutationObserver"))
        assertTrue(js.contains("iframe"))
        assertTrue(js.contains("setInterval"))
        assertTrue(js.contains(KazumiSniff.BRIDGE_NAME))
        assertTrue(js.contains("requestId"))
    }

    @Test
    fun extm3uPayloadWithDeclaredHlsAndQueryIsAccepted() {
        // hls.js 动态 m3u8 常带查询参数不是 .m3u8 结尾:显式 format=hls 必须被收。
        val media = KazumiSniff.parse(
            """{"url":"https://site.example/v/hls?id=6290-1-8&token=abc","format":"hls","offsetMs":0,"requestId":7}""",
            7L,
        )
        assertEquals("hls", media.mediaType)
        assertEquals("https://site.example/v/hls?id=6290-1-8&token=abc", media.url)
    }

    @Test
    fun securityGuardsStillHoldForNetworkHooks() {
        // 放宽格式判定不能连带删掉 requestId 绑定、public https、格式白名单。
        assertCode("kazumi_sniff_stale") {
            KazumiSniff.parse("""{"url":"https://site.example/v.m3u8","format":"hls","requestId":6}""", 7L)
        }
        assertCode("kazumi_unsupported_media") {
            KazumiSniff.parse("""{"url":"http://site.example/v.m3u8","format":"hls","requestId":7}""", 7L)
        }
        assertCode("kazumi_unsupported_media") {
            KazumiSniff.parse("""{"url":"https://127.0.0.1/v.m3u8","format":"hls","requestId":7}""", 7L)
        }
        assertCode("kazumi_unsupported_media") {
            KazumiSniff.parse("""{"url":"https://site.example/v.abc","format":"webp","requestId":7}""", 7L)
        }
    }
}
