// Ported from Zilux2 (AGPL-3.0) — original: web/src/ui/letterStage/motion.ts, layout.ts, frame.ts, rig.ts; web/src/ui/wenflashSettings.ts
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
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

// --- 文闪 (wenflash) —— 原版 letterStage 系统直译 -------------------------------------------

private const val WF_ENTRY_TIME_SEC = 0.5f
private const val WF_EXIT_SECONDS = 0.8f
private const val WF_LETTERBOX_PERCENT = 0.25f
private const val WF_CAMERA_ROTATION = 47f
private const val WF_ENTRY_ROTATION = 223f

private data class WfGlyphSpec(
    val ch: String,
    val index: Int,
    val startMs: Long,
    val endMs: Long,
    val cx: Float,
    val cy: Float,
    val rotDeg: Float,
    val fontSize: Float,
    val enterStyle: Int,
    val enterX: Float,
    val enterY: Float,
    val enterRotation: Float,
    val enterScale: Float,
    val layout: TextLayoutResult,
)

private data class WfPose(val x: Float, val y: Float, val rotation: Float, val sx: Float, val sy: Float)

private fun wfHash(seed: Int, salt: Int): Float {
    var x = seed * 374761393 + salt * 668265263
    x = (x xor (x ushr 13)) * 1274126177
    x = x xor (x ushr 16)
    return ((x ushr 8) and 0xFFFFFF) / 16777216f
}

/** 原版 letterStage/motion.ts 的 letterPose：相位 0→1 的逐字入场姿态。 */
private fun wfLetterPose(g: WfGlyphSpec, phase: Float): WfPose {
    val t = phase.coerceIn(0f, 1f)
    val r = 1f - t
    val side = if (g.enterX < 0f) -1f else 1f
    val size = g.fontSize
    val arc = 4f * t * r
    val kick = sin((2.0 * PI * t).toFloat()) * r
    var x = g.enterX * r
    var y = g.enterY * r
    var angle = g.enterRotation * r
    var sx = 1f - (1f - g.enterScale) * r
    var sy = sx
    when (g.enterStyle) {
        0 -> { // stamp
            y *= -0.64f
            sx = 1f + 0.54f * r - 0.23f * arc
            sy = 1f + 0.82f * r - 0.46f * arc
        }
        1 -> { // slide
            x = side * size * (1.08f * r - 0.32f * arc)
            y *= 0.18f
            sx = 1f + 0.45f * r
            sy = 1f - 0.25f * r
        }
        2 -> { // lift
            y = size * (0.92f * r - 0.34f * arc)
            x *= 0.4f
            sy = 1f + 0.34f * r - 0.14f * arc
        }
        3 -> { // pop
            x *= 0.22f
            y *= 0.25f
            sx = 1f - 0.68f * r + 0.52f * arc
            sy = sx
        }
        4 -> { // fold
            x *= 0.35f
            y *= 0.38f
            sx = 1f - 0.8f * r + 0.24f * arc
            sy = 1f + 0.46f * r - 0.23f * arc
            angle += side * 0.35f * kick
        }
        5 -> { // swing
            angle += side * (1.05f * r - 0.52f * arc)
            x = side * size * (0.74f * r - 0.36f * arc)
            y = -size * (0.65f * r * r + 0.16f * kick)
        }
        else -> { // spiral
            val turn = side * 2.2f * r
            val radius = size * 0.84f * r
            x = radius * sin(turn)
            y = radius * cos(turn)
            angle += turn
            sx = 1f - 0.52f * r + 0.19f * arc
            sy = sx
        }
    }
    return WfPose(x, y, angle, max(0.09f, sx), max(0.09f, sy))
}

/**
 * 把一句歌词拆成逐字：字的位置来自原版 layout 的三种排布（横排 / 竖排 / 环形），
 * 入场方向、旋转、缩放由原版 resolveFlowEntrance 的哈希采样公式决定。
 */
