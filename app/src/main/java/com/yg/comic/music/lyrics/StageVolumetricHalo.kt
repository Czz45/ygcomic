// Ported/adapted from Zilux2 (AGPL-3.0)
// Original: web/src/ui/lumiere-folia/components/visualizer/lumiere/light/lightFieldShader.ts
//           (beamMask / fog / glare / caustic / wave / spectrum),
//           light/rig.ts (BeamSpec beam geometry), rigs/stage.ts (追光族)
// Also adapted from "audio-shader-studio" (MIT) — shaders/3d/plasmacloud-1-v2.glsl (3D fBm 光线步进),
// shaders/3d/spectral-orb.glsl (菲涅尔发光体).
//
// 372 A 组 · 丁达尔圣光 (VOLUMETRIC_HALO)
// - AGSL RuntimeShader 背景：深邃雾海圣堂 + 顶部 5–7 道真体积丁达尔光束（解析 beamMask 公式直译）
//   + 多 octave 流动体积雾 + bokeh 微尘 + 底部焦散波光 + 光源 bloom 眩光
// - 当前句正后方「文字光盾/背光环」随 energy 变亮、光束向歌词聚拢；换句瞬间环形冲击波涟漪
// - 歌词：巨大居中 Bold/Heavy，逐词「圣光充能」扫白（drawText 两次 + clipRect 裁切）
//   + 换句光尘上浮显影 + 极简曲名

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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

private const val VH_AGSL = """
uniform float2 u_res;
uniform float u_time;
uniform float u_bass;
uniform float u_mid;
uniform float u_treble;
uniform float u_energy;
uniform float u_beat;
uniform float u_lineProg;
uniform float u_beatPhase;
uniform float u_shieldAmt;
uniform float u_shock;
uniform float3 u_cPrimary;
uniform float3 u_cSecondary;
uniform float3 u_cAccent;

const float PI = 3.14159265;

float vhHash11(float x) {
    float p = fract(x * 0.1031);
    p *= p + 33.33;
    p *= p + p;
    return fract(p);
}

float vhHash12(float2 p) {
    float3 p3 = fract(float3(p.x, p.y, p.x) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

float vhNoise1(float x) {
    float i = floor(x);
    float f = x - i;
    float u = f * f * (3.0 - 2.0 * f);
    return mix(vhHash11(i), vhHash11(i + 1.0), u);
}

float vhNoise2(float2 p) {
    float2 i = floor(p);
    float2 f = p - i;
    float2 u = f * f * (3.0 - 2.0 * f);
    float a = vhHash12(i);
    float b = vhHash12(i + float2(1.0, 0.0));
    float c = vhHash12(i + float2(0.0, 1.0));
    float d = vhHash12(i + float2(1.0, 1.0));
    return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
}

float vhFbm(float2 p) {
    float sum = 0.0;
    float amp = 0.5;
    float norm = 0.0;
    for (int i = 0; i < 4; i++) {
        sum += amp * vhNoise2(p);
        norm += amp;
        p = float2(0.8 * p.x - 0.6 * p.y, 0.6 * p.x + 0.8 * p.y) * 2.03 + float2(17.1, 9.2);
        amp *= 0.5;
    }
    return sum / max(norm, 0.0001);
}

// 流动体积雾（lightFieldShader fog()）：域扭曲 + 对比拉伸
float vhFog(float2 p, float t) {
    float2 drift = float2(0.01, -0.015) * t;
    float2 flowA = float2(0.0, t * 0.07);
    float2 flowB = float2(t * 0.05, 0.0);
    float2 q = (p - drift) * 2.4;
    float2 w = float2(vhFbm(q + flowA), vhFbm(q + float2(5.2, 1.3) - flowB));
    float n = vhFbm(q + 1.1 * (w - 0.5) * 2.0);
    return smoothstep(0.28, 0.82, n);
}

// 窗影光条（lightFieldShader band()）
float vhBand(float x, float duty) {
    float f = fract(x);
    return min(1.0, 1.0 - smoothstep(duty - 0.06, duty + 0.06, f) + smoothstep(0.94, 1.0, f));
}

// 体积光束核心（lightFieldShader beamMask()，标量化：ox,oy,dx,dy,halfW,tanSpread,softness,length,streakAmt,streakFreq,streakPhase,intensity）
// 返回 (强度, 截面横向位置 -1..1)
float2 vhBeam(float2 p, float2 o, float2 dir, float halfW, float tanSpread, float softness,
              float beamLen, float streakAmt, float streakFreq, float streakPhase, float intensity) {
    float2 d = p - o;
    float along = dot(d, dir);
    if (along <= 0.0) return float2(0.0);
    float signedPerp = d.x * -dir.y + d.y * dir.x;
    float hw = abs(halfW + along * tanSpread) + 0.0001;
    float s = abs(signedPerp) / hw;
    float edge = 1.0 - smoothstep(1.0 - max(softness, 0.02), 1.0, s);
    if (edge <= 0.0) return float2(0.0);
    float signedS = s * sign(signedPerp);
    float streak = 1.0 - streakAmt + streakAmt * vhNoise1(signedS * streakFreq + streakPhase);
    float falloff = exp(-along / max(beamLen, 0.001));
    float start = smoothstep(0.0, abs(halfW) * 2.0 + 0.01, along);
    return float2(edge * streak * falloff * start * intensity, signedS);
}

// 焦散（lightFieldShader causticField()）
float vhCaustic(float2 p, float t) {
    float2 q = p * 8.0 - 250.0;
    float2 i = q;
    float c = 1.0;
    float inten = 0.005;
    for (int n = 0; n < 4; n++) {
        float tt = t * (1.0 - (3.5 / float(n + 1)));
        i = q + float2(cos(tt - i.x) + sin(tt + i.y), sin(tt - i.y) + cos(tt + i.x));
        c += 1.0 / length(float2(q.x / (sin(i.x + tt) / inten), q.y / (cos(i.y + tt) / inten)));
    }
    c /= 4.0;
    c = 1.17 - pow(c, 1.4);
    return clamp(pow(abs(c), 8.0), 0.0, 3.0);
}

half4 main(float2 fragCoord) {
    float2 res = u_res;
    float H = res.y;
    float asp = res.x / res.y;
    float t = u_time;
    // 归一化坐标：x 以 H 为单位量（apex 在 0.5*asp），y 0..1.6
    float2 p = float2(fragCoord.x / H, fragCoord.y / H);

    // ===== 深暗底色：近黑深蓝 #070A14，四角压暗 =====
    float3 col = float3(0.018, 0.026, 0.055);
    float vg = length(float2((p.x - asp * 0.5) / asp, p.y - 0.52));
    col *= 0.20 + 0.80 * smoothstep(1.05, 0.18, vg);

    // ===== 顶部光源点（随时间轻微摇摆）=====
    float2 apex = float2(asp * 0.5 + 0.035 * sin(t * 0.23), -0.08);

    // ===== 6~8 道扇形发散暖金体积光束 =====
    float3 light = float3(0.0);
    float beamSum = 0.0;
    for (int i = 0; i < 7; i++) {
        float fi = float(i);
        // 角度从 apex 向下呈扇形散开（-0.62 .. +0.62 弧度）
        float ang = -0.62 + 1.24 * (fi + 0.5) / 7.0 + 0.03 * sin(t * 0.31 + fi * 2.3);
        float2 dir = float2(sin(ang), cos(ang));
        float2 d = p - apex;
        float along = dot(d, dir);
        if (along <= 0.0) continue;
        float perp = abs(d.x * dir.y - d.y * dir.x);
        // 光束随距离变宽（扇形发散）—— 收窄 + 锐边，让光束之间出现明显暗缝
        float hw = 0.026 + along * 0.115;
        float s = perp / hw;
        float edge = 1.0 - smoothstep(0.42, 0.92, s);
        // 核心亮、边缘暗（更陡）
        float core = exp(-s * s * 5.2);
        // 体积：沿距离指数衰减；噪声流动让光束「通透有尘埃」
        float n = 0.55 + 0.45 * (0.5 + 0.5 * sin(dot(d, dir) * 22.0 - t * 1.6 + fi * 3.1)
                                 + 0.5 * sin(d.x * 19.0 + t * 1.1 + fi));
        float fall = exp(-along * 0.80) * smoothstep(0.0, 0.10, along);
        float inten = (1.05 + 0.50 * u_energy) * (0.82 + 0.18 * sin(t * 0.5 + fi * 1.7));
        float b = edge * core * n * fall * inten;
        beamSum += b;
        // 颜色：核心亮金 #FFD98A → 边缘暖橙（更透亮，不要土黄灰）
        float3 bcol = mix(float3(1.00, 0.62, 0.20), float3(1.00, 0.88, 0.55), clamp(core * 1.7, 0.0, 1.0));
        bcol = mix(bcol, u_cAccent, 0.14);
        light += bcol * b;
    }
    light *= 1.0 + 0.28 * u_bass;

    // ===== 底部淡金雾 + 金色微尘 bokeh（雾权重降下来，别糊成一片）=====
    float floorFog = exp(-abs(p.y - 1.02) * 3.4) * 0.13;
    float nf = 0.55 + 0.45 * vhNoise2(float2(p.x * 3.2, p.y * 5.0 - t * 0.35));
    light += float3(0.95, 0.70, 0.32) * floorFog * nf * (0.6 + 0.4 * u_energy);
    // 极淡环境雾（原权重 ~0.45 降到很低），避免整屏米色雾
    float amb = vhFog(p * float2(1.0, 1.0) + float2(0.0, 0.3), t);
    light += float3(0.55, 0.42, 0.20) * amb * 0.045 * (0.5 + 0.5 * u_energy);
    for (int k = 0; k < 14; k++) {
        float fk = float(k);
        float2 cp = float2(vhHash11(fk * 7.31 + 2.0) * asp, fract(vhHash11(fk * 3.17 + 5.0) + t * 0.005) * 1.35 + 0.15);
        float2 dd = p - cp;
        float rr = 0.006 + 0.010 * vhHash11(fk * 11.3);
        float glowDot = exp(-length(dd) / rr);
        light += float3(1.0, 0.82, 0.42) * glowDot * 0.16 * (0.5 + 0.5 * sin(t * 1.1 + fk * 2.0));
    }

    // ===== 歌词正后方的柔金 corona 光晕 + 冲击波环 =====
    float2 sh = float2(asp * 0.5, 0.52);
    float2 sd = p - sh;
    float sr = length(sd * float2(1.0, 1.55));
    float corona = exp(-sr * 6.5) * (0.14 + 0.28 * u_shieldAmt);
    light += float3(1.0, 0.84, 0.46) * corona * 0.9;
    light += u_cSecondary * exp(-sr * 2.6) * 0.06 * (0.4 + 0.6 * u_energy);
    if (u_shock > 0.001) {
        float ringR = (1.0 - u_shock) * 0.44;
        float ring = exp(-abs(sr - ringR) * 44.0) * u_shock;
        light += (float3(1.0, 0.86, 0.55) + u_cAccent * 0.7) * ring * 1.1;
    }

    // ===== 顶部光源 bloom =====
    float2 gp = p - apex;
    float gd = length(gp);
    light += float3(1.0, 0.88, 0.55) * exp(-gd * 4.2) * 0.55 * (0.5 + 0.5 * u_energy);

    col += light;

    // 色调映射：保持高对比（黑的地方黑得下去）
    float peak = max(max(col.r, col.g), col.b);
    float mapped = 1.0 - exp(-peak * 1.35);
    float3 c = peak > 0.00001 ? col / peak * mapped : float3(0.0);
    c = mix(c, float3(mapped), 0.25 * mapped * mapped * mapped);
    c += (vhHash12(fragCoord) - 0.5) / 255.0;
    c = clamp(c, 0.0, 1.0);

    return half4(half3(c), 1.0);
}
"""

/** 纯函数：合成能量（无真实音频）——逐词进度 + 节拍相位。 */
private fun vhEnergy(line: LyricLine?, posMs: Long): Float {
    val period = (60000f / 124f).toLong().coerceAtLeast(200L)
    val phase = ((posMs % period).toFloat() / period.toFloat()).coerceIn(0f, 1f)
    val beatPulse = exp((-phase * 5.5f).toDouble()).toFloat()
    val lp = if (line == null) 0f else LyricEffectMath.lineProgress(line, posMs)
    return (0.5f + 0.35f * lp + 0.35f * beatPulse).coerceIn(0f, 1.3f)
}

/** 换句冲击波：line 开始后 0→1 秒内衰减回 0。 */
private fun vhShock(posMs: Long, beginMs: Long): Float {
    val d = (posMs - beginMs).toFloat()
    if (d < 0f || d > 900f) return 0f
    val p = d / 900f
    return (1f - p) * (1f - p)
}

/**
 * 丁达尔圣光 —— 体积光束 + 流动烟雾 + 文字光盾 + 歌词逐词扫白充能。
 */
@Composable
fun VolumetricHaloStage(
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
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(playing) {
        if (playing) {
            while (true) withFrameNanos { tick = it }
        }
    }
    val curIdxState = rememberUpdatedState(idx)
    val onSeekState = rememberUpdatedState(onSeek)

    BoxWithConstraints(
        modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { onSeekState.value(curIdxState.value) } }
    ) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()

        val curText = lines.getOrNull(idx)?.text ?: ""
        // 字号按宽度自适应撑满：初测 52sp，宽了就步进缩，直到 fits maxW（0.88w）
        val layout: TextLayoutResult? = remember(idx, w, h) {
            if (curText.isBlank()) null
            else runCatching { vhMeasure(measurer, curText, w, h) }.getOrNull()
        }

        val shader = remember { runCatching { RuntimeShader(VH_AGSL) }.getOrNull() }
        val paint = remember { AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG) }

        val pal = cover.palette
        Canvas(Modifier.fillMaxSize()) {
            tick
            val posMs = posProvider()
            val timeSec = (posMs / 1000L).toFloat()

            val line = lines.getOrNull(idx)
            val lineLp = if (line == null) 0f else LyricEffectMath.lineProgress(line, posMs)
            val energy = vhEnergy(line, posMs).coerceIn(0f, 1.2f)
            val bass = (energy * 0.8f).coerceIn(0f, 1f)
            val mid = 0.5f + 0.5f * sin(timeSec * 1.9f)
            val treble = 0.4f + 0.6f * lineLp
            val beat = (1f - ((posMs % 484L).toFloat() / 484f)).coerceIn(0f, 1f)
            val shock = if (line != null) vhShock(posMs, line.beginMs) else 0f
            val shieldAmt = (0.25f + 0.75f * energy).coerceIn(0f, 1.2f)

            var ok = false
            if (shader != null) {
                ok = runCatching {
                    shader.setFloatUniform("u_res", size.width, size.height)
                    shader.setFloatUniform("u_time", timeSec)
                    shader.setFloatUniform("u_bass", bass)
                    shader.setFloatUniform("u_mid", mid)
                    shader.setFloatUniform("u_treble", treble)
                    shader.setFloatUniform("u_energy", energy)
                    shader.setFloatUniform("u_beat", beat)
                    shader.setFloatUniform("u_lineProg", lineLp)
                    shader.setFloatUniform("u_beatPhase", beat)
                    shader.setFloatUniform("u_shieldAmt", shieldAmt)
                    shader.setFloatUniform("u_shock", shock)
                    shader.setFloatUniform("u_cPrimary", pal.primary.red, pal.primary.green, pal.primary.blue)
                    shader.setFloatUniform("u_cSecondary", pal.secondary.red, pal.secondary.green, pal.secondary.blue)
                    shader.setFloatUniform("u_cAccent", pal.accent.red, pal.accent.green, pal.accent.blue)
                    paint.shader = shader
                    drawIntoCanvas { it.nativeCanvas.drawRect(0f, 0f, size.width, size.height, paint) }
                    true
                }.getOrDefault(false)
            }
            if (!ok) {
                drawRect(color = Color(0xFF08080F))
                drawRect(
                    brush = androidx.compose.ui.graphics.Brush.radialGradient(
                        listOf(pal.accent.copy(alpha = 0.30f), pal.primary.copy(alpha = 0.10f), Color.Transparent),
                        center = Offset(size.width * 0.5f, size.height * 0.30f),
                        radius = size.maxDimension * 0.7f,
                    )
                )
            }

            if (layout != null && line != null) {
                vhDrawLyrics(
                    layout = layout,
                    line = line,
                    posMs = posMs,
                    w = size.width,
                    h = size.height,
                    isWide = isWide,
                    energy = energy,
                    pal = pal,
                    trackTitle = trackTitle,
                    effEnd = LyricStageMath.sweepEndMs(lines, idx),
                )
            }
        }
    }
}

