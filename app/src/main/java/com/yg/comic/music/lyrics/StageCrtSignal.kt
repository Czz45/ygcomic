// Ported/adapted from Zilux2 (AGPL-3.0) — original:
//   web/src/ui/signal.ts · signalScore.ts · signalSettings.ts · signalFX.js · signalWorld.js
// CRT scanline / phosphor mask / data-stream glitch formulas adapted from
//   audio-shader-studio (MIT) — shaders/image-effects/crt-emp-v2.glsl · shaders/glitches/datastream-1.glsl
package com.yg.comic.music.lyrics

import android.graphics.Paint as AndroidPaint
import android.graphics.RuntimeShader
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.sin

// ---------------------------------------------------------------------------------------------
// AGSL: CRT monitor interior. Barrel vignette + scanlines + phosphor tri-stripe + grain + the
// line-switch "signal re-acquisition" tear (u_glitch 1 -> 0 driven by enterProgress).
// ---------------------------------------------------------------------------------------------
private const val CRT_SIGNAL_AGSL: String = """
uniform float2 u_res;
uniform float u_time;
uniform float u_bass;
uniform float u_mid;
uniform float u_treble;
uniform float u_energy;
uniform float u_beat;
uniform float u_lineProg;
uniform float u_glitch;
uniform float3 u_cPrimary;
uniform float3 u_cSecondary;
uniform float3 u_cAccent;

const float PI = 3.14159265;

float hs1(float n) {
    return fract(sin(n * 12.9898) * 43758.5453);
}

float hs2(float2 p) {
    return fract(sin(dot(p, float2(12.9898, 78.233))) * 43758.5453);
}

half4 main(float2 fragCoord) {
    float2 res = u_res;
    float2 uv = fragCoord / res;
    float t = u_time;
    float2 c = uv - 0.5;
    float rad = length(c * float2(1.08, 1.0));

    float3 col = u_cPrimary * 0.055;
    col += u_cPrimary * (0.13 + 0.14 * u_energy) * exp(-rad * 3.0);

    float grain = hs2(fragCoord * 0.85 + float2(floor(t * 24.0), 0.0));
    col += u_cPrimary * grain * grain * (0.025 + 0.10 * u_glitch);

    float rowId = floor(uv.y * 42.0);
    float rowH = hs1(rowId * 3.17 + floor(t * 28.0));
    float tearMask = step(1.0 - 0.42 * u_glitch, rowH);
    col += u_cSecondary * tearMask * (0.06 + 0.30 * u_glitch * rowH);
    col += u_cPrimary * (rowH - 0.5) * 0.10 * u_glitch * tearMask;

    float roll = fract(uv.y - t * 0.22);
    float bar = 1.0 - smoothstep(0.0, 0.11, abs(roll - 0.5));
    col += u_cPrimary * bar * (0.04 + 0.18 * u_glitch);

    float scan = 0.80 + 0.20 * sin(fragCoord.y * 1.55 + u_glitch * 5.0);
    col *= scan;

    float stripe = mod(fragCoord.x, 3.0);
    float mask = 0.92 + 0.16 * (1.0 - step(0.5, stripe));
    col *= mask;

    col += u_cPrimary * u_beat * 0.07 * (0.55 + 0.45 * sin(fragCoord.y * 2.7));

    float vig = 1.0 - smoothstep(0.46, 0.88, rad);
    col *= 0.42 + 0.58 * vig;

    float glint = 1.0 - smoothstep(0.0, 0.04, abs(uv.y - 0.06 + (uv.x - 0.5) * (uv.x - 0.5) * 0.22));
    col += float3(0.72, 0.90, 0.95) * glint * 0.030;

    float snow = hs2(floor(fragCoord / 2.0) + floor(t * 40.0));
    col += float3(0.70, 0.88, 1.0) * snow * snow * 0.55 * u_glitch;

    col += u_cAccent * 0.015 * (0.4 + 0.6 * sin(t * PI * 0.25 + uv.x * 3.0));
    return half4(half3(clamp(col, 0.0, 1.0)), 1.0);
}
"""

