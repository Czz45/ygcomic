package com.yg.comic.anime

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * Regression for "点集后由 YGComic 原生播放器直接获取媒体".
 *
 * A Kazumi rule whose episode page has no static <video>/<source> tag and no
 * third-party-playback API has no legal native media source. The store must
 * surface a clear "no native media" failure and must NEVER hand a plain web
 * page back to the caller as if it were playable (that was the 0.1.275 web
 * player detour, which the user rejected).
 */
class KazumiNativePlaybackTest {
    private val episode = AnimeEpisode(
        key = "show-1",
        showKey = "show",
        showTitle = "Show",
        number = 1,
        variants = listOf(AnimeVariant("src", "Site", "", pageUrl = "https://site.example/ep/1")),
    )

    private fun storeWithWebOnlyPage(): KazumiStore {
        var mediaCalls = 0
        val engine = AnimeEngine { text ->
            val request = Json.parseToJsonElement(text).jsonObject
            when (request.getValue("op").jsonPrimitive.content) {
                "kazumi_media" -> {
                    mediaCalls++
                    if (mediaCalls == 1) {
                        // First pass: no direct media, only a public page plan to fetch.
                        """{"data":{"request":{"url":"https://site.example/ep/1","json":false,"maxBytes":65536,"acceptMedia":true},"episode":null}}"""
                    } else {
                        // Second pass: page fetched, but no static <video>/<source> media tag.
                        """{"error":"kazumi_media_no_standard_tags"}"""
                    }
                }
                else -> error("Unexpected op")
            }
        }
        return KazumiStore(
            engine,
            { """{"version":1}""" },
            { },
            load = { error("Unexpected download") },
            loadPage = { KazumiSearchPage("https://site.example/ep/1", "<html><body>Episode 1</body></html>") },
        )
    }

    private val nativeEpisodeJson = """{"data":{"episode":{"key":"show-1","show_key":"show","show_title":"Show","number":1,"variants":[{"source_id":"src","source_name":"Site","media_url":"https://site.example/v.mp4"}]}}}"""

    @Test fun webOnlyEpisodeIsRejectedAsUnsupportedNativeMedia() {
        val error = runCatching { storeWithWebOnlyPage().resolve(episode) }.exceptionOrNull()
        assertNotNull("resolve must fail instead of returning a web page as playback", error)
        assertEquals("kazumi_media_no_standard_tags", (error as AnimeEngineException).code)
    }

    @Test fun directLinkEpisodeIsResolvedForNativePlayer() {
        val engine = AnimeEngine { nativeEpisodeJson }
        val store = KazumiStore(engine, { """{"version":1}""" }, { }, load = { error("no download") })
        val resolved = store.resolve(episode)
        assertEquals("https://site.example/v.mp4", resolved.variants.single().mediaUrl)
    }

    @Test fun staticVideoTagEpisodeIsResolvedForNativePlayer() {
        var mediaCalls = 0
        val engine = AnimeEngine { text ->
            val request = Json.parseToJsonElement(text).jsonObject
            assertEquals("kazumi_media", request.getValue("op").jsonPrimitive.content)
            mediaCalls++
            if (mediaCalls == 1) {
                """{"data":{"request":{"url":"https://site.example/ep/1","json":false,"maxBytes":65536,"acceptMedia":true},"episode":null}}"""
            } else nativeEpisodeJson
        }
        val store = KazumiStore(engine, { """{"version":1}""" }, { }, load = { error("no download") },
            loadPage = { KazumiSearchPage("https://site.example/ep/1", "<html><video src='v.mp4'></video></html>") })
        val resolved = store.resolve(episode)
        assertEquals("https://site.example/v.mp4", resolved.variants.single().mediaUrl)
        assertEquals(2, mediaCalls)
    }
}
