package com.yg.comic.source

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 目录卷识别与排序：第X集是章节单位，不能当卷；第142集不能因“第一期开播”被算成第1集。 */
class SourceTocOrderTest {
    private fun ch(title: String, url: String = "u-${title.hashCode()}", volume: Boolean = false) =
        SourceChapter(title = title, url = url, isVolume = volume)

    @Test
    fun episodeTitlesAreNotVolumesAndSortByEpisodeNumber() {
        val raw = listOf(
            ch("第142集 第一期开播"),
            ch("第2集 江家大小姐"),
            ch("第1集 蛋皮吐司"),
            ch("第3集 组团点外卖"),
            ch("第10集 下头校霸"),
        )
        val out = SourceRepository.normalizeToc(raw)
        assertEquals(listOf("第1集 蛋皮吐司", "第2集 江家大小姐", "第3集 组团点外卖", "第10集 下头校霸", "第142集 第一期开播"), out.map { it.title })
        assertTrue(out.none { it.isVolume })
        assertEquals(142, SourceRepository.tocChapterNumber("第142集 第一期开播"))
    }

    @Test
    fun staleCachedEpisodeVolumesAreRepaired() {
        val cached = listOf(
            ch("第1集 蛋皮吐司", volume = true),
            ch("第142集 第一期开播", volume = false),
            ch("第2集 江家大小姐", volume = true),
        )
        val out = SourceRepository.normalizeToc(cached)
        assertTrue(out.none { it.isVolume })
        assertEquals(listOf("第1集 蛋皮吐司", "第2集 江家大小姐", "第142集 第一期开播"), out.map { it.title })
    }

    @Test
    fun realVolumeTitlesStillWork() {
        val vol = "第三卷 扬名修魔海"
        assertEquals(vol, SourceRepository.splitVolume(vol).first)
        assertEquals("", SourceRepository.splitVolume(vol).second)
        assertTrue(SourceRepository.normalizeToc(listOf(ch(vol))).single().isVolume)

        val combined = "第三卷 扬名修魔海 第一百四十一章 斗邪派"
        assertEquals(vol, SourceRepository.splitVolume(combined).first)
        assertEquals("第一百四十一章 斗邪派", SourceRepository.splitVolume(combined).second)
        assertEquals(141, SourceRepository.tocChapterNumber(combined))
    }

    @Test
    fun episodeUnitOnlyActsAsVolumeWhenFollowedByExplicitChapter() {
        assertNull(SourceRepository.splitVolume("第1集 蛋皮吐司").first)
        assertNull(SourceRepository.splitVolume("第1集").first)
        val (volume, chapter) = SourceRepository.splitVolume("第一集 风起 第3章 出发")
        assertEquals("第一集 风起", volume)
        assertEquals("第3章 出发", chapter)
        assertFalse(SourceRepository.normalizeToc(listOf(ch("第一集 风起 第3章 出发"))).single().isVolume)
    }
}