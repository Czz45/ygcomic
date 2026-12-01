package com.yg.comic.anime

import com.yg.comic.diagnostics.DiagEvent
import com.yg.comic.diagnostics.DiagModule
import com.yg.comic.diagnostics.DiagPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Diagnostics-only coverage for the真机定位 build. No playback logic is asserted here —
 * only that the three new sniff phases / engine codes survive the strict 12-field row
 * encoder, that a hook's `via` tag maps to a whitelisted engine code, and that the
 * injected JS actually tags every hook so the bridge line can name its origin.
 */
class KazumiSniffDiagTest {

    @Test
    fun diagPhasesAndEnginesSurviveLineEncoding() {
        val engines = listOf(
            "kazumi_sniff_net", "kazumi_sniff_bridge", "kazumi_sniff_frame",
            "kazumi_sniff_via_xhr", "kazumi_sniff_via_fetch", "kazumi_sniff_via_response",
            "kazumi_sniff_via_video", "kazumi_sniff_via_iframe", "kazumi_sniff_via_intercept",
            "kazumi_sniff_via_unknown",
        )
        engines.forEach { code ->
            val line = DiagEvent(DiagModule.ANIME, DiagPhase.SNIFF_BRIDGE, engine = code, count = 1)
                .line(0L, "0.1.279")
            assertEquals("engine code $code must survive the whitelist", code, line.split(' ')[10])
        }
        listOf(DiagPhase.SNIFF_NETWORK, DiagPhase.SNIFF_BRIDGE, DiagPhase.SNIFF_FRAME).forEach { phase ->
            val line = DiagEvent(DiagModule.ANIME, phase).line(0L, "0.1.279")
            assertEquals(phase.name, line.split(' ')[3])
        }
    }

    @Test
    fun viaEngineMapsEachHook() {
        assertEquals("kazumi_sniff_via_xhr", KazumiSniff.viaEngine("xhr"))
        assertEquals("kazumi_sniff_via_fetch", KazumiSniff.viaEngine("fetch"))
        assertEquals("kazumi_sniff_via_response", KazumiSniff.viaEngine("response"))
        assertEquals("kazumi_sniff_via_video", KazumiSniff.viaEngine("video"))
        assertEquals("kazumi_sniff_via_iframe", KazumiSniff.viaEngine("iframe"))
        assertEquals("kazumi_sniff_via_intercept", KazumiSniff.viaEngine("intercept"))
        assertEquals("kazumi_sniff_via_unknown", KazumiSniff.viaEngine(null))
        assertEquals("kazumi_sniff_via_unknown", KazumiSniff.viaEngine("mystery"))
    }

    @Test
    fun injectionJsTagsEveryHookWithVia() {
        val modern = KazumiSniff.injectionJs(7L, useLegacyParser = false)
        assertTrue("payload must carry via", modern.contains("via:"))
        assertTrue("xhr hook tagged", modern.contains("'xhr'"))
        assertTrue("fetch hook tagged", modern.contains("'fetch'"))
        assertTrue("response hook tagged", modern.contains("'response'"))
        assertTrue("video-tag hook tagged", modern.contains("'video'"))

        val legacy = KazumiSniff.injectionJs(7L, useLegacyParser = true)
        assertTrue("iframe hook tagged", legacy.contains("'iframe'"))
    }
}
