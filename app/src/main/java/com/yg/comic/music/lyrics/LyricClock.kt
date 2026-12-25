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
 * 规则（369 规格 + 370 切歌修复 + 373 防回跳）：
 *  - 播放中：以 controller.state.positionMs（约 500ms 刷一次）为锚点 + 系统时钟插值；
 *  - 暂停时停住，不空转（不跑帧时钟）；
 *  - 370：换歌（trackKey 变化）无条件强制对齐、归零，不走阈值判断；
 *  - 373：播放中误差被分为三档——
 *      · |err| > 2000ms：真·外部 seek / 拖进度条 → 立即硬对齐（允许前后跳）；
 *      · 1000ms < |err| ≤ 2000ms → 仍走限速平滑（慢慢追上），避免误把抖动当 seek；
 *      · 否则 → 平滑收敛（每次只修正误差的 15%，且每秒最多 ±80ms 的修正速度），
 *        并保证播放中 positionMs 绝不向后倒退（maxOf(positionMs, computed)）。
 *  - 暂停 / 恢复播放 / 换歌：保持原有立即对齐逻辑。
 */
class LyricClock(
    /** 可注入时钟（JVM 单测用）；默认 System.nanoTime。 */
    private val nowNanos: () -> Long = { System.nanoTime() },
) {
    var positionMs by mutableLongStateOf(0L)
        var playing by mutableStateOf(false)
        private set

    private var anchorPos = 0L
    private var anchorNanos = 0L
    private var seeded = false

    /** 370：当前锚定的歌（通常是 trackUri）。变 = 换歌 → 强制 softReset。 */
    private var trackKey: String? = null

    /** 373：上次 anchor 的时间（nano），用于按「每 500ms 最多 ±40ms」的修正速度上限换算。 */
    private var lastAnchorNanos = 0L

    /** 用 controller 的最近进度重置锚点（约每 500ms 被调用一次）。 */
    fun anchor(isPlaying: Boolean, controllerPosMs: Long) {
        anchor(isPlaying, controllerPosMs, trackKey)
    }

    /**
     * 370 新增：带 trackKey 的锚定。trackKey 与上次不同（换歌）时无条件对齐。
     * 373：播放中走「限速平滑收敛 + 绝不倒退」，只有 >2s 的误差才硬对齐。
     */
    fun anchor(isPlaying: Boolean, controllerPosMs: Long, newTrackKey: String?) {
        val now = nowNanos()
        val switched = newTrackKey != trackKey
        val expected = if (seeded) anchorPos + (now - anchorNanos) / 1_000_000L else controllerPosMs
        val err = controllerPosMs - expected

        if (switched || !seeded || isPlaying != playing) {
            // 换歌 / 首次 / 播放状态切换：立即对齐（原有逻辑）
            anchorPos = controllerPosMs
            anchorNanos = now
            seeded = true
            lastAnchorNanos = now
            if (switched) trackKey = newTrackKey
            playing = isPlaying
            positionMs = controllerPosMs
        } else if (!isPlaying) {
            // 暂停中：直接跟 controller（位置不变）
            anchorPos = controllerPosMs
            anchorNanos = now
            lastAnchorNanos = now
            positionMs = controllerPosMs
        } else if (kotlin.math.abs(err) > HARD_SEEK_MS) {
            // 真·外部 seek：立即硬对齐
            anchorPos = controllerPosMs
            anchorNanos = now
            lastAnchorNanos = now
            positionMs = controllerPosMs
        } else {
            // 播放中抖动：限速平滑收敛
            val dtMs = ((now - lastAnchorNanos) / 1_000_000L).coerceAtLeast(0L).coerceAtMost(2000L)
            val maxFix = MAX_FIX_PER_SEC_MS * dtMs / 1000f
            val fix = kotlin.math.min(kotlin.math.abs(err).toFloat() * 0.15f, maxFix)
            val signedFix = if (err >= 0) fix else -fix
            anchorPos = (expected + signedFix.toLong())
            anchorNanos = now
            lastAnchorNanos = now
            // 播放中绝不倒退：只允许前进
            val computed = anchorPos
            if (computed > positionMs) positionMs = computed
        }
    }

    /** 每帧调用：position = anchor + 经过的毫秒（只有播放中才推进）。 */
    fun tick(frameNanos: Long) {
        if (!playing) return
        val p = anchorPos + (frameNanos - anchorNanos) / 1_000_000L
        if (p != positionMs) positionMs = p
    }

    companion object {
        /** 373：真·外部 seek 的硬对齐阈值（ms）。超过才允许前后跳。 */
        const val HARD_SEEK_MS = 2000L

        /** 373：播放中平滑收敛的最大修正速度（ms / 秒）。 */
        const val MAX_FIX_PER_SEC_MS = 80f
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
