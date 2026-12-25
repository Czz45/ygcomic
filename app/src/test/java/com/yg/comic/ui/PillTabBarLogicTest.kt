package com.yg.comic.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PillTabBarLogicTest {
    @Test fun capsuleReservesRoomForFloatingMusicSlotAndGap() {
        assertEquals(344f, pillTabCapsuleWidth(344.dp, 4, 0.dp).value, 0.01f)
        assertEquals(284f, pillTabCapsuleWidth(344.dp, 4, 50.dp).value, 0.01f)
        // 3 tab 时保留 75% 比例，同样先扣圆钮与间距。
        assertEquals(213f, pillTabCapsuleWidth(344.dp, 3, 50.dp).value, 0.01f)
    }

    @Test fun floatingButtonOnlyShowsPauseBadgeWhenTrackExistsAndPlaying() {
        val playing = floatingMusicButtonState(hasTrack = true, playing = true)
        assertTrue(playing.first)
        assertTrue(playing.second)

        val paused = floatingMusicButtonState(hasTrack = true, playing = false)
        assertTrue(paused.first)
        assertFalse(paused.second)

        val empty = floatingMusicButtonState(hasTrack = false, playing = true)
        assertFalse(empty.first)
        assertFalse(empty.second)
    }

    @Test fun bottomMarginAdaptsToSystemNavigationBar() {
        assertEquals(20f, glassTabBottomMarginDp(16f, 0f), 0.01f)
        assertEquals(28f, glassTabBottomMarginDp(28f, 0f), 0.01f)
        assertEquals(38f, glassTabBottomMarginDp(26f, 0f), 0.01f)
    }
}