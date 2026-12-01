package com.yg.comic.anime

import com.yg.comic.diagnostics.DiagEvent
import com.yg.comic.diagnostics.DiagModule
import com.yg.comic.diagnostics.DiagPhase
import com.yg.comic.diagnostics.DiagZh
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 299 三件事的红测：legacy 网络抓取 / PROBE_EXHAUSTED 诊断 / 首页缓存兜底。 */
class Anime299FixesTest {
    private fun ep(key: String) = AnimeEpisode(
        key = key, showKey = "s", showTitle = "Show", number = 1, variants = emptyList(),
    )
    private fun failed(s: String) = AnimeProbeOutcome(s, null, true)
    private fun playable(s: String) = AnimeProbeOutcome(s, ep(s), false)
    private fun title(id: Int) = BangumiTitle(id, "中$id", "JP$id", null, "", "", emptyList())

    @Test
    fun legacyInjectionAlsoHooksXhrFetchResponse() {
        val legacy = KazumiSniff.injectionJs(7L, useLegacyParser = true)
        assertTrue("legacy 需含 XHR hook 才能抓动态 m3u8", legacy.contains("XMLHttpRequest"))
        assertTrue("legacy 需含 fetch hook", legacy.contains("fetch"))
        assertTrue("legacy 需含 Response.text hook", legacy.contains("Response") && legacy.contains(".text"))
        assertTrue("legacy 仍需保留 iframe 抓取", legacy.contains("MutationObserver"))
        assertTrue(legacy.contains("iframe"))
    }

    @Test
    fun modernAndLegacyBothReportThroughBridgeAndKeepRequestId() {
        for (legacy in listOf(false, true)) {
            val js = KazumiSniff.injectionJs(7L, useLegacyParser = legacy)
            assertTrue(js.contains(KazumiSniff.BRIDGE_NAME))
            assertTrue(js.contains("requestId"))
            assertTrue(js.contains("XMLHttpRequest"))
            assertTrue(js.contains("fetch"))
        }
    }

    @Test
    fun probeExhaustedRecordsOnlyWhenAllFailed() {
        val exhausted = AnimeSourceProber.probeExhausted(listOf(failed("s1"), failed("s2")), 2)
        assertNotNull(exhausted)
        assertEquals(DiagPhase.PROBE_EXHAUSTED, exhausted!!.phase)
        assertEquals(2, exhausted.count ?: -1)
        assertNull("有可播源不算探测耗尽", AnimeSourceProber.probeExhausted(listOf(playable("s1"), failed("s2")), 2))
        assertNull("无候选不算探测耗尽", AnimeSourceProber.probeExhausted(emptyList(), 0))
    }

    @Test
    fun probeExhaustedAnnotatesInChinese() {
        val line = DiagEvent(DiagModule.ANIME, DiagPhase.PROBE_EXHAUSTED, count = 2).line(1000L, "0.1.299")
        assertTrue(DiagZh.annotate(line).contains("探测全失败"))
    }

    @Test
    fun catalogFallbackUsesCacheOnlyForNonSearch() {
        val cached = listOf(title(1), title(2))
        assertEquals(cached, catalogFallbackItems(BangumiMode.Season, emptyList(), cached))
        assertEquals(cached, catalogFallbackItems(BangumiMode.Popular, emptyList(), cached))
        assertEquals(emptyList<BangumiTitle>(), catalogFallbackItems(BangumiMode.Search, emptyList(), cached))
        val fresh = listOf(title(9))
        assertEquals(fresh, catalogFallbackItems(BangumiMode.Season, fresh, cached))
    }
}
