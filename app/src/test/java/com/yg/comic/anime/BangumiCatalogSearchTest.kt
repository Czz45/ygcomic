package com.yg.comic.anime

import com.yg.comic.diagnostics.DiagEvent
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 297 搜索加速：假200早判 + 并发竞速 + 短超时 + 本地兜底 + 全网搜索保留。 */
class BangumiCatalogSearchTest {
    private val jsonBody = """{"data":[
        {"id":1,"type":2,"name":"OnePiece","name_cn":"航海王","images":{"common":"https://lain.bgm.tv/one.jpg"}}
    ],"total":1}""".trimIndent()
    private val htmlBody = "<!doctype html><html><body>请完成验证</body></html>"

    private fun title(id: Int, cn: String, jp: String = "", aliases: List<String> = emptyList()) =
        BangumiTitle(id, cn, jp, null, "", "", aliases)

    private fun response(url: String, code: Int, body: String, contentType: String = "application/json"): Response =
        Response.Builder()
            .request(okhttp3.Request.Builder().url(url).build())
            .protocol(Protocol.HTTP_1_1).code(code).message("fixture")
            .header("Content-Type", contentType)
            .body(body.toResponseBody()).build()

    private fun catalog(
        interceptor: Interceptor,
        sink: MutableList<DiagEvent> = mutableListOf(),
        timeoutMs: Long = 6_000L,
    ): BangumiCatalog = BangumiCatalog(
        record = { sink.add(it) }, injectedClient = OkHttpClient.Builder().addInterceptor(interceptor).build(),
        useKazumiMirror = false, searchTimeoutMs = timeoutMs,
    )

    @Test fun fakeHtmlResponseIsRejectedBeforeParsing() {
        assertTrue(looksLikeJsonResponse("application/json; charset=utf-8", jsonBody))
        assertTrue(looksLikeJsonResponse(null, "  {\"data\":[]}"))
        assertFalse(looksLikeJsonResponse("text/html; charset=utf-8", htmlBody))
        assertFalse(looksLikeJsonResponse("application/json", htmlBody)) // body 首字符不是 {/[ 也拒
        assertFalse(looksLikeJsonResponse(null, "<!doctype html>..."))
    }

    @Test fun localFilterMatchesChineseAndAliasesButNotSubstringNoise() {
        val items = listOf(
            title(1, "航海王"),
            title(2, "黑色五叶草", "Black Clover", listOf("黑色四叶草")),
            title(3, "葬送的芙莉莲"),
        )
        assertEquals(listOf(1), filterLocalTitles(items, "航海王").map { it.id })
        assertEquals(listOf(2), filterLocalTitles(items, "黑色四叶草").map { it.id }) // 别名命中
        assertEquals(emptyList<Int>(), filterLocalTitles(items, "不存在的番").map { it.id })
        assertEquals(emptyList<Int>(), filterLocalTitles(items, "").map { it.id })
    }

    @Test fun searchSkipsFakeHtmlAndUsesFirstValidJson() = runBlocking {
        val hits = java.util.Collections.synchronizedList(mutableListOf<String>())
        val c = catalog(Interceptor { chain ->
            val url = chain.request().url
            hits.add(url.host)
            if (url.host == "api.bgm.lat") response(url.toString(), 200, htmlBody, "text/html")
            else {
                Thread.sleep(150)
                response(url.toString(), 200, jsonBody)
            }
        })
        val page = c.browse(BangumiMode.Search, "航海王", 0, 0)
        assertEquals("航海王", page.items[0].title)
        assertTrue("both hosts should be attempted: $hits", hits.contains("api.bgm.lat") && hits.contains("api.bgm.tv"))
    }

    @Test fun searchAttemptsHostsConcurrently() = runBlocking {
        val barrier = CyclicBarrier(2)
        val c = catalog(Interceptor { chain ->
            barrier.await(3, TimeUnit.SECONDS) // 两个请求必须同时到达；串行实现会超时失败
            response(chain.request().url.toString(), 200, jsonBody)
        })
        val page = c.browse(BangumiMode.Search, "航海王", 0, 0)
        assertEquals(1, page.items.size)
        assertEquals("航海王", page.items[0].title)
    }

    @Test fun searchTimeoutFallsBackToLocalItemsQuickly() = runBlocking {
        val local = listOf(title(9, "本地航海王"))
        val c = catalog(Interceptor { chain ->
            Thread.sleep(900)
            response(chain.request().url.toString(), 200, jsonBody)
        }, timeoutMs = 300)
        val start = System.nanoTime()
        val page = c.browse(BangumiMode.Search, "航海王", 0, 0, local)
        val elapsedMs = (System.nanoTime() - start) / 1_000_000
        assertEquals("本地航海王", page.items[0].title)
        assertTrue("should fall back fast, took ${elapsedMs}ms", elapsedMs < 800)
    }

    @Test fun fullNetworkSearchStillParsesForAnyKeyword() = runBlocking {
        val c = catalog(Interceptor { chain -> response(chain.request().url.toString(), 200, jsonBody) })
        val page = c.browse(BangumiMode.Search, "任意关键词", 0, 0)
        assertEquals("航海王", page.items[0].title)
    }
}
