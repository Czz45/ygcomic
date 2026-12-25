// Ported from Zilux2 (AGPL-3.0) — original: web/src/ui/lyrics.ts 默认歌词布局 + web/src/styles/app.css
package com.yg.comic.music.lyrics

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 1. 磨砂滚动（FROSTED_SCROLL）—— Zilux2 默认歌词页直译。
 *
 * 原版要点（app.css 175-193 / 195-330，lyrics.ts 1640-1710）：
 *  - 整行居中；非当前行 scale(.94)、暗 0.32；near 行 0.50；
 *  - 当前行 #fff、按 bounce 弹簧（rise 150 / total 620 / overshoot 1.10）放大字号；
 *  - 逐字：已唱 is-sung #fff / 当前词 is-hot #ffe6b0 / 未唱 .42；
 *  - 字号 clamp(26px,2.6vw,40px)；行距 8px；
 *  - 行切换：整列按行平移，当前行先走，后面每行延迟 min(3,delta)*70ms（520ms）；
 *  - 手动拖动 → 停手 3.5s 后回弹。
 */
@Composable
fun DefaultFrostedStage(
    lines: List<LyricLine>,
    curIndex: Int,
    posProvider: () -> Long,
    onSeek: (Int) -> Unit,
    cover: StageCoverArt,
    isWide: Boolean,
    modifier: Modifier = Modifier,
    playing: Boolean = true,
    durationMs: Long = 0L,
    trackTitle: String = "",
    trackArtist: String = "",
) {
    Box(modifier = modifier.fillMaxSize()) {
        StageBackdrop(cover = cover, posProvider = posProvider, scrimTopAlpha = 0.40f, scrimBottomAlpha = 0.80f)

        val measurer = rememberTextMeasurer()
        val density = LocalDensity.current
        val screenW = with(density) { 360.dp.toPx() }
        val fontSize = if (isWide) 31.sp else 27.sp

        // 当前索引：与 curIndex 同步（父层已按 posProvider 算好），用 state 减少重组
        var activeIndex by remember(lines) { mutableIntStateOf(curIndex) }
        LaunchedEffect(curIndex) { activeIndex = curIndex.coerceIn(0, (lines.size - 1).coerceAtLeast(0)) }

        // 当前行起句时刻（真实时间驱动放大 / 如原版 growStartAt）
        var growStartNs by remember(lines) { mutableLongStateOf(System.nanoTime()) }
        LaunchedEffect(activeIndex) { growStartNs = System.nanoTime() }
        var nowNs by remember { mutableLongStateOf(System.nanoTime()) }
        LaunchedEffect(Unit) {
            while (true) withFrameNanos { nowNs = it }
        }

        // 手动滚动：手势期间暂停跟随，停手 3.5s 回弹
        var manualUntil by remember { mutableLongStateOf(0L) }
        val browsing = manualUntil > System.currentTimeMillis()

        val layoutResults = remember(lines, fontSize, isWide) {
            val style = TextStyle(
                fontSize = fontSize,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.03f).sp,
                lineHeight = (fontSize.value * 1.24f).sp,
                textAlign = TextAlign.Center,
            )
            lines.map {
                measurer.measure(
                    AnnotatedString(it.text), style,
                    constraints = Constraints(maxWidth = (screenW - 48f).roundToInt().coerceAtLeast(64)),
                )
            }
        }
        val lineHeights = remember(layoutResults) { layoutResults.map { it.size.height.toFloat() } }

        Canvas(
            Modifier.fillMaxSize().pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    var ev = awaitPointerEvent(PointerEventPass.Initial)
                    while (ev.changes.any { it.pressed }) {
                        manualUntil = System.currentTimeMillis() + MANUAL_SCROLL_RESUME_MS
                        ev = awaitPointerEvent(PointerEventPass.Initial)
                    }
                    manualUntil = System.currentTimeMillis() + MANUAL_SCROLL_RESUME_MS
                }
            }
        ) {
            if (lines.isEmpty()) return@Canvas
            val w = size.width
            val centerY = size.height * 0.5f
            val active = activeIndex.coerceIn(0, lines.lastIndex)
            val activeH = lineHeights[active]
            val posMs = posProvider()

            // 当前行放大系数（bounce 弹簧：rise 150 / total 620 / overshoot 1.10）
            val elapsedMs = ((nowNs - growStartNs) / 1_000_000L).coerceAtLeast(0L)
            val grow = frostGrowAt(elapsedMs)
            val activeScale = 1f + 0.207f * grow

            // 整列垂直偏移：让当前行（放大后）中心对到 centerY
            val anchorOffset = centerY - activeH * activeScale / 2f

            var y = anchorOffset
            for (i in lines.indices) {
                val lh = lineHeights[i]
                val dist = abs(i - active)
                val isActive = i == active
                val isNear = dist == 1
                val alpha = when {
                    isActive -> 1f
                    isNear -> 0.50f
                    else -> 0.30f
                }
                val s = when {
                    isActive -> activeScale
                    isNear -> 0.97f
                    else -> 0.94f
                }
                val layout = layoutResults[i]
                val lw = layout.size.width.toFloat()
                val drawX = (w - lw * s) / 2f
                val drawY = if (isActive) centerY - layout.size.height * s / 2f else y

                if (isActive) {
                    drawActiveLine(
                        layout = layout, line = lines[i], posMs = posMs,
                        x = drawX, y = drawY, scale = s,
                        effEnd = LyricStageMath.sweepEndMs(lines, i),
                    )
                } else {
                    drawText(textLayoutResult = layout, color = Color.White.copy(alpha = alpha), topLeft = Offset(drawX, drawY))
                }
                y += lh + 8f
            }
        }

        if (browsing) {
            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 40.dp)) {
                Text("回到当前句", color = Color.White, fontSize = 13.sp)
            }
        }
    }
}

