package com.yg.comic.music.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.Deflater

/**
 * 歌词解析纯函数单测：LRC 多时间标签 + offset、网易 YRC、酷狗 KRC（XOR+zlib）、AMLL TTML。
 */
class LyricParserTest {

    // ---------- LRC ----------

    @Test
    fun lrc_basic_and_offset() {
        val text = """
            [ti:晴天]
            [ar:周杰伦]
            [offset:500]
            [00:29.26]故事的小黄花
            [00:32.71]从出生那年就飘着
            [00:36.24][01:36.24]童年的荡秋千
        """.trimIndent()
        val lines = LyricParser.parseLrc(text)
        // 多时间标签展开成 4 行：故事、从出生、童年(00:36)、童年(01:36)
        assertEquals(4, lines.size)
        // offset 500 叠加：[00:29.26] + 500ms = 29760
        assertEquals(29760L, lines[0].beginMs)
        assertEquals("故事的小黄花", lines[0].text)
        assertTrue(lines[0].words.isEmpty())
        // 多时间标签 → 展开成两行同一文本
        assertEquals(2, lines.count { it.text == "童年的荡秋千" })
        // 结束时间是下一行 begin
        assertEquals(lines[1].beginMs, lines[0].endMs)
    }

    @Test
    fun lrc_handles_colon_centiseconds_and_three_digit_frac() {
        val t = "[01:02:3]A\n[01:05.12]B\n[01:05.125]C"
        val l = LyricParser.parseLrc(t)
        assertEquals(62300L, l[0].beginMs) // 1:02 第 3 个小数点 → 0.3s
        assertEquals(65120L, l[1].beginMs)
    }

    @Test
    fun lrc_empty_or_garbage_returns_empty() {
        assertEquals(0, LyricParser.parseLrc("").size)
        assertEquals(0, LyricParser.parseLrc("no timestamps here").size)
    }

    // ---------- 网易 YRC ----------

    @Test
    fun yrc_word_level() {
        val yrc = """
            [0,1000] 作词 : 方文山
            [22070,1620](22070,130,0)一(22200,210,0)群(22410,130,0)嗜
        """.trimIndent()
        val lines = LyricParser.parseYrc(yrc)
        assertEquals(2, lines.size)
        assertEquals(22070L, lines[1].beginMs)
        assertEquals(22070L + 1620, lines[1].endMs)
        assertEquals(3, lines[1].words.size)
        assertEquals("一", lines[1].words[0].text)
        assertEquals(130L, lines[1].words[0].durMs)
        assertTrue(lines[1].isWordLevel)
        // 无逐词括号的元信息行 → 行级
        assertTrue(lines[0].words.isEmpty())
        assertEquals("作词 : 方文山", lines[0].text)
    }

    @Test
    fun yrc_single_word_parenthesized_metadata_does_not_crash() {
        // 网易 YRC 里 (0,1000,0) 包着整句元信息的写法也要兜住
        val yrc = "[0,1000](0,1000,0) 作词 : 方文山\n[22070,1620](22070,130,0)一"
        val lines = LyricParser.parseYrc(yrc)
        assertEquals(2, lines.size)
        assertEquals("作词 : 方文山", lines[0].text.trim())
        assertTrue(lines[1].isWordLevel)
    }

    // ---------- 酷狗 KRC ----------

