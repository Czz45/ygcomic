package com.yg.comic.anime

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** b/301: rule-level UA/Referer must reach the media request, with safe defaults preserved. */
class KazumiMediaRuleHeadersTest {
    private val target = "https://cdn.example.org/seg.ts".toHttpUrl()

    @Test fun ruleHeadersOverrideBuiltinUaAndAddReferer() {
        val input = Request.Builder().url(target).header("Range", "bytes=0-").build()
        val out = kazumiMediaRequest(input, target, "RuleUA/9.9", "https://site.example.org/ep")
        assertEquals("RuleUA/9.9", out.header("User-Agent"))
        assertEquals("https://site.example.org/ep", out.header("Referer"))
        assertEquals("bytes=0-", out.header("Range"))
        assertEquals("identity", out.header("Accept-Encoding"))
    }

    @Test fun blankRuleHeadersKeepBuiltinUaAndOmitReferer() {
        val input = Request.Builder().url(target).build()
        val out = kazumiMediaRequest(input, target, "   ", "  ")
        assertTrue(out.header("User-Agent")!!.startsWith("Mozilla/5.0"))
        assertNull(out.header("Referer"))
    }

    @Test fun refererOnlyKeepsBuiltinUa() {
        val input = Request.Builder().url(target).build()
        val out = kazumiMediaRequest(input, target, null, "https://site.example.org/ep")
        assertTrue(out.header("User-Agent")!!.startsWith("Mozilla/5.0"))
        assertEquals("https://site.example.org/ep", out.header("Referer"))
    }
}