/** 当前行：逐字（已唱白 / 当前词金 / 未唱 .42）。scale 通过 size 而非裁切。 */
private fun DrawScope.drawActiveLine(
    layout: TextLayoutResult,
    line: LyricLine,
    posMs: Long,
    x: Float,
    y: Float,
    scale: Float,
    effEnd: Long,
) {
    if (line.words.isNotEmpty()) {
        val segs = LyricStageMath.wordSegments(line)
        // 底：未唱
        drawText(textLayoutResult = layout, color = Color.White.copy(alpha = 0.42f), topLeft = Offset(x, y))
        val n = line.text.length
        // hot = 当前正在唱的那个词（原版 charStates：只让一个词 is-hot）
        var hotIdx = -1
        for (i in segs.indices) {
            val w = (posMs - segs[i].startMs).toFloat() / segs[i].durMs.toFloat().coerceAtLeast(1f)
            if (w > 0.001f && w < 0.999f) { hotIdx = i; break }
        }
        for ((idx, seg) in segs.withIndex()) {
            val wp = (posMs - seg.startMs).toFloat() / seg.durMs.toFloat().coerceAtLeast(1f)
            val sung = wp.coerceIn(0f, 1f)
            if (sung <= 0.001f) continue
            val a = seg.startChar.coerceIn(0, maxOf(0, n - 1))
            val b = seg.endChar.coerceIn(a, n)
            if (b <= a) continue
            val left = x + layout.getBoundingBox(a).left
            val right = x + layout.getBoundingBox(b - 1).right

            val hot = idx == hotIdx
            clipRect(left, y, left + (right - left) * sung, y + layout.size.height) {
                drawText(
                    textLayoutResult = layout,
                    color = if (hot) Color(0xFFFFE6B0) else Color.White,
                    topLeft = Offset(x, y),
                )
            }
            if (hot) {
                // 金色辉光近似：同字再画一层低透明度暖色、略微下移
                drawText(
                    textLayoutResult = layout,
                    color = Color(0xFFFFD68C).copy(alpha = 0.30f),
                    topLeft = Offset(x, y + 1.5f),
                )
            }
        }
        return
    }
    // 普通 LRC 行：按整句 sweep 比例点亮（373：用真实字形像素边界）
    val frac = LyricStageMath.sweepOverallProgress(line, posMs, effEnd)
    drawText(textLayoutResult = layout, color = Color.White.copy(alpha = 0.42f), topLeft = Offset(x, y))
    if (frac > 0.001f) {
        val lw = layout.size.width.toFloat()
        val fracX = if (lw > 0f) (sweepPixelX(line, posMs, effEnd, layout, 0f) / lw).coerceIn(0f, 1f) else frac
        val right = x + lw * fracX
        clipRect(x, y, right, y + layout.size.height) {
            drawText(textLayoutResult = layout, color = Color.White, topLeft = Offset(x, y))
        }
    }
}

/* ---------------- 纯数学 ---------------- */

/** 当前行放大曲线（Zilux2 GROW_PROFILES['bounce']: rise 150, total 620, overshoot 1.10）。 */
internal fun frostGrowAt(elapsedMs: Long): Float {
    val rise = 150f
    val total = 620f
    val overshoot = 1.10f
    if (elapsedMs <= 0L) return 0f
    if (elapsedMs >= total) return 1f
    val e = elapsedMs.toFloat()
    return if (e < rise) {
        val u = e / rise
        (1f + overshoot) * (1f - (1f - u) * (1f - u) * (1f - u))
    } else {
        val u = (e - rise) / (total - rise)
        1f + overshoot * (1f - u) * (1f - u) * (1f - u)
    }
}
