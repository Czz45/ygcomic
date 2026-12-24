// Ported from Zilux2 (AGPL-3.0) — original: web/src/ui/overlapScene.ts, web/src/ui/overlapSettings.ts (OVERLAP_DEFAULTS)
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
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
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

// --- 重合 (overlap) —— 原版 OVERLAP_DEFAULTS 直译 --------------------------------------------
// paper #05080f / ink #e8f1f6 / accent #5fd6c9 / placement grid / glyphMotion .82 /
// glyphFadeSeconds .32 / glyphSettleStretch 1.32 / intensity 1.82 / zoomRest 1.35 /
// zoomSwell .095 / exitSeconds 2.6 / scatter .165 / ghostDrift .18 / holdFade .45 /
// ghostBlur .38 / stagger .55 / turnChance .13

private const val OV_PAPER = 0xFF05080F
private const val OV_INK = 0xFFE8F1F6
private const val OV_ACCENT = 0xFF5FD6C9
private const val OV_GLYPH_MOTION = 0.82f
private const val OV_GLYPH_FADE = 0.32f
private const val OV_SETTLE_STRETCH = 1.32f
private const val OV_INTENSITY = 1.82f
private const val OV_ZOOM_SWELL = 0.095f
private const val OV_EXIT_SECONDS = 2.6f
private const val OV_SCATTER = 0.165f
private const val OV_GHOST_DRIFT = 0.18f
private const val OV_HOLD_FADE = 0.45f
private const val OV_STAGGER = 0.55f

private data class OvGlyph(
    val ch: String,
    val index: Int,
    val startMs: Long,
    val endMs: Long,
    val cx: Float,
    val cy: Float,
    val fontSize: Float,
    val spin: Float,
    val layout: TextLayoutResult,
)

private fun ovHash(seed: Int, salt: Int): Float {
    var x = seed * 374761393 + salt * 668265263
    x = (x xor (x ushr 13)) * 1274126177
    x = x xor (x ushr 16)
    return ((x ushr 8) and 0xFFFFFF) / 16777216f
}

private fun ovBuildGlyphs(
    line: LyricLine,
    lineIndex: Int,
    w: Float,
    h: Float,
    measurer: TextMeasurer,
    density: Float,
): List<OvGlyph> {
    val chars = ArrayList<String>()
    val starts = ArrayList<Long>()
    val ends = ArrayList<Long>()
    if (line.words.isNotEmpty()) {
        for (word in line.words) {
            val cs = word.text.filter { !it.isWhitespace() }
            if (cs.isEmpty()) continue
            for (i in cs.indices) {
                chars.add(cs[i].toString())
                starts.add(word.startMs + word.durMs * i / cs.length)
                ends.add(word.startMs + word.durMs * (i + 1) / cs.length)
            }
        }
    }
    if (chars.isEmpty()) {
        val cs = line.text.filter { !it.isWhitespace() }
        val span = (line.endMs - line.beginMs).coerceAtLeast(1L)
        for (i in cs.indices) {
            chars.add(cs[i].toString())
            starts.add(line.beginMs + span * i / cs.length)
            ends.add(line.beginMs + span * (i + 1) / cs.length)
        }
    }
    val n = chars.size
    if (n == 0) return emptyList()
    val cols = kotlin.math.ceil(kotlin.math.sqrt(n.toDouble())).toInt().coerceAtLeast(1)
    val rows = (n + cols - 1) / cols
    val step = min(w * 0.82f / cols * 0.86f, h * 0.155f)
    val fs = step * 0.82f
    val style = TextStyle(
        fontSize = (fs / density).sp,
        fontWeight = FontWeight.Bold,
        lineHeight = (fs * 1.18f / density).sp,
    )
    val midX = w * 0.5f
    val midY = h * 0.5f
    val out = ArrayList<OvGlyph>(n)
    for (i in 0 until n) {
        val row = i / cols
        val col = i % cols
        // placement: grid —— 阶梯格（原版默认）
        val x = midX + (col - (cols - 1) / 2f) * step + (if (row % 2 == 0) 0f else step * 0.32f)
        val y = midY + (row - (rows - 1) / 2f) * step * 1.12f
        val lay = measurer.measure(AnnotatedString(chars[i]), style)
        out.add(
            OvGlyph(
                ch = chars[i], index = i, startMs = starts[i], endMs = ends[i],
                cx = x, cy = y, fontSize = fs,
                spin = (ovHash(lineIndex * 97 + 3, i * 41 + 11) - 0.5f) * 2f,
                layout = lay,
            )
        )
    }
    return out
}

