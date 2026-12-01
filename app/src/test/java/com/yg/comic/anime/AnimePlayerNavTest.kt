package com.yg.comic.anime

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 323：快速进入→返回卡半截、返回失效的回归保护。
 * 核心不变量：任意进入/退出被打断后，状态只能是「Play 全屏」或「Catalog 干净」两态之一，
 * 绝不出现半截；在播放页时返回永远有效。
 */
class AnimePlayerNavTest {

    @Test
    fun fullscreenActive_playingOrLeaving() {
        assertTrue(animeFullscreenActive(playing = true, leaving = false))
        assertTrue(animeFullscreenActive(playing = false, leaving = true)) // 退出收回动画期间仍全屏
        assertFalse(animeFullscreenActive(playing = false, leaving = false))
    }

    @Test
    fun backEnabled_whilePlaying_evenWhenSubjectAndEpisodeCleared_bug323() {
        // 快速进入→返回：subject/episode 已被清空，但路由仍在播放页，返回必须有效（旧逻辑此处失效）
        assertTrue(animeBackEnabled(playing = true, hasSubject = false, hasShow = false, hasShelf = false))
    }

    @Test
    fun backEnabled_catalogOnly_isFalse() {
        assertFalse(animeBackEnabled(playing = false, hasSubject = false, hasShow = false, hasShelf = false))
    }

    @Test
    fun backEnabled_subjectDetail_orShelf_areTrue() {
        assertTrue(animeBackEnabled(playing = false, hasSubject = true, hasShow = false, hasShelf = false))
        assertTrue(animeBackEnabled(playing = false, hasSubject = false, hasShow = false, hasShelf = true))
    }

    @Test
    fun interruptInvariant_neverHalfState_convergesToPlayOrCleanCatalog() {
        // 进入播放：playing=true → 全屏
        var playing = true
        var leaving = false
        assertTrue(animeFullscreenActive(playing, leaving))
        // 快速返回打断：pop 路由 + 兜底 leaving → 动画途中仍全屏（不露底栏、不半截）
        leaving = true
        playing = false
        assertTrue(animeFullscreenActive(playing, leaving))
        // 收回动画结束：只剩 Catalog，状态干净，返回归目录逻辑
        leaving = false
        assertFalse(animeFullscreenActive(playing, leaving))
        assertFalse(animeBackEnabled(playing, hasSubject = false, hasShow = false, hasShelf = false))
    }
}
