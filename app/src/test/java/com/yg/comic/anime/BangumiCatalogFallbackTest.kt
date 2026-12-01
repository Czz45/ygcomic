package com.yg.comic.anime

import com.yg.comic.diagnostics.DiagError
import com.yg.comic.diagnostics.DiagEvent
import com.yg.comic.diagnostics.DiagPhase
import java.net.SocketTimeoutException
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 番剧首页多线路回退 + 封面白名单回归。 */
class BangumiCatalogFallbackTest {
    private fun catalog(interceptor: Interceptor, sink: MutableList<DiagEvent>): BangumiCatalog {
        val client = OkHttpClient.Builder().addInterceptor(interceptor).build()
        return BangumiCatalog(record = { sink.add(it) }, injectedClient = client, useKazumiMirror = false)
    }

    private fun response(url: String, code: Int, body: String): Response = Response.Builder()
        .request(okhttp3.Request.Builder().url(url).build())
        .protocol(Protocol.HTTP_1_1).code(code).message("fixture")
        .body(body.toResponseBody()).build()

    private val oneItem = """{"data":[{"id":1,"type":2,"name":"Demo","name_cn":"测试"}],"total":1}"""

    @Test fun primaryHostFailureFallsBackToSecondary() = runBlocking {
        val sink = mutableListOf<DiagEvent>()
        val hit = mutableListOf<String>()
        val catalog = catalog(Interceptor { chain ->
            val url = chain.request().url
            hit.add(url.host)
            if (url.host == "api.bgm.lat") throw SocketTimeoutException("fixture primary down")
            response(url.toString(), 200, oneItem)
        }, sink)
        val page = catalog.browse(BangumiMode.Popular, "", 0, 0)
        assertEquals(1, page.items.size)
        assertEquals("测试", page.items[0].title)
        assertTrue("should try lat then tv: $hit", hit.contains("api.bgm.lat") && hit.contains("api.bgm.tv"))
        assertTrue("route switch should be recorded: $sink",
            sink.any { it.phase == DiagPhase.CATALOG_ROUTE && it.count == 2 })
    }

    @Test fun allHostsFailureStillThrowsAndRecordsLoad() = runBlocking {
        val sink = mutableListOf<DiagEvent>()
        val catalog = catalog(Interceptor { throw SocketTimeoutException("fixture all down") }, sink)
        val error = runCatching { catalog.browse(BangumiMode.Popular, "", 0, 0) }.exceptionOrNull()
        assertNotNull("catalog should fail when all hosts down", error)
        assertTrue("final LOAD timeout should be recorded: $sink",
            sink.any { it.phase == DiagPhase.LOAD && it.error == DiagError.TIMEOUT })
    }

    private suspend fun coverFor(raw: String): String? {
        val sink = mutableListOf<DiagEvent>()
        val body = """{"data":[{"id":1,"type":2,"name":"Demo","images":{"common":"$raw"}}],"total":1}"""
        val catalog = catalog(Interceptor { chain -> response(chain.request().url.toString(), 200, body) }, sink)
        return catalog.browse(BangumiMode.Popular, "", 0, 0).items.firstOrNull()?.cover
    }

    @Test fun coverWhitelistAcceptsBothHostsAndUpgradesHttp() = runBlocking {
        assertEquals("https://lain.bgm.lat/c.jpg", coverFor("https://lain.bgm.lat/c.jpg"))
        assertEquals("https://lain.bgm.tv/c.jpg", coverFor("http://lain.bgm.tv/c.jpg"))
        assertEquals("https://lain.bgm.lat/c.jpg", coverFor("http://lain.bgm.lat/c.jpg"))
        assertNull(coverFor("https://evil.example/c.jpg"))
        assertNull(coverFor("https://lain.bgm.tv.evil.com/c.jpg"))
    }
}
