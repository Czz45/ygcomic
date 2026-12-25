package com.yg.comic.music.lyrics

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 376 · 覆盖 WebGL 失败回调与暂停停更/恢复续推的门控逻辑。 */
class LiuguangStagePolicyTest {

    @Test
    fun error_callback_marks_failed_and_never_ready() {
        val errors = ArrayList<String>()
        val policy = LiuguangStagePolicy(onRuntimeError = { errors.add(it) })
        policy.setPlaying(true)
        policy.markReady()
        assertTrue(policy.shouldPushPosition())

        policy.markError("webgl: WebGL context unavailable")
        assertEquals(listOf("webgl: WebGL context unavailable"), errors)
        assertTrue(policy.failed)
        assertFalse(policy.ready)
        assertFalse(policy.playing)
        assertFalse(policy.shouldPushPosition())

        // 失败回调后即使宿主再报 ready 或恢复播放，也不得复活
        policy.markReady()
        policy.setPlaying(true)
        assertFalse(policy.ready)
        assertFalse(policy.shouldPushPosition())
        assertEquals(1, errors.size)
    }

    @Test
    fun pause_stops_position_loop_and_resume_continues() = runBlocking {
        val policy = LiuguangStagePolicy(intervalMs = 10L)
        policy.markReady()
        policy.setPlaying(true)
        var pushes = 0
        val loop = async { policy.runPositionLoop { pushes++ } }
        delay(55L)
        policy.setPlaying(false)
        loop.await()
        val pausedCount = pushes
        assertTrue("playing should push frames", pausedCount >= 2)

        delay(80L)
        assertEquals("paused must not push frames", pausedCount, pushes)

        policy.setPlaying(true)
        val resumed = async { policy.runPositionLoop { pushes++ } }
        delay(55L)
        policy.setPlaying(false)
        resumed.await()
        assertTrue("resumed must push frames again", pushes > pausedCount)
    }

    @Test
    fun error_while_playing_stops_loop_and_notifies_once() = runBlocking {
        val errors = ArrayList<String>()
        val policy = LiuguangStagePolicy(intervalMs = 10L, onRuntimeError = { errors.add(it) })
        policy.markReady()
        policy.setPlaying(true)
        var pushes = 0
        val loop = async { policy.runPositionLoop { pushes++ } }
        delay(55L)
        policy.markError("webgl: context lost")
        loop.await()
        val atError = pushes
        delay(60L)
        assertEquals(atError, pushes)
        assertEquals(listOf("webgl: context lost"), errors)
    }
}
