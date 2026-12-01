package com.yg.comic.anime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 327：书架点番剧必须直达播放、绝不落回剧集列表/详情页。 */
class Anime327ShelfDirectTest {

    private fun ep(key: String, number: Int) = AnimeEpisode(
        key = key, showKey = "anich:1", showTitle = "命运石之门", number = number, title = null,
        variants = emptyList(),
    )

    @Test
    fun directPlayFromShelf_startsInPlay() {
        assertTrue(animeStartInPlay(true, "anich:1"))
    }

    @Test
    fun directPlay_requiresShelfKey() {
        assertFalse(animeStartInPlay(true, null))
        assertFalse(animeStartInPlay(false, "anich:1"))
    }

    @Test
    fun directPlay_neverShowsShelfIntermediate() {
        // playing 即使瞬时为 false（首帧/加载/失败），也不能露出书架剧集列表，否则就是"有概率进详情页"
        assertFalse(animeShowsShelfIntermediate(watching = false, openDirectlyToPlay = true))
        assertFalse(animeShowsShelfIntermediate(watching = true, openDirectlyToPlay = true))
    }

    @Test
    fun normalMode_canShowIntermediateWhenNotWatching() {
        assertTrue(animeShowsShelfIntermediate(watching = false, openDirectlyToPlay = false))
        assertFalse(animeShowsShelfIntermediate(watching = true, openDirectlyToPlay = false))
    }

    @Test
    fun resumeKey_missingOrStaleFallsBackToFirstEpisode() {
        val episodes = listOf(ep("e1", 1), ep("e2", 2), ep("e3", 3))
        // ① 无续播记录 → 第一集
        assertEquals("e1", animePickResumeKey(episodes, savedKey = null, savedNumber = null))
        // 精确命中
        assertEquals("e2", animePickResumeKey(episodes, savedKey = "e2", savedNumber = null))
        // ② 记录指向已下架的集 → 按集号兜底；集号也没有 → 第一集
        assertEquals("e3", animePickResumeKey(episodes, savedKey = null, savedNumber = 3))
        assertEquals("e1", animePickResumeKey(episodes, savedKey = "gone", savedNumber = null))
        assertEquals("e1", animePickResumeKey(episodes, savedKey = "gone", savedNumber = 99))
        // 空剧集 → null（调用方据此停在加载/失败重试态，而非列表）
        assertEquals(null, animePickResumeKey(emptyList(), savedKey = "x", savedNumber = 1))
    }
}
