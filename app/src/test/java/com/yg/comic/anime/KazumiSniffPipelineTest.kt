package com.yg.comic.anime

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 端到端接线回归:「静态解析无媒体 -> 应用主动注入 JS 嗅探本集入口 -> 结果接入原有 Media3 播放计划」。
 *
 * 这里的 ScriptedSniffer 返回由 KazumiSniff.parse 真实解析出的媒体(KazumiSniffTest 覆盖 JS hook 与校验),
 * 只替代无法在 JVM 单测里运行的真 WebView 宿主;它证明的是接线与错误分流,不是真源实播。
 */
class KazumiSniffPipelineTest {
    private val episode = AnimeEpisode(
        key = "show-1", showKey = "show", showTitle = "Show", number = 1,
        variants = listOf(AnimeVariant("src", "Site", "", pageUrl = "https://site.example/ep/1")),
    )
    private val sniffedPayload = """{"url":"https://site.example/v/ep1.m3u8","format":"hls","offsetMs":0,"requestId":1}"""

    private fun engine(secondPass: String): AnimeEngine {
        var mediaCalls = 0
        return AnimeEngine { text ->
            val request = Json.parseToJsonElement(text).jsonObject
            when (request.getValue("op").jsonPrimitive.content) {
                "plan" -> """{"data":{"episode_key":"show-1","source_id":"src","source_name":"Site","media_url":"https://site.example/v/ep1.m3u8","position_ms":0,"media_type":"hls"}}"""
                "kazumi_media" -> {
                    mediaCalls++
                    if (mediaCalls == 1) {
                        """{"data":{"request":{"url":"https://site.example/ep/1","json":false,"maxBytes":65536,"acceptMedia":true},"episode":null}}"""
                    } else secondPass
                }
                else -> error("Unexpected op")
            }
        }
    }

    private fun store(engine: AnimeEngine, sniffer: KazumiSniffer) = KazumiStore(
        engine, { """{"version":1}""" }, { }, load = { error("no download") },
        loadPage = { KazumiSearchPage("https://site.example/ep/1", "<html><script>player()</script></html>") },
        sniffer = sniffer,
    )

    private class ScriptedSniffer(
        private val payload: String,
        var failWith: String? = null,
    ) : KazumiSniffer {
        var cancelled = 0
        var released = 0
        override fun sniff(pageUrl: String, useLegacyParser: Boolean): KazumiSniff.Media {
            failWith?.let { throw AnimeEngineException(it) }
            return KazumiSniff.parse(payload, 1L)
        }
        override fun cancel() { cancelled++ }
        override fun release() { released++ }
    }

    private fun assertCode(expected: String, block: () -> Unit) {
        val error = runCatching(block).exceptionOrNull()
        if (error !is AnimeEngineException) fail("expected AnimeEngineException($expected), got ${error ?: "none"}")
        assertEquals(expected, (error as AnimeEngineException).code)
    }

    @Test
    fun sniffedMediaIsConnectedToExistingPlaybackPlan() {
        val sniffer = ScriptedSniffer(sniffedPayload)
        val engine = engine("""{"error":"kazumi_media_no_standard_tags"}""")
        val resolved = store(engine, sniffer).resolve(episode)

        val variant = resolved.variants.single()
        assertEquals("https://site.example/v/ep1.m3u8", variant.mediaUrl)
        assertEquals("hls", variant.mediaType)
        assertEquals(null, variant.pageUrl)
        assertEquals(episode.key, resolved.key) // 同一集身份未变

        val target = engine.plan(resolved, AnimeHistory(), AnimePlanOptions())
        assertEquals("https://site.example/v/ep1.m3u8", target.mediaUrl)
        assertEquals("hls", target.mediaType)
        val session = AnimePlaybackSession()
        session.select(episode.key)
        assertTrue(session.start(target) != null)
    }

    @Test
    fun accessAndIdentityErrorsAreNotTurnedIntoSniffing() {
        for (code in listOf("kazumi_access_restricted", "invalid_episode_key", "kazumi_cross_origin_page")) {
            val sniffer = ScriptedSniffer(sniffedPayload)
            assertCode(code) { store(engine("""{"error":"$code"}"""), sniffer).resolve(episode) }
            assertEquals("访问/身份错误不得触发嗅探", 0, sniffer.cancelled + sniffer.released)
        }
    }

    @Test
    fun snifferErrorIsPropagatedNotMasked() {
        val sniffer = ScriptedSniffer(sniffedPayload, failWith = "kazumi_timeout")
        assertCode("kazumi_timeout") { store(engine("""{"error":"kazumi_media_no_standard_tags"}"""), sniffer).resolve(episode) }
    }

    @Test
    fun withoutSnifferWebOnlyPageStillFailsAsBefore() {
        val store = KazumiStore(engine("""{"error":"kazumi_media_no_standard_tags"}"""),
            { """{"version":1}""" }, { }, load = { error("no download") },
            loadPage = { KazumiSearchPage("https://site.example/ep/1", "<html></html>") })
        assertCode("kazumi_media_no_standard_tags") { store.resolve(episode) }
    }

    @Test
    fun cancelAndReleaseAreForwardedToSniffer() {
        val sniffer = ScriptedSniffer(sniffedPayload)
        val store = store(engine("""{"error":"kazumi_media_no_standard_tags"}"""), sniffer)
        store.cancelSniff()
        store.releaseSniff()
        assertEquals(1, sniffer.cancelled)
        assertEquals(1, sniffer.released)
    }
}
