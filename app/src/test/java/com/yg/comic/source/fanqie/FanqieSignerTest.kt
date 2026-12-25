package com.yg.comic.source.fanqie

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/** 番茄听书 2026-12 设备注册/请求签名相关算法的离线回归锁。 */
class FanqieSignerTest {

    @Test fun sm3MatchesStandardVector() {
        val hex = FanqieAppClient.sm3("abc".toByteArray()).joinToString("") { "%02x".format(it) }
        assertEquals("66c7f0f462eeedd9d1f2d46bdc10e4e24167c4875cf2f7a2297da02b8f4ba8e0", hex)
    }

    @Test fun argusStartsWithLowRandHeaderAndProducesBase64() {
        val query = "iid=123&device_id=456&version_name=7.0.1.32&item_ids=789&tone_id=0"
        val argus = FanqieAppClient.buildArgus(query, "", 1798211379L, 123456)
        val raw = Base64.getDecoder().decode(argus)
        assertTrue(argus.isNotBlank())
        assertEquals(0xF2.toByte(), raw[0])
        assertEquals(0x81.toByte(), raw[1])
        assertTrue(raw.size > 32)
    }

    @Test fun ladonEncodesTimestampPayload() {
        val ladon = FanqieAppClient.buildLadon(1798211379L, byteArrayOf(1, 2, 3, 4))
        val raw = Base64.getDecoder().decode(ladon)
        assertEquals(1, raw[0].toInt())
        assertEquals(4, raw[3].toInt())
        assertTrue(raw.size > 20)
    }

    @Test fun spadeKeyMatchesLivePlayinfoSample() {
        // 2026-12 实测 playinfo 的 encryption_key 原值，推导结果与 Python 原型一致
        val spade = "orws9mGKKdp4lDPuSqEG8UmJMfRNszD6TrMH/XiwA8p+jTaKig=="
        val hex = FanqieAudioProvider.spadeKey(spade).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        assertEquals("c46f19984ca8486bafd0e1e216f5bac1", hex)
    }

    @Test fun playbackUriClassifier() {
        assertTrue(com.yg.comic.ui.reader.AudiobookPlayback.isPlayableUri("file:///cache/a.m4a"))
        assertTrue(com.yg.comic.ui.reader.AudiobookPlayback.isPlayableUri("https://example.com/a.mp3"))
        assertTrue(!com.yg.comic.ui.reader.AudiobookPlayback.isPlayableUri("fya:c:0:123:456"))
    }
}