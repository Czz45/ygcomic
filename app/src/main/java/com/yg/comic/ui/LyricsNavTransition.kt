package com.yg.comic.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.hypot

/**
 * 378 · 播放页进入/退出转场：单层壳圆形 reveal。
 *
 * 任意一帧只存在一份播放页内容节点：不给播放页另套过渡壳，
 * 直接把 composable("lyrics") 的内容层用圆形 Shape 裁切，
 * 圆心取右下圆钮实测中心，半径从圆钮半径扩到覆盖整屏最远角；
 * 退出时同一进度反向收缩，前后完全对称。
 */

internal const val LYRICS_REVEAL_DURATION_MS = 420

/** 圆心到矩形四角的最大距离：progress=1 时圆必须完整覆盖整屏。 */
internal fun maxRevealRadius(size: Size, center: Offset): Float {
    val dx = maxOf(center.x, size.width - center.x).coerceAtLeast(0f)
    val dy = maxOf(center.y, size.height - center.y).coerceAtLeast(0f)
    return hypot(dx, dy)
}

/** 半径插值：progress=0 时恰好等于圆钮半径，1 时覆盖全屏。 */
internal fun revealRadius(
    size: Size,
    center: Offset,
    buttonRadiusPx: Float,
    progress: Float,
): Float {
    val p = progress.coerceIn(0f, 1f)
    val start = buttonRadiusPx.coerceAtLeast(0f)
    val end = maxOf(maxRevealRadius(size, center), start)
    return start + (end - start) * p
}

/** 以本地坐标 center 为圆心、radius 为半径的圆形裁切 Shape。 */
internal class CircularRevealShape(
    private val center: Offset,
    private val radius: Float,
) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline.Generic = Outline.Generic(
        Path().apply {
            val r = radius.coerceAtLeast(0f)
            addOval(Rect(center.x - r, center.y - r, center.x + r, center.y + r))
        },
    )
}
