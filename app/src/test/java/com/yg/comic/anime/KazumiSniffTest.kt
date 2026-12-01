package com.yg.comic.anime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Regression for "点集后用与原版等价的 WebView 嗅探拿到本集视频地址，再交给自带播放器".
 *
 * The parse entry is the JSON payload delivered by the app-injected sniff bridge
 * (the same shape the injected JS emits when it observes a <video> source). The
 * [KazumiSniff] core parses + validates it (public https, supported format,
 * current-request binding), and the result feeds the existing plan/session path.
 * Stale callbacks, http/private/unsupported destinations are explicitly rejected.
 */
class KazumiSniffTest {
    private val entry = "https://site.example/watch/1/1"

    private fun assertCode(expected: String, code: String, block: () -> Unit) {
        val error = runCatching(block).exceptionOrNull()
        if (error !is AnimeEngineException) {
            fail("expected AnimeEngineException($expected), got ${error ?: "no exception"}")
        }
        assertEquals(expected, (error as AnimeEngineException).code)
    }

    @Test
    fun injectionJsHooksVideoSrcAndBindsRequestId() {
        val js = KazumiSniff.injectionJs(7L)
        assertTrue(js.contains("HTMLMediaElement"))
        assertTrue(js.contains("setAttribute"))
        assertTrue(js.contains(KazumiSniff.BRIDGE_NAME))
        assertTrue(js.contains("requestId"))
    }

    @Test
    fun sniffResultFeedsExistingPlaybackPlan() {
        val media = KazumiSniff.parse(
            """{"url":"https://site.example/v/ep1.m3u8","format":"hls","offsetMs":0,"requestId":7}""",
            7L,
        )
        assertEquals("hls", media.mediaType)
        assertEquals(0L, media.offsetMs)

        val episode = AnimeEpisode(
            key = "e1", showKey = "s", showTitle = "S", number = 1,
            variants = listOf(AnimeVariant("src", "Site", "", pageUrl = entry)),
        )
        val resolved = episode.copy(variants = listOf(episode.variants.first().copy(
            mediaUrl = media.url, pageUrl = null, mediaType = media.mediaType,
        )))
        val engine = AnimeEngine {
            """{"data":{"episode_key":"e1","source_id":"src","source_name":"Site","media_url":"https://site.example/v/ep1.m3u8","position_ms":0,"media_type":"hls"}}"""
        }
        val target = engine.plan(resolved, AnimeHistory(), AnimePlanOptions())
        assertEquals("https://site.example/v/ep1.m3u8", target.mediaUrl)
        assertEquals("hls", target.mediaType)

        val session = AnimePlaybackSession()
        session.select("e1")
        assertNotNull(session.start(target))
    }

    @Test
    fun staleHttpPrivateAndUnsupportedDestinationsAreRejected() {
        assertCode("kazumi_sniff_stale", "stale") {
            KazumiSniff.parse("""{"url":"https://site.example/v.m3u8","format":"hls","requestId":6}""", 7L)
        }
        assertCode("kazumi_unsupported_media", "http") {
            KazumiSniff.parse("""{"url":"http://site.example/v.m3u8","format":"hls","requestId":7}""", 7L)
        }
        assertCode("kazumi_unsupported_media", "private") {
            KazumiSniff.parse("""{"url":"https://127.0.0.1/v.m3u8","format":"hls","requestId":7}""", 7L)
        }
        assertCode("kazumi_unsupported_media", "unsupported format") {
            KazumiSniff.parse("""{"url":"https://site.example/v.flv","format":"flv","requestId":7}""", 7L)
        }
    }

    @Test
    fun formatIsInferredFromUrlWhenBridgeOmitsIt() {
        val media = KazumiSniff.parse("""{"url":"https://site.example/ep2.mp4","requestId":1}""", 1L)
        assertEquals("mp4", media.mediaType)
        assertEquals("https://site.example/ep2.mp4", media.url)
    }
}
