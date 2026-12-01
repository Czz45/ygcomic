package com.yg.comic.anime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C1 回归：嗅探脚本必须作为 document-start 脚本注入到**所有 frame**（含跨源 iframe），
 * 不能再用只作用主 frame 的 evaluateJavascript。
 *
 * 真 WebView 的多 frame / document-start 行为 JVM 测不了，只能靠真机验；这里把
 * 「注入注册生命周期」这段纯 Kotlin 决策抽出来测：
 *  - 入口脚本带当前 requestId，且注册到全 origin（"*" = 所有 frame）
 *  - 换集（requestId 变化）必须先 remove 旧脚本，避免旧 rid 脚本叠加导致 stale / 误命中
 *  - 同一个 requestId 重复调用不重复注册（幂等）
 *  - 平台不支持 DOCUMENT_START_SCRIPT 时注册失败 → 回退主 frame evaluateJavascript
 *  - 释放时清掉脚本句柄
 */
class DocumentStartInjectionTest {

    private class Recorder {
        var support = true
        val installs = mutableListOf<Pair<Long, Set<String>>>()
        var removes = 0
        var lastScript = ""

        val install: (String, Set<String>) -> (() -> Unit)? = { script, origins ->
            lastScript = script
            val rid = Regex("var rid = (\\d+)").find(script)?.groupValues?.get(1)?.toLongOrNull() ?: -1L
            installs += rid to origins
            if (!support) null else ({ removes++ })
        }
    }

    @Test
    fun refreshRegistersCurrentRidOnAllOrigins() {
        val rec = Recorder()
        val inj = DocumentStartInjection(rec.install)
        inj.refresh(7L, useLegacyParser = false)

        assertEquals(1, rec.installs.size)
        assertEquals(7L, rec.installs[0].first)
        assertEquals(setOf("*"), rec.installs[0].second) // 全 frame 含跨源
        assertTrue(rec.lastScript.contains(KazumiSniff.BRIDGE_NAME))
        assertTrue(rec.lastScript.contains("var rid = 7"))
    }

    @Test
    fun refreshRemovesOldScriptBeforeReRegisteringOnNewRid() {
        val rec = Recorder()
        val inj = DocumentStartInjection(rec.install)
        inj.refresh(7L, false)
        inj.refresh(8L, false)

        assertEquals(2, rec.installs.size)
        assertEquals(7L, rec.installs[0].first)
        assertEquals(8L, rec.installs[1].first)
        assertEquals(1, rec.removes) // 换集先撤掉带旧 rid 的脚本
    }

    @Test
    fun refreshIsIdempotentForSameRid() {
        val rec = Recorder()
        val inj = DocumentStartInjection(rec.install)
        inj.refresh(7L, false)
        inj.refresh(7L, false)
        inj.refresh(7L, false)

        assertEquals(1, rec.installs.size)
        assertEquals(0, rec.removes)
    }

    @Test
    fun installFailureFallsBackToMainFrame() {
        val rec = Recorder()
        rec.support = false
        val inj = DocumentStartInjection(rec.install)

        val needsFallback = inj.refresh(7L, false)

        assertTrue(needsFallback) // 调用方据此改用 evaluateJavascript 主 frame 注入
    }

    @Test
    fun clearRemovesRegisteredScript() {
        val rec = Recorder()
        val inj = DocumentStartInjection(rec.install)
        inj.refresh(7L, false)
        inj.clear()

        assertEquals(1, rec.removes)
    }

    @Test
    fun clearThenRefreshRegistersAgain() {
        val rec = Recorder()
        val inj = DocumentStartInjection(rec.install)
        inj.refresh(7L, false)
        inj.clear()
        inj.refresh(8L, false)

        assertEquals(2, rec.installs.size)
        assertEquals(1, rec.removes) // clear 已撤掉旧的；第二次是全新注册，无需再 remove
    }
}
