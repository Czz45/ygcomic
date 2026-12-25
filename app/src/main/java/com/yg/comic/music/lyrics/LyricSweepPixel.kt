package com.yg.comic.music.lyrics

import androidx.compose.ui.text.TextLayoutResult

/**
 * 373：扫光位置按真实字形像素对齐（不做「按字数等分」的近似）。
 *
 * 旧实现：`sweep = 已唱字符数 / 总字符数`，再由舞台乘 `layout.size.width` 得到裁切宽度。
 * 中英文混排、空格、标点宽度不同 → 亮条竖线切在错误的字上（「对不齐」）。
 *
 * 新实现：先用 [LyricStageMath.sweepOverallProgress] 拿到「总字符进度」0..1（逐词/普通 LRC 都走它），
 * 再把这个浮点字符位置映射成 [TextLayoutResult] 里真实字符边界的像素 x：
 *  - 字符 i 的左边界 = layout.getHorizontalPosition(i, true)
 *  - 字符 i 的右边界 = 字符 i+1 的左边界；跨行（或最后一个字符）取该行 getLineRight
 *  - 把 charPos = frac * text.length 用 [LyricStageMath.progressToX] 在边界数组上线性插值
 *
 * 坐标约定：返回值是**绝对屏幕 x** = [leftX] + 相对布局左边缘的偏移
 * （[leftX] 就是调用方把 layout 画到画布上的 topLeft.x）。
 * clipRect 直接用 `right = sweepPixelX(...)`；
 * 给 GPU shader 的 sweep uniform（0..1 比例）用 `sweepPixelFraction(...)`。
 */
fun sweepPixelX(
    line: LyricLine,
    positionMs: Long,
    effectiveEndMs: Long,
    layout: TextLayoutResult,
    leftX: Float,
): Float {
    val text = line.text
    val laidOutLen = layout.layoutInput.text.length
    val n = minOf(text.length, laidOutLen)
    if (n <= 0) return leftX

    val frac = LyricStageMath.sweepOverallProgress(line, positionMs, effectiveEndMs).coerceIn(0f, 1f)
    val lastLine = (layout.lineCount - 1).coerceAtLeast(0)

    // 边界数组：length = n + 1（boundaries[i] = 第 i 个字符左缘；boundaries[n] = 末字符右缘）
    val bounds = FloatArray(n + 1)
    bounds[0] = 0f
    for (i in 0 until n) {
        val lineOfI = layout.getLineForOffset(i).coerceIn(0, lastLine)
        val right: Float = if (i + 1 < n) {
            val lineOfNext = layout.getLineForOffset(i + 1).coerceIn(0, lastLine)
            if (lineOfNext == lineOfI) layout.getHorizontalPosition(i + 1, true)
            else layout.getLineRight(lineOfI)
        } else {
            layout.getLineRight(lineOfI)
        }
        bounds[i + 1] = maxOf(bounds[i], right)
    }
    // 多行时下一行左缘会回到 0 —— 用「单调不减」的累计边界避免插值倒退。
    // （每行都从 bounds[i] 接续：行尾接下一行行首，视觉上扫光连续。）
    for (i in 1..n) if (bounds[i] < bounds[i - 1]) bounds[i] = bounds[i - 1]

    val x = LyricStageMath.progressToX(frac, bounds)
    return leftX + x
}

/**
 * 373：同 [sweepPixelX] 的「比例版」，给 GPU shader 的 sweep uniform（0..1）用。
 * = (sweepPixelX - leftX) / layout.size.width，与亮条位置一致。
 */
fun sweepPixelFraction(
    line: LyricLine,
    positionMs: Long,
    effectiveEndMs: Long,
    layout: TextLayoutResult,
    leftX: Float,
): Float {
    val w = layout.size.width.toFloat().coerceAtLeast(1f)
    return ((sweepPixelX(line, positionMs, effectiveEndMs, layout, leftX) - leftX) / w).coerceIn(0f, 1f)
}
