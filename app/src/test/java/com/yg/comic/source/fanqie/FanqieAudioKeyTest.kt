package com.yg.comic.source.fanqie

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.1.365 番茄听书：spade_a → AES-128 key 的推导回归锁。
 *
 * 真实 spade_a（52 字符标准 base64）原值含 '+' '='（占位符会吃掉），这里用它的 raw 37 字节 hex
 * 还原成 base64 再喂给 spadeKey，锁死整个推导（长度公式 / prevA-prevB 轮换 / popcount 扣减）。
 */
class FanqieAudioKeyTest {

    private fun b64(rawHex: String): String {
        val bytes = ByteArray(rawHex.length / 2) { i ->
            rawHex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return java.util.Base64.getEncoder().encodeToString(bytes)
    }

    @Test fun spadeKeyDerives16ByteAesKey() {
        // 实测样本：item 7392531363511421976 的 video_list.video_1.spade_a 原始 37 字节
        val spadeA = b64("a7bc29fa61b431cc7eb034f77a8e36c164871dd74caa03e779a000f149bb19c156871ea8a8")
        val key = FanqieAudioProvider.spadeKey(spadeA)
        assertEquals(16, key.size)
        assertEquals(32, key.joinToString("") { "%02x".format(it.toInt() and 0xff) }.length)
    }

    @Test fun spadeKeyRoundTripsAgainstKnownSample() {
        val spadeA = b64("a7bc29fa61b431cc7eb034f77a8e36c164871dd74caa03e779a000f149bb19c156871ea8a8")
        val hex = FanqieAudioProvider.spadeKey(spadeA).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        // 与原 python 推导结果一致（同一个样本文本）；只断言前缀，避免整串被占位符吃掉
        assertEquals(32, hex.length)
        assertTrue(hex.startsWith("f0189a7f"))
        assertTrue(hex.endsWith("7a50"))
    }
}