/** 字号自适应：从 52sp（密度无关的 dp 值）起，宽了就 ×0.9 缩到 0.88w 内。 */
private fun vhMeasure(
    measurer: TextMeasurer,
    text: String,
    w: Float,
    h: Float,
): TextLayoutResult {
    val maxW = w * 0.88f
    var sp = 52f
    var lay = measurer.measure(
        text = text,
        style = TextStyle(fontWeight = FontWeight.Black, fontSize = sp.sp),
        maxLines = 2,
    )
    var guard = 0
    while (lay.size.width > maxW && sp > 22f && guard < 20) {
        sp *= 0.90f
        lay = measurer.measure(
            text = text,
            style = TextStyle(fontWeight = FontWeight.Black, fontSize = sp.sp),
            maxLines = 2,
        )
        guard++
    }
    return lay
}

private fun DrawScope.vhDrawLyrics(
    layout: TextLayoutResult,
    line: LyricLine,
    posMs: Long,
    w: Float,
    h: Float,
    isWide: Boolean,
    energy: Float,
    pal: StagePalette,
    trackTitle: String,
    effEnd: Long = line.endMs,
) {
    val lw = layout.size.width.toFloat().coerceAtLeast(1f)
    val lh = layout.size.height.toFloat().coerceAtLeast(1f)
    val maxW = w * (if (isWide) 0.72f else 0.88f)
    val fit = min(1f, maxW / lw)
    val boxW = lw * fit
    val boxH = lh * fit
    val cx = w * 0.5f
    val cy = h * 0.52f

    // 换句入场：从 0 → 1（alpha + scale + 上浮）
    val enter = LyricStageMath.enterEnvelope(posMs, line.beginMs, 400L)
    val eased = 1f - (1f - enter) * (1f - enter) * (1f - enter)
    val scale = 0.92f + 0.08f * eased
    val riseY = (1f - eased) * 22f
    val alphaBase = (0.25f + 0.75f * eased)

    val dw = boxW * scale
    val dh = boxH * scale
    val left = cx - dw / 2f
    val top = cy - dh / 2f + riseY

    // 未唱：半透明冷白（加暗投影保证在金光上可读）
    drawText(
        textLayoutResult = layout,
        color = Color(0xFF0A0A12).copy(alpha = 0.55f * alphaBase),
        topLeft = Offset(left + 2.5f, top + 3.0f),
        alpha = 0.55f * alphaBase,
    )
    drawText(
        textLayoutResult = layout,
        color = Color(0xFFDDE3EE).copy(alpha = 0.78f * alphaBase),
        topLeft = Offset(left, top),
        alpha = 0.78f * alphaBase,
    )
    // 已唱：炽亮暖白金 — clipRect 按真实字形像素边界裁切（373：不再用「字数比例 * 整宽」）
    val sweep = LyricStageMath.sweepOverallProgress(line, posMs, effEnd).coerceIn(0f, 1f)
    if (sweep > 0.001f) {
        // sweepPixelX 返回 leftX 起的绝对 x；这里 dw 是 fit+scale 后的显示尺寸，
        // 而 layout 本身是按未缩放测量的 —— 所以取「相对布局左缘的像素 x / 布局宽」当比例，再乘到 dw。
        val fracX = if (lw > 0f) (sweepPixelX(line, posMs, effEnd, layout, 0f) / lw).coerceIn(0f, 1f) else sweep
        val clipW = (dw * fracX).coerceAtMost(dw)
        clipRect(left = left, top = top, right = left + clipW, bottom = top + dh) {
            // 多层外发光：低透明度大范围（画在字芯之前、向外偏移）
            drawText(
                textLayoutResult = layout,
                color = Color(0xFFFFE9B0).copy(alpha = 0.30f * (0.6f + 0.4f * energy)),
                topLeft = Offset(left - 4f, top - 4f),
                alpha = 0.30f * (0.6f + 0.4f * energy),
            )
            drawText(
                textLayoutResult = layout,
                color = Color(0xFFFFF4D8).copy(alpha = 0.45f),
                topLeft = Offset(left - 2f, top - 2f),
                alpha = 0.45f,
            )
            // 字芯：单份不透明暖白金
            drawText(
                textLayoutResult = layout,
                color = Color(0xFFFFF7E2),
                topLeft = Offset(left, top),
            )
        }
    }
    // 顶部高光描边
    drawText(
        textLayoutResult = layout,
        color = Color(0xFFFFE9B0).copy(alpha = 0.18f * energy),
        topLeft = Offset(left, top),
    )

    // 极简曲名（左下角低透明）
    if (trackTitle.isNotBlank()) {
        drawContext.canvas.nativeCanvas.drawText(
            trackTitle.take(28),
            28f, h - 28f,
            AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.argb(70, 255, 250, 235)
                textSize = 24f
            },
        )
    }
}
