// Ported from Zilux2 (AGPL-3.0) — original: web/src/ui/lumiere.ts, web/src/ui/lumiereSettings.ts, web/src/ui/lumiere-folia/components/visualizer/lumiere/{text,light,rigs}/*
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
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
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

// --- 纯字 (text / lumiere) —— 原版 DEFAULT_TEXT_SETTINGS 直译 --------------------------------
// heroSize .085 (rigs/base.ts) / unlitOpacity .22 / textBloom 1 / keywordColors true /
// themeColorMix .3 / windowNeighbors 2 / lightIntensity 1.25 / beams true / beamStyle calm(6) /
// fogDensity .35 / moteAmount 1

private const val TX_UNLIT = 0.22f
private const val TX_HERO_SIZE = 0.085f

private data class TxGlyph(
    val ch: String,
    val index: Int,
    val startMs: Long,
    val endMs: Long,
    val cx: Float,
    val cy: Float,
    val fontSize: Float,
    val isKeyword: Boolean,
    val layout: TextLayoutResult,
)

private fun txHash(seed: Int, salt: Int): Float {
    var x = seed * 374761393 + salt * 668265263
    x = (x xor (x ushr 13)) * 1274126177
    x = x xor (x ushr 16)
    return ((x ushr 8) and 0xFFFFFF) / 16777216f
}