private fun wfBuildGlyphs(
    line: LyricLine,
    lineIndex: Int,
    w: Float,
    h: Float,
    measurer: TextMeasurer,
    density: Float,
): List<WfGlyphSpec> {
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
    val seed = lineIndex * 7919 + 17
    val arrangement = lineIndex % 3

    var fontSize = (1.5f * w / (1.05f * n)).coerceIn(34f, 150f) * (0.8f + 0.15f * wfHash(seed, 31))

    fun measureAll(size: Float): List<TextLayoutResult> {
        val style = TextStyle(
            fontSize = (size / density).sp,
            fontWeight = FontWeight.Black,
            lineHeight = (size * 1.2f / density).sp,
        )
        return chars.map { measurer.measure(AnnotatedString(it), style) }
    }

    var layouts = measureAll(fontSize)
    if (arrangement == 0) {
        val total = layouts.fold(0f) { acc, l -> acc + l.size.width }
        if (total > w * 0.9f) {
            fontSize *= (w * 0.9f) / total
            layouts = measureAll(fontSize)
        }
    } else if (arrangement == 1) {
        val totalH = n * fontSize * 1.08f
        if (totalH > h * 0.82f) {
            fontSize *= (h * 0.82f) / totalH
            layouts = measureAll(fontSize)
        }
    }

    val out = ArrayList<WfGlyphSpec>(n)
    val midX = w * 0.5f
    val midY = h * 0.5f
    var cursor = 0f
    val totalW = layouts.fold(0f) { acc, l -> acc + l.size.width }
    for (i in 0 until n) {
        val lay = layouts[i]
        val gw = lay.size.width.toFloat()
        val cx: Float
        val cy: Float
        when (arrangement) {
            0 -> {
                cx = midX - totalW / 2f + cursor + gw / 2f
                cy = midY
                cursor += gw
            }
            1 -> {
                cx = midX
                cy = h * 0.16f + fontSize * 0.5f + cursor
                cursor += fontSize * 1.08f
            }
            else -> {
                val radius = min(w, h) * 0.30f
                val theta = -PI.toFloat() / 2f + i * (2f * PI.toFloat()) / n
                cx = midX + radius * cos(theta)
                cy = midY + radius * sin(theta)
            }
        }
        val salt = lineIndex * 997 + i * 37 + 7
        val spread = (wfHash(seed, salt + 149) - 0.5f) * 1.7f
        val magnitude = fontSize * 0.6f * (0.55f + wfHash(seed, salt + 151) * 1.05f)
        val ang = PI.toFloat() / 2f + spread
        val ex = cos(ang) * magnitude
        val ey = sin(ang) * magnitude
        val er = (wfHash(seed, salt + 157) - 0.5f) * 0.7f +
            (wfHash(seed, salt + 167) - 0.5f) * 2f * WF_ENTRY_ROTATION
        val es = 0.6f + wfHash(seed, salt + 163) * 0.3f
        val est = ((wfHash(seed, salt + 193) * 7f).toInt()).coerceIn(0, 6)
        out.add(
            WfGlyphSpec(
                ch = chars[i], index = i, startMs = starts[i], endMs = ends[i],
                cx = cx, cy = cy, rotDeg = 0f, fontSize = fontSize,
                enterStyle = est, enterX = ex, enterY = ey, enterRotation = er, enterScale = es,
                layout = lay,
            )
        )
    }
    return out
}

private fun DrawScope.wfDrawGlyphs(
    specs: List<WfGlyphSpec>,
    posMs: Long,
    lineEndMs: Long,
    alphaMul: Float,
) {
    if (specs.isEmpty()) return
    val exitE = ((posMs - lineEndMs).toFloat() / 1000f / WF_EXIT_SECONDS).coerceIn(0f, 1f)
    val cw = size.width
    val chh = size.height
    for (g in specs) {
        val el = (posMs - g.startMs) / 1000f
        if (el < 0f) continue
        val t = (el / WF_ENTRY_TIME_SEC).coerceIn(0f, 1f)
        val p = wfLetterPose(g, t)
        val appear = (el / 0.055f).coerceIn(0f, 1f)
        val alpha = alphaMul * appear * (1f - exitE)
        if (alpha <= 0.01f) continue
        var gx = g.cx + p.x
        var gy = g.cy + p.y
        var rot = (p.rotation + g.rotDeg) * 180f / PI.toFloat()
        if (exitE > 0f) {
            gx += (g.cx - cw / 2f) * exitE * 0.45f
            gy += (g.cy - chh / 2f) * exitE * 0.45f
            rot += exitE * (if (g.index % 2 == 0) 14f else -14f)
        }
        val pivot = Offset(gx, gy)
        rotate(degrees = rot, pivot = pivot) {
            scale(scaleX = p.sx, scaleY = p.sy, pivot = pivot) {
                drawText(
                    textLayoutResult = g.layout,
                    color = Color(0xFF111114),
                    topLeft = Offset(gx - g.layout.size.width / 2f, gy - g.layout.size.height / 2f),
                    alpha = alpha,
                )
            }
        }
    }
}

/**
 * 文闪 (wenflash)：原版 white 纸面 + 上下 25% 黑边(letterbox) + 随机入场姿态的巨字。
 * 直译自 letterStage/motion.ts(letterPose) / layout.ts(resolveFlowEntrance) / rig.ts(letterbox 公式)。
 */
@Composable
fun WenflashPortStage(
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
        val curSpecs = remember(idx, w, h) {
            if (lines.isEmpty()) emptyList() else wfBuildGlyphs(lines[idx], idx, w, h, measurer, density)
        }
        val prevSpecs = remember(idx, w, h) {
            if (idx > 0) wfBuildGlyphs(lines[idx - 1], idx - 1, w, h, measurer, density) else emptyList()
        }
        Canvas(Modifier.fillMaxSize()) {
            tick
            val posMs = posProvider()
            val cw = size.width
            val chh = size.height
            drawRect(
                brush = Brush.verticalGradient(
                    listOf(Color(0xFFFDFDFC), Color(0xFFF1F0EB), Color(0xFFFDFDFC)),
                    startY = 0f, endY = chh,
                ),
                size = size,
            )
            // letterbox: rig.ts → height * wenflashLetterboxPercent / (1 + zoom^4)
            val zoom = 0.25f * (0.5f + 0.5f * sin(posMs / 4300f))
            val bar = chh * WF_LETTERBOX_PERCENT / (1f + zoom * zoom * zoom * zoom)
            drawRect(Color(0xFF07070A), Offset(0f, 0f), Size(cw, bar))
            drawRect(Color(0xFF07070A), Offset(0f, chh - bar), Size(cw, bar))
            val cameraRot = WF_CAMERA_ROTATION * 0.02f * sin(posMs / 6100f)
            rotate(degrees = cameraRot, pivot = Offset(cw / 2f, chh / 2f)) {
                if (prevSpecs.isNotEmpty()) {
                    wfDrawGlyphs(prevSpecs, posMs, lines[idx - 1].endMs, 1f)
                }
                if (curSpecs.isNotEmpty()) {
                    wfDrawGlyphs(curSpecs, posMs, lines[idx].endMs, 1f)
                }
            }
        }
    }
}
