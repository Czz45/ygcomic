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
 * 规则（369 规格 + 370 切歌修复）：
 *  - 播放中：以 controller.state.positionMs（约 500ms 刷一次）为锚点 + 系统时钟插值；
 *  - 暂停时停住，不空转（不跑帧时钟）；
 *  - seek/进度跳变（|anchor - expect| > 600ms）立即校正；
 *  - **370：换歌（trackKey 变化）无条件强制对齐、归零**，不走 600ms 阈值判断。
 */
class LyricClock {
    var positionMs by mutableLongStateOf(0L)
    var playing by mutableStateOf(false)
        private set

    private var anchorPos = 0L
    private var anchorNanos = 0L
    private var seeded = false

    /** 370：当前锚定的歌（通常是 trackUri）。变 = 换歌 → 强制 softReset。 */
    private var trackKey: String? = null

    /** 用 controller 的最近进度重置锚点（约每 500ms 被调用一次）。 */
    fun anchor(isPlaying: Boolean, controllerPosMs: Long) {
        anchor(isPlaying, controllerPosMs, trackKey)
    }

    /**
     * 370 新增：带 trackKey 的锚定。trackKey 与上次不同（换歌）时无条件对齐：
     * 不再用 |controllerPos - expected| > 600 的阈值（换歌瞬间 expected 还是上一首的秒数）。
     */
    fun anchor(isPlaying: Boolean, controllerPosMs: Long, newTrackKey: String?) {
        val now = System.nanoTime()
        val switched = newTrackKey != trackKey
        val expected = if (seeded) anchorPos + (now - anchorNanos) / 1_000_000L else controllerPosMs
        val jump = switched || kotlin.math.abs(controllerPosMs - expected) > 600
        if (jump || !seeded || isPlaying != playing) {
            anchorPos = controllerPosMs
            anchorNanos = now
            seeded = true
        }
        if (switched) trackKey = newTrackKey
        playing = isPlaying
        if (switched) positionMs = controllerPosMs
        else if (!isPlaying) positionMs = controllerPosMs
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
    // 370：把「当前歌的 trackUri」也带进 anchor，换歌就强制对齐（不等 600ms 阈值）
    val trackKey = st.current?.trackUri
    LaunchedEffect(st.playing, st.positionMs, st.index, st.queue.size, trackKey) {
        clock.anchor(st.playing, st.positionMs, trackKey)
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
