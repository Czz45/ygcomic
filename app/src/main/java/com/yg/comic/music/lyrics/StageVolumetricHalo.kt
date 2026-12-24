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
    float t = u_time;
    // 高度归一化坐标（同 lightFieldShader：p = vPos / H）
    float2 p = float2(fragCoord.x, fragCoord.y) / H;

    // ===== 雾海底色（随封面 deep/primary 调和） =====
    float density = vhFog(p, t);
    float tyndall = 0.10 + 0.90 * density;
    float3 base = u_cPrimary * 0.055 + u_cSecondary * 0.025;
    float3 col = base * (0.5 + 0.5 * density);
    col += u_cSecondary * 0.05 * density * density;

    // ===== 丁达尔光束：6 道从顶部光源斜射而下 =====
    float3 light = float3(0.0);
    float beamSum = 0.0;
    // 光源汇聚中心：歌词背光（shield）位置
    float2 focus = float2(res.x / H * 0.5, 0.52);
    float convergeAmt = u_shieldAmt;   // 强能量时光束向歌词中心聚拢

    for (int i = 0; i < 6; i++) {
        float fi = float(i);
        // 光源沿顶部一字排开
        float sx = (fi + 0.5) / 6.0 * (res.x / H) + 0.06 * sin(t * 0.21 + fi * 1.7);
        float2 o = float2(sx, -0.06);
        // 方向：朝下方 + 轻微向歌词中心偏（convergeAmt 越大偏得越多）
        float2 target = mix(float2(sx, 1.2), focus, 0.25 + 0.45 * convergeAmt);
        float2 dirRaw = target - o;
        float dl = max(length(dirRaw), 0.001);
        float2 dir = dirRaw / dl;
        // 轻微摆动
        float sway = 0.05 * sin(t * 0.33 + fi * 2.1 + u_beat * 1.2);
        dir = float2(dir.x * cos(sway) - dir.y * sin(sway), dir.x * sin(sway) + dir.y * cos(sway));

        float halfW = 0.02 + 0.012 * vhHash11(fi + 1.0);
        float tanSpread = 0.015 + 0.02 * vhHash11(fi + 7.0);
        float softness = 0.55;
        float beamLen = 1.6;
        float streakAmt = 0.55;
        float streakFreq = 6.0 + 3.0 * vhHash11(fi + 3.0);
        float streakPhase = t * 0.15 + fi * 2.3;
        float inten = (0.55 + 0.45 * u_energy) * (0.75 + 0.25 * sin(t * 0.42 + fi * 1.3));

        float2 m = vhBeam(p, o, dir, halfW, tanSpread, softness, beamLen, streakAmt, streakFreq, streakPhase, inten);
        beamSum += m.x;

        // 光束色：主体暖白金（accent），边缘偏 primary/secondary 氛围
        float3 beamCol = mix(u_cAccent, float3(1.0, 0.96, 0.88), 0.55);
        beamCol = mix(beamCol, u_cSecondary, 0.22 + 0.12 * sin(fi * 0.9));
        light += beamCol * m.x;
    }
    // 丁达尔：只有经过烟时才可见
    light *= (0.10 + 0.90 * density) * (1.0 + 0.35 * u_bass);

    // ===== 文字光盾 / 背光环（在歌词正后方） =====
    float2 sh = float2(res.x / H * 0.5, 0.52);
    float2 sd = p - sh;
    float sr = length(sd * float2(1.0, 1.25));
    float halo = exp(-sr * 11.0) * (0.35 + 0.65 * u_shieldAmt);
    float corona = exp(-sr * 4.2) * 0.20 * (0.4 + 0.6 * u_energy);
    light += (u_cAccent * 0.9 + float3(1.0, 0.95, 0.82) * 0.5) * halo;
    light += u_cSecondary * corona;
    // 环形冲击波（换句瞬间触发，u_shock 1→0 衰减）
    if (u_shock > 0.001) {
        float ringR = (1.0 - u_shock) * 0.42;
        float ring = exp(-abs(sr - ringR) * 46.0) * u_shock;
        light += (u_cAccent * 0.8 + float3(1.0)) * ring * 0.9;
    }

    // ===== 底部焦散波光 + 水面倒影感 =====
    float caustic = vhCaustic(p, t * 0.55 + 23.0);
    float floorMask = smoothstep(0.62, 1.02, p.y + 0.12 * sin(p.x * 5.0 + t * 0.3));
    light += u_cPrimary * caustic * floorMask * 0.35 * (0.6 + 0.4 * u_energy);

    // ===== 光源顶部 bloom 眩光 =====
    float2 gp = float2(p.x - res.x / H * 0.5, p.y + 0.10);
    float gd = length(gp);
    float glare = exp(-gd * 5.0) * 0.35 + exp(-gd * gd * 22.0) * 0.55;
    float streak = exp(-abs(gp.y) * 70.0) * exp(-abs(gp.x) * 5.0) * 0.35;
    light += (u_cAccent * 1.1 + float3(1.0)) * (glare + streak) * (0.35 + 0.3 * u_energy);

    // ===== 漂浮微尘 bokeh =====
    for (int k = 0; k < 10; k++) {
        float fk = float(k);
        float2 cp = float2(vhHash11(fk * 7.31 + 2.0) * res.x / H, fract(vhHash11(fk * 3.17 + 5.0) + t * 0.006));
        float2 dd = p - cp;
        float r = 0.008 + 0.012 * vhHash11(fk * 11.3);
        float glowDot = exp(-length(dd) / r);
        light += u_cAccent * glowDot * 0.10 * (0.5 + 0.5 * sin(t * 1.1 + fk * 2.0));
    }

    col += light;

    // 保持色相压缩（lightFieldShader 尾部）
    float peak = max(max(col.r, col.g), col.b);
    float mapped = 1.0 - exp(-peak);
    float3 c = peak > 0.00001 ? col / peak * mapped : float3(0.0);
    c = mix(c, float3(mapped), 0.3 * mapped * mapped * mapped);
    c += (vhHash12(fragCoord) - 0.5) / 255.0;
    c = clamp(c, 0.0, 1.0);

    // 垂直渐隐暗场：底部压暗让文字更亮
    c *= 1.0 - 0.28 * smoothstep(0.72, 1.05, p.y);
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
        val layout: TextLayoutResult? = remember(idx, w, h) {
            if (curText.isBlank()) null
            else runCatching {
                measurer.measure(
                    text = curText,
                    style = TextStyle(fontWeight = FontWeight.Black, fontSize = 30.sp),
                    maxLines = 2,
                )
            }.getOrNull()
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
                )
            }
        }
    }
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

    // 未唱：半透明白玉
    drawText(
        textLayoutResult = layout,
        color = Color(0xFFF3EFE0).copy(alpha = 0.38f * alphaBase),
        topLeft = Offset(left, top),
        alpha = 0.38f * alphaBase,
    )
    // 已唱：炽亮暖金/纯白 — clipRect 按 sweepOverallProgress 裁切
    val sweep = LyricStageMath.sweepOverallProgress(line, posMs).coerceIn(0f, 1f)
    if (sweep > 0.001f) {
        val clipW = (dw * sweep).coerceAtMost(dw)
        clipRect(left = left, top = top, right = left + clipW, bottom = top + dh) {
            // 多层外发光：低透明度大范围
            drawText(
                textLayoutResult = layout,
                color = Color(0xFFFFE9B0).copy(alpha = 0.28f * (0.6f + 0.4f * energy)),
                topLeft = Offset(left - 4f, top - 4f),
                alpha = 0.28f * (0.6f + 0.4f * energy),
            )
            drawText(
                textLayoutResult = layout,
                color = Color(0xFFFFF4D8).copy(alpha = 0.45f),
                topLeft = Offset(left - 2f, top - 2f),
                alpha = 0.45f,
            )
            drawText(
                textLayoutResult = layout,
                color = Color(0xFFFFFFFF),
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