private val CRT_PHOSPHORS: List<Color> = listOf(
    Color(0xFF39FF88),
    Color(0xFFFFB02E),
    Color(0xFF5CF2FF),
)

private val CRT_ROOM_TOP = Color(0xFF04060A)
private val CRT_ROOM_MID = Color(0xFF0A0F15)
private val CRT_ROOM_BOTTOM = Color(0xFF020406)

private data class CrtScreen(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val kind: Int,
    val seekOffset: Int,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
}

private fun crtMainScreen(w: Float, h: Float, wide: Boolean): CrtScreen {
    val mw = if (wide) minOf(w * 0.62f, h * 1.15f) else w * 0.86f
    val mh = mw * 0.60f
    val cx = w * 0.5f
    val cy = if (wide) h * 0.54f else h * 0.50f
    return CrtScreen(cx - mw / 2f, cy - mh / 2f, cx + mw / 2f, cy + mh / 2f, 0, 0)
}

private fun crtScreens(w: Float, h: Float, wide: Boolean): List<CrtScreen> =
    if (wide) {
        listOf(
            CrtScreen(0.012f * w, 0.10f * h, 0.17f * w, 0.40f * h, 1, -1),
            CrtScreen(0.012f * w, 0.55f * h, 0.17f * w, 0.85f * h, 5, 0),
            CrtScreen(0.83f * w, 0.10f * h, 0.988f * w, 0.40f * h, 2, 1),
            CrtScreen(0.83f * w, 0.55f * h, 0.988f * w, 0.85f * h, 4, 0),
            CrtScreen(0.30f * w, 0.012f * h, 0.44f * w, 0.115f * h, 3, 0),
            CrtScreen(0.56f * w, 0.012f * h, 0.70f * w, 0.115f * h, 6, 0),
        )
    } else {
        listOf(
            CrtScreen(0.04f * w, 0.075f * h, 0.43f * w, 0.225f * h, 1, -1),
            CrtScreen(0.57f * w, 0.065f * h, 0.965f * w, 0.215f * h, 2, 1),
            CrtScreen(0.02f * w, 0.245f * h, 0.30f * w, 0.375f * h, 5, 0),
            CrtScreen(0.70f * w, 0.235f * h, 0.98f * w, 0.365f * h, 3, 0),
            CrtScreen(0.03f * w, 0.655f * h, 0.35f * w, 0.79f * h, 4, 0),
            CrtScreen(0.65f * w, 0.66f * h, 0.97f * w, 0.795f * h, 6, 0),
        )
    }

private class CrtTextPack(
    val cur: TextLayoutResult?,
    val prev: TextLayoutResult?,
    val next: TextLayoutResult?,
    val title: TextLayoutResult?,
    val artist: TextLayoutResult?,
)

private fun crtMeasure(measurer: TextMeasurer, text: String, sp: Float, weight: FontWeight): TextLayoutResult =
    measurer.measure(
        text = AnnotatedString(text),
        style = TextStyle(
            fontSize = sp.sp,
            fontWeight = weight,
            fontFamily = FontFamily.Monospace,
            letterSpacing = 0.5.sp,
        ),
        softWrap = false,
        maxLines = 1,
    )

private fun crtFitLayout(
    measurer: TextMeasurer,
    text: String,
    maxWidth: Float,
    density: Float,
    startPx: Float,
    weight: FontWeight = FontWeight.Black,
): TextLayoutResult? {
    if (text.isBlank()) return null
    var px = startPx.coerceAtLeast(10f)
    var result = crtMeasure(measurer, text, px / density, weight)
    var guard = 0
    while (result.size.width > maxWidth && px > 8f && guard < 40) {
        px *= 0.90f
        result = crtMeasure(measurer, text, px / density, weight)
        guard++
    }
    return result
}

