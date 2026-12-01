package com.yg.comic.ui.anime

import org.junit.Assert.assertEquals
import org.junit.Test

internal class AnimePosterVisualTest {
    @Test
    fun posterAlphaIsZeroUntilSuccessThenStaysRevealed() {
        assertEquals(0f, animePosterTargetAlpha(success = false, previouslyRevealed = false), 0f)
        assertEquals(1f, animePosterTargetAlpha(success = true, previouslyRevealed = false), 0f)
        // Coil 在列表复用/重组时会重发 Loading，已经显示过的图不能再退回透明
        assertEquals(1f, animePosterTargetAlpha(success = false, previouslyRevealed = true), 0f)
    }
}
