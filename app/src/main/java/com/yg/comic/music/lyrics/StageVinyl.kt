// Ported from Zilux2 (AGPL-3.0) — original: web/src/ui/vinylScene.ts, vinylSettings.ts
package com.yg.comic.music.lyrics

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

// --- 唱片 (vinyl) —— 原版 vinylScene / vinylSettings DEFAULT_VINYL_SETTINGS 的直译 ---------------
// 暖褐色聆听室 + 33⅓ 转黑胶 + 黄铜唱臂 + 唱片下方歌词。
// DEFAULT_VINYL_SETTINGS: discSize .3, discX .5, discY .36, discColor #171310, labelColor #e8d4ae,
// accentColor #c9a068, labelSize .37, grooveStrength .6, sheen .55, dust 26, vignette .52,
// spotGlow .5, bgTop #1d1713, bgBottom #090807, lyricY .685, lyricX .5, lyricWidth .86,
// neighborLines 1, rpm 33.33, spinDirection cw, armLiftOnPause true, energy 1.
// 歌词三态：color #f2e7d8 / sungColor #fff8ec / activeColor #ffe9c2，glowColor #ffcf8a
// unsungOpacity .34 / sungOpacity .86 / activeOpacity 1。

private const val VN_BG_TOP: Int =  0xFF1D1713.toInt()
private const val VN_BG_BOTTOM: Int =  0xFF090807.toInt()
private const val VN_DISC: Int =  0xFF171310.toInt()
private const val VN_LABEL: Int =  0xFFE8D4AE.toInt()
private const val VN_ACCENT: Int =  0xFFC9A068.toInt()
private const val VN_WHITE: Int =  0xFFFFF8EC.toInt()
private const val VN_WARM: Int =  0xFFFFCF8A.toInt()
private const val VN_GLOW: Int =  0xFFFFCF8A.toInt()
private const val VN_COLOR: Int =  0xFFF2E7D8.toInt()
private const val VN_SUNG: Int =  0xFFFFF8EC.toInt()
private const val VN_ACTIVE: Int =  0xFFFFE9C2.toInt()

