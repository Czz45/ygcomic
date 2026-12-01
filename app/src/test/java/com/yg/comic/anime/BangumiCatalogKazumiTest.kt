package com.yg.comic.anime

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
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 首页三档主线路切 api.kazumi.fyi 的解析 + 兜底 + 诊断回归。
 * 按 host 返回不同 fixture：kazumi.fyi 返回镜像结构，bgm hosts 返回旧 /calendar 数组。
 */
class BangumiCatalogKazumiTest {
    private val popular = """{"data":[
        {"id":1,"type":2,"name":"HotJP","nameCN":"热门中文","rating":{"rank":10,"score":9.0,"total":100},"images":{"common":"https://lain.bgm.tv/a.jpg"}},
        {"id":2,"type":2,"name":"ColdJP","nameCN":"冷门中文","rating":{"rank":99,"score":7.0,"total":5},"images":{"common":"http://lain.bgm.tv/b.jpg"}}
    ]}""".trimIndent()

    private val season = """{
        "1":[{"subject":{"id":11,"type":2,"name":"MonJP","nameCN":"周一中文","name_cn":"周一中文","date":"2026-10-05","summary":"简介一","rating":{"rank":5},"images":{"common":"https://api.bgm.tv/v0/subjects/11/image?type=large"}}}],
        "3":[{"subject":{"id":13,"type":2,"name":"WedJP","nameCN":"周三中文","name_cn":"周三中文","date":"2026-11-10","summary":"简介三","rating":{"rank":3},"images":{"common":"https://api.bgm.tv/v0/subjects/13/image?type=grid"}}}]
    }""".trimIndent()

    private val oldCalendar = """[
        {"weekday":{"id":1,"cn":"星期一"},"items":[
          {"id":21,"type":2,"name":"FallbackHot","name_cn":"兜底热门","air_date":"2026-10-01","collection":{"doing":999},"images":{"common":"https://lain.bgm.tv/fb.jpg"}}
        ]}
    ]""".trimIndent()

    private fun response(url: String, code: Int, body: String): Response = Response.Builder()
        .request(okhttp3.Request.Builder().url(url).build())
        .protocol(Protocol.HTTP_1_1).code(code).message("fixture")
        .body(body.toResponseBody()).build()

    private fun catalog(
        sink: MutableList<DiagEvent>,
        hits: MutableList<String>,
        kazumiBody: () -> String = { popular },
        kazumiThrow: Boolean = false,
    ): BangumiCatalog {
        val client = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            val url = chain.request().url
            hits.add(url.host + url.encodedPath)
            when (url.host) {
                "api.kazumi.fyi" -> {
                    if (kazumiThrow) throw SocketTimeoutException("fixture kazumi down")
                    response(url.toString(), 200, kazumiBody())
                }
                "api.bgm.lat" -> throw SocketTimeoutException("fixture lat down")
                "api.bgm.tv" -> response(url.toString(), 200, oldCalendar)
                else -> response(url.toString(), 200, """{}""")
            }
        }).build()
        return BangumiCatalog(record = { sink.add(it) }, injectedClient = client)
    }

    @Test fun popularUsesNameCNCoverAndKazumiMirror() = runBlocking {
        val sink = mutableListOf<DiagEvent>(); val hits = mutableListOf<String>()
        val page = catalog(sink, hits).browse(BangumiMode.Popular, "", 0, 0)
        assertTrue("should hit kazumi popular, got $hits", hits.any { it.contains("api.kazumi.fyi") && it.contains("popular") })
        assertEquals("热门中文", page.items[0].title)
        assertEquals(listOf(1, 2), page.items.map { it.id }) // 接口默认顺序，不硬造 doing
        assertEquals("https://lain.bgm.tv/a.jpg", page.items[0].cover)
        assertEquals("https://lain.bgm.tv/b.jpg", page.items[1].cover) // http 升级 https
    }

    @Test fun seasonUsesNameCNDateSortAndApiBgmCover() = runBlocking {
        val sink = mutableListOf<DiagEvent>(); val hits = mutableListOf<String>()
        val page = catalog(sink, hits, kazumiBody = { season }).browse(BangumiMode.Season, "", 0, 0)
        assertTrue("should hit kazumi calendar/season, got $hits", hits.any { it.contains("api.kazumi.fyi") && it.contains("calendar") })
        assertEquals(listOf(13, 11), page.items.map { it.id }) // date 降序：11-10 在 10-05 前
        assertEquals("周三中文", page.items[0].title)
        assertEquals("https://api.bgm.tv/v0/subjects/13/image?type=grid", page.items[0].cover) // 新白名单
        assertEquals("简介三", page.items[0].summary)
    }

    @Test fun scheduleFiltersByWeekdayKey() = runBlocking {
        val sink = mutableListOf<DiagEvent>(); val hits = mutableListOf<String>()
        val page = catalog(sink, hits, kazumiBody = { season }).browse(BangumiMode.Schedule, "", 3, 0)
        assertEquals(1, page.items.size)
        assertEquals(13, page.items[0].id)
    }

    @Test fun kazumiFailureFallsBackToBgmCalendar() = runBlocking {
        val sink = mutableListOf<DiagEvent>(); val hits = mutableListOf<String>()
        val page = catalog(sink, hits, kazumiThrow = true).browse(BangumiMode.Popular, "", 0, 0)
        assertEquals(1, page.items.size)
        assertEquals("兜底热门", page.items[0].title)
        assertTrue("should record route switch: $sink", sink.any { it.phase == DiagPhase.CATALOG_ROUTE })
        assertTrue("should reach bgm.tv fallback: $hits", hits.any { it.contains("api.bgm.tv") })
    }

    @Test fun kazumiBadDataFallsBack() = runBlocking {
        val sink = mutableListOf<DiagEvent>(); val hits = mutableListOf<String>()
        val html = "<!doctype html><html><body>502 Bad Gateway</body></html>"
        val page = catalog(sink, hits, kazumiBody = { html }).browse(BangumiMode.Season, "", 0, 0)
        assertEquals("兜底热门", page.items[0].title)
        assertTrue("should reach bgm.tv fallback: $hits", hits.any { it.contains("api.bgm.tv") })
    }

    @Test fun searchNeverTouchesKazumiMirror() = runBlocking {
        val sink = mutableListOf<DiagEvent>(); val hits = mutableListOf<String>()
        runCatching { catalog(sink, hits).browse(BangumiMode.Search, "航海王", 0, 0) }
        assertTrue("search must not touch kazumi.fyi: $hits", hits.none { it.contains("api.kazumi.fyi") })
    }
}
