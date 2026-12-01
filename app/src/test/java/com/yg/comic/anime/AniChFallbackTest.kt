package com.yg.comic.anime

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 309：首页/搜索不能因为「拉 GitHub 域名配置 + 两个域名各等 15 秒」而一直转圈。
 * 这里锁死三件事：①域名优先用缓存、接口请求直接打到缓存域名；②全部域名失败返回 null（上层切备用源）；
 * ③接口正常但没内容返回空表（不该触发兜底）；④30 分钟节流，不重复拉 GitHub。
 */
class AniChFallbackTest {
    private val json = Json { ignoreUnknownKeys = true }

    private class Cache(
        var endpoints: List<String> = emptyList(),
        var refreshedAt: Long = 0L,
    ) : AniChEndpointCache {
        var written: List<String>? = null
        override fun readEndpoints(): List<String> = endpoints
        override fun writeEndpoints(endpoints: List<String>) { written = endpoints; this.endpoints = endpoints }
        override fun readRefreshedAt(): Long = refreshedAt
        override fun writeRefreshedAt(at: Long) { refreshedAt = at }
    }

    private fun engineReturning(itemsJson: String) = AnimeEngine { raw ->
        val op = json.parseToJsonElement(raw).jsonObject["op"]!!.jsonPrimitive.content
        when (op) {
            "anich_decode_latest", "anich_decode_list" -> itemsJson
            "anich_resolve_apis" -> """{"data":{"endpoints":["https://fresh.example"]}}"""
            else -> """{"error":"unexpected_op"}"""
        }
    }

    private fun clientRecording(
        urls: MutableList<String>,
        code: Int = 200,
        body: String = "[8,1]",
        githubBody: String? = null,
    ): OkHttpClient {
        val hits = AtomicInteger()
        return OkHttpClient.Builder().addInterceptor { chain: Interceptor.Chain ->
            val timestamped = chain.request().url.toString()
            urls += timestamped
            hits.incrementAndGet()
            val payload = if (githubBody != null && timestamped.contains("api.github.com")) githubBody else body
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(code).message(if (code == 200) "OK" else "ERR")
                .body(payload.toResponseBody("application/octet-stream".toMediaType()))
                .build()
        }.build()
    }

    /** AniCh 条目字段齐全的假解码结果（缺字段会让 Rust 侧解码当空表）。 */
    private val oneItem = """{"data":{"items":[{"id":7,"episode":1,"image":"https://wework.qpic.cn/a.jpg","title":"番剧A","name":"第1集"}]}}"""

    @Test fun browseUsesCachedEndpointsInsteadOfBuiltin() {
        val urls = mutableListOf<String>()
        val cache = Cache(endpoints = listOf("https://cached.example"))
        val catalog = AniChCatalog(engineReturning(oneItem),
            record = {}, injectedClient = clientRecording(urls), cache = cache)

        assertEquals(listOf("https://cached.example"), catalog.currentEndpoints())
        val titles = runBlocking { catalog.browse(BangumiMode.Season) }

        assertEquals(1, titles.size)
        assertEquals(7, titles[0].id)
        assertTrue(urls.single().startsWith("https://cached.example/bangumi/latest"))
        // 首页路径上不许出现 GitHub 请求（以前就是这里同步拉 api.json 导致干等）
        assertTrue(urls.none { it.contains("api.github.com") })
    }

    @Test fun allEndpointsFailingReturnsNullSoUpperLayerCanFallBack() {
        val urls = mutableListOf<String>()
        val catalog = AniChCatalog(engineReturning("{}"), record = {},
            injectedClient = clientRecording(urls, code = 500), cache = Cache())
        assertNull(runBlocking { catalog.browseOrNull(BangumiMode.Season) })
        assertNull(runBlocking { catalog.searchOrNull("进击", 0) })
        // 两个内置域名都试过才放弃
        assertEquals(4, urls.size)
    }

    @Test fun reachableButEmptyCatalogIsNotTreatedAsFailure() {
        val catalog = AniChCatalog(engineReturning("""{"data":{"items":[]}}"""), record = {},
            injectedClient = clientRecording(mutableListOf()), cache = Cache())
        val result = runBlocking { catalog.browseOrNull(BangumiMode.Popular) }
        assertNotNull(result)
        assertTrue(result!!.isEmpty())
    }

    @Test fun refreshWritesResolvedEndpointsIntoCache() = runBlocking {
        val cache = Cache()
        // GitHub contents API 返回 base64（"e30=" = "{}"），Rust 侧再解出真正域名
        val catalog = AniChCatalog(engineReturning(oneItem), record = {},
            injectedClient = clientRecording(mutableListOf(), githubBody = """{"content":"e30="}"""), cache = cache)
        catalog.refreshEndpoints()
        assertEquals(listOf("https://fresh.example"), cache.written)
        assertEquals(listOf("https://fresh.example"), catalog.currentEndpoints())
    }

    @Test fun scheduleRefreshIsThrottledForThirtyMinutes() {
        val urls = mutableListOf<String>()
        val now = 1_800_000_000_000L
        val cache = Cache(refreshedAt = now - 60_000L)
        val catalog = AniChCatalog(engineReturning("""{"data":{"items":[]}}"""), record = {},
            injectedClient = clientRecording(urls), cache = cache)

        catalog.scheduleRefresh(now)
        Thread.sleep(300)
        assertTrue("节流期内不该发起任何刷新请求", urls.isEmpty())
    }
}
