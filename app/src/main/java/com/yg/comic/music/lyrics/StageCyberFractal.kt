// Adapted from audio-shader-studio (MIT) by Daniel Sandner —
//   shaders/3d/fractal-cyberspace-v2.glsl  (Menger sponge raymarch loop / folding)
//   shaders/geometric-patterns/synthwave-grid.glsl (neon grid palette)
//   shaders/3d/spectral-orb.glsl (fresnel corona & beat rays)
// NEON_FRACTAL / CyberFractalStage — 霓虹分形光城 / 赛博超空间隧道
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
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
import kotlin.math.sqrt

// ---------------------------------------------------------------------------------------------
// AGSL — Menger sponge fractal tunnel, raymarched, neon glow accumulation, lyric-band dimmer.
// ---------------------------------------------------------------------------------------------
private const val CYBER_FRACTAL_AGSL: String = """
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

float sdBox(float3 p, float3 b) {
    float3 q = abs(p) - b;
    return length(max(q, float3(0.0, 0.0, 0.0))) + min(max(q.x, max(q.y, q.z)), 0.0);
}

float sdMenger(float3 p) {
    float d = sdBox(p, float3(1.0, 1.0, 1.0));
    float s = 1.0;
    for (int i = 0; i < 4; i++) {
        float3 a = mod(p * s, 2.0) - 1.0;
        s *= 3.0;
        float3 r = abs(1.0 - 3.0 * abs(a));
        float da = max(r.x, r.y);
        float db = max(r.y, r.z);
        float dc = max(r.z, r.x);
        float c = (min(da, min(db, dc)) - 1.0) / s;
        d = max(d, c);
    }
    return d;
}

float mapDist(float3 p) {
    float3 q = p;
    q.z = mod(q.z + u_time * 2.4 + u_glitch * 0.7, 4.0) - 2.0;
    float d = sdMenger(q);
    return d * 0.72;
}

half4 main(float2 fragCoord) {
    float2 res = u_res;
    float2 uv = (fragCoord - 0.5 * res) / res.y;
    float t = u_time;
    float zoom = 1.0 + 0.30 * u_glitch;
    float3 rd = normalize(float3(uv * (1.45 / zoom), 1.0));
    float3 ro = float3(0.0, 0.0, 0.0);

    float tt = 0.0;
    float glow = 0.0;
    float hit = 0.0;
    for (int i = 0; i < 48; i++) {
        float3 p = ro + rd * tt;
        float d = mapDist(p);
        glow += exp(-d * 16.0) * 0.020;
        if (d < 0.0012) { hit = 1.0; break; }
        tt += max(d, 0.012);
        if (tt > 26.0) break;
    }

    float3 cA = u_cPrimary;
    float3 cB = u_cSecondary;
    float3 cC = u_cAccent;
    float hueMix = 0.5 + 0.5 * sin(t * 0.35 + tt * 0.18);
    float3 gcol = mix(cA, cB, hueMix);

    float3 col = float3(0.0);
    col += gcol * glow * (0.55 + 1.3 * u_energy);
    col += cC * glow * glow * (0.35 + 1.4 * u_beat);
    if (hit > 0.5) {
        col += gcol * 0.16;
    }

    float core = exp(-length(uv) * 5.5);
    col += cB * core * (0.10 + 0.18 * u_energy);

    float ring = 1.0 - smoothstep(0.0, 0.05, abs(length(uv) - (0.25 + 0.45 * fract(t * 0.37))));
    col += cC * ring * u_beat * 0.10;

    col *= 1.0 + 0.06 * u_treble * sin(fragCoord.y * 1.7 + t * 30.0);

    float2 q = float2(uv.x * 1.05, uv.y * 3.1);
    float dim = exp(-dot(q, q) * 2.6);
    col *= 1.0 - 0.55 * dim;

    col *= 0.90 + 0.10 * sin(fragCoord.y * 2.2 + t * 2.0);

    return half4(half3(clamp(col, 0.0, 1.0)), 1.0);
}
"""

