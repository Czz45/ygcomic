package com.yg.comic.music.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 歌词特效纯数学单测（18 种特效共用的 progress / beatPhase / distanceWeight / enterProgress）。
 */
class LyricEffectMathTest {

    private fun word(start: Long, dur: Long, text: String = "字") =
        LyricWord(startMs = start, durMs = dur, text = text)

    private fun line(begin: Long, end: Long, words: List<LyricWord> = emptyList(), text: String = "行") =
        LyricLine(beginMs = begin, endMs = end, text = text, words = words)

    @Test
    fun wordProgress_clamps_to_0_1() {
        val w = word(1000, 500)
        assertEquals(0f, LyricEffectMath.wordProgress(w, 500), 0.0001f)
        assertEquals(0f, LyricEffectMath.wordProgress(w, 1000), 0.0001f)
        assertEquals(0.5f, LyricEffectMath.wordProgress(w, 1250), 0.0001f)
        assertEquals(1f, LyricEffectMath.wordProgress(w, 1500), 0.0001f)
        assertEquals(1f, LyricEffectMath.wordProgress(w, 9999), 0.0001f)
    }

    @Test
    fun wordProgress_zeroDur_switches_on_start() {
        val w = word(1000, 0)
        assertEquals(0f, LyricEffectMath.wordProgress(w, 999), 0.0001f)
        assertEquals(1f, LyricEffectMath.wordProgress(w, 1000), 0.0001f)
    }

    @Test
    fun lineProgress_without_words_is_linear() {
        val l = line(1000, 3000)
        assertEquals(0f, LyricEffectMath.lineProgress(l, 1000), 0.0001f)
        assertEquals(0.5f, LyricEffectMath.lineProgress(l, 2000), 0.0001f)
        assertEquals(1f, LyricEffectMath.lineProgress(l, 5000), 0.0001f)
    }

    @Test
    fun lineProgress_with_words_is_mean_of_word_progress() {
        val l = line(0, 2000, listOf(word(0, 500), word(500, 500)))
        assertEquals(0f, LyricEffectMath.lineProgress(l, 0), 0.0001f)
        // 500ms：第一词 1.0，第二词 0.0 → 均值 0.5
        assertEquals(0.5f, LyricEffectMath.lineProgress(l, 500), 0.0001f)
        assertEquals(1f, LyricEffectMath.lineProgress(l, 1000), 0.0001f)
    }

    @Test
    fun beatPhase_is_periodic_and_bounded() {
        assertEquals(0f, LyricEffectMath.beatPhase(0, 500), 0.0001f)
        assertEquals(0.5f, LyricEffectMath.beatPhase(250, 500), 0.0001f)
        assertEquals(0f, LyricEffectMath.beatPhase(500, 500), 0.0001f)
        val p = LyricEffectMath.beatPhase(1234567, 1200)
        assertTrue(p in 0f..1f)
        assertEquals(0f, LyricEffectMath.beatPhase(100, 0), 0.0001f)
    }

    @Test
    fun distanceWeight_current_is_one_and_decays() {
        assertEquals(1f, LyricEffectMath.distanceWeight(3, 3), 0.0001f)
        val w1 = LyricEffectMath.distanceWeight(4, 3)
        val w2 = LyricEffectMath.distanceWeight(6, 3)
        assertTrue(w1 < 1f)
        assertTrue(w2 < w1)
        assertTrue(w2 > 0f)
    }

    @Test
    fun enterProgress_ramps_in_350ms_then_holds() {
        val l = line(1000, 2000)
        assertEquals(0f, LyricEffectMath.enterProgress(l, 1000), 0.0001f)
        assertEquals(0.5f, LyricEffectMath.enterProgress(l, 1175), 0.0001f)
        assertEquals(1f, LyricEffectMath.enterProgress(l, 1350), 0.0001f)
        assertEquals(1f, LyricEffectMath.enterProgress(l, 9000), 0.0001f)
    }

    @Test
    fun all_twenty_two_effects_have_unique_keys_and_labels() {
        // 381：新增 Folia 浮名 / 心象 / 群唱 / 云阶四个前排主题。
        assertEquals(22, LyricEffect.entries.size)
        assertEquals(22, LyricEffect.entries.map { it.key }.toSet().size)
        assertEquals(22, LyricEffect.entries.map { it.label }.toSet().size)
        assertEquals(LyricEffect.FROSTED_SCROLL, LyricEffect.byKey(null))
        assertEquals(LyricEffect.FROSTED_SCROLL, LyricEffect.byKey("nope"))
        assertEquals(LyricEffect.VINYL, LyricEffect.byKey("vinyl"))
        assertEquals(LyricEffect.LIUGUANG, LyricEffect.byKey("liuguang"))
        assertEquals(LyricEffect.FOLIA_FUME, LyricEffect.byKey("folia_fume"))
        assertEquals(LyricEffect.FOLIA_CADENZA, LyricEffect.byKey("folia_cadenza"))
        assertEquals(LyricEffect.FOLIA_CAPPELLA, LyricEffect.byKey("folia_cappella"))
        assertEquals(LyricEffect.FOLIA_PARTITA, LyricEffect.byKey("folia_partita"))
        assertEquals(
            listOf("浮名", "心象", "群唱", "云阶"),
            listOf("folia_fume", "folia_cadenza", "folia_cappella", "folia_partita")
                .map { LyricEffect.byKey(it).label },
        )
    }
}
