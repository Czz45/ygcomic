// Ported from Zilux2 (AGPL-3.0) — original: web/src/ui/candyWorld.ts, candyPalette.ts, candySettings.ts, candyMotion.ts, candyRoute.ts
package com.yg.comic.music.lyrics

import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

// --- 糖果飞行 (candy) —— 原版 candyPalette / candySettings 默认值直译 ---------------------------
// candySettings defaults: flightSpeed .8 / depth 1 / spring 1 / jelly 1 / cameraSpring 1 /
// levity 1 / travel 1050 / quickCut 1600 / returnTime 1250 / bank 1 / pull 1 / beat 1 /
// palette -1(跟随封面) / splitChance .55 / maxParts 3 / spacing 1.42

private val CD_PALETTE = listOf(
    Color(0xFFFF7AA8), Color(0xFFFFB86B), Color(0xFFB98CFF),
    Color(0xFF6FD3FF), Color(0xFFFFE066), Color(0xFF7BE08A),
)
private val CD_LIGHT = listOf(
    Color(0xFFFFE6F0), Color(0xFFFFF0DE), Color(0xFFEFE3FF),
    Color(0xFFE0F4FF), Color(0xFFFFF8D6), Color(0xFFE2F8E6),
)
private val CD_OUTLINE = Color(0xFF3A2438)

private data class CdWord(
    val text: String,
    val startMs: Long,
    val endMs: Long,
    val cx: Float,
    val cy: Float,
    val fontSize: Float,
    val colorIdx: Int,
    val tilt: Float,
    val layout: TextLayoutResult,
)

private fun cdHash(seed: Int, salt: Int): Float {
    var x = seed * 374761393 + salt * 668265263
    x = (x xor (x ushr 13)) * 1274126177
    x = x xor (x ushr 16)
    return ((x ushr 8) and 0xFFFFFF) / 16777216f
}

private fun cdEaseOutBack(t: Float): Float {
    val c1 = 1.70158f
    val c3 = c1 + 1f
    val x = t - 1f
    return 1f + c3 * x * x * x + c1 * x * x
}

private fun cdBuildWords(
    line: LyricLine,
    lineIndex: Int,
    w: Float,
    h: Float,
    measurer: TextMeasurer,
    density: Float,
): List<CdWord> {
    val ws: List<Pair<String, LongRange>> = if (line.words.isNotEmpty()) {
        line.words.map { it.text to (it.startMs until (it.startMs + it.durMs)) }
    } else {
        listOf(line.text to (line.beginMs until line.endMs))
    }
    val words = ws.filter { it.first.isNotBlank() }
    if (words.isEmpty()) return emptyList()
    var fs = h * 0.095f
    // 粗略估算宽度，超宽就缩字号
    val approx = words.sumOf { it.first.length } * fs * 1.05f
    if (approx > w * 0.82f) fs *= (w * 0.82f) / approx
    val style = TextStyle(
        fontSize = (fs / density).sp,
        fontWeight = FontWeight.Black,
        lineHeight = (fs * 1.15f / density).sp,
    )
    val measured = words.map { it to measurer.measure(AnnotatedString(it.first), style) }
    // 逐词换行
    val rowsOut = ArrayList<MutableList<Pair<Pair<String, LongRange>, TextLayoutResult>>>()
    var row = ArrayList<Pair<Pair<String, LongRange>, TextLayoutResult>>()
    var rowW = 0f
    for (m in measured) {
        val ww = m.second.size.width.toFloat() + fs * 0.45f
        if (row.isNotEmpty() && rowW + ww > w * 0.88f) {
            rowsOut.add(row); row = ArrayList(); rowW = 0f
        }
        row.add(m); rowW += ww
    }
    if (row.isNotEmpty()) rowsOut.add(row)
    val rowStep = fs * 1.28f
    val out = ArrayList<CdWord>()
    var i = 0
    for (r in rowsOut.indices) {
        val theRow = rowsOut[r]
        val total = theRow.sumOf { (it.second.size.width + fs * 0.45f).toDouble() }.toFloat()
        var x = w * 0.5f - total / 2f
        val y = h * 0.46f + (r - (rowsOut.size - 1) / 2f) * rowStep
        for (m in theRow) {
            val wtxt = m.first.first
            val rng = m.first.second
            val ww = m.second.size.width.toFloat()
            val cx = x + ww / 2f
            x += ww + fs * 0.45f
            out.add(
                CdWord(
                    text = wtxt,
                    startMs = rng.first,
                    endMs = (rng.last + 1).toLong(),
                    cx = cx, cy = y,
                    fontSize = fs,
                    colorIdx = (i + lineIndex) % CD_PALETTE.size,
                    tilt = (cdHash(lineIndex * 97 + 13, i * 29 + 7) - 0.5f) * 9f,
                    layout = m.second,
                )
            )
            i++
        }
    }
    return out
}