private fun cyHash01(seed: Int): Float {
    val v = sin((seed * 131 + 7) * 12.9898) * 43758.5453
    return (v - floor(v)).toFloat()
}

private fun cyBeatPulse(posMs: Long): Float {
    val sec = posMs / 1000.0
    val phase = ((sec * 122.0 / 60.0) % 1.0).toFloat()
    return exp(-phase * 5.0).toFloat()
}

private fun cyEaseOutBack(t: Float): Float {
    val c1 = 1.70158f
    val c3 = c1 + 1f
    val p = t - 1f
    return 1f + c3 * p * p * p + c1 * p * p
}

private class CyWord(
    val text: String,
    val layout: TextLayoutResult,
    val left: Float,
    val top: Float,
    val startMs: Long,
    val durMs: Long,
)

private class CyBlock(
    val words: List<CyWord>,
    val width: Float,
    val height: Float,
)

private fun cyMeasure(measurer: TextMeasurer, text: String, sp: Float, weight: FontWeight): TextLayoutResult =
    measurer.measure(
        text = AnnotatedString(text),
        style = TextStyle(
            fontSize = sp.sp,
            fontWeight = weight,
            fontFamily = FontFamily.SansSerif,
            letterSpacing = 0.5.sp,
        ),
        softWrap = false,
        maxLines = 1,
    )

private fun cyFitLayout(
    measurer: TextMeasurer,
    text: String,
    maxWidth: Float,
    density: Float,
    startPx: Float,
): TextLayoutResult? {
    if (text.isBlank()) return null
    var px = startPx.coerceAtLeast(12f)
    var lay = cyMeasure(measurer, text, px / density, FontWeight.SemiBold)
    var guard = 0
    while (lay.size.width > maxWidth && px > 10f && guard < 30) {
        px *= 0.90f
        lay = cyMeasure(measurer, text, px / density, FontWeight.SemiBold)
        guard++
    }
    return lay
}

/**
 * Word-level layout for the neon tube lyric. Measures each word, shrinks the font until the
 * single line fits, then greedily wraps into rows when even the minimum size is too wide.
 */
private fun cyBuildBlock(
    measurer: TextMeasurer,
    line: LyricLine,
    maxWidth: Float,
    basePx: Float,
    density: Float,
): CyBlock? {
    if (line.text.isBlank()) return null
    val segs = LyricStageMath.wordSegments(line).ifEmpty {
        listOf(
            LyricStageMath.WordSegment(
                text = line.text,
                startChar = 0,
                endChar = line.text.length,
                startMs = line.beginMs,
                durMs = (line.endMs - line.beginMs).coerceAtLeast(1L),
            )
        )
    }
    val items = segs.filter { it.text.isNotBlank() }
    if (items.isEmpty()) return null

    var px = basePx.coerceAtLeast(14f)
    var layouts: List<TextLayoutResult> = emptyList()
    var gap = px * 0.045f
    var guard = 0
    while (true) {
        gap = px * 0.045f
        layouts = items.map { s -> cyMeasure(measurer, s.text, px / density, FontWeight.Black) }
        var total = 0f
        for (l in layouts) total += l.size.width
        total += gap * (items.size - 1).coerceAtLeast(0)
        if (total <= maxWidth || px <= 14f || guard > 30) break
        px *= 0.90f
        guard++
    }

    // greedy row wrap in case the line is still too wide at the minimum size
    val rows = ArrayList<ArrayList<Int>>()
    var row = ArrayList<Int>()
    var rowW = 0f
    for (i in items.indices) {
        val wv = layouts[i].size.width + (if (row.isEmpty()) 0f else gap)
        if (row.isNotEmpty() && rowW + wv > maxWidth) {
            rows.add(row)
            row = ArrayList()
            rowW = 0f
        }
        row.add(i)
        rowW += wv
    }
    if (row.isNotEmpty()) rows.add(row)

    var blockW = 0f
    for (r in rows) {
        var rw = 0f
        for (i in r) rw += layouts[i].size.width + gap
        rw -= gap
        if (rw > blockW) blockW = rw
    }

    val out = ArrayList<CyWord>()
    var y = 0f
    for (r in rows) {
        var rw = 0f
        for (i in r) rw += layouts[i].size.width + gap
        rw -= gap
        var rh = 0f
        for (i in r) rh = maxOf(rh, layouts[i].size.height.toFloat())
        var x = (blockW - rw) / 2f
        for (i in r) {
            out.add(
                CyWord(
                    text = items[i].text,
                    layout = layouts[i],
                    left = x,
                    top = y + (rh - layouts[i].size.height) / 2f,
                    startMs = items[i].startMs,
                    durMs = items[i].durMs,
                )
            )
            x += layouts[i].size.width + gap
        }
        y += rh + px * 0.20f
    }
    return CyBlock(out, blockW, y)
}

