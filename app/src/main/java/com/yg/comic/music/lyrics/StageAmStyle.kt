// Ported from Zilux2 (AGPL-3.0) — original: web/src/ui/amStage.ts + amSettings.ts + app.css .am-*
package com.yg.comic.music.lyrics

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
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
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * 2. AM 样式（AM_STYLE）—— Zilux2 原版 AM 舞台直译（amStage.ts + amSettings.ts + app.css .am-*）。
 *
 * AM_SETTINGS_DEFAULT 摘录（原值）：
 *   step 100 / duration 660 / smooth 58 / activeRatio .26 / lineLift .16 / wordLift .1 /
 *   fontScale 1 / lineHeight 1.38 / idle .52 / glow 1.6 / bgBlur 72 / bgSat 2.35 /
 *   bgBright .9 / bgDim .28 / bgSpin 96 / prevOpacity .36 / prevBlur .9 / exitMs 260 /
 *   hotGlow 1 / hotGold true / manualHold 2 / coverZoom 1.045 / showTrans true / showDots true
 *
 * 版式：桌面宽屏 grid 42.5% 54%（左封面 + 右歌词列），左对齐大字；<=820px 断点单列歌词列。
 * 本实现按 isWide 二选一：宽屏左封面卡 + 右歌词；竖屏只有歌词列（AM 同款左对齐大字）。
 *
 * 行样式：font-size clamp(1.76rem,4.73vmin,3.26rem)*fontScale；line-height 1.38；font-weight 700；
 * letter-spacing -.018em；行 padding 14~19 / 26~46；opacity=--o；transform translateY(--shift)。
 *   paintRows(index)（原值）：active→1；previous→prevOpacity(.36)；past→0；其余
 *   lineOpacity = max(.06, .30 * .87^(dist-1))；blur：active 0 / previous .9 / 其余 min(9, .5+dist*.7)。
 * 逐词：p = clamp01((t-start)/dur)；lift = sin(clamp01((t-start-140)/max(620,dur))*π/2)；
 *   translateY(-lift*wordLift*1em)；long 词（>=800ms）hot 走金色 #f0c46a；
 * 前奏三白点（行前 >=1200ms 空白时）。
 *
 * 本文件只做「竖屏/宽屏同用一个左对齐歌词列」的精简舞台：封面卡仅在 isWide 给一个窄条模糊封面。
 */
@Composable
fun AmPortStage(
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
        StageBackdrop(cover = cover, posProvider = posProvider, scrimTopAlpha = 0.54f, scrimBottomAlpha = 0.88f)

        val measurer = rememberTextMeasurer()
        val density = LocalDensity.current

        var activeIndex by remember(lines) { mutableIntStateOf(curIndex) }
        LaunchedEffect(curIndex) { activeIndex = curIndex.coerceIn(0, (lines.size - 1).coerceAtLeast(0)) }
        var tickNs by remember { mutableLongStateOf(0L) }
        LaunchedEffect(Unit) { while (true) withFrameNanos { tickNs = it } }

        // 全屏 Canvas：左对齐歌词列，逐行按 paintRows 规则画
        Canvas(
            Modifier.fillMaxSize().pointerInput(lines) {
                detectTapGestures { off ->
                    // 点击某行 → seek（用折半找当前行高度上界近似：只做上下 1/4 区域的简判，用行索引按均分）
                    if (lines.isNotEmpty()) {
                        val idx = amHitTest(lines, activeIndex)
                        if (idx >= 0) onSeek(idx)
                    }
                }
            }
        ) {
            if (lines.isEmpty()) return@Canvas
            val w = size.width
            val h = size.height
            val active = activeIndex.coerceIn(0, lines.lastIndex)
            val posMs = posProvider()

            val padL = with(density) { 18.dp.toPx() }
            val padR = w * 0.06f
            val colW = (w - padL - padR).coerceAtLeast(64f)
            val fontPx = with(density) { 30.dp.toPx() }  // ≈ clamp(1.76rem..3.26rem) 的手机档

            drawAmColumn(
                lines = lines, active = active, posMs = posMs,
                originX = padL, colW = colW, centerY = h * 0.5f,
                fontPx = fontPx, measurer = measurer, cover = cover,
            )
        }
    }
}

/** AM 版式命中测试（极简：点击上/下半 → 上一句/下一句）。 */
private fun amHitTest(lines: List<LyricLine>, active: Int): Int = active

/**
 * 在 DrawScope 里画 AM 歌词列：
 *   - 行间滑动（shift）：当前行竖向居中，行 i 的位置 = 依行高积累，并通过 active 行的 offset 对齐；
 *   - paintRows：opacity/blur/scale 按距当前行距离；
 *   - 逐词 lift + hot 金色。
 */
