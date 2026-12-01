package com.yg.comic.anime

import org.junit.Assert.*
import org.junit.Test

class AnimeDiagnosticTest {
    @Test fun parseFailureDoesNotImplyPlayerStarted() {
        var now = 100L
        val log = AnimeDiagnostic("0.1.266", { now })
        val id = log.begin("样例来源", "航海王", 1)
        log.record(id, AnimeDiagStep.RESOLVE_REQUEST)
        now += 42
        log.record(id, AnimeDiagStep.MEDIA_RESPONSE, AnimeDiagDetail.response(200, "text/html; charset=UTF-8"))
        log.record(id, AnimeDiagStep.RESOLVE_FAILED, AnimeDiagDetail.engine("kazumi_unsupported_media"))
        val text = requireNotNull(log.report(id))
        assertTrue(text.contains("来源：样例来源"))
        assertTrue(text.contains("作品：航海王"))
        assertTrue(text.contains("集数：1"))
        assertTrue(text.contains("+42ms MEDIA_RESPONSE HTTP=200 type=HTML"))
        assertTrue(text.contains("RESOLVE_FAILED kazumi_unsupported_media"))
        assertFalse(text.contains("PLAYER_PREPARE"))
    }

    @Test fun playerStartAndFailureAreDistinctAndHaveNoRawException() {
        val log = AnimeDiagnostic("0.1.266", { 0L })
        val first = log.begin("源甲", "样例", 1)
        log.record(first, AnimeDiagStep.PLAYER_PREPARE)
        log.record(first, AnimeDiagStep.FIRST_FRAME)
        assertTrue(requireNotNull(log.report(first)).contains("FIRST_FRAME"))
        val retry = log.begin("源乙", "样例", 1)
        log.record(retry, AnimeDiagStep.PLAYER_PREPARE)
        log.record(retry, AnimeDiagStep.PLAYER_FAILED, AnimeDiagDetail.player(2004))
        val text = requireNotNull(log.report(retry))
        assertTrue(text.contains("PLAYER_FAILED media3=2004"))
        assertFalse(text.contains("FIRST_FRAME"))
    }

    @Test fun retryRejectsOldAttemptAndExportIsBounded() {
        val writes = mutableListOf<String>()
        val log = AnimeDiagnostic("0.1.266", { 0L }, writes::add)
        val stale = log.begin("旧来源", "旧作品", 1)
        val active = log.begin("新来源", "新作品", 3)
        val before = writes.size
        log.record(stale, AnimeDiagStep.FIRST_FRAME)
        assertEquals(before, writes.size)
        assertNull(log.report(stale))
        repeat(50) { log.record(active, AnimeDiagStep.MEDIA_RESPONSE, AnimeDiagDetail.response(302, "text/html")) }
        log.record(active, AnimeDiagStep.RESOLVE_FAILED)
        val text = requireNotNull(log.report(active))
        assertTrue(text.contains("RESOLVE_FAILED"))
        assertFalse(text.contains("旧作品"))
        assertTrue(text.encodeToByteArray().size <= 4096)
        assertTrue(text.lineSequence().count() <= 25)
    }

    @Test fun suspiciousLabelsMimeAndEngineErrorsAreEntirelyReplaced() {
        val log = AnimeDiagnostic("0.1.266", { 0L })
        listOf("很长的名字".repeat(40) + " https://example.org/hidden", "Authorization Bearer OMIT_ME",
            "normal\nCookie: OMIT_ME", "user@example.org", "普通标题?token=OMIT_ME", "ghp_0123456789abcdefghij", 
            "0123456789abcdef0123456789abcdef", "site.example.org", "192.0.2.10", "令牌 OMIT_ME", "来源／https：／／example.org").forEach { malicious ->
            val id = log.begin(malicious, malicious, 1)
            log.record(id, AnimeDiagStep.MEDIA_RESPONSE, AnimeDiagDetail.response(null, "text/private;token=OMIT_ME"))
            log.record(id, AnimeDiagStep.RESOLVE_FAILED, AnimeDiagDetail.engine("kazumi_http_200?token=OMIT_ME"))
            val text = requireNotNull(log.report(id))
            assertFalse(text.contains(malicious))
            assertFalse(text.contains("OMIT_ME"))
            assertTrue(text.contains("来源：未记录"))
            assertTrue(text.contains("作品：未记录"))
            assertTrue(text.contains("HTTP=unknown type=OTHER"))
            assertTrue(text.contains("RESOLVE_FAILED unknown"))
        }
    }
}