private class CyPlan(
    val block: CyBlock?,
    val prev: TextLayoutResult?,
    val next: TextLayoutResult?,
    val nextTop: Float,
    val nextBottom: Float,
)

private class CyStreak(
    val angle: Float,
    val phase: Float,
    val speed: Float,
    val len: Float,
    val tint: Int,
)

// ---------------------------------------------------------------------------------------------
// CyberFractalStage — 霓虹分形光城 / NEON_FRACTAL
// ---------------------------------------------------------------------------------------------
@Composable
fun CyberFractalStage(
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

    val shader = remember { runCatching { RuntimeShader(CYBER_FRACTAL_AGSL) }.getOrNull() }
    val paint = remember { AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG) }
    val streaks = remember {
        List(72) { i ->
            CyStreak(
                angle = cyHash01(i * 3 + 1) * 6.2831853f,
                phase = cyHash01(i * 5 + 2),
                speed = 0.25f + 0.55f * cyHash01(i * 7 + 3),
                len = 0.06f + 0.18f * cyHash01(i * 11 + 4),
                tint = i % 3,
            )
        }
    }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        val maxW = if (isWide) w * 0.62f else w * 0.86f
        val basePx = if (isWide) h * 0.175f else w * 0.155f

        val plan = remember(idx, w, h, isWide, lines) {
            val cur = lines.getOrNull(idx)
            val block = if (cur != null) cyBuildBlock(measurer, cur, maxW, basePx, density) else null
            val prevText = lines.getOrNull(idx - 1)?.text
            val nextText = lines.getOrNull(idx + 1)?.text
            val prevLay = if (prevText != null) cyFitLayout(measurer, prevText, maxW * 0.78f, density, basePx * 0.40f) else null
            val nextLay = if (nextText != null) cyFitLayout(measurer, nextText, maxW * 0.78f, density, basePx * 0.40f) else null
            val bh = block?.height ?: 0f
            val cy = h * 0.46f
            val nt = cy + bh / 2f + h * 0.035f
            CyPlan(block, prevLay, nextLay, nt, nt + (nextLay?.size?.height ?: 0).toFloat())
        }

        val planState = rememberUpdatedState(plan)
        val idxState = rememberUpdatedState(idx)
        val seekState = rememberUpdatedState(onSeek)
        val lineCountState = rememberUpdatedState(lines.size)

        Canvas(
            Modifier.fillMaxSize().pointerInput(Unit) {
                detectTapGestures { p ->
                    val pl = planState.value
                    val n = lineCountState.value
                    if (pl != null && p.y >= pl.nextTop && p.y <= pl.nextBottom) {
                        seekState.value((idxState.value + 1).coerceAtMost((n - 1).coerceAtLeast(0)))
                    } else {
                        seekState.value(idxState.value)
                    }
                }
            }
        ) {
            tick
            val posMs = posProvider()
            val t = posMs / 1000f
            val curLine = lines.getOrNull(idx)
            val lineProg = if (curLine != null) LyricStageMath.lineSpanProgress(curLine, posMs).coerceIn(0f, 1f) else 0f
            val energy = (0.30f + 0.70f * lineProg).coerceIn(0f, 1f)
            val beat = cyBeatPulse(posMs)
            val glitch = if (curLine != null) (1f - LyricEffectMath.enterProgress(curLine, posMs, 550L)).coerceIn(0f, 1f) else 0f

            var ok = false
            if (shader != null) {
                ok = runCatching {
                    shader.setFloatUniform("u_res", size.width, size.height)
                    shader.setFloatUniform("u_time", t)
                    shader.setFloatUniform("u_bass", (0.25f + 0.55f * energy + 0.35f * beat).coerceIn(0f, 1f))
                    shader.setFloatUniform("u_mid", (0.20f + 0.40f * energy).coerceIn(0f, 1f))
                    shader.setFloatUniform("u_treble", (0.15f + 0.60f * beat + 0.25f * energy).coerceIn(0f, 1f))
                    shader.setFloatUniform("u_energy", energy)
                    shader.setFloatUniform("u_beat", beat)
                    shader.setFloatUniform("u_lineProg", lineProg)
                    shader.setFloatUniform("u_glitch", glitch)
                    shader.setFloatUniform("u_cPrimary", cover.palette.primary.red, cover.palette.primary.green, cover.palette.primary.blue)
                    shader.setFloatUniform("u_cSecondary", cover.palette.secondary.red, cover.palette.secondary.green, cover.palette.secondary.blue)
                    shader.setFloatUniform("u_cAccent", cover.palette.accent.red, cover.palette.accent.green, cover.palette.accent.blue)
                    paint.shader = shader
                    drawIntoCanvas { c -> c.nativeCanvas.drawRect(0f, 0f, size.width, size.height, paint) }
                    true
                }.getOrDefault(false)
            }
            if (!ok) {
                drawRect(
                    brush = Brush.verticalGradient(listOf(Color(0xFF08031C), Color(0xFF140636), Color(0xFF02020C))),
                    topLeft = Offset.Zero,
                    size = size,
                )
            }

            // speed streaks (tunnel parallax)
            val cx = size.width / 2f
            val cy = size.height * 0.46f
            val maxR = sqrt(size.width * size.width + size.height * size.height) * 0.52f
            val neonA = cover.palette.primary
            val neonB = cover.palette.secondary
            val neonC = cover.palette.accent
            for (st in streaks) {
                val p = (((st.phase + t * st.speed) % 1f) + 1f) % 1f
                val r = p * p * maxR
                val dx = cos(st.angle)
                val dy = sin(st.angle)
                val x0 = cx + dx * r
                val y0 = cy + dy * r
                val x1 = cx + dx * (r + st.len * maxR * (0.35f + 0.8f * p))
                val y1 = cy + dy * (r + st.len * maxR * (0.35f + 0.8f * p))
                val scol = when (st.tint) {
                    0 -> neonA
                    1 -> neonB
                    else -> neonC
                }
                drawLine(
                    color = scol.copy(alpha = (1f - p) * 0.50f),
                    start = Offset(x0, y0),
                    end = Offset(x1, y1),
                    strokeWidth = 1.2f + 2.4f * p,
                    cap = StrokeCap.Round,
                )
            }

            // distant neighbours along the tunnel: prev above, next below
            val pl = plan
            val bh = pl?.block?.height ?: 0f
            val topY = cy - bh / 2f
            val prevLay = pl?.prev
            if (prevLay != null) {
                val pxx = (w - prevLay.size.width) / 2f
                val pyy = topY - prevLay.size.height - h * 0.02f
                drawText(prevLay, color = Color(0xFF8E7BFF).copy(alpha = 0.34f), topLeft = Offset(pxx, pyy), drawStyle = Stroke(width = prevLay.size.height * 0.045f))
                drawText(prevLay, color = Color(0xFFB7A8FF).copy(alpha = 0.42f), topLeft = Offset(pxx, pyy))
            }
            val nextLay = pl?.next
            if (nextLay != null) {
                val pxx = (w - nextLay.size.width) / 2f
                val pyy = pl.nextTop
                drawText(nextLay, color = Color(0xFF79E6FF).copy(alpha = 0.34f), topLeft = Offset(pxx, pyy), drawStyle = Stroke(width = nextLay.size.height * 0.045f))
                drawText(nextLay, color = Color(0xFFA8F0FF).copy(alpha = 0.48f), topLeft = Offset(pxx, pyy))
            }

            // current lyric — crisp filled core + soft neon glow behind it.
            // 稳态：只画一份 100% 不透明字芯（FILL），外圈用低透明度 FILL 光晕；
            // 横向撕裂 / RGB 重影只在换句后前 0.4s 或节拍重击瞬间短暂出现。
            val block = pl?.block
            if (block != null && curLine != null) {
                val blockLeft = (w - block.width) / 2f
                val blockTop = topY
                // 换句后的短暂 glitch 窗口（0 → 1），迅速衰减
                val burst = if (curLine != null) {
                    val sinceBegin = (posMs - curLine.beginMs).coerceAtLeast(0L).toFloat()
                    (1f - (sinceBegin / 400f).coerceIn(0f, 1f)).let { it * it }
                } else 0f
                // 节拍重击瞬间（偶发短促信号脉冲，<80ms）
                val beatPulse = if (beat > 0.86f) ((beat - 0.86f) / 0.14f).coerceIn(0f, 1f) else 0f
                for (wd in block.words) {
                    val wp = LyricEffectMath.wordProgress(LyricWord(wd.startMs, wd.durMs, wd.text), posMs).coerceIn(0f, 1f)
                    val tx = blockLeft + wd.left
                    val ty = blockTop + wd.top
                    val hh = wd.layout.size.height.toFloat()
                    if (wp <= 0.001f) {
                        // 未唱：暗紫霓虹描边 + 半透字芯（可读）
                        drawText(wd.layout, color = Color(0xFFFF5CD0).copy(alpha = 0.16f), topLeft = Offset(tx, ty), drawStyle = Stroke(width = hh * 0.10f))
                        drawText(wd.layout, color = Color(0xFF9D8CFF).copy(alpha = 0.80f), topLeft = Offset(tx, ty), drawStyle = Stroke(width = hh * 0.030f))
                        drawText(wd.layout, color = Color(0xFF3A2F70).copy(alpha = 0.85f), topLeft = Offset(tx, ty))
                    } else {
                        val sc = 1f + 0.10f * cyEaseOutBack(wp) * (1f - wp)
                        val pcx = tx + wd.layout.size.width / 2f
                        val pcy = ty + hh / 2f
                        scale(sc, sc, pivot = Offset(pcx, pcy)) {
                            // 外圈霓虹辉光：只在字芯之前画，低透明度宽描边 —— 不填字腔
                            drawText(wd.layout, color = neonB.copy(alpha = 0.20f), topLeft = Offset(tx, ty), drawStyle = Stroke(width = hh * 0.30f))
                            drawText(wd.layout, color = neonC.copy(alpha = 0.26f), topLeft = Offset(tx, ty), drawStyle = Stroke(width = hh * 0.14f))
                            drawText(wd.layout, color = neonB.copy(alpha = 0.42f), topLeft = Offset(tx, ty), drawStyle = Stroke(width = hh * 0.055f))

                            // 短暂 glitch 重影（换句 / 节拍重击）
                            val g = maxOf(burst, beatPulse * 0.6f)
                            if (g > 0.05f) {
                                val sd = 2f + 10f * g
                                drawText(wd.layout, color = Color(0xFFFF2E63).copy(alpha = 0.45f * g), topLeft = Offset(tx - sd, ty))
                                drawText(wd.layout, color = Color(0xFF2EF2FF).copy(alpha = 0.45f * g), topLeft = Offset(tx + sd, ty))
                            }

                            // 字芯：单份 100% 不透明 FILL —— 清晰锐利
                            drawText(wd.layout, color = Color(0xFFEAFEFF), topLeft = Offset(tx, ty))
                            // 微弱内亮（同位置同色，不偏移，不加宽）
                            drawText(wd.layout, color = Color.White.copy(alpha = 0.35f), topLeft = Offset(tx, ty))
                        }
                    }
                }
            }
        }
    }
}