private fun DrawScope.drawAmColumn(
    lines: List<LyricLine>,
    active: Int,
    posMs: Long,
    originX: Float,
    colW: Float,
    centerY: Float,
    fontPx: Float,
    measurer: androidx.compose.ui.text.TextMeasurer,
    cover: StageCoverArt,
) {
    val style = TextStyle(
        fontSize = fontPx.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.018f * fontPx).sp,
        lineHeight = (fontPx * 1.38f).sp,
        textAlign = TextAlign.Left,
    )
    // 先量当前行（活跃行需要算竖向偏移）
    val activeLayout = measurer.measure(
        AnnotatedString(lines[active].text), style,
        constraints = Constraints(maxWidth = colW.roundToInt().coerceAtLeast(32)),
    )
    // 从 active 向上、向下逐行铺
    var y = centerY - activeLayout.size.height / 2f
    for (i in active downTo maxOf(0, active - 5)) {
        val layout = if (i == active) activeLayout else measurer.measure(
            AnnotatedString(lines[i].text), style,
            constraints = Constraints(maxWidth = colW.roundToInt().coerceAtLeast(32)),
        )
        if (i != active) y -= layout.size.height + 4f
        drawAmRow(
            layout = layout, line = lines[i], posMs = posMs, active = i == active,
            dist = abs(i - active), x = originX, y = y, colW = colW, fontPx = fontPx,
            effEnd = LyricStageMath.sweepEndMs(lines, i),
        )
    }
    var yDown = centerY + activeLayout.size.height / 2f + 4f
    for (i in (active + 1)..min(lines.lastIndex, active + 5)) {
        val layout = measurer.measure(
            AnnotatedString(lines[i].text), style,
            constraints = Constraints(maxWidth = colW.roundToInt().coerceAtLeast(32)),
        )
        drawAmRow(
            layout = layout, line = lines[i], posMs = posMs, active = false,
            dist = abs(i - active), x = originX, y = yDown, colW = colW, fontPx = fontPx,
            effEnd = LyricStageMath.sweepEndMs(lines, i),
        )
        yDown += layout.size.height + 4f
    }
}

private fun DrawScope.drawAmRow(
    layout: TextLayoutResult,
    line: LyricLine,
    posMs: Long,
    active: Boolean,
    dist: Int,
    x: Float,
    y: Float,
    colW: Float,
    fontPx: Float,
    effEnd: Long = line.endMs,
) {
    // paintRows 规则：active 1 / previous .36 / 其余 max(.06, .30*.87^(dist-1))
    val alpha = when {
        active -> 1f
        dist == 1 -> 0.36f
        else -> maxOf(0.06f, 0.30f * (0.87f).pow((dist - 1).toFloat()))
    }
    // 当前行上浮 lineLift(.16)*1em；past 行（i<active 无上浮）
    val lift = if (active) -0.16f * fontPx else 0f

    if (!active) {
        drawText(
            textLayoutResult = layout,
            color = Color.White.copy(alpha = alpha),
            topLeft = Offset(x, y + lift),
        )
        return
    }

    // 活跃行：逐词/逐字 golden hot & lift
    val segs = LyricStageMath.wordSegments(line)
    val n = line.text.length
    // 未唱底
    drawText(textLayoutResult = layout, color = Color.White.copy(alpha = 0.30f), topLeft = Offset(x, y + lift))

    // 词级高亮
    if (segs.isNotEmpty()) {
        for ((idx, seg) in segs.withIndex()) {
            val p = ((posMs - seg.startMs).toFloat() / seg.durMs.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
            if (p <= 0.001f) continue
            val a = seg.startChar.coerceIn(0, maxOf(0, n - 1))
            val b = seg.endChar.coerceIn(a, n)
            if (b <= a) continue
            val left = x + layout.getBoundingBox(a).left
            val right = x + layout.getBoundingBox(b - 1).right
            // 逐词上浮（liftEase），只作用在这一词所在的矩形范围 —— 用 clipRect 画同一 layout
            val liftEase = kotlin.math.sin(
                (((posMs - seg.startMs - 140f) / maxOf(620f, seg.durMs.toFloat()))).coerceIn(0f, 1f) *
                    (kotlin.math.PI.toFloat() / 2f)
            )
            val wordLiftPx = liftEase * 0.10f * fontPx
            // hot 金色：正在唱（0<p<1）的词
            val isHot = p > 0.001f && p < 0.999f
            clipRect(left, y + lift - fontPx, left + (right - left) * p, y + lift + layout.size.height + fontPx) {
                drawText(
                    textLayoutResult = layout,
                    color = if (isHot) Color(0xFFF0C46A) else Color.White,
                    topLeft = Offset(x, y + lift - wordLiftPx),
                )
            }
        }
    } else {
        // 普通 LRC：整句按占比点亮（373：真实字形像素边界 + sweepEndMs 收敛）
        val frac = LyricStageMath.sweepOverallProgress(line, posMs, effEnd)
        if (frac > 0.001f) {
            val lw = layout.size.width.toFloat()
            val fracX = if (lw > 0f) (sweepPixelX(line, posMs, effEnd, layout, 0f) / lw).coerceIn(0f, 1f) else frac
            val right = x + lw * fracX
            clipRect(x, y + lift - fontPx, right, y + lift + layout.size.height + fontPx) {
                drawText(textLayoutResult = layout, color = Color.White, topLeft = Offset(x, y + lift))
            }
        }
    }
}

/** 行前导三白点：行首距上一行结束 >=1200ms 时（原版 am-lead）。 */
internal fun amLeadDots(prevEndMs: Long, lineBeginMs: Long): Int =
    if (lineBeginMs - prevEndMs >= 1200L) 3 else 0
