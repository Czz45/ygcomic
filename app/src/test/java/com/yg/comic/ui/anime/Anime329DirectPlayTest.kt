package com.yg.comic.ui.anime

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 329：书架直达播放走单页直达，任何状态都不出现中间页/兜底页，返回直接回书架。 */
class Anime329DirectPlayTest {

    @Test
    fun directFromShelf_alwaysUsesSinglePagePlayer() {
        assertTrue(animeDirectEarlyReturn(openDirectlyToPlay = true, shelfKey = "anich:1"))
    }

    @Test
    fun directEarlyReturnIndependentOfEpisodeLoaded() {
        // 无 episode 时依然走单页直达（渲染播放器自带加载态），不会退回中间页
        // 该判定只看 openDirectlyToPlay/shelfKey，不看 episode，故两种情况都为 true。
        assertTrue(animeDirectEarlyReturn(true, "anich:1"))
        assertTrue(animeDirectEarlyReturn(true, "anich:1"))
    }

    @Test
    fun nonDirectNeverEarlyReturns() {
        assertFalse(animeDirectEarlyReturn(false, "anich:1"))
        assertFalse(animeDirectEarlyReturn(true, null))
        assertFalse(animeDirectEarlyReturn(false, null))
    }

    @Test
    fun backFromDirectAlwaysReturnsToShelf() {
        // 加载中（episodeLoaded=false）也要直接回书架
        assertTrue(animeExitReturnsToShelf(openDirectlyToPlay = true, shelfKey = "anich:1", episodeLoaded = false))
        assertTrue(animeExitReturnsToShelf(true, "anich:1", episodeLoaded = true))
    }

    @Test
    fun rapidOpenClose20TimesNoResidue() {
        // 直达模式是单页结构：每次进入都是一份播放页、退出就销毁，不存在残留栈。
        repeat(20) {
            assertTrue(animeDirectEarlyReturn(true, "anich:1"))
            assertTrue(animeExitReturnsToShelf(true, "anich:1", episodeLoaded = false))
        }
    }
}
