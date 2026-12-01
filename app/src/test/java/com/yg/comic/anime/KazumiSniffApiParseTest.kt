package com.yg.comic.anime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * /api/parse 这类"返回 JSON 里嵌真 m3u8"的解析接口回归。
 *
 * Win 端到端实测(DM84 dmbus.cc 第8集):播放页主文档无 video,跨域 iframe 里 bootstrap
 * 脚本 POST /api/parse,响应 {"code":200,"url":"https://.../index.m3u8"},再把 url 交给
 * artplayer+hls.js 播。真链藏在 JSON 字段里,不是 #EXTM3U 开头、也不是浏览器直接请求的
 * .m3u8,所以旧的"只看响应体是否 #EXTM3U / URL 是否 .m3u8"两道钩子都漏。
 *
 * [KazumiSniff.extractMediaUrl] 是纯提取函数:从一段响应体(可能是 JSON,也可能是
 * manifest)里认出候选媒体地址,最终的安全校验仍交给 [KazumiSniff.parse]。这里只验证提取,
 * 不替真机 WebView 下"已修通"的结论。
 */
class KazumiSniffApiParseTest {

    @Test
    fun extractsM3u8FromApiParseJson() {
        val body = """{"code":200,"msg":"成功","url":"https://play.example.com/20261122/35009/index.m3u8","ext":""}"""
        assertEquals(
            "https://play.example.com/20261122/35009/index.m3u8",
            KazumiSniff.extractMediaUrl(body),
        )
    }

    @Test
    fun extractsM3u8WithQueryAndUppercaseExtension() {
        val body = """{"code":200,"url":"https://cdn.example.com/v/STREAM.M3U8?token=abc&t=1"}"""
        assertEquals(
            "https://cdn.example.com/v/STREAM.M3U8?token=abc&t=1",
            KazumiSniff.extractMediaUrl(body),
        )
    }

    @Test
    fun extractsMp4FromJsonUrl() {
        val body = """{"code":0,"data":{"url":"https://cdn.example.com/movie/bbb.mp4"}}"""
        assertEquals("https://cdn.example.com/movie/bbb.mp4", KazumiSniff.extractMediaUrl(body))
    }

    @Test
    fun manifestBodyFallsBackToRequestUrl() {
        // 响应体本身就是 #EXTM3U manifest 时,直链是发起这次请求的 URL。
        assertEquals(
            "https://cdn.example.com/live/index.m3u8",
            KazumiSniff.extractMediaUrl("#EXTM3U\n#EXT-X-VERSION:3\n#EXTINF:10,", "https://cdn.example.com/live/index.m3u8"),
        )
    }

    @Test
    fun rejectsNonMediaJsonHtmlAndMalformed() {
        assertNull(KazumiSniff.extractMediaUrl("""{"code":200,"url":"https://example.com/page.html"}"""))
        assertNull(KazumiSniff.extractMediaUrl("<html><video src='x'></video></html>"))
        assertNull(KazumiSniff.extractMediaUrl("not json at all"))
        assertNull(KazumiSniff.extractMediaUrl("""{"code":500,"msg":"fail"}"""))
    }

    @Test
    fun viaEngineMapsParseApi() {
        assertEquals("kazumi_sniff_via_parse_api", KazumiSniff.viaEngine("parse_api"))
    }

    @Test
    fun injectionJsHooksJsonUrlField() {
        val js = KazumiSniff.injectionJs(7L, useLegacyParser = false)
        assertTrue("payload must be tagged via=parse_api for JSON url hits", js.contains("parse_api"))
        assertTrue("must look at response body url field", js.contains("url"))
    }
}
