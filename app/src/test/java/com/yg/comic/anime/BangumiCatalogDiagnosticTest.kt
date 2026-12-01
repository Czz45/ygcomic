package com.yg.comic.anime

import com.yg.comic.diagnostics.DiagError
import com.yg.comic.diagnostics.DiagEvent
import com.yg.comic.diagnostics.DiagModule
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
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Catalog load failures must be visible in the diagnostic journal as ANIME rows.
 * Before this existed loadCatalog silently set failed=true and the exported log
 * had no ANIME line at all, so a user reporting "anime home won't load" could not
 * be diagnosed. The sink stands in for AppDiagnostics.record; it proves the real
 * failure reason reaches the journal, expressed only as enums/numbers (no text).
 */
class BangumiCatalogDiagnosticTest {
    private fun catalog(sink: MutableList<DiagEvent>, interceptor: Interceptor): BangumiCatalog {
        val client = OkHttpClient.Builder().addInterceptor(interceptor).build()
        return BangumiCatalog(record = { sink.add(it) }, injectedClient = client, useKazumiMirror = false)
    }

    private fun response(code: Int, body: String): Response = Response.Builder()
        .request(okhttp3.Request.Builder().url("https://api.bgm.tv/v0/subjects").build())
        .protocol(Protocol.HTTP_1_1).code(code).message("fixture")
        .body(body.toResponseBody()).build()

    private fun firstAnime(sink: List<DiagEvent>): DiagEvent =
        sink.firstOrNull { it.module == DiagModule.ANIME }
            ?: throw AssertionError("no ANIME diagnostic recorded: $sink")

    @Test fun httpFailureRecordsAnimeLoadWithStatus() = runBlocking {
        val sink = mutableListOf<DiagEvent>()
        val catalog = catalog(sink, Interceptor { response(503, "unavailable") })
        val error = runCatching { catalog.browse(BangumiMode.Popular, "", 0, 0) }.exceptionOrNull()
        assertNotNull("catalog should fail on HTTP 503", error)
        val event = firstAnime(sink)
        assertEquals(DiagPhase.LOAD, event.phase)
        assertEquals(DiagError.HTTP, event.error)
        assertEquals(503, event.status)
    }

    @Test fun timeoutRecordsAnimeLoadTimeout() = runBlocking {
        val sink = mutableListOf<DiagEvent>()
        val catalog = catalog(sink, Interceptor { throw SocketTimeoutException("fixture") })
        val error = runCatching { catalog.browse(BangumiMode.Popular, "", 0, 0) }.exceptionOrNull()
        assertNotNull("catalog should fail on timeout", error)
        assertEquals(DiagError.TIMEOUT, firstAnime(sink).error)
    }

    @Test fun invalidJsonRecordsAnimeLoadParse() = runBlocking {
        val sink = mutableListOf<DiagEvent>()
        val catalog = catalog(sink, Interceptor { response(200, "{ this is not json") })
        val error = runCatching { catalog.browse(BangumiMode.Popular, "", 0, 0) }.exceptionOrNull()
        assertNotNull("catalog should fail on malformed JSON", error)
        assertEquals(DiagError.PARSE, firstAnime(sink).error)
    }

    @Test fun emptyDataRecordsAnimeLoadEmpty() = runBlocking {
        val sink = mutableListOf<DiagEvent>()
        val catalog = catalog(sink, Interceptor { response(200, """{"data":[],"total":0}""") })
        val page = catalog.browse(BangumiMode.Popular, "", 0, 0)
        assertTrue("expected empty page", page.items.isEmpty())
        assertEquals(DiagError.EMPTY, firstAnime(sink).error)
    }
}
