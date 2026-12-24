package com.yg.comic.music.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 370 歌词数据层修复单测：
 *  - YRC 逐字时间 = 行 begin + 词内相对偏移（369 漏加）
 *  - LRC 多时间标签 / 同时间多行不丢句（「只有一半」）
 *  - 本地文件名清洗（`primary:Music/歌名.mp3` → `歌名`）与 .lrc 匹配等级
 *  - scoreMatch 时长差过滤 + Live/翻唱 降权 + 接受门槛
 *  - 本地 LRC 编码识别（UTF-8 / UTF-16 BOM / GBK）
 *  - fixLastLineEnd
 *  - LyricClock 换歌强制对齐
 */
class Lyric370DataFixesTest {

    // ---------- 现象 2：YRC 逐字时间必须加行 begin ----------

    @Test
    fun yrc_word_start_is_begin_plus_ws() {
        // 网易 YRC 的 wStart 是相对该行 begin 的偏移
        val yrc = "[22070,1620](0,130,0)一(130,210,0)群(340,130,0)嗜"
        val lines = LyricParser.parseYrc(yrc)
        assertEquals(1, lines.size)
        val l = lines[0]
        assertEquals(22070L, l.beginMs)
        assertEquals(3, l.words.size)
        assertEquals(22070L, l.words[0].startMs)  // 22070 + 0
        assertEquals(22200L, l.words[1].startMs)  // 22070 + 130
        assertEquals(22410L, l.words[2].startMs)  // 22070 + 340
    }

    @Test
    fun yrc_word_offsets_are_absolute_matching_krc_semantics() {
        // KRC 分支一直是 begin + ws：两边口径必须一致
        val krc = "[1000,500]<0,100,0>晴<100,100,0>天"
        val lines = LyricParser.parseKrc(krc)
        assertEquals(1000L, lines[0].words[0].startMs)
        assertEquals(1100L, lines[0].words[1].startMs)
    }

    // ---------- 现象 2「只有一半」：多时间标签 / 同时间多行 ----------

    @Test
    fun lrc_multi_time_tags_expand_all_occurrences() {
        val t = "[00:10.00][01:10.00][02:10.00]副歌"
        val l = LyricParser.parseLrc(t)
        assertEquals(3, l.size)
        assertEquals(listOf(10000L, 70000L, 130000L), l.map { it.beginMs })
        assertTrue(l.all { it.text == "副歌" })
    }

    @Test
    fun lrc_same_timestamp_different_text_is_not_dropped() {
        // 同毫秒的原文 + 翻译 两行：不能 distinctBy 丢掉后半
        val t = "[00:10.00]原文一句\n[00:10.00]translation line"
        val l = LyricParser.parseLrc(t)
        assertEquals(1, l.size)
        assertTrue(l[0].text.contains("原文一句"))
        assertTrue(l[0].text.contains("translation line"))
    }

    @Test
    fun lrc_identical_duplicate_is_deduped_but_different_kept() {
        val t = "[00:10.00]同一句\n[00:10.00]同一句\n[00:10.00]另一句"
        val l = LyricParser.parseLrc(t)
        assertEquals(1, l.size)
        assertTrue(l[0].text.contains("另一句"))
    }

    // ---------- 现象 1：本地文件名清洗 ----------

    @Test
    fun local_file_name_cleans_saf_document_last_segment() {
        assertEquals("晴天.mp3", LyricMatch.localFileName("primary:Music/晴天.mp3"))
        assertEquals("晴天", LyricMatch.localBaseName("primary:Music/晴天.mp3"))
        assertEquals("晴天", LyricMatch.localBaseName("primary:Music/sub/晴天.mp3"))
        assertEquals("晴天", LyricMatch.localBaseName("raw:/storage/emulated/0/Music/晴天.mp3"))
        assertEquals("", LyricMatch.localBaseName(null))
    }

    @Test
    fun local_lrc_match_level_exact_and_loose() {
        assertEquals(2, LyricMatch.localLrcMatchLevel("晴天", "晴天.lrc"))
        assertEquals(2, LyricMatch.localLrcMatchLevel("晴天", "晴天.LRC"))
        assertEquals(1, LyricMatch.localLrcMatchLevel("晴天", "晴天 - 周杰伦.lrc"))
        assertEquals(1, LyricMatch.localLrcMatchLevel("晴天 (Live)", "晴天.lrc"))
        assertEquals(0, LyricMatch.localLrcMatchLevel("晴天", "晴天.txt"))
        assertEquals(0, LyricMatch.localLrcMatchLevel("晴天", "雨天.lrc"))
        assertEquals(0, LyricMatch.localLrcMatchLevel("晴天", null))
    }