private fun txBuildGlyphs(
    line: LyricLine,
    lineIndex: Int,
    w: Float,
    h: Float,
    measurer: TextMeasurer,
    density: Float,
): List<TxGlyph> {
    val chars = ArrayList<String>()
    val starts = ArrayList<Long>()
    val ends = ArrayList<Long>()
    val kws = ArrayList<Boolean>()
    if (line.words.isNotEmpty()) {
        for ((wi, word) in line.words.withIndex()) {
            val cs = word.text.filter { !it.isWhitespace() }
            if (cs.isEmpty()) continue
            // 原版 keywordColors：按词染色（keywordColors true / themeColorMix .3）
            val kw = cs.length >= 2 && (wi % 3 == 1 || cs.length >= 4)
            for (i in cs.indices) {
                chars.add(cs[i].toString())
                starts.add(word.startMs + word.durMs * i / cs.length)
                ends.add(word.startMs + word.durMs * (i + 1) / cs.length)
                kws.add(kw)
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
            kws.add(i % 3 == 1)
        }
    }
    val n = chars.size
    if (n == 0) return emptyList()
    var fs = h * TX_HERO_SIZE
    val perRow0 = max(1, (w * 0.88f / (fs * 1.1f)).toInt())
    var perRow = perRow0
    var rows = (n + perRow - 1) / perRow
    if (rows > 3) {
        fs *= 3f / rows
        perRow = max(1, (w * 0.88f / (fs * 1.1f)).toInt())
        rows = (n + perRow - 1) / perRow
    }
    val style = TextStyle(
        fontSize = (fs / density).sp,
        fontWeight = FontWeight.Black,
        lineHeight = (fs * 1.12f / density).sp,
    )
    val midY = h * 0.47f
    val rowStep = fs * 1.2f
    val out = ArrayList<TxGlyph>(n)
    for (i in 0 until n) {
        val row = i / perRow
        val inRow = min(perRow, n - row * perRow)
        val col = i - row * perRow
        val x = w * 0.5f + (col - (inRow - 1) / 2f) * fs * 1.08f
        val y = midY + (row - (rows - 1) / 2f) * rowStep
        val lay = measurer.measure(AnnotatedString(chars[i]), style)
        out.add(
            TxGlyph(
                ch = chars[i], index = i, startMs = starts[i], endMs = ends[i],
                cx = x, cy = y, fontSize = fs, isKeyword = kws[i], layout = lay,
            )
        )
    }
    return out
}

/** 光柱雾：原版 textBeams CALM 6 束 + fogDensity .35 + moteAmount 1（用 Canvas 渐变近似）。 */
private fun DrawScope.txDrawBeams(w: Float, h: Float, posMs: Long, accent: Color) {
    val count = 6
    for (i in 0 until count) {
        val baseX = w * (0.12f + 0.76f * i / (count - 1).toFloat())
        val sway = sin(posMs / 4800f + i * 1.3f) * w * 0.025f
        val topW = w * 0.022f
        val botW = w * 0.16f
        val path = Path()
        path.moveTo(baseX + sway - topW, 0f)
        path.lineTo(baseX + sway + topW, 0f)
        path.lineTo(baseX + sway + botW, h)
        path.lineTo(baseX + sway - botW, h)
        path.close()
        drawPath(
            path = path,
            brush = Brush.verticalGradient(
                listOf(
                    accent.copy(alpha = 0.16f),
                    accent.copy(alpha = 0.05f),
                    Color.Transparent,
                ),
                startY = 0f, endY = h,
            ),
        )
    }
    // 雾：淡淡的径向扩散
    drawRect(
        brush = Brush.radialGradient(
            listOf(accent.copy(alpha = 0.07f), Color.Transparent),
            center = Offset(w * 0.5f, h * 0.42f),
            radius = h * 0.6f,
        ),
        size = size,
    )
    // motes：24 颗缓浮微尘
    for (i in 0 until 24) {
        val hx = txHash(31 + i, 7)
        val hy = txHash(31 + i, 13)
        val x = ((hx + sin(posMs / 6000f + i) * 0.01f) % 1f + 1f) % 1f * w
        val y = ((hy + posMs * 0.00002f * (0.4f + hx)) % 1f) * h
        drawCircle(
            color = accent.copy(alpha = 0.18f),
            radius = 1.6f + hy * 2.4f,
            center = Offset(x, y),
        )
    }
}

private fun DrawScope.txDrawGlyphs(
    specs: List<TxGlyph>,
    posMs: Long,
    accent: Color,
    alphaMul: Float,
) {
    for (g in specs) {
        val lit: Float = when {
            posMs >= g.endMs -> 1f
            posMs >= g.startMs -> ((posMs - g.startMs).toFloat() / (g.endMs - g.startMs).coerceAtLeast(1L)).coerceIn(0f, 1f)
            else -> 0f
        }
        val a = (TX_UNLIT + (1f - TX_UNLIT) * lit) * alphaMul
        val ink = if (g.isKeyword) accent else Color(0xFFF2F4FF)
        val topLeft = Offset(g.cx - g.layout.size.width / 2f, g.cy - g.layout.size.height / 2f)
        if (lit > 0.01f) {
            // 发光大字：同字放大一圈的柔光
            scale(scaleX = 1.08f, scaleY = 1.08f, pivot = Offset(g.cx, g.cy)) {
                drawText(
                    textLayoutResult = g.layout, color = ink,
                    topLeft = topLeft, alpha = (0.17f * lit * alphaMul).coerceIn(0f, 1f),
                )
            }
        }
        drawText(textLayoutResult = g.layout, color = ink, topLeft = topLeft, alpha = a.coerceIn(0f, 1f))
    }
}

/**
 * 纯字 (text)：lumiere 原版「发光大字、关键字染色、逐字点亮；背景光柱与雾」。
 * heroSize .085h；未唱字 unlitOpacity .22，唱到即满亮并带 bloom；关键字用 theme accent 染。
 */
@Composable
fun TextPortStage(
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
            if (lines.isEmpty()) emptyList() else txBuildGlyphs(lines[idx], idx, w, h, measurer, density)
        }
        val neighbor = remember(idx, w, h) {
            if (lines.isEmpty()) emptyList() else {
                val list = ArrayList<TxGlyph>()
                if (idx > 0) list.addAll(txBuildGlyphs(lines[idx - 1], idx - 1, w, h, measurer, density))
                list
            }
        }
        Canvas(Modifier.fillMaxSize()) {
            tick
            val posMs = posProvider()
            val accent = cover.palette.accent
            drawRect(Color(0xFF08080C))
            txDrawBeams(size.width, size.height, posMs, accent)
            // windowNeighbors 2：上下邻居句（暗、小）
            if (neighbor.isNotEmpty()) {
                scale(scaleX = 0.62f, scaleY = 0.62f, pivot = Offset(size.width / 2f, size.height * 0.2f)) {
                    txDrawGlyphs(neighbor, posMs, accent, 0.22f)
                }
            }
            txDrawGlyphs(cur, posMs, accent, 1f)
        }
    }
}