    /** 把明文 KRC 按酷狗算法加密成 base64，用于端到端验证解密。 */
    private fun encryptKrc(plain: String): String {
        val key = byteArrayOf(
            0x40, 0x47, 0x61, 0x77, 0x5e, 0x32, 0x74,
            0x47, 0x51, 0x36, 0x31, 0x2d, 0xce.toByte(), 0xd2.toByte(), 0x6e, 0x69,
        )
        val bo = ByteArrayOutputStream()
        val d = Deflater()
        d.setInput(plain.toByteArray(Charsets.UTF_8))
        d.finish()
        val buf = ByteArray(4096)
        while (!d.finished()) {
            val n = d.deflate(buf)
            if (n > 0) bo.write(buf, 0, n) else break
        }
        // 用 zlib 默认头
        val z = bo.toByteArray()
        val body = ByteArray(z.size) { i -> (z[i].toInt() xor key[i % 16].toInt()).toByte() }
        val out = ByteArray(4 + body.size)
        out[0] = 'k'.code.toByte(); out[1] = 'r'.code.toByte(); out[2] = 'c'.code.toByte(); out[3] = '1'.code.toByte()
        System.arraycopy(body, 0, out, 4, body.size)
        return Base64.getEncoder().encodeToString(out)
    }

    @Test
    fun krc_decrypt_and_parse_roundtrip() {
        val plain = "[ti:晴天]\n[offset:0]\n[0,2250]<0,160,0>晴<160,160,0>天\n[2250,2250]<0,450,0>词<450,450,0>："
        val b64 = encryptKrc(plain)
        val dec = LyricParser.decryptKrc(b64)
        assertNotNull(dec)
        assertEquals(plain, dec)
        val lines = LyricParser.parseKrc(dec!!)
        assertEquals(2, lines.size)
        assertEquals("晴天", lines[0].text)
        assertEquals(2, lines[0].words.size)
        assertEquals(0L, lines[0].words[0].startMs)
        assertEquals(160L, lines[0].words[1].startMs)
        assertEquals("天", lines[0].words[1].text)
        assertEquals(0L + 2250, lines[0].endMs)
    }

    @Test
    fun krc_bad_payload_returns_null() {
        assertEquals(null, LyricParser.decryptKrc("not base64 !!!"))
        assertEquals(null, LyricParser.decryptKrcBytes(byteArrayOf(1, 2, 3)))
    }

    // ---------- AMLL TTML ----------

    @Test
    fun ttml_word_level_with_mmss_and_hhmmss() {
        val ttml = """<tt xmlns="http://www.w3.org/ns/ttml"><body><div>
            <p begin="00:29.231" end="00:32.723"><span begin="00:29.231" end="00:29.692">故</span><span begin="00:29.692" end="00:30.057">事</span></p>
            <p begin="00:01:00.000" end="00:01:02.000"><span begin="00:01:00.000" end="00:01:01.000">A</span></p>
        </div></body></tt>"""
        val lines = LyricParser.parseTtml(ttml)
        assertEquals(2, lines.size)
        assertEquals(29231L, lines[0].beginMs)
        assertEquals(32723L, lines[0].endMs)
        assertEquals("故事", lines[0].text)
        assertEquals(2, lines[0].words.size)
        assertEquals(29231L, lines[0].words[0].startMs)
        // HH:MM:SS
        assertEquals(60000L, lines[1].beginMs)
    }

    @Test
    fun parseAuto_dispatches_all_formats() {
        assertTrue(LyricParser.parseAuto("[00:01.00]hi").isNotEmpty())
        assertTrue(LyricParser.parseAuto("[0,1000](0,1000,0)词").first().isWordLevel)
        assertTrue(LyricParser.parseAuto("<tt><body><p begin=\"1s\" end=\"2s\">x</p></body></tt>").isNotEmpty())
    }

    // ---------- 模型索引 ----------

    @Test
    fun indexAt_and_gapAfter() {
        val lines = listOf(
            LyricLine(0, 1000, "a"),
            LyricLine(1000, 2000, "b"),
            LyricLine(5000, 6000, "c"),
        )
        val doc = LyricDocument(lines, LyricSourceKind.LOCAL_LRC)
        assertEquals(0, doc.indexAt(500))
        assertEquals(1, doc.indexAt(1999))
        assertEquals(2, doc.indexAt(5000))
        assertEquals(-1, doc.indexAt(-1))
        // b 到 c 之间空 3000ms → 呼吸点
        assertEquals(3000L, doc.gapAfter(1))
    }
}
