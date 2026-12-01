package com.yg.comic.anime

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 293 回归：legacy 规则标记能从引擎 JSON 一路带出来，注入脚本在 iframe src
 * 上报前先 decodeVideoSource（把 query 里内嵌的 m3u8/mp4 解成真链）。
 * 接线只靠数据类字段 + 脚本行为 + 传参，安全校验仍由 KazumiSniff.parse 守住。
 */
class AnimeLegacyParserTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun episodeWithLegacyFlagIsDeserialized() {
        val raw = """{"key":"k","show_key":"s","show_title":"S","number":1,
            "variants":[],"use_legacy_parser":true}"""
        val ep = json.decodeFromString<AnimeEpisode>(raw)
        assertTrue("legacy flag from engine must be read", ep.useLegacyParser)
    }

    @Test
    fun episodeWithoutLegacyFlagDefaultsToFalse() {
        val raw = """{"key":"k","show_key":"s","show_title":"S","number":1,"variants":[]}"""
        val ep = json.decodeFromString<AnimeEpisode>(raw)
        assertEquals("missing flag defaults to false", false, ep.useLegacyParser)
    }

    @Test
    fun legacyInjectionDecodesIframeSrcBeforeReport() {
        val js = KazumiSniff.injectionJs(7L, useLegacyParser = true)
        assertTrue("legacy JS must decode before report", js.contains("decodeSrc"))
        assertTrue("decode must URL-decode embedded query", js.contains("decodeURIComponent"))
        assertTrue("decoded src must be reported through iframe path", js.contains("report(decodeSrc(s)"))
        assertTrue(js.contains("MutationObserver"))
    }

    @Test
    fun modernInjectionHasNoLegacyDecoder() {
        val js = KazumiSniff.injectionJs(7L, useLegacyParser = false)
        assertTrue("modern JS must not carry legacy decoder", !js.contains("decodeSrc"))
    }
}