private fun DrawScope.ovDrawCurrent(specs: List<OvGlyph>, posMs: Long, lineBegin: Long, alphaMul: Float) {
    if (specs.isEmpty()) return
    val n = specs.size
    val cw = size.width
    for (g in specs) {
        val el = (posMs - lineBegin).let { it / 1000f - g.index * OV_STAGGER * 0.05f }
        val f = (el / OV_GLYPH_FADE).coerceIn(0f, 1f)
        if (f <= 0f) continue
        val inv = 1f - f
        val motion = OV_GLYPH_MOTION * OV_INTENSITY * g.fontSize
        val bob = sin((posMs / 1000f) * 1.9f + g.index * 0.9f) * g.fontSize * 0.055f
        val gx = g.cx + sin(g.index * 1.7f) * motion * 0.25f * inv
        val gy = g.cy - motion * 0.30f * inv + bob
        val sx = 1f + 0.22f * inv
        val sy = 1f + (OV_SETTLE_STRETCH - 1f) * inv
        val rot = g.spin * 22f * inv
        val sung = posMs >= g.startMs
        val alpha = (f * 0.98f * alphaMul).coerceIn(0f, 1f)
        val pivot = Offset(gx, gy)
        rotate(degrees = rot, pivot = pivot) {
            scale(scaleX = sx, scaleY = sy, pivot = pivot) {
                drawText(
                    textLayoutResult = g.layout,
                    color = if (sung) Color(OV_INK) else Color(OV_INK).copy(alpha = 0.62f),
                    topLeft = Offset(gx - g.layout.size.width / 2f, gy - g.layout.size.height / 2f),
                    alpha = if (sung) alpha else alpha * 0.6f,
                )
            }
        }
        // accent 逐字点亮（唱到该字时叠一层 accent 的柔光）
        if (sung) {
            drawText(
                textLayoutResult = g.layout,
                color = Color(OV_ACCENT),
                topLeft = Offset(gx - g.layout.size.width / 2f, gy - g.layout.size.height / 2f),
                alpha = 0.18f * alpha,
            )
        }
    }
}

private fun DrawScope.ovDrawGhost(
    specs: List<OvGlyph>,
    posMs: Long,
    alphaMul: Float,
    driftX: Float,
    driftY: Float,
) {
    if (specs.isEmpty()) return
    for (g in specs) {
        val dx = driftX + sin(posMs / 3000f + g.index) * size.width * 0.012f * OV_GHOST_DRIFT
        val dy = driftY + sin(posMs / 3300f + g.index * 0.7f) * size.height * 0.008f * OV_GHOST_DRIFT
        val gx = g.cx + dx
        val gy = g.cy + dy
        drawText(
            textLayoutResult = g.layout,
            color = Color(OV_INK),
            topLeft = Offset(gx - g.layout.size.width / 2f, gy - g.layout.size.height / 2f),
            alpha = (alphaMul).coerceIn(0f, 1f),
        )
    }
}

/**
 * 重合 (overlap)：原版 overlap 的「逐字运镜，上一句留在画面中，隔一句再退出」。
 * 纸面 #05080f、墨 #e8f1f6、点缀 #5fd6c9，grid 阶梯格排字；当前句逐字入场带 settleStretch 弹压，
 * 上一句以 holdFade 留场、按 exitSeconds 2.6 淡出；scatter/ghostDrift 全部取 OVERLAP_DEFAULTS。
 */
@Composable
fun OverlapPortStage(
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
            if (lines.isEmpty()) emptyList() else ovBuildGlyphs(lines[idx], idx, w, h, measurer, density)
        }
        val prev = remember(idx, w, h) {
            if (idx >= 1) ovBuildGlyphs(lines[idx - 1], idx - 1, w, h, measurer, density) else emptyList()
        }
        val prev2 = remember(idx, w, h) {
            if (idx >= 2) ovBuildGlyphs(lines[idx - 2], idx - 2, w, h, measurer, density) else emptyList()
        }
        Canvas(Modifier.fillMaxSize()) {
            tick
            val posMs = posProvider()
            val cw = size.width
            val chh = size.height
            drawRect(Color(OV_PAPER))
            // 纸面微光 + 网格底纹（overlapGrid：gridParallax .32 / gridLens .56）
            drawRect(
                brush = Brush.radialGradient(
                    listOf(Color(OV_ACCENT).copy(alpha = 0.10f), Color.Transparent),
                    center = Offset(cw / 2f, chh * 0.5f),
                    radius = chh * 0.55f,
                ),
                size = size,
            )
            val gy = 12
            for (i in 1 until gy) {
                drawLine(
                    Color(OV_ACCENT).copy(alpha = 0.05f),
                    Offset(0f, chh * i / gy), Offset(cw, chh * i / gy), 1f,
                )
            }
            val gx = 8
            for (i in 1 until gx) {
                drawLine(
                    Color(OV_ACCENT).copy(alpha = 0.04f),
                    Offset(cw * i / gx, 0f), Offset(cw * i / gx, chh), 1f,
                )
            }
            // zoom swell：一行开头有一个轻微推近（zoomSwell .095）
            val lineDur = (lines[idx].endMs - lines[idx].beginMs).coerceAtLeast(1L).toFloat()
            val lp = ((posMs - lines[idx].beginMs).toFloat() / lineDur).coerceIn(0f, 1f)
            val zoomSwell = 1f + OV_ZOOM_SWELL * sin(lp * 3.14159f)
            scale(scaleX = zoomSwell, scaleY = zoomSwell, pivot = Offset(cw / 2f, chh / 2f)) {
                // 隔一句的残影：按 exitSeconds 2.6 淡出
                if (prev2.isNotEmpty()) {
                    val e2 = ((posMs - lines[idx].beginMs).toFloat() / 1000f / OV_EXIT_SECONDS).coerceIn(0f, 1f)
                    val a2 = OV_HOLD_FADE * 0.35f * (1f - e2)
                    if (a2 > 0.01f) ovDrawGhost(prev2, posMs, a2, 0f, -chh * 0.03f)
                }
                if (prev.isNotEmpty()) {
                    val e1 = ((posMs - lines[idx].beginMs).toFloat() / 1000f / OV_EXIT_SECONDS).coerceIn(0f, 1f)
                    val a1 = OV_HOLD_FADE * (1f - e1)
                    if (a1 > 0.01f) ovDrawGhost(prev, posMs, a1, 0f, -chh * 0.015f)
                }
                ovDrawCurrent(cur, posMs, lines[idx].beginMs, 1f)
            }
        }
    }
}
