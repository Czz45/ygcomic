package com.yg.comic.anime

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 318 三处修复的纯逻辑回归：
 * ① 线路标签命名 + 去重（animeLineChips / animeVariantQuality / animeVariantTail）
 * ② 书架长按「清除观看记录」只清进度、不丢收藏（AnimeShelfStore.clearProgress）
 */
class Anime318FixesTest {
    @get:Rule val temp = TemporaryFolder()

    private fun variant(id: String, caption: String, url: String) =
        AnimeVariant(sourceId = id, sourceName = caption, mediaUrl = url)

    // ① 同一集 4 条直链、caption 全是「第01集·1080P」：旧版会显示 4 个一模一样的 chip，现在应是线路1..4。
    @Test fun lineChipsRelabelRepeatedCaptionsAsDistinctLines() {
        val variants = (1..4).map { variant("anich:1:$it", "第01集·1080P", "https://m/$it.mp4") }
        val chips = animeLineChips(variants, playingSourceId = "anich:1:2")
        assertEquals(4, chips.size)
        assertEquals(listOf("线路1", "线路2", "线路3", "线路4"), chips.map { it.label })
        assertTrue(chips.all { it.quality == "1080P" })
        assertTrue(chips.none { it.label.contains("第01集") })
        assertEquals(listOf(false, true, false, false), chips.map { it.current })
    }

    // ① 同一 mediaUrl 的多条直链视为同一条线路，去重后只留一条。
    @Test fun lineChipsDedupeSameMediaUrl() {
        val variants = listOf(
            variant("a", "1080P", "https://m/x.mp4"),
            variant("b", "1080P", "https://m/x.mp4"),
            variant("c", "720P", "https://m/y.mp4"),
        )
        val chips = animeLineChips(variants, null)
        assertEquals(2, chips.size)
        assertEquals(listOf("线路1", "线路2"), chips.map { it.label })
    }

    // ① caption 带字幕组时附在后面，画质单独放 quality。
    @Test fun lineChipsKeepSubtitleGroupTail() {
        val chips = animeLineChips(listOf(variant("s", "第01集·1080P·桜都字幕组", "https://m/1.mp4")), null)
        assertEquals("线路1 · 桜都字幕组", chips.single().label)
        assertEquals("1080P", chips.single().quality)
    }

    @Test fun qualityAndTailParsing() {
        assertEquals("1080P", animeVariantQuality("第01集·1080P"))
        assertEquals("2160P", animeVariantQuality("4K HDR"))
        assertEquals("", animeVariantQuality("第01集"))
        assertEquals("", animeVariantTail("第01集·1080P"))
        assertEquals("桜都字幕组", animeVariantTail("第01集·1080P·桜都字幕组"))
    }

    // ② 清除观看记录：保留收藏/封面，只把集/源/进度/时间清空。
    @Test fun clearProgressKeepsMembershipButWipesPlaybackState() {
        val data = File(temp.root, "shelf.json")
        val key = "anich:39419"
        val show = AnimeShow(
            key, "混在末日，独自成仙", 1, listOf("a"),
            listOf(AnimeEpisode("$key:6", key, "t", 6, null,
                listOf(AnimeVariant("anich:6:2", "a", "https://m/6.mp4")))),
        )
        fun store() = AnimeShelfStore(
            read = { if (data.exists()) data.readText() else null },
            write = { data.writeText(it) },
        )
        val shelf = store()
        shelf.setSaved(show, cover = "https://c/cover.jpg", value = true)
        shelf.remember(key, "$key:6", 6, "anich:6:2", 512_000L)

        shelf.clearProgress(key)

        val got = store().entries.value.single()
        assertEquals(key, got.key)
        assertEquals("https://c/cover.jpg", got.cover)
        assertNull(got.episodeKey)
        assertEquals(0, got.episodeNumber)
        assertNull(got.sourceId)
        assertEquals(0L, got.positionMs)
        assertEquals(0L, got.updatedAt)
    }
}
