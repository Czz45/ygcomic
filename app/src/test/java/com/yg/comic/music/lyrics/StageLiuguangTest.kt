package com.yg.comic.music.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「流光」移植单测：覆盖 17-cjk-word-segmenter 核心规则与 16-folia-classic-lyrics 时序/边界。
 */
class StageLiuguangTest {

    @Test
    fun `chinese segmentation groups words instead of per character`() {
        assertEquals(listOf("我曾", "跨过", "山海"), LiuguangCjkSegmenter.splitWords("我曾跨过山海"))
        assertEquals(listOf("我们", "一起", "看见", "星光"), LiuguangCjkSegmenter.splitWords("我们一起看见星光"))
        assertEquals(listOf("温柔的", "夜晚"), LiuguangCjkSegmenter.splitWords("温柔的夜晚"))
    }

    @Test
    fun `segmentation keeps latin runs and attaches punctuation and whitespace`() {
        assertEquals(listOf("On ", "My ", "Love..."), LiuguangCjkSegmenter.splitWords("On My Love..."))
        assertEquals(listOf("He~", "he...", "he~", "he"), LiuguangCjkSegmenter.splitWords("He~he...he~he"))
        assertEquals(listOf("星光，", "月光"), LiuguangCjkSegmenter.splitWords("星光，月光"))
    }

    @Test
    fun `segmentation handles empty and punctuation only`() {
        assertTrue(LiuguangCjkSegmenter.splitWords("").isEmpty())
        assertTrue(LiuguangCjkSegmenter.splitWords("……").isEmpty())
        assertEquals(listOf("A"), LiuguangCjkSegmenter.splitWords("A"))
    }

    @Test
    fun `hashUnit and linePose are deterministic for seek`() {
        assertEquals(LiuguangTiming.hashUnit(12.345), LiuguangTiming.hashUnit(12.345), 0f)
        assertTrue(LiuguangTiming.hashUnit(1.0) in 0f..1f)
        val a = LiuguangTiming.linePose(12.5)
        val b = LiuguangTiming.linePose(12.5)
        assertEquals(a, b)
        assertEquals(a.scale, 0.88f + LiuguangTiming.hashUnit(12.5 * 9.19 + 3.7) * 0.16f, 1e-5f)
        assertTrue(a.scale in 0.88f..1.04f)
        assertTrue(a.scaleX in 0.92f..1.08f)
    }

    @Test
    fun `sungSpanSeconds and sustained vocal lines`() {
        assertEquals(0.34f * 4 + 0.9f, LiuguangTiming.sungSpanSeconds("跨过山海"), 1e-4f)
        assertEquals(0.34f * 0.35f * 2 + 0.9f, LiuguangTiming.sungSpanSeconds("Hi"), 1e-4f)
        assertEquals(0f, LiuguangTiming.sungSpanSeconds("……"), 1e-4f)
        assertTrue(LiuguangTiming.isSustainedVocalLine("On My Love......"))
        assertTrue(LiuguangTiming.isSustainedVocalLine("He~he...he~he"))
        assertFalse(LiuguangTiming.isSustainedVocalLine("我曾跨过山海"))
    }

    @Test
    fun `lineSpanEnd clamps long interlude and caps at twelve seconds`() {
        val line = LyricLine(beginMs = 1000L, endMs = 20000L, text = "跨过山海")
        // 演唱时长 4*0.34+0.9=2.26s，下一行 20s 时收束
        assertEquals(1000L + 2260L, LiuguangTiming.lineSpanEnd(line, 20000L))
        // 拖音行不收束，但上限 12s
        val sustained = LyricLine(beginMs = 1000L, endMs = 20000L, text = "爱~~~~")
        assertEquals(13000L, LiuguangTiming.lineSpanEnd(sustained, 20000L))
        // 行级 LRC 有真实逐词时间轴时不收束
        val yrc = line.copy(words = listOf(LyricWord(1000L, 500L, "跨"), LyricWord(8000L, 600L, "海")))
        assertEquals(13000L, LiuguangTiming.lineSpanEnd(yrc, 20000L))
    }

