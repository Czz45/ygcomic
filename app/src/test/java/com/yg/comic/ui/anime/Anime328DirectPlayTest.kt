package com.yg.comic.ui.anime

import com.yg.comic.anime.animeBackEnabled
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 328：书架直达播放——初始栈即 Play、无 episode 也不空白、退出无条件回书架、快速开关收敛。 */
class Anime328DirectPlayTest {

    @Test
    fun initialStackTopIsPlayWhenDirectFromShelf() {
        val stack = animeInitialRouteStack(openDirectlyToPlay = true, shelfKey = "anich:1")
        assertEquals(2, stack.size)
        assertTrue(stack.last() is AnimeWatchRoute.Play)
        assertEquals("anich:1", (stack.last() as AnimeWatchRoute.Play).key)
    }

    @Test
    fun catalogOnlyWhenNotDirect() {
        assertTrue(animeInitialRouteStack(false, "anich:1").last() is AnimeWatchRoute.Catalog)
        assertTrue(animeInitialRouteStack(true, null).last() is AnimeWatchRoute.Catalog)
    }

    @Test
    fun directFallbackIsNotBlank() {
        // 直达模式且 top 非 Play（playing=false）→ 必须显示兜底加载态（非空白）
        assertTrue(animeDirectFallbackShown(openDirectlyToPlay = true, shelfKey = "anich:1", playing = false))
        // 正常播放态不显示兜底
        assertFalse(animeDirectFallbackShown(true, "anich:1", playing = true))
        // 非直达模式不接管
        assertFalse(animeDirectFallbackShown(false, "anich:1", playing = false))
    }

    @Test
    fun exitReturnsToShelfEvenWithoutEpisode() {
        // 直达模式、一集都没加载（episodeLoaded=false）也必须回书架
        assertTrue(animeExitReturnsToShelf(openDirectlyToPlay = true, shelfKey = "anich:1", episodeLoaded = false))
        assertTrue(animeExitReturnsToShelf(true, "anich:1", episodeLoaded = true))
        // 首页路径：没 episode 就不回书架
        assertFalse(animeExitReturnsToShelf(false, "anich:1", episodeLoaded = false))
    }

    @Test
    fun rapidOpenClose20TimesConvergesToCatalogNoResidue() {
        var stack = animeInitialRouteStack(true, "anich:1").toMutableList()
        repeat(20) {
            // 打开：确保栈顶是 Play
            if (stack.lastOrNull() !is AnimeWatchRoute.Play) stack.add(AnimeWatchRoute.Play("anich:1"))
            // 关闭/返回：弹出 Play
            if (stack.lastOrNull() is AnimeWatchRoute.Play) stack.removeAt(stack.lastIndex)
            // 每次都收敛到"只剩 Catalog、无残留 Play"
            assertEquals(1, stack.size)
            assertTrue(stack.last() is AnimeWatchRoute.Catalog)
            // 重新从栈重建（模拟再次进入直达页）
            stack = animeInitialRouteStack(true, "anich:1").toMutableList()
        }
    }

    @Test
    fun backHandlerAlwaysEnabledInDirectShelfMode() {
        // 直达模式 playing=true 时可用
        assertTrue(animeBackEnabled(playing = true, hasSubject = false, hasShow = false, hasShelf = true))
        // 即使瞬时非播放态，只要在书架直达页（shelfKey 存在）返回也要可用
        assertTrue(animeBackEnabled(playing = false, hasSubject = false, hasShow = false, hasShelf = true))
    }
}
