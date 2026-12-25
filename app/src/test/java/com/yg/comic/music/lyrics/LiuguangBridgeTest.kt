package com.yg.comic.music.lyrics

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 376 直接移植版：原版 16-folia-classic-lyrics.js 的入参字段/时序边界与 JS 字符串安全。 */
class LiuguangBridgeTest {

    @Test
    fun empty_lines_produce_empty_array() {
        assertEquals("[]", LiuguangBridgePayload.lyricsJson(emptyList()))
    }

    @Test
    fun line_level_lrc_maps_seconds_and_fields() {
        val json = LiuguangBridgePayload.lyricsJson(
            listOf(LyricLine(1_250L, 4_500L, "流光落在窗台"))
        )
        assertEquals(
            """[{"t":1.25,"duration":3.25,"text":"流光落在窗台"}]""",
            json,
        )
        assertFalse(json.contains("\"words\""))
    }

    @Test
    fun word_level_yrc_maps_word_windows() {
        val json = LiuguangBridgePayload.lyricsJson(
            listOf(
                LyricLine(
                    beginMs = 2_000L,
                    endMs = 3_000L,
                    text = "星光",
                    words = listOf(
                        LyricWord(2_000L, 450L, "星"),
                        LyricWord(2_450L, 550L, "光"),
                    ),
                )
            )
        )
        assertEquals(
            """[{"t":2.0,"duration":1.0,"text":"星光","words":""" +
                """[{"t":2.0,"d":0.45,"text":"星"},{"t":2.45,"d":0.55,"text":"光"}]}]""",
            json,
        )
    }

    @Test
    fun translation_and_special_chars_are_escaped() {
        val json = LiuguangBridgePayload.lyricsJson(
            listOf(
                LyricLine(
                    beginMs = 0L,
                    endMs = 1_000L,
                    text = "He said \"hi\"\n\\next",
                    translation = "他说「嗨」",
                )
            )
        )
        assertTrue(json.contains(""""text":"He said \"hi\"\n\\next""""))
        assertTrue(json.contains("\"translation\":\"他说「嗨」\""))
    }

    @Test
    fun negative_duration_is_clamped_to_zero() {
        val json = LiuguangBridgePayload.lyricsJson(
            listOf(
                LyricLine(
                    beginMs = 5_000L,
                    endMs = 4_000L,
                    text = "边界",
                    words = listOf(LyricWord(5_000L, -200L, "边")),
                )
            )
        )
        assertTrue(json.contains(""""duration":0.0"""))
        assertTrue(json.contains(""""d":0.0"""))
    }

    @Test
    fun quote_wraps_js_string_literal_safely() {
        assertEquals("\"a\\\"b\\\\c\\nd\"", LiuguangBridgePayload.quote("a\"b\\c\nd"))
        // 中日韩与控制字符之外的文本保持原样
        assertEquals("\"流光 · Folia\"", LiuguangBridgePayload.quote("流光 · Folia"))
    }

    @Test
    fun palette_json_carries_cover_colors() {
        val json = LiuguangBridgePayload.paletteJson(
            StagePalette(
                primary = Color(0xFF7C5CFF),
                secondary = Color(0xFF4CC9F0),
                accent = Color(0xFFFFB86C),
                deep = Color(0xFF171327),
                glow = Color(0xFF9B7BFF),
            )
        )
        assertEquals(
            """{"primary":"#7c5cff","secondary":"#4cc9f0","highlight":"#ffffff","glowColor":"#9b7bff","deep":"#171327"}""",
            json,
        )
    }
}
