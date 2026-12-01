package com.yg.comic.anime

import com.yg.comic.diagnostics.DiagError
import com.yg.comic.diagnostics.DiagEvent
import com.yg.comic.diagnostics.DiagPhase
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

/** 首页"本季/热门/放送"改走 /calendar 后的解析与三档区分。 */
class BangumiCatalogCalendarTest {
    private val calendar = """
        [
          {"weekday":{"id":1,"cn":"星期一"},"items":[
            {"id":11,"type":2,"name":"OldHot","name_cn":"老热门","air_date":"2020-01-01","collection":{"doing":9999},"images":{"common":"https://lain.bgm.tv/old.jpg"}},
            {"id":12,"type":2,"name":"NewCold","name_cn":"新冷门","air_date":"2026-10-01","collection":{"doing":5},"images":{"common":"http://lain.bgm.lat/new.jpg"}}
          ]},
          {"weekday":{"id":2,"cn":"星期二"},"items":[
            {"id":13,"type":2,"name":"Tue","name_cn":"周二番","air_date":"2026-09-01","collection":{"doing":100},"images":{"common":"https://evil.example/bad.jpg"}}
          ]}
        ]
    """.trimIndent()

    private fun catalog(body: String, sink: MutableList<DiagEvent>, paths: MutableList<String>): BangumiCatalog {
        val client = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            paths.add(chain.request().url.encodedPath)
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("fixture").body(body.toResponseBody()).build()
        }).build()
        return BangumiCatalog(record = { sink.add(it) }, injectedClient = client, useKazumiMirror = false)
    }

    @Test fun popularUsesCalendarAndSortsByDoing() = runBlocking {
        val sink = mutableListOf<DiagEvent>(); val paths = mutableListOf<String>()
        val page = catalog(calendar, sink, paths).browse(BangumiMode.Popular, "", 0, 0)
        assertTrue("should hit calendar, got $paths", paths.any { it.contains("calendar") })
        assertEquals(11, page.items[0].id) // doing=9999 排最前
    }

    @Test fun seasonUsesCalendarAndSortsByAirDate() = runBlocking {
        val sink = mutableListOf<DiagEvent>(); val paths = mutableListOf<String>()
        val page = catalog(calendar, sink, paths).browse(BangumiMode.Season, "", 0, 0)
        assertTrue("should hit calendar, got $paths", paths.any { it.contains("calendar") })
        assertEquals(12, page.items[0].id) // air_date 2026-10 最新排最前
    }

    @Test fun scheduleStillFiltersByWeekday() = runBlocking {
        val sink = mutableListOf<DiagEvent>(); val paths = mutableListOf<String>()
        val page = catalog(calendar, sink, paths).browse(BangumiMode.Schedule, "", 2, 0)
        assertEquals(1, page.items.size)
        assertEquals(13, page.items[0].id)
    }

    @Test fun popularAndSeasonOrderDiffer() = runBlocking {
        val sink = mutableListOf<DiagEvent>(); val paths = mutableListOf<String>()
        val c = catalog(calendar, sink, paths)
        val popular = c.browse(BangumiMode.Popular, "", 0, 0).items.map { it.id }
        val season = c.browse(BangumiMode.Season, "", 0, 0).items.map { it.id }
        assertEquals(listOf(11, 13, 12), popular)
        assertEquals(listOf(12, 13, 11), season)
    }

    @Test fun calendarCoverMappingAndWhitelist() = runBlocking {
        val sink = mutableListOf<DiagEvent>(); val paths = mutableListOf<String>()
        val items = catalog(calendar, sink, paths).browse(BangumiMode.Season, "", 0, 0).items
        val newCold = items.first { it.id == 12 }
        val tue = items.first { it.id == 13 }
        assertEquals("https://lain.bgm.lat/new.jpg", newCold.cover)
        assertNull(tue.cover) // evil.example 不在白名单
    }

    @Test fun badHtmlContentStillFails() = runBlocking {
        val sink = mutableListOf<DiagEvent>(); val paths = mutableListOf<String>()
        val html = "<!doctype html><html><body>502 Bad Gateway</body></html>"
        val error = runCatching { catalog(html, sink, paths).browse(BangumiMode.Popular, "", 0, 0) }.exceptionOrNull()
        assertNotNull("HTML must not be accepted as catalog", error)
        assertTrue("should record PARSE: $sink", sink.any { it.phase == DiagPhase.LOAD && it.error == DiagError.PARSE })
    }

    @Test fun calendarEndpointRecordedInDiagnostics() = runBlocking {
        val sink = mutableListOf<DiagEvent>(); val paths = mutableListOf<String>()
        catalog(calendar, sink, paths).browse(BangumiMode.Popular, "", 0, 0)
        assertTrue("endpoint switch should be recorded: $sink",
            sink.any { it.phase == DiagPhase.CATALOG_ENDPOINT && it.count == 1 })
    }
}
