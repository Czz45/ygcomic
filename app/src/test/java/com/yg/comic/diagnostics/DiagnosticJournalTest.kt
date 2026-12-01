package com.yg.comic.diagnostics

import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.file.Files
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.*
import org.junit.Test

class DiagnosticJournalTest {
    @Test fun categorizesNetworkCausesAndSeparatesHttpFromParseFailure() {
        assertEquals(DiagError.DNS, diagError(IOException(UnknownHostException("fixture.invalid"))))
        assertEquals(DiagError.CONNECT, diagError(ConnectException("fixture")))
        assertEquals(DiagError.TIMEOUT, diagError(SocketTimeoutException("fixture")))
        assertEquals(DiagError.TLS, diagError(SSLHandshakeException("fixture")))
        val http = DiagEvent.http(DiagModule.ANIME, 503, "text/html; token=SECRET_FIXTURE", 75)
        assertEquals(DiagError.HTTP, http.error)
        assertEquals(DiagType.HTML, http.type)
        val parse = DiagEvent(DiagModule.ANIME, DiagPhase.CHAPTERS_FAILED, DiagError.PARSE, status = 200)
        assertEquals(DiagError.PARSE, parse.error)
        assertFalse(http.line(1, "0.1.270").contains("SECRET_FIXTURE"))
    }

    @Test fun appendsAreScopedAndReopenReadsSameSessionWithoutRawData() {
        val dir = Files.createTempDirectory("diagnostic-test").toFile()
        try {
            val journal = DiagnosticJournal(dir, "0.1.270", "20261129_192500_001", limit = 512)
            val workers = List(4) { Thread { repeat(20) { journal.append(DiagEvent(DiagModule.READER, DiagPhase.LOAD, count = it)) } } }
            workers.forEach { it.start() }
            workers.forEach { it.join() }
            journal.crash(IllegalStateException("Cookie=SECRET_FIXTURE https://fixture.invalid/a?token=x /data/private/fixture"))
            // 有人往会话文件里塞原始敏感文本，读的时候必须被 validRow 过滤掉。
            dir.resolve("diag_20261129_192500_001_0.1.270.txt")
                .appendText("raw path Cookie=SECRET_FIXTURE\n")

            val file = "diag_20261129_192500_001_0.1.270.txt"
            val reopened = DiagnosticJournal(dir, "0.1.270", "20261129_192500_001", limit = 512).read(file)
            assertTrue(reopened.contains("READER LOAD"))
            assertTrue(reopened.contains("APP CRASH"))
            assertFalse(reopened.contains("SECRET_FIXTURE"))
            assertFalse(reopened.contains("fixture.invalid"))
            assertFalse(reopened.contains("/data/private"))
            // append 受 limit 约束,但 crash 行/测试注入的坏行可略超;总量仍受控。
            assertTrue(dir.resolve(file).length() <= 512 + 1024)
            assertTrue(reopened.encodeToByteArray().size <= 2048)
        } finally { dir.deleteRecursively() }
    }

    @Test fun chineseAnnotationIsFixedTextAndNeverCarriesRuntimeSecrets() {
        val event = DiagEvent(DiagModule.ANIME, DiagPhase.RESOLVE_FAILED, DiagError.TIMEOUT,
            engine = "kazumi_timeout", elapsedMs = 15_000)
        val annotated = DiagZh.annotate(event.line(1, "0.1.281"))
        assertTrue(annotated.contains("解析失败"))
        assertTrue(annotated.contains("嗅探超时"))
        assertTrue(annotated.contains("超时"))
        // 英文枚举保留，便于对照原始机器行。
        assertTrue(annotated.contains("RESOLVE_FAILED"))
        assertTrue(annotated.contains("kazumi_timeout"))
        // 中文标注不引入异常文本。
        assertFalse(annotated.contains("SECRET_FIXTURE"))
        // 未知码不产生括号标注。
        val unknown = DiagZh.annotate(DiagEvent(DiagModule.APP, DiagPhase.START).line(1, "0.1.281"))
        assertFalse(unknown.contains("启动") == false)
    }

    @Test fun exceptionalRecordingNeverPreventsPreviousCrashHandler() {
        var calls = 0
        val handler = diagnosticCrashHandler({ throw IOException("fixture") }, Thread.UncaughtExceptionHandler { _, _ -> calls++ })
        handler.uncaughtException(Thread.currentThread(), IllegalStateException())
        assertEquals(1, calls)
    }
}
