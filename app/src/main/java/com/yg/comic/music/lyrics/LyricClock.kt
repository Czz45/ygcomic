package com.yg.comic.music.lyrics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yg.comic.music.MusicController

/**
 * 歌词播放位置时钟：withFrameNanos 自开帧时钟 + 用 MusicController 最近进度做插值基准。
 *
 * 规则（369 规格）：
 *  - 播放中：以 controller.state.positionMs（约 500ms 刷一次）为锚点 + 系统时钟插值；
 *  - 暂停时停住，不空转（不跑帧时钟）；
 *  - seek/进度跳变（|anchor - expect| > 600ms）立即校正。
 */
class LyricClock {
    var positionMs by mutableLongStateOf(0L)
    var playing by mutableStateOf(false)
        private set

    private var anchorPos = 0L
    private var anchorNanos = 0L
    private var seeded = false

    /** 用 controller 的最近进度重置锚点（约每 500ms 被调用一次）。 */
    fun anchor(isPlaying: Boolean, controllerPosMs: Long) {
        val now = System.nanoTime()
        val expected = if (seeded) anchorPos + (now - anchorNanos) / 1_000_000L else controllerPosMs
        val jump = kotlin.math.abs(controllerPosMs - expected) > 600
        if (jump || !seeded || isPlaying != playing) {
            anchorPos = controllerPosMs
            anchorNanos = now
            seeded = true
        }
        playing = isPlaying
        if (!isPlaying) positionMs = controllerPosMs
        else if (jump) positionMs = controllerPosMs
    }

    /** 每帧调用：position = anchor + 经过的毫秒（只有播放中才推进）。 */
    fun tick(frameNanos: Long) {
        if (!playing) return
        val p = anchorPos + (frameNanos - anchorNanos) / 1_000_000L
        if (p != positionMs) positionMs = p
    }
}

@Composable
fun rememberLyricClock(controller: MusicController): LyricClock {
    val clock = remember { LyricClock() }
    val st by controller.state.collectAsStateWithLifecycle()
    LaunchedEffect(st.playing, st.positionMs, st.index, st.queue.size) {
        clock.anchor(st.playing, st.positionMs)
    }
    // 帧时钟：只在 playing 时挂；暂停时不跑（不空转耗电）
    if (st.playing) {
        LaunchedEffect(Unit) {
            var first = true
            while (true) {
                withFrameNanos { nt ->
                    if (first) first = false else clock.tick(nt)
                }
            }
        }
    }
    return clock
}
