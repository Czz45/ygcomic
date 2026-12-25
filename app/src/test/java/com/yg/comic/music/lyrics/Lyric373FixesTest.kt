package com.yg.comic.music.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 373 歌词对齐 / 校时 修复单测：
 *  - progressToX：非等宽字符边界的插值（不再按字数等分切错字）
 *  - sweepEndMs：普通 LRC 75% 收敛 + 1600ms 下限 / 6000ms 上限；逐词行不受影响
 *  - LyricClock：播放中 650ms 抖动不倒退；>2s 才硬对齐 seek
 *  - 本地 .lrc 名字匹配收紧（isPlausibleLrcNameMatch）
 */
class Lyric373FixesTest {

    // ---------- progressToX ----------

    @Test
    fun progressToX_interpolates_between_uneven_boundaries() {
        // 4 字符，宽度不等：0..10, 10..70（宽字）, 70..80, 80..90
        val b = floatArrayOf(0f, 10f, 70f, 80f, 90f)
        assertEquals(0f, LyricStageMath.progressToX(0f, b), 0.001f)
        assertEquals(90f, LyricStageMath.progressToX(1f, b), 0.001f)
        // 25% = 字符序号 1.0 → 恰在边界 10
        assertEquals(10f, LyricStageMath.progressToX(0.25f, b), 0.001f)
        // 50% = 字符序号 2.0 → 恰在边界 70
        assertEquals(70f, LyricStageMath.progressToX(0.5f, b), 0.001f)
        // 37.5% = 字符序号 1.5 → 10..70 中间 = 40（按字宽插值，而不是 90*0.375=33.75）
        assertEquals(40f, LyricStageMath.progressToX(0.375f, b), 0.001f)
    }

    @Test
    fun progressToX_coerces_out_of_range_and_handles_degenerate() {
        val b = floatArrayOf(0f, 5f, 15f)
        assertEquals(0f, LyricStageMath.progressToX(-1f, b), 0.001f)
        assertEquals(15f, LyricStageMath.progressToX(2f, b), 0.001f)
        assertEquals(0f, LyricStageMath.progressToX(0.5f, floatArrayOf()), 0.001f)
        assertEquals(7f, LyricStageMath.progressToX(0.5f, floatArrayOf(7f)), 0.001f)
    }

    // ---------- sweepEndMs ----------

    private fun line(b: Long, e: Long, text: String = "歌词", words: List<LyricWord> = emptyList()) =
        LyricLine(beginMs = b, endMs = e, text = text, words = words)

    @Test
    fun sweepEndMs_plain_lrc_converges_to_75_percent_but_capped_6s() {
        // span = 4s → 75% = 3s
        val lines = listOf(line(0, 4000), line(4000, 8000))
        assertEquals(3000L, LyricStageMath.sweepEndMs(lines, 0))
    }

    @Test
    fun sweepEndMs_plain_lrc_min_1600_ms_for_short_line() {
        // span = 1s → 75% = 750ms，但下限 1600 → 用 1600（实际 span 只有 1000 → minOf(span,1600)=1000）
        // span = 1s 时 minOf(span, maxOf(1600,...)) = span → begin + 1000
        val lines = listOf(line(0, 1000), line(1000, 2000))
        assertEquals(1000L, LyricStageMath.sweepEndMs(lines, 0))
        // span = 2000 → 75% = 1500 → 下限 1600 → 1600
        val lines2 = listOf(line(0, 2000), line(2000, 4000))
        assertEquals(1600L, LyricStageMath.sweepEndMs(lines2, 0))
    }

    @Test
    fun sweepEndMs_plain_lrc_capped_at_6s_even_for_long_span() {
        // span = 20s → 75% = 15s → 上限 6000 → begin + 6000
        val lines = listOf(line(0, 20_000), line(20_000, 40_000))
        assertEquals(6000L, LyricStageMath.sweepEndMs(lines, 0))
    }

    @Test
    fun sweepEndMs_word_level_line_uses_effective_end() {
        val words = listOf(LyricWord(0, 1000, "歌"), LyricWord(1000, 1000, "词"))
        val lines = listOf(line(0, 4000, "歌词", words), line(4000, 8000))
        // 逐词：返回 effectiveEndMs（= line.endMs = 4000）
        assertEquals(4000L, LyricStageMath.sweepEndMs(lines, 0))
    }

    // ---------- LyricClock 防回跳 ----------

    @Test
    fun lyricClock_play_does_not_go_backwards_on_650ms_jitter() {
        var now = 1_000_000_000L
        val c = LyricClock { now }
        c.anchor(true, 10_000L, "t1")
        assertEquals(10_000L, c.positionMs)
        // 模拟 500ms 后 controller 位置比 expected 小 650ms（播放循环略慢）
        now += 500_000_000L
        // expected = anchor + 500 = 10500; controller 给 9850 → err = -650
        c.anchor(true, 9_850L, "t1")
        assertTrue("播放中绝不能倒退", c.positionMs >= 10_000L)

        // 多次 500ms 抖动也不应真的往回退
        repeat(10) {
            now += 500_000_000L
            c.anchor(true, c.positionMs - 650L, "t1")
            assertTrue(c.positionMs >= 10_000L)
        }
    }