private fun crtHash01(seed: Int, salt: Int = 0): Float {
    val v = sin((seed * 131 + salt * 17 + 7) * 12.9898) * 43758.5453
    return (v - floor(v)).toFloat()
}

private fun crtBeatPulse(posMs: Long): Float {
    val sec = posMs / 1000.0
    val phase = ((sec * 122.0 / 60.0) % 1.0).toFloat()
    return exp(-phase * 5.0).toFloat()
}

// ---------------------------------------------------------------------------------------------
// Secondary monitors: previous line ghost, next line preview, spectrum bars, oscilloscope,
// snow test card, now-playing card.
// ---------------------------------------------------------------------------------------------
private fun DrawScope.crtDrawSecondary(
    s: CrtScreen,
    posMs: Long,
    phosphor: Color,
    accent: Color,
    energy: Float,
    beat: Float,
    pack: CrtTextPack,
) {
    val sw = s.width
    val sh = s.height
    if (sw <= 1f || sh <= 1f) return

    drawRoundRect(
        color = Color(0xFF13171C),
        topLeft = Offset(s.left, s.top),
        size = Size(sw, sh),
        cornerRadius = CornerRadius(sw * 0.045f),
    )
    val pad = sw * 0.038f
    val il = s.left + pad
    val it = s.top + pad
    val ir = s.right - pad
    val ib = s.bottom - pad
    drawRoundRect(
        color = Color(0xFF02060A),
        topLeft = Offset(il, it),
        size = Size(ir - il, ib - it),
        cornerRadius = CornerRadius(sw * 0.028f),
    )

    clipRect(il, it, ir, ib) {
        val iw = ir - il
        val ih = ib - it
        when (s.kind) {
            1 -> {
                val lay = pack.prev
                if (lay != null) {
                    val tx = il + (iw - lay.size.width) / 2f
                    val ty = it + (ih - lay.size.height) / 2f
                    drawText(lay, color = phosphor.copy(alpha = 0.20f), topLeft = Offset(tx + 2f, ty))
                    drawText(lay, color = phosphor.copy(alpha = 0.42f), topLeft = Offset(tx, ty))
                    drawText(lay, color = phosphor.copy(alpha = 0.22f), topLeft = Offset(tx, ty), drawStyle = Stroke(1.5f))
                }
            }
            2 -> {
                val lay = pack.next
                if (lay != null) {
                    val tx = il + (iw - lay.size.width) / 2f
                    val ty = it + (ih - lay.size.height) / 2f
                    drawText(lay, color = Color(0xFFBFE9FF).copy(alpha = 0.55f), topLeft = Offset(tx, ty))
                    drawText(lay, color = accent.copy(alpha = 0.25f), topLeft = Offset(tx, ty), drawStyle = Stroke(1.5f))
                }
            }
            3 -> {
                val n = 26
                val cell = iw / n
                val baseY = it + ih * 0.92f
                for (i in 0 until n) {
                    val wob = abs(sin(i * 0.73f + posMs * 0.0042f))
                    val v = (0.14f + 0.62f * wob * (0.55f + 0.45f * energy) + 0.30f * beat * abs(sin(i * 0.41f))).coerceIn(0f, 1f)
                    val bh = ih * 0.78f * v
                    drawRect(
                        color = phosphor.copy(alpha = 0.82f),
                        topLeft = Offset(il + i * cell + cell * 0.16f, baseY - bh),
                        size = Size(cell * 0.68f, bh),
                    )
                    drawRect(
                        color = Color.White.copy(alpha = 0.30f * v),
                        topLeft = Offset(il + i * cell + cell * 0.16f, baseY - bh),
                        size = Size(cell * 0.68f, bh * 0.12f),
                    )
                }
            }
            4 -> {
                val path = Path()
                val midY = it + ih * 0.5f
                val amp = ih * 0.20f * (0.45f + 0.55f * energy)
                val n = 64
                for (i in 0..n) {
                    val x = il + iw * i / n
                    val y = midY + sin(i * 0.34f + posMs * 0.006f) * amp * (0.5f + 0.5f * beat)
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(path, color = phosphor.copy(alpha = 0.9f), style = Stroke(width = 2.4f))
                drawLine(
                    color = phosphor.copy(alpha = 0.18f),
                    start = Offset(il, midY),
                    end = Offset(ir, midY),
                    strokeWidth = 1f,
                )
            }
            5 -> {
                val flick = (posMs / 80L).toInt()
                for (i in 0 until 80) {
                    val h1 = crtHash01(i, flick)
                    val h2 = crtHash01(i + 91, flick + 3)
                    val h3 = crtHash01(i + 173, flick + 7)
                    drawRect(
                        color = Color(0xFFCFE8FF).copy(alpha = 0.10f + 0.45f * h3),
                        topLeft = Offset(il + h1 * iw, it + h2 * ih),
                        size = Size(1.6f + 2.2f * h3, 1.6f + 2.2f * h3),
                    )
                }
                drawLine(
                    color = phosphor.copy(alpha = 0.25f),
                    start = Offset(il, it + ih * 0.5f),
                    end = Offset(ir, it + ih * 0.5f),
                    strokeWidth = 1.2f,
                )
            }
            else -> {
                val tl = pack.title
                val al = pack.artist
                if (tl != null) {
                    drawText(tl, color = phosphor.copy(alpha = 0.9f), topLeft = Offset(il + (iw - tl.size.width) / 2f, it + ih * 0.18f))
                }
                if (al != null) {
                    drawText(al, color = phosphor.copy(alpha = 0.55f), topLeft = Offset(il + (iw - al.size.width) / 2f, it + ih * 0.56f))
                }
                val blink = if ((posMs / 500L) % 2L == 0L) 1f else 0.25f
                drawCircle(color = Color(0xFFFF4040).copy(alpha = 0.8f * blink), radius = ih * 0.045f, center = Offset(il + iw * 0.09f, it + ih * 0.88f))
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// CRT_SIGNAL — 失真频道
// ---------------------------------------------------------------------------------------------
@Composable
fun CrtSignalStage(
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

    val shader = remember { runCatching { RuntimeShader(CRT_SIGNAL_AGSL) }.getOrNull() }
    val paint = remember { AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG) }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        val main = remember(w, h, isWide) { crtMainScreen(w, h, isWide) }
        val screens = remember(w, h, isWide) { crtScreens(w, h, isWide) }

        val pack = remember(idx, w, h, isWide, lines, trackTitle, trackArtist) {
            val cur = lines.getOrNull(idx)
            val prev = lines.getOrNull(idx - 1)
            val next = lines.getOrNull(idx + 1)
            val prevScreen = screens.firstOrNull { it.kind == 1 }
            val nextScreen = screens.firstOrNull { it.kind == 2 }
            val titleScreen = screens.firstOrNull { it.kind == 6 }
            CrtTextPack(
                cur = cur?.let { crtFitLayout(measurer, it.text, main.width * 0.84f, density, main.width * 0.20f) },
                prev = if (prevScreen != null) prev?.let { crtFitLayout(measurer, it.text, prevScreen.width * 0.84f, density, prevScreen.height * 0.42f) } else null,
                next = if (nextScreen != null) next?.let { crtFitLayout(measurer, it.text, nextScreen.width * 0.84f, density, nextScreen.height * 0.42f) } else null,
                title = if (titleScreen != null) crtFitLayout(measurer, trackTitle, titleScreen.width * 0.84f, density, titleScreen.height * 0.28f, FontWeight.Bold) else null,
                artist = if (titleScreen != null) crtFitLayout(measurer, trackArtist, titleScreen.width * 0.84f, density, titleScreen.height * 0.20f, FontWeight.Normal) else null,
            )
        }

        val screensState = rememberUpdatedState(screens)
        val idxState = rememberUpdatedState(idx)
        val seekState = rememberUpdatedState(onSeek)
        val lineCountState = rememberUpdatedState(lines.size)

        Canvas(
            Modifier.fillMaxSize().pointerInput(Unit) {
                detectTapGestures { p ->
                    val hit = screensState.value.firstOrNull {
                        p.x >= it.left && p.x <= it.right && p.y >= it.top && p.y <= it.bottom
                    }
                    val n = lineCountState.value
                    val target = if (hit != null) {
                        (idxState.value + hit.seekOffset).coerceIn(0, (n - 1).coerceAtLeast(0))
                    } else {
                        idxState.value
                    }
                    seekState.value(target)
                }
            }
        ) {
            tick
            val posMs = posProvider()
            val curLine = lines.getOrNull(idx)
            val lineProg = if (curLine != null) LyricStageMath.lineSpanProgress(curLine, posMs).coerceIn(0f, 1f) else 0f
            val energy = (0.30f + 0.70f * lineProg).coerceIn(0f, 1f)
            val beat = crtBeatPulse(posMs)
            val phosphor = CRT_PHOSPHORS[(idx).mod(CRT_PHOSPHORS.size)]
            val accent = cover.palette.accent
            val glitch = if (curLine != null) (1f - LyricEffectMath.enterProgress(curLine, posMs, 600L)).coerceIn(0f, 1f) else 0f

            // dark control room
            drawRect(
                brush = Brush.verticalGradient(listOf(CRT_ROOM_TOP, CRT_ROOM_MID, CRT_ROOM_BOTTOM), startY = 0f, endY = size.height),
                topLeft = Offset.Zero,
                size = size,
            )
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(phosphor.copy(alpha = 0.10f), Color.Transparent),
                    center = Offset(size.width / 2f, size.height * 0.50f),
                    radius = size.width * 0.72f,
                ),
                topLeft = Offset.Zero,
                size = size,
            )

            for (s0 in screens) {
                crtDrawSecondary(s0, posMs, phosphor, accent, energy, beat, pack)
            }

            // ---- main screen ----
            val ml = main.left
            val mt = main.top
            val mw = main.width
            val mh = main.height
            val bezel = mw * 0.030f
            drawRoundRect(
                color = Color(0xFF1A1E24),
                topLeft = Offset(ml - bezel, mt - bezel),
                size = Size(mw + bezel * 2f, mh + bezel * 2f),
                cornerRadius = CornerRadius(mw * 0.05f),
            )
            drawRoundRect(
                color = Color(0xFF090B0E),
                topLeft = Offset(ml - bezel, mt - bezel),
                size = Size(mw + bezel * 2f, mh + bezel * 2f),
                cornerRadius = CornerRadius(mw * 0.05f),
                style = Stroke(width = bezel * 0.22f),
            )

            var shaderOk = false
            if (shader != null) {
                shaderOk = runCatching {
                    shader.setFloatUniform("u_res", mw, mh)
                    shader.setFloatUniform("u_time", posMs / 1000f)
                    shader.setFloatUniform("u_bass", (0.25f + 0.55f * energy + 0.35f * beat).coerceIn(0f, 1f))
                    shader.setFloatUniform("u_mid", (0.20f + 0.40f * energy).coerceIn(0f, 1f))
                    shader.setFloatUniform("u_treble", (0.15f + 0.60f * beat + 0.25f * energy).coerceIn(0f, 1f))
                    shader.setFloatUniform("u_energy", energy)
                    shader.setFloatUniform("u_beat", beat)
                    shader.setFloatUniform("u_lineProg", lineProg)
                    shader.setFloatUniform("u_glitch", glitch)
                    shader.setFloatUniform("u_cPrimary", phosphor.red, phosphor.green, phosphor.blue)
                    shader.setFloatUniform("u_cSecondary", accent.red, accent.green, accent.blue)
                    shader.setFloatUniform("u_cAccent", cover.palette.primary.red, cover.palette.primary.green, cover.palette.primary.blue)
                    paint.shader = shader
                    clipRect(ml, mt, ml + mw, mt + mh) {
                        drawIntoCanvas { c -> c.nativeCanvas.drawRect(ml, mt, ml + mw, mt + mh, paint) }
                    }
                    true
                }.getOrDefault(false)
            }
            if (!shaderOk) {
                drawRect(
                    brush = Brush.verticalGradient(listOf(phosphor.copy(alpha = 0.16f), Color(0xFF020406))),
                    topLeft = Offset(ml, mt),
                    size = Size(mw, mh),
                )
            }

            // ---- phosphor lyric ----
            // 稳态：主屏当前句只画一份清晰字形主体（亮荧光绿/封面高亮）；
            // 撕裂与 RGB 分离只在换句后 0.45s 内（glitch 窗口）或偶发 <80ms 脉冲里出现。
            val lay = pack.cur
            if (lay != null && curLine != null) {
                val lw = lay.size.width.toFloat()
                val lh = lay.size.height.toFloat()
                val tx = ml + (mw - lw) / 2f
                val ty = mt + (mh - lh) / 2f
                val sweep = LyricStageMath.sweepOverallProgress(curLine, posMs).coerceIn(0f, 1f)
                // 换句后 450ms 的 glitch 窗（平方衰减）+ 偶发 80ms 脉冲（按时间片 hash）
                val sinceBegin = (posMs - curLine.beginMs).coerceAtLeast(0L).toFloat()
                val burst = (1f - (sinceBegin / 450f).coerceIn(0f, 1f)).let { it * it }
                val slot = (posMs / 1600L)
                val pulsePhase = (posMs % 1600L).toFloat() / 1600f
                val pulse = if (crtHash01(slot.toInt(), 7) > 0.72f && pulsePhase < 0.05f) 1f - pulsePhase / 0.05f else 0f
                val g = maxOf(burst, pulse * 0.7f)

                // 未唱部分：亮绿 65%（可读，不再叠双影）
                drawText(lay, color = phosphor.copy(alpha = 0.65f), topLeft = Offset(tx, ty), alpha = 0.65f)

                // 已唱部分：clip 到 sweep 区间，只画一层极亮绿白字芯 + 同色外发光（低透明度 Stroke，不填字腔）
                clipRect(tx - 6f, ty - 10f, tx + lw * sweep, ty + lh + 10f) {
                    drawText(lay, color = phosphor.copy(alpha = 0.22f), topLeft = Offset(tx, ty), drawStyle = Stroke(width = lh * 0.20f))
                    drawText(lay, color = phosphor.copy(alpha = 0.40f), topLeft = Offset(tx, ty), drawStyle = Stroke(width = lh * 0.08f))
                    drawText(lay, color = phosphor, topLeft = Offset(tx, ty))
                    drawText(lay, color = Color(0xFFF0FFF4).copy(alpha = 0.88f), topLeft = Offset(tx, ty))
                }

                // 短暂 glitch 重影（只在 g>0.05 时）：RGB 分离偏移
                if (g > 0.05f) {
                    val d = 2f + 14f * g
                    drawText(lay, color = Color(0xFFFF335C).copy(alpha = 0.45f * g), topLeft = Offset(tx - d, ty))
                    drawText(lay, color = Color(0xFF3DF2FF).copy(alpha = 0.45f * g), topLeft = Offset(tx + d, ty))
                }

                // scanning beam at the sweep edge
                if (sweep < 0.995f) {
                    val xx = tx + lw * sweep
                    drawRect(color = phosphor.copy(alpha = 0.22f), topLeft = Offset(xx - 9f, ty - 4f), size = Size(18f, lh + 8f))
                    drawRect(color = Color.White.copy(alpha = 0.85f), topLeft = Offset(xx - 1.5f, ty - 4f), size = Size(3f, lh + 8f))
                }
            }
        }
    }
}
