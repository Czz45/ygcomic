package com.yg.comic.ui.anime

import com.yg.comic.anime.AnimePlayerSettings
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 310：画中画闸门。
 * 只有 MainActivity.onUserLeaveHint()（用户主动按 Home）会 arm，
 * 返回键 / 应用内导航不会，所以这里守住"没 arm 就绝不进小窗"。
 */
class AnimePipGateTest {

    @Test
    fun `not armed by default so back navigation never opens pip`() {
        AnimePipGate.disarm()
        assertFalse(AnimePipGate.consume())
    }

    @Test
    fun `armed once allows exactly one pip entry`() {
        AnimePipGate.disarm()
        AnimePipGate.arm()
        assertTrue(AnimePipGate.consume())
        // 进过一次就复位，避免下一次随手进后台又被弹窗
        assertFalse(AnimePipGate.consume())
    }

    @Test
    fun `disarm clears a stale permission`() {
        AnimePipGate.arm()
        AnimePipGate.disarm()
        assertFalse(AnimePipGate.consume())
    }

    @Test
    fun `background playback is off by default in 310`() {
        assertFalse(AnimePlayerSettings().backgroundPlayback)
    }
}