private fun DrawScope.cdDrawBackdrop(w: Float, h: Float, posMs: Long) {
    drawRect(
        brush = Brush.verticalGradient(
            listOf(Color(0xFFFFF6E6), Color(0xFFFFEAF2), Color(0xFFE9F3FF)),
            startY = 0f, endY = h,
        ),
        size = size,
    )
    // 分层画面：远近两层糖果色大圆，随镜头缓慢漂移（camera travel 的 parallax 感）
    for (i in 0 until 5) {
        val fx = (0.12f + i * 0.21f + 0.04f * sin(posMs / 5000f + i)) * w
        val fy = h * (0.78f + 0.06f * ((i % 3) - 1)) + sin(posMs / 7000f + i * 2f) * h * 0.01f
        drawCircle(CD_LIGHT[i % CD_LIGHT.size], radius = w * (0.22f + 0.05f * (i % 2)), center = Offset(fx, fy))
    }
    // 波点糖纸
    for (i in 0 until 26) {
        val hx = cdHash(7 + i, 3)
        val hy = cdHash(7 + i, 11)
        val x = hx * w
        val y = ((hy + posMs * 0.000012f * (0.5f + hx)) % 1f) * h
        drawCircle(
            color = CD_PALETTE[i % CD_PALETTE.size].copy(alpha = 0.18f),
            radius = 4f + hy * 9f,
            center = Offset(x, y),
        )
    }
    // 糖针 sprinkles
    for (i in 0 until 28) {
        val hx = cdHash(101 + i, 5)
        val hy = cdHash(101 + i, 17)
        val x = hx * w
        val y = ((hy + posMs * 0.00003f * (0.4f + hx)) % 1f) * h
        rotate(degrees = hx * 180f, pivot = Offset(x, y)) {
            drawRoundRect(
                color = CD_PALETTE[(i + 3) % CD_PALETTE.size].copy(alpha = 0.55f),
                topLeft = Offset(x - 8f, y - 2.4f),
                size = Size(16f, 4.8f),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.4f, 2.4f),
            )
        }
    }
    // 底部糖霜带
    drawRect(
        brush = Brush.verticalGradient(
            listOf(Color.Transparent, Color(0xFFFFD9EA).copy(alpha = 0.7f)),
            startY = h * 0.72f, endY = h,
        ),
        topLeft = Offset(0f, h * 0.72f),
        size = Size(w, h * 0.28f),
    )
}

private fun DrawScope.cdDrawWord(wn: CdWord, posMs: Long, alphaMul: Float) {
    val el = posMs - wn.startMs
    if (el < -250) return
    val tp = (el / 300f).coerceIn(0f, 1f)
    val sc = max(0.05f, cdEaseOutBack(tp))
    val a = (tp.coerceIn(0f, 1f)) * alphaMul
    if (a <= 0.01f) return
    val wob = if (posMs >= wn.startMs) sin(posMs / 260f + wn.cx * 0.01f) * 1.8f else 0f
    val pivot = Offset(wn.cx, wn.cy)
    val topLeft = Offset(wn.cx - wn.layout.size.width / 2f, wn.cy - wn.layout.size.height / 2f)
    val fill = CD_PALETTE[wn.colorIdx]
    rotate(degrees = wn.tilt + wob, pivot = pivot) {
        scale(scaleX = sc, scaleY = sc, pivot = pivot) {
            // 糖衣阴影
            drawText(
                textLayoutResult = wn.layout, color = CD_OUTLINE.copy(alpha = 0.28f),
                topLeft = Offset(topLeft.x + wn.fontSize * 0.05f, topLeft.y + wn.fontSize * 0.09f),
                alpha = a,
            )
            // 深色描边（糖衣轮廓）
            drawText(
                textLayoutResult = wn.layout, color = CD_OUTLINE,
                topLeft = topLeft, alpha = a,
                drawStyle = Stroke(width = wn.fontSize * 0.11f),
            )
            // 糖体填色
            drawText(textLayoutResult = wn.layout, color = fill, topLeft = topLeft, alpha = a)
            // 高光糖霜（上半）
            drawText(
                textLayoutResult = wn.layout, color = Color.White.copy(alpha = 0.35f),
                topLeft = Offset(topLeft.x, topLeft.y - wn.fontSize * 0.02f), alpha = a * 0.5f,
            )
        }
    }
    // 糖星 sparkle
    if (tp >= 1f) {
        val sx = wn.cx + wn.layout.size.width * 0.42f
        val sy = wn.cy - wn.fontSize * 0.55f
        val r = wn.fontSize * (0.10f + 0.04f * sin(posMs / 320f + wn.cx))
        drawCircle(fill.copy(alpha = 0.65f * alphaMul), r, Offset(sx, sy))
    }
}

/**
 * 糖果飞行 (candy)：原版 candy 的「糖衣字逐词弹出，镜头在分层画面间穿越、下落与翻转」。
 * 糖果配色取 candyPalette 的 6 组色（palette -1 跟随封面），字逐词 easeOutBack 弹出 + 果冻晃。
 */
@Composable
fun CandyStage(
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
        val cur = remember(idx, w, h) {
            if (lines.isEmpty()) emptyList() else cdBuildWords(lines[idx], idx, w, h, measurer, density)
        }
        Canvas(Modifier.fillMaxSize()) {
            tick
            val posMs = posProvider()
            cdDrawBackdrop(size.width, size.height, posMs)
            if (cur.isNotEmpty() && !lines.isEmpty()) {
                val lineDur = (lines[idx].endMs - lines[idx].beginMs).coerceAtLeast(1L).toFloat()
                val lp = ((posMs - lines[idx].beginMs).toFloat() / lineDur).coerceIn(0f, 1f)
                // 镜头：每句轻微推近 + 下落翻转的俯仰
                val zoom = 1f + 0.055f * sin(lp * PI.toFloat())
                val tilt = sin(lp * PI.toFloat()) * 4.5f
                rotate(degrees = tilt, pivot = Offset(size.width / 2f, size.height * 0.46f)) {
                    scale(scaleX = zoom, scaleY = zoom, pivot = Offset(size.width / 2f, size.height * 0.46f)) {
                        for (wn in cur) cdDrawWord(wn, posMs, 1f)
                    }
                }
            }
        }
    }
}