    @Test
    fun `spreadUnits reserves ten percent tail and handles punctuation`() {
        val units = LiuguangTiming.spreadUnits(listOf("我曾", "跨过", "山海", "，"), 0L, 10000L)
        assertEquals(4, units.size)
        assertEquals(0L, units.first().startMs)
        assertEquals(9000L, units.last().endMs) // active = 90%，末尾 10% 留尾音
        for (i in 1 until units.size) {
            assertEquals(units[i - 1].endMs, units[i].startMs)
            assertTrue(units[i].endMs >= units[i].startMs)
        }
        assertTrue(LiuguangTiming.spreadUnits(emptyList(), 0L, 1000L).isEmpty())
    }

    @Test
    fun `buildWords prefers yrc when word starts differ`() {
        val line = LyricLine(
            beginMs = 100L, endMs = 5000L, text = "跨过山海",
            words = listOf(LyricWord(100L, 400L, "跨过"), LyricWord(700L, 600L, "山海")),
        )
        val words = LiuguangTiming.buildWords(line, 9000L)
        assertEquals(listOf("跨过", "山海"), words.map { it.text })
        assertEquals(100L, words[0].startMs)
        assertEquals(500L, words[0].endMs)
        assertEquals(1300L, words[1].endMs)
    }

    @Test
    fun `reveal mode and paint state boundaries`() {
        assertEquals(LiuguangTiming.RevealMode.INSTANT, LiuguangTiming.revealMode(99L))
        assertEquals(LiuguangTiming.RevealMode.FAST, LiuguangTiming.revealMode(100L))
        assertEquals(LiuguangTiming.RevealMode.FAST, LiuguangTiming.revealMode(179L))
        assertEquals(LiuguangTiming.RevealMode.NORMAL, LiuguangTiming.revealMode(180L))
        val w = LiuguangTiming.TimedWord("山海", 1000L, 2000L)
        assertEquals(LiuguangTiming.WordState.WAITING, LiuguangTiming.paintState(849L, w, LiuguangTiming.RevealMode.NORMAL, 2240L))
        assertEquals(LiuguangTiming.WordState.ACTIVE, LiuguangTiming.paintState(850L, w, LiuguangTiming.RevealMode.NORMAL, 2240L))
        assertEquals(LiuguangTiming.WordState.ACTIVE, LiuguangTiming.paintState(2000L, w, LiuguangTiming.RevealMode.NORMAL, 2240L))
        assertEquals(LiuguangTiming.WordState.PASSED, LiuguangTiming.paintState(2001L, w, LiuguangTiming.RevealMode.NORMAL, 2240L))
    }

    @Test
    fun `camera target clamps to plus minus thirty six`() {
        assertEquals(-36f, LiuguangTiming.cameraTarget(1000f))
        assertEquals(36f, LiuguangTiming.cameraTarget(-1000f))
        assertEquals(-4f, LiuguangTiming.cameraTarget(50f))
        assertEquals(0f, LiuguangTiming.cameraTarget(0f))
    }

    @Test
    fun `cubic bezier and enum registration`() {
        assertEquals(0f, LiuguangTiming.cubicBezier(0f, 0.22f, 0.90f, 0.28f, 1f), 1e-4f)
        assertEquals(1f, LiuguangTiming.cubicBezier(1f, 0.22f, 0.90f, 0.28f, 1f), 1e-4f)
        assertTrue(LiuguangTiming.cubicBezier(0.5f, 0.22f, 0.90f, 0.28f, 1f) > 0.5f)
        assertEquals(LyricEffect.LIUGUANG, LyricEffect.byKey("liuguang"))
        assertEquals(18, LyricEffect.entries.size)
    }
}
