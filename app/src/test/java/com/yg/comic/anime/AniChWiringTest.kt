package com.yg.comic.anime

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AniCh 第一阶段 JVM 侧接线测试：核心解码在 Rust（已单测），这里只验
 * ①总开关切换 ②Kotlin→Rust wire op 协议 ③域名兜底 ④首页三档映射与封面过滤。
 */
class AniChWiringTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test fun sourcePolicyDefaultsToAniChAndCanSwitchBack() {
        assertTrue(AniChSourcePolicy.useAniCh(null))       // 默认 AniCh
        assertTrue(AniChSourcePolicy.useAniCh(""))
        assertTrue(AniChSourcePolicy.useAniCh("weird"))
        assertTrue(AniChSourcePolicy.useAniCh("ANICH"))
        assertFalse(AniChSourcePolicy.useAniCh("kazumi"))  // 一键切回 301
        assertFalse(AniChSourcePolicy.useAniCh(" KaZuMi "))
    }

    @Test fun engineCallsCorrectWireOpsAndParsesReplies() {
        val seen = mutableListOf<String>()
        val engine = AnimeEngine { raw ->
            val req = json.parseToJsonElement(raw).jsonObject
            val op = req["op"]!!.jsonPrimitive.content
            seen += op
            when (op) {
                "anich_decode_latest" -> """{"data":{"items":[{"id":37499,"episode":155,"image":"https://wework.qpic.cn/a.jpg","title":"百炼成神3","name":"第155集"}]}}"""
                "anich_decode_vod" -> """{"data":{"links":[{"url":"https://akua.girigirilove.com/a.m3u8","caption":"08(简中)"}]}}"""
                "anich_resolve_apis" -> """{"data":{"endpoints":["https://anich.sends.eu.org","https://api.500403.xyz"]}}"""
                else -> """{"error":"unexpected_op"}"""
            }
        }
        val items = engine.anichDecodeLatest("[1,2,3]")
        assertEquals(1, items.size)
        assertEquals("百炼成神3", items[0].title)
        assertEquals(37499, items[0].id)

        val links = engine.anichDecodeVod("[10,20]")
        assertEquals(1, links.size)
        assertTrue(links[0].url.endsWith(".m3u8"))

        val endpoints = engine.anichResolveApis("{\"baseUrl\":\"x\"}")
        assertEquals(2, endpoints.size)
        assertEquals("https://anich.sends.eu.org", endpoints[0])

        assertEquals(listOf("anich_decode_latest", "anich_decode_vod", "anich_resolve_apis"), seen)
    }

    @Test fun browseMapsAniChLatestToBangumiTitlesAndDropsNonHttpsCover() {
        val engine = fakeEngineForLatest()
        // 注入 OkHttp：拦截 latest 请求，返回一段假 protobuf 字节（Rust 解码在 JVM stub 里由 fakeEngine 代替）。
        val client = OkHttpClient.Builder().addInterceptor { chain: Interceptor.Chain ->
            val resp = Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK")
                .body("""[8,1]""".toResponseBody("application/octet-stream".toMediaType()))
                .build()
            resp
        }.build()
        val catalog = AniChCatalog(engine, record = {}, injectedClient = client)
        // runBlocking 触发 browse（IO dispatcher 在 JVM 可用）
        val titles = kotlinx.coroutines.runBlocking { catalog.browse(BangumiMode.Season) }
        assertEquals(2, titles.size)
        assertEquals("番剧A", titles[0].chinese)
        assertEquals("第1集", titles[0].summary)
        assertEquals("https://wework.qpic.cn/a.jpg", titles[0].cover)
        assertNull(titles[1].cover) // http 封面被过滤
    }

    @Test fun browseFallsBackToEmptyWhenAllEndpointsFail() {
        val engine = AnimeEngine { """{"error":"anich_bad_body"}" """ }
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(500).message("err").body("".toResponseBody("text/plain".toMediaType()))
                .build()
        }.build()
        val catalog = AniChCatalog(engine, record = {}, injectedClient = client)
        val titles = kotlinx.coroutines.runBlocking { catalog.browse(BangumiMode.Season) }
        assertTrue(titles.isEmpty())
    }

    /** 第二阶段：detail/episodes wire op 正确调用+解析 reply。 */
    @Test fun engineCallsDetailAndEpisodesWireOps() {
        val seen = mutableListOf<String>()
        val engine = AnimeEngine { raw ->
            val op = json.parseToJsonElement(raw).jsonObject["op"]!!.jsonPrimitive.content
            seen += op
            when (op) {
                "anich_decode_detail" -> """{"data":{"detail":{"id":39419,"title":"学生会也有洞！","episode":8,"episodes_total":12,"status":"standard"}}}"""
                "anich_decode_episodes" -> """{"data":{"items":[{"number":1,"available":true,"title":"第1集"},{"number":9,"available":false,"title":"第9集"}]}}"""
                "anich_decode_list" -> """{"data":{"items":[{"id":40043,"episode":1,"title":"Crossing borders","name":"第1集"}]}}"""
                else -> """{"error":"unexpected_op"}"""
            }
        }
        val detail = engine.anichDecodeDetail("{}")
        assertEquals(39419, detail.id)
        assertEquals(12, detail.episodesTotal)
        val episodes = engine.anichDecodeEpisodes("[1,2]")
        assertEquals(2, episodes.size)
        assertTrue(episodes[0].available)
        assertFalse(episodes[1].available)
        val list = engine.anichDecodeList("[3]")
        assertEquals("Crossing borders", list[0].title)
        assertEquals(listOf("anich_decode_detail", "anich_decode_episodes", "anich_decode_list"), seen)
    }

    /** 第二阶段：三档 mode 分流——Popular 走 list?type=tv，Season/Schedule 走 latest。 */
    @Test fun browseRoutesByMode() {
        val seenPaths = mutableListOf<String>()
        val engine = AnimeEngine { """{"data":{"items":[{"id":1,"episode":1,"title":"番","name":"第1集","airdate":1750000000}]}}""" }
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            seenPaths += chain.request().url.encodedPath + "?" + (chain.request().url.query ?: "")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body("""[8,1]""".toResponseBody("application/octet-stream".toMediaType()))
                .build()
        }.build()
        val catalog = AniChCatalog(engine, record = {}, injectedClient = client)
        kotlinx.coroutines.runBlocking {
            catalog.browse(BangumiMode.Season)
            catalog.browse(BangumiMode.Popular)
            catalog.browse(BangumiMode.Schedule)
        }
        // 第一、三档是 latest，热门是 list?type=tv
        assertEquals("/bangumi/latest", seenPaths[0].substringBefore("?"))
        assertTrue(seenPaths[1].contains("type=tv"))
        assertEquals("/bangumi/latest", seenPaths[2].substringBefore("?"))
    }

    /** 第二阶段：VOD 真线路转 AnimeVariant，mediaType 按 m3u8/mp4 推（喂 AnimeVideo 选 MediaSource）。 */
    @Test fun vodLinksToVariantsInfersMediaType() {
        val engine = AnimeEngine { """{"error":"unused"}""" }
        val catalog = AniChCatalog(engine, record = {})
        val variants = catalog.vodLinksToVariants(listOf(
            AniChVodLink("https://cdn.example/a.m3u8", "08(简中)"),
            AniChVodLink("https://cdn.example/b.mp4?token=x", "1080P"),
            AniChVodLink("https://cdn.example/video/123", "未知"),
        ), 8)
        assertEquals(3, variants.size)
        assertEquals("hls", variants[0].mediaType)
        assertEquals("mp4", variants[1].mediaType)
        assertNull(variants[2].mediaType)
        assertEquals("08(简中)", variants[0].sourceName)
        assertEquals("anich:8:0", variants[0].sourceId)
        assertTrue(variants.all { it.pageUrl == null })
    }

    /** 307：搜索走 AniCh 自己的 /bangumi/search（带 skip），结果带 ANICH 标记 → 点进去走 AniCh 播放链路。 */
    @Test fun searchUsesAniChEndpointAndMarksTitlesAsAniCh() {
        val seen = mutableListOf<okhttp3.HttpUrl>()
        val engine = AnimeEngine { """{"data":{"items":[{"id":39419,"episode":8,"title":"学生会也有洞！","name":"第8集","image":"https://wework.qpic.cn/a.jpg"}]}}""" }
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            seen += chain.request().url
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body("""[8,1]""".toResponseBody("application/octet-stream".toMediaType()))
                .build()
        }.build()
        val catalog = AniChCatalog(engine, record = {}, injectedClient = client)
        val titles = kotlinx.coroutines.runBlocking { catalog.search("学生会") }
        assertEquals(1, seen.size)
        assertEquals("/bangumi/search", seen[0].encodedPath)
        assertEquals("学生会", seen[0].queryParameter("keyword")) // 关键词正确带上且编码往返无损
        assertEquals("0", seen[0].queryParameter("skip"))        // skip 必须带，漏了接口会 500
        assertEquals(1, titles.size)
        assertEquals("学生会也有洞！", titles[0].chinese)
        assertTrue(titles[0].isAniCh)
        assertEquals(39419, titles[0].id)
    }

    /** 查无结果/接口拒绝时返回空表而不是抛错，搜索框不该因此报红。 */
    @Test fun searchReturnsEmptyWhenAniChRejects() {
        val engine = AnimeEngine { """{"error":"anich_bad_body"}" """ }
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(500).message("err")
                .body("""{"error":true,"message":"unauthorized"}""".toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        val catalog = AniChCatalog(engine, record = {}, injectedClient = client)
        assertTrue(kotlinx.coroutines.runBlocking { catalog.search("zzzznotexist") }.isEmpty())
        assertTrue(kotlinx.coroutines.runBlocking { catalog.search("   ") }.isEmpty())
    }

    private fun fakeEngineForLatest(): AnimeEngine = AnimeEngine { raw ->
        val req = json.parseToJsonElement(raw).jsonObject
        when (req["op"]!!.jsonPrimitive.content) {
            "anich_decode_latest" -> """{"data":{"items":[
                {"id":1,"episode":1,"image":"https://wework.qpic.cn/a.jpg","title":"番剧A","name":"第1集"},
                {"id":2,"episode":2,"image":"http://plain.example.com/b.jpg","title":"番剧B","name":"第2集"}
            ]}}"""
            else -> """{"error":"unexpected_op"}"""
        }
    }
}