private fun vnMix(a: Int, b: Int, t: Float): Int {
    val k = t.coerceIn(0f, 1f)
    val ar = (a ushr 16) and 0xFF; val ag = (a ushr 8) and 0xFF; val ab = a and 0xFF
    val br = (b ushr 16) and 0xFF; val bg = (b ushr 8) and 0xFF; val bb = b and 0xFF
    val r = (ar + (br - ar) * k).toInt(); val g = (ag + (bg - ag) * k).toInt(); val bl = (ab + (bb - ab) * k).toInt()
    return (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
}

private fun vnMul(a: Int, alpha: Float): Color =
    Color(a).copy(alpha = ((a ushr 24) and 0xFF).let { if (it == 0) alpha else (it / 255f) * alpha })

/** 顶视唱臂几何：转轴角度 -0.34、距离半径 1.34、臂长 1.48。返回 [pivotX, pivotY, contactX, contactY, armAngle]。 */
private fun vnArmGeometry(cx: Float, cy: Float, radius: Float, armProgress: Float): FloatArray {
    val pivotAngle = -0.34f
    val pivotDist = radius * 1.34f
    val armLength = radius * 1.48f
    val outerRadius = radius * 0.9f
    val innerRadius = radius * 0.44f
    val pivotX = cx + cos(pivotAngle) * pivotDist
    val pivotY = cy + sin(pivotAngle) * pivotDist
    val reach = outerRadius + (innerRadius - outerRadius) * armProgress.coerceIn(0f, 1f)
    val cosValue = ((reach * reach + pivotDist * pivotDist - armLength * armLength) / (2 * reach * pivotDist)).coerceIn(-1f, 1f)
    val stylusAngle = pivotAngle - acos(cosValue)
    val contactX = cx + cos(stylusAngle) * reach
    val contactY = cy + sin(stylusAngle) * reach
    val armAngle = atan2(contactY - pivotY, contactX - pivotX)
    return floatArrayOf(pivotX, pivotY, contactX, contactY, armAngle)
}

/**
 * 唱片 (vinyl)：原版 vinylScene 的 33⅓ 黑胶直译。
 * 暖褐渐变底 + 唱盘（径向渐变盘面、旋转的纹路圈、中心贴纸印歌名、盘面反光、外圈进度环）
 * + 黄铜唱臂（转轴/臂管/唱头，随播放进度从外圈滑向内圈，暂停抬臂）+ 漂浮尘埃
 * + 唱片下方逐字三态歌词（未唱/已唱/正在唱）。
 */
@Composable
fun VinylPortStage(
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
    val idx = curIndex.coerceIn(0, (lines.size - 1).coerceAtLeast(0))
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current.density
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(playing) {
        if (playing) {
            while (true) {
                withFrameNanos { tick = it }
            }
        }
    }
    BoxWithConstraints(
        modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { onSeek(idx) } }
    ) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        Canvas(Modifier.fillMaxSize().background(Color(VN_BG_BOTTOM))) {
            tick
            val posMs = posProvider()
            val minSide = min(w, h)
            val cx = w * 0.5f
            val cy = h * 0.36f
            val radius = minSide * 0.3f

            // 背景（上暖下暗的竖渐变）
            drawRect(
                brush = Brush.verticalGradient(
                    0f to Color(VN_BG_TOP),
                    0.62f to Color(vnMix(VN_BG_TOP, VN_BG_BOTTOM, 0.6f)),
                    1f to Color(VN_BG_BOTTOM),
                ),
            )
            // 顶光
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(Color(VN_WARM).copy(alpha = 0.10f), Color.Transparent),
                    center = Offset(cx, cy - radius * 0.25f),
                    radius = minSide * 0.92f,
                ),
                radius = minSide * 0.92f,
                center = Offset(cx, cy),
            )

            // 唱片投影
            drawOval(
                brush = Brush.radialGradient(
                    listOf(Color.Black.copy(alpha = 0.55f), Color.Black.copy(alpha = 0.28f), Color.Transparent),
                    center = Offset(cx, cy + radius * 1.02f),
                    radius = radius * 1.6f,
                ),
                topLeft = Offset(cx - radius * 1.6f, cy + radius * 1.02f - radius * 1.6f * 0.22f),
                size = Size(radius * 3.2f, radius * 3.2f * 0.22f),
            )

            // 盘面：径向渐变大圆
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(
                        Color(vnMix(VN_DISC, VN_WHITE, 0.09f)),
                        Color(VN_DISC),
                        Color(vnMix(VN_DISC, 0xFF000000.toInt(), 0.45f)),
                    ),
                    center = Offset(cx - radius * 0.34f, cy - radius * 0.42f),
                    radius = radius * 1.02f,
                ),
                radius = radius,
                center = Offset(cx, cy),
            )
            drawCircle(
                Color(vnMix(VN_DISC, VN_WHITE, 0.24f)).copy(alpha = 0.5f),
                radius = radius * 0.997f,
                center = Offset(cx, cy),
                style = Stroke(max(1f, radius * 0.0035f)),
            )

            // 纹路：绕盘心旋转（每圈带正弦扰动），暂停时随旋转停住 → 用旋转角
            val rot = (posMs / 1000f * 33.33f / 60f * 360f) % 360f
            rotate(rot, pivot = Offset(cx, cy)) {
                for (i in 0 until 46) {
                    val t = i / 45f
                    val base = radius * (0.455f + t * 0.535f)
                    drawCircle(
                        Color(vnMix(VN_DISC, VN_WHITE, 0.42f)).copy(alpha = 0.6f * 0.055f),
                        radius = base,
                        center = Offset(cx, cy),
                        style = Stroke(max(0.8f, radius * 0.0026f)),
                    )
                }
            }

            // 中心贴纸（无封面：纯色贴纸 + 歌名/歌手）
            val labelR = radius * 0.37f
            drawCircle(Color(vnMix(VN_LABEL, VN_WHITE, 0.24f)), radius = labelR, center = Offset(cx, cy))
            drawCircle(Color(vnMix(VN_LABEL, 0xFF000000.toInt(), 0.18f)), radius = labelR, center = Offset(cx, cy), style = Stroke(1f))
            val titleFont = max(9f, labelR * 0.155f) / density
            if (trackTitle.isNotBlank()) {
                val tl = measurer.measure(
                    AnnotatedString(trackTitle.take(16)),
                    TextStyle(fontSize = titleFont.sp, fontWeight = FontWeight.Black, color = Color(vnMix(VN_LABEL, 0xFF000000.toInt(), 0.74f))),
                )
                drawText(tl, topLeft = Offset(cx - tl.size.width / 2f, cy - labelR * 0.13f - tl.size.height / 2f))
            }
            if (trackArtist.isNotBlank()) {
                val al = measurer.measure(
                    AnnotatedString(trackArtist.take(22)),
                    TextStyle(fontSize = (titleFont * 0.62f).sp, fontWeight = FontWeight.Normal, color = Color(vnMix(VN_LABEL, 0xFF000000.toInt(), 0.6f)).copy(alpha = 0.68f)),
                )
                drawText(al, topLeft = Offset(cx - al.size.width / 2f, cy + labelR * 0.16f - al.size.height / 2f))
            }
            // 中心孔
            drawCircle(Color(VN_BG_BOTTOM).copy(alpha = 0.94f), radius = max(2f, labelR * 0.05f), center = Offset(cx, cy))
            drawCircle(Color(VN_ACCENT).copy(alpha = 0.55f), radius = max(2f, labelR * 0.05f), center = Offset(cx, cy), style = Stroke(1f))

            // 盘面反光（左上高光）
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(Color.White.copy(alpha = 0.55f * 0.17f), Color.White.copy(alpha = 0.55f * 0.05f), Color.Transparent),
                    center = Offset(cx - radius * 0.38f, cy - radius * 0.47f),
                    radius = radius * 1.32f,
                ),
                radius = radius * 0.996f,
                center = Offset(cx, cy),
            )

            // 外圈进度环
            if (durationMs > 0) {
                val prog = (posMs.toFloat() / durationMs).coerceIn(0f, 1f)
                val ringR = radius * 1.028f
                drawCircle(Color(VN_ACCENT).copy(alpha = 0.16f), radius = ringR, center = Offset(cx, cy), style = Stroke(max(1.4f, radius * 0.011f)))
                if (prog > 0.001f) {
                    drawArc(
                        color = Color(VN_ACCENT).copy(alpha = 0.88f),
                        startAngle = -90f,
                        sweepAngle = prog * 360f,
                        useCenter = false,
                        topLeft = Offset(cx - ringR, cy - ringR),
                        size = Size(ringR * 2, ringR * 2),
                        style = Stroke(max(1.4f, radius * 0.011f), cap = StrokeCap.Round),
                    )
                }
            }

            // 唱臂
            val armProg = if (durationMs > 0) (posMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
            val ag = vnArmGeometry(cx, cy, radius, armProg)
            val pivotX = ag[0]; val pivotY = ag[1]; val contactX = ag[2]; val contactY = ag[3]; val armAngle = ag[4]
            // 底座
            drawCircle(Color(0xFF2A211A), radius = radius * 0.086f, center = Offset(pivotX, pivotY))
            drawCircle(Color(vnMix(VN_ACCENT, 0xFF000000.toInt(), 0.35f)), radius = radius * 0.086f, center = Offset(pivotX, pivotY), style = Stroke(max(1f, radius * 0.008f)))
            // 臂管
            drawLine(
                Color(vnMix(VN_ACCENT, VN_WHITE, 0.28f)),
                Offset(pivotX, pivotY), Offset(contactX, contactY),
                strokeWidth = max(1.1f, radius * 0.0115f), cap = StrokeCap.Round,
            )
            // 唱头
            drawCircle(Color(0xFF1A1410), radius = radius * 0.042f, center = Offset(contactX, contactY))
            drawCircle(Color(VN_ACCENT).copy(alpha = 0.8f), radius = radius * 0.042f, center = Offset(contactX, contactY), style = Stroke(1f))
            // 唱针落点小圆
            drawCircle(Color(VN_WHITE).copy(alpha = 0.8f), radius = max(1.5f, radius * 0.012f), center = Offset(contactX, contactY))

            // 尘埃：静态分布 + 轻微闪烁（很轻）。
            for (i in 0 until 26) {
                val mx = pxHashV(300 + i * 7) * w
                val my = ((pxHashV(700 + i * 11) * h) + (posMs / 1000f) * 8f * (0.5f + pxHashV(i))) % h
                drawCircle(Color(VN_WARM).copy(alpha = 0.12f + 0.12f * abs(sin(posMs / 700f + i))), radius = 1.2f + pxHashV(i * 3) * 1.1f, center = Offset(mx, my))
            }

            // 暗角
            drawRect(
                brush = Brush.radialGradient(
                    listOf(Color.Transparent, Color.Black.copy(alpha = 0.52f)),
                    center = Offset(w * 0.5f, h * 0.52f),
                    radius = max(w, h) * 0.78f,
                ),
            )

            // 歌词区：唱片下方，逐字三态
            val base = min(w * (if (w < h * 0.92f) 0.082f else 0.055f), h * (if (w < h * 0.92f) 0.043f else 0.058f))
                .coerceIn(19f, if (w < h * 0.92f) 46f else 68f)
            val centerY = h * 0.685f
            val gap = base * 1.88f
            for (k in -1..1) {
                val li = idx + k
                if (li !in lines.indices) continue
                val line = lines[li]
                val y = centerY + k * gap
                drawVinylLine(line, li == idx, y + 1.9f, base * (if (k == 0) 1f else 0.82f), posMs, w, density, measurer, k == 0)
            }
        }
    }
}

