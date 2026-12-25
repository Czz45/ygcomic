// Ported from ShaoZhige/Mineradio-paused「流光」 (AGPL-3.0, originally based on Folia by chthollyphile)
// 378 · WebGL 初始化失败 / 上下文丢失时的原生 Canvas 星河粒子降级，
// 仅用于降级画面；正常路径 100% 由原版 03-lyrics-star-river.js 渲染。
// 来源：app/src/main/assets/liuguang/js/03-lyrics-star-river.js（420 基准星数 + 缓动漂移 + 闪烁）
// 许可证说明：docs/THIRD_PARTY_PORTS.md

package com.yg.comic.music.lyrics

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 无分配的星河粒子状态模型：预分配 FloatArray，step() 每帧只原地更新，
 * 暂停时不再调用 step，粒子静止保留在画面上而不空转。
 */
internal class LiuguangFallbackParticles(val count: Int, seed: Long = 0x4C494755L) {
    private val xs = FloatArray(count)
    private val ys = FloatArray(count)
    private val radii = FloatArray(count)
    private val vx = FloatArray(count)
    private val vy = FloatArray(count)
    private val phase = FloatArray(count)
    private val twinkle = FloatArray(count)

    init {
        var s = seed
        fun next(): Float {
            s = s * 6364136223846793005L + 1442695040888963407L
            return (s ushr 40).toFloat() / (1L shl 24).toFloat()
        }
        for (i in 0 until count) {
            xs[i] = next()
            ys[i] = next()
            radii[i] = 0.9f + next() * 2.1f
            vx[i] = (0.008f + next() * 0.024f) * if (next() > 0.5f) 1f else -1f
            vy[i] = (next() - 0.5f) * 0.012f
            phase[i] = next() * 6.2831853f
            twinkle[i] = 0.55f + next() * 0.7f
        }
    }

    fun step(dtSec: Float) {
        val dt = dtSec.coerceIn(0f, 0.05f)
        for (i in 0 until count) {
            var x = xs[i] + vx[i] * dt
            var y = ys[i] + vy[i] * dt + sin(phase[i] + xs[i] * 6.2831853f) * 0.0015f * dt
            if (x < 0f) x += 1f else if (x > 1f) x -= 1f
            if (y < 0f) y += 1f else if (y > 1f) y -= 1f
            xs[i] = x
            ys[i] = y
        }
    }

    fun x(i: Int): Float = xs[i]
    fun y(i: Int): Float = ys[i]
    fun radius(i: Int): Float = radii[i]
    fun alpha(i: Int, timeSec: Float): Float =
        0.22f + 0.55f * (0.5f + 0.5f * sin(timeSec * twinkle[i] + phase[i]))

    companion object {
        /** 与原版 03-lyrics-star-river.js:24-25 相同的面积缩放基准，下限保证低端机仍有可见星河。 */
        fun countForArea(widthPx: Float, heightPx: Float): Int =
            (420f * (widthPx * heightPx) / (1080f * 1920f)).roundToInt().coerceIn(120, 420)
    }
}

/** WebGL 降级画面的星河粒子层：playing=false 时停止帧循环，粒子静态可见。 */
@Composable
internal fun LiuguangFallbackStarfield(
    palette: StagePalette,
    playing: Boolean,
    modifier: Modifier = Modifier,
) {
    val config = LocalConfiguration.current
    val density = LocalDensity.current.density
    val count = remember(config.screenWidthDp, config.screenHeightDp, density) {
        LiuguangFallbackParticles.countForArea(
            config.screenWidthDp * density,
            config.screenHeightDp * density,
        )
    }
    val particles = remember(count) { LiuguangFallbackParticles(count) }
    val starColors = remember(palette) {
        arrayOf(palette.secondary, palette.primary, palette.glow)
    }
    val frameMs = remember { mutableLongStateOf(0L) }
    LaunchedEffect(particles, playing) {
        if (!playing) return@LaunchedEffect
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                if (last != 0L) particles.step((now - last) / 1_000_000_000f)
                last = now
                frameMs.longValue = now / 1_000_000L
            }
        }
    }
    Canvas(modifier) {
        val timeSec = frameMs.longValue / 1000f
        for (i in 0 until particles.count) {
            drawCircle(
                color = starColors[i % 3].copy(alpha = particles.alpha(i, timeSec)),
                radius = particles.radius(i) * density * 0.75f,
                center = Offset(particles.x(i) * size.width, particles.y(i) * size.height),
            )
        }
    }
}