    @Test
    fun lyricClock_large_jump_over_2s_hard_aligns() {
        var now = 1_000_000_000L
        val c = LyricClock { now }
        c.anchor(true, 10_000L, "t1")
        now += 500_000_000L  // expected 10500
        c.anchor(true, 60_000L, "t1")   // err = +49500 → 硬对齐
        assertEquals(60_000L, c.positionMs)
        // 向后的大 seek 也一样硬对齐
        now += 500_000_000L
        c.anchor(true, 5_000L, "t1")
        assertEquals(5_000L, c.positionMs)
    }

    @Test
    fun lyricClock_pause_resume_immediate_align() {
        var now = 1_000_000_000L
        val c = LyricClock { now }
        c.anchor(true, 10_000L, "t1")
        now += 500_000_000L
        c.anchor(false, 10_500L, "t1")  // pause
        assertEquals(10_500L, c.positionMs)
        now += 5_000_000_000L
        c.anchor(false, 10_500L, "t1")
        assertEquals(10_500L, c.positionMs)  // 暂停期间不推进
        now += 100_000_000L
        c.anchor(true, 10_500L, "t1")  // resume
        assertEquals(10_500L, c.positionMs)
    }

    // ---------- 本地 .lrc 名字匹配收紧 ----------

    @Test
    fun lrc_name_match_accepts_exact_and_reasonable_suffix() {
        assertTrue(LyricMatch.isPlausibleLrcNameMatch("晴天", "晴天.lrc"))
        assertTrue(LyricMatch.isPlausibleLrcNameMatch("晴天", "晴天 (Live).lrc"))
        assertTrue(LyricMatch.isPlausibleLrcNameMatch("晴天", "晴天 - 周杰伦.lrc"))
    }

    @Test
    fun lrc_name_match_rejects_unrelated_or_short_substring() {
        assertFalse(LyricMatch.isPlausibleLrcNameMatch("晴天", "雨天.lrc"))
        // 晴天娃娃：较短者 2 / 较长者 4 = 0.5 < 0.75 → 拒绝
        assertFalse(LyricMatch.isPlausibleLrcNameMatch("晴天", "晴天娃娃.lrc"))
        // 一两个字碰巧包含：歌名很长，候选只包含里边的两个字
        assertFalse(LyricMatch.isPlausibleLrcNameMatch("这是一首非常长的歌曲名字", "歌曲.lrc"))
    }

    @Test
    fun lrc_match_level_still_exact_and_tightened_loose() {
        assertEquals(2, LyricMatch.localLrcMatchLevel("晴天", "晴天.lrc"))
        assertEquals(1, LyricMatch.localLrcMatchLevel("晴天", "晴天 - 周杰伦.lrc"))
        assertEquals(1, LyricMatch.localLrcMatchLevel("晴天 (Live)", "晴天.lrc"))
        assertEquals(0, LyricMatch.localLrcMatchLevel("晴天", "晴天娃娃.lrc"))
        assertEquals(0, LyricMatch.localLrcMatchLevel("晴天", "雨天.lrc"))
    }

    // ---------- 380：歌手 - 歌名 形式不能因歌手段相同而串歌 ----------

    @Test
    fun lrc_dash_names_with_same_artist_do_not_cross_match() {
        // 旧实现把两段都截成「周杰伦」，发如雪.lrc 会命中晴天/稻香。
        assertEquals(0, LyricMatch.localLrcMatchLevel("周杰伦 - 稻香", "周杰伦 - 发如雪.lrc"))
        assertEquals(0, LyricMatch.localLrcMatchLevel("周杰伦 - 晴天", "周杰伦 - 发如雪.lrc", "周杰伦"))
        assertFalse(LyricMatch.isPlausibleLrcNameMatch("周杰伦 - 稻香", "周杰伦 - 发如雪.lrc"))
        assertFalse(LyricMatch.isPlausibleLrcNameMatch("周杰伦 - 稻香", "周杰伦.lrc", "周杰伦"))
    }

    @Test
    fun lrc_dash_names_still_match_same_song() {
        assertEquals(2, LyricMatch.localLrcMatchLevel("周杰伦 - 稻香", "周杰伦 - 稻香.lrc"))
        assertEquals(2, LyricMatch.localLrcMatchLevel("周杰伦 - 稻香", "周杰伦 - 稻香.lrc", "周杰伦"))
        assertEquals(1, LyricMatch.localLrcMatchLevel("周杰伦 - 稻香", "稻香.lrc", "周杰伦"))
        assertEquals(1, LyricMatch.localLrcMatchLevel("稻香", "周杰伦 - 稻香.lrc", "周杰伦"))
    }
}