private fun pxHashV(seed: Int): Float {
    var x = seed
    x = x * 374761393 + 668265263
    x = (x xor (x ushr 13)) * 1274126177
    x = x xor (x ushr 16)
    return ((x ushr 8) and 0xFFFFFF) / 16777216f
}

/** 画一行唱片歌词：逐字状态（0 未唱 / 1 已唱 / 2 正在唱），逐字居中，三态上色。 */
private fun DrawScope.drawVinylLine(
    line: LyricLine,
    isCurrent: Boolean,
    centerY: Float,
    fontSize: Float,
    posMs: Long,
    w: Float,
    density: Float,
    measurer: androidx.compose.ui.text.TextMeasurer,
    glow: Boolean,
) {
    val text = line.text
    if (text.isEmpty()) return
    val segs = LyricStageMath.wordSegments(line)
    val chars = ArrayList<Pair<String, Long>>()
    if (segs.isNotEmpty()) {
        for (s in segs) {
            val cs = s.text.filter { !it.isWhitespace() }
            for (i in cs.indices) chars.add(cs[i].toString() to (s.startMs + s.durMs * i / cs.length))
        }
    } else {
        val cs = text.filter { !it.isWhitespace() }
        val span = (LyricStageMath.effectiveEndMs(listOf(line), 0) - line.beginMs).coerceAtLeast(1L)
        for (i in cs.indices) chars.add(cs[i].toString() to (line.beginMs + span * i / cs.length))
    }
    if (chars.isEmpty()) return
    val styleTemplate = TextStyle(fontSize = fontSize.sp, fontWeight = FontWeight.Black)
    val lays = chars.map { measurer.measure(AnnotatedString(it.first), styleTemplate) }
    val total = lays.sumOf { it.size.width.toInt() }
    var x = w * 0.5f - total / 2f
    for (i in chars.indices) {
        val lay = lays[i]
        val at = chars[i].second
        val state = when {
            posMs >= at + 400 -> 1
            posMs >= at -> 2
            else -> 0
        }
        val alpha = if (state == 2) 1f else if (state == 1) 0.86f else 0.34f
        val color = if (state == 2) Color(VN_ACTIVE) else if (state == 1) Color(VN_SUNG) else Color(VN_COLOR)
        if (glow && state == 2) {
            for (g in 0 until 3) {
                drawText(lay, color = Color(VN_GLOW).copy(alpha = 0.10f), topLeft = Offset(x + (g - 1), centerY - lay.size.height / 2f), alpha = 0.10f)
            }
        }
        drawText(lay, color = color, topLeft = Offset(x, centerY - lay.size.height / 2f), alpha = alpha)
        x += lay.size.width
    }
}