    // ---------- 现象 2：scoreMatch 时长 + Live 降权 ----------

    @Test
    fun score_match_duration_gap_over_12s_is_eliminated() {
        val good = LyricMatch.scoreMatch("晴天", "周杰伦", "晴天", "周杰伦", 269000, 269000)
        val bad = LyricMatch.scoreMatch("晴天", "周杰伦", "晴天", "周杰伦", 601000, 269000)
        assertTrue(LyricMatch.isAcceptable(good))
        assertFalse(LyricMatch.isAcceptable(bad))
        assertTrue(bad < good)
    }

    @Test
    fun score_match_live_version_penalized_when_query_has_no_flag() {
        val plain = LyricMatch.scoreMatch("晴天", "周杰伦", "晴天", "周杰伦", 269000, 269000)
        val live = LyricMatch.scoreMatch("晴天", "周杰伦", "晴天 (Live)", "周杰伦", 269000, 269000)
        assertTrue(live < plain)
    }

    @Test
    fun score_match_reject_artist_mismatch_and_title_partial() {
        // 同名但是别人的歌（歌手不符）→ 不该接受
        val wrongArtist = LyricMatch.scoreMatch("晴天", "周杰伦", "晴天", "某翻唱", 269000, 269000)
        assertFalse(LyricMatch.isAcceptable(wrongArtist))
    }

    @Test
    fun score_match_accepts_full_hit() {
        val s = LyricMatch.scoreMatch("晴天", "周杰伦", "晴天", "周杰伦", 269500, 269000)
        assertTrue(s >= 55)
    }

    // ---------- 编码识别 ----------

    @Test
    fun decode_local_lrc_utf8_with_bom() {
        val body = "[00:01.00]晴天"
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + body.toByteArray(Charsets.UTF_8)
        assertEquals(body, LyricMatch.decodeLocalLrc(bytes))
    }

    @Test
    fun decode_local_lrc_gbk_fallback() {
        val body = "[00:01.00]周杰伦 - 晴天"
        val gbk = body.toByteArray(java.nio.charset.Charset.forName("GBK"))
        assertEquals(body, LyricMatch.decodeLocalLrc(gbk))
    }

    @Test
    fun decode_local_lrc_utf16le_bom() {
        val body = "[00:01.00]晴天"
        val bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + body.toByteArray(Charsets.UTF_16LE)
        assertEquals(body, LyricMatch.decodeLocalLrc(bytes))
    }

    // ---------- fixLastLineEnd ----------

    @Test
    fun fix_last_line_end_extends_last_line_to_duration() {
        val lines = listOf(
            LyricLine(0, 4000, "a"),
            LyricLine(4000, 8000, "b"),   // end 只有 4s 后
        )
        val fixed = LyricParser.fixLastLineEnd(lines, 180000)
        assertEquals(180000L, fixed.last().endMs)
        assertEquals(0, fixed.first().endMs.compareTo(4000))
    }

    @Test
    fun fix_last_line_end_noop_for_zero_duration() {
        val lines = listOf(LyricLine(0, 4000, "a"))
        assertEquals(lines, LyricParser.fixLastLineEnd(lines, 0))
    }

    // ---------- LyricClock 换歌强制对齐 ----------

    @Test
    fun lyric_clock_switches_track_forces_align_even_within_600ms() {
        val c = LyricClock()
        c.anchor(true, 100_000L, "trackA")
        // 同一首：一点小差异不算 jump
        c.anchor(true, 100_000L, "trackA")

        // 换歌：controller 还没归零时（旧值 100_000）也要立刻对齐（switched 强制）
        c.anchor(true, 100_000L, "trackB")
        assertEquals("换歌必须强制对齐到 controllerPos", 100_000L, c.positionMs)

        // 换歌后 controller 归零 = 0
        c.anchor(true, 0L, "trackB")
        assertEquals(0L, c.positionMs)
    }

    @Test
    fun lyric_clock_normal_play_does_not_reset_on_small_diff() {
        val c = LyricClock()
        c.anchor(true, 1000L, "t1")
        // 600ms 内的小差异不是 jump → 不应把 positionMs 打回去
        val before = c.positionMs
        c.anchor(true, 1400L, "t1")
        assertEquals(before, c.positionMs)
    }
}
