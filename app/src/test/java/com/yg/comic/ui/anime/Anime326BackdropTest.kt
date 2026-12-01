package com.yg.comic.ui.anime

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 326：锁定播放器背景底色选型——有封面才压黑，没封面必须回退主题色（surfaceVariant），
 * 不能在展开动画里露出硬编码黑块。书架 Anime 路由的 NavDisplay backdropColor 也已改为主题色。
 */
class Anime326BackdropTest {
    @Test
    fun backdropUsesBlack_whenHasCover() {
        assertTrue(backdropUsesBlack(true))
    }

    @Test
    fun backdropUsesBlack_whenNoCover_fallsBackToTheme() {
        assertFalse(backdropUsesBlack(false))
    }
}
