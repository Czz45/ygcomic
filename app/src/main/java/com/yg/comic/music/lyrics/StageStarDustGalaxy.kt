// Ported/adapted from Zilux2 (AGPL-3.0)
// Original: web/src/ui/zhaixing.ts, zhaixingGalaxy.ts, zhaixingVerse.ts,
//           zhaixingCamera.ts, zhaixingTiming.ts, zhaixingSettings.ts
//
// 372 A 组 · 星尘银河 (STAR_DUST_GALAXY)
// - AGSL RuntimeShader 背景：倾斜透视的 3D 银河盘面（对数螺旋主旋臂 + 羽状分支 +
//   FBM 暗尘埃带 + 银心炽热亮核 + 3 层视差星空 + 深空星云雾气）
// - 歌词「星尘凝聚」：离屏 Bitmap 采样当前句字形 alpha → 目标点 → 粒子从旋臂螺旋坠落聚合
// - 逐词按 wordProgress 点亮，已唱金字璀璨、未唱半透明星砂轮廓；换句爆散 + 吸入

package com.yg.comic.music.lyrics

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint as AndroidPaint
import android.graphics.RuntimeShader
import android.graphics.Typeface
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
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
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

private const val SDG_AGSL = """
uniform float2 u_res;
uniform float u_time;
uniform float u_bass;
uniform float u_mid;
uniform float u_treble;
uniform float u_energy;
uniform float u_beat;
uniform float u_lineProg;
uniform float u_beatPhase;
uniform float3 u_cPrimary;
uniform float3 u_cSecondary;
uniform float3 u_cAccent;

const float PI = 3.14159265;

float sdgHash2(float2 p) {
    float2 q = fract(p * float2(123.34, 456.21));
    q += dot(q, q + 45.32);
    return fract(q.x * q.y);
}

float sdgNoise(float2 p) {
    float2 i = floor(p);
    float2 f = fract(p);
    float2 u = f * f * (3.0 - 2.0 * f);
    float a = sdgHash2(i);
    float b = sdgHash2(i + float2(1.0, 0.0));
    float c = sdgHash2(i + float2(0.0, 1.0));
    float d = sdgHash2(i + float2(1.0, 1.0));
    return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
}

float sdgFbm(float2 p) {
    float s = 0.0;
    float a = 0.5;
    for (int i = 0; i < 4; i++) {
        s += a * sdgNoise(p);
        p = p * 2.03 + float2(17.1, 9.2);
        a *= 0.5;
    }
    return s;
}

// 银盘坐标：屏幕中心 + 透视压扁 + 倾角旋转
float2 sdgDiskXY(float2 frag, float2 res, float spin) {
    float2 p = frag / res;
    p.x = (p.x - 0.5) * (res.x / res.y);
    p.y = p.y - 0.5 + 0.06 * u_energy;
    float c = cos(spin);
    float s = sin(spin);
    float2 r = float2(p.x * c - p.y * s, p.x * s + p.y * c);
    r.y *= 1.0 / 0.40;
    return r * 2.0;
}

float4 sdgGalaxy(float2 disk) {
    float r = length(disk);
    // 对数螺旋相位（zhaixingGalaxy bakeFragment: a = atan - 4.1*log(1+6r)）
    float ang = atan(disk.y, disk.x) - 4.1 * log(1.0 + 6.0 * r);
    float2 q = r * float2(cos(ang), sin(ang));

    float wisps = sdgFbm(disk * 8.0 + 1.8 * q);
    float clumps = sdgFbm(q * float2(12.0, 35.0) + 0.38 * wisps);
    float grit = sdgFbm(disk * 110.0);

    float phase = 2.0 * ang + 0.82 * wisps + 0.3 * clumps;
    float primary = exp(3.3 * (cos(phase) - 1.0));
    float spur = exp(5.0 * (cos(phase * 2.0 + 1.3 * r + 0.5 * clumps) - 1.0));
    float arms = 0.11 + 0.73 * primary + 0.26 * spur;

    float fogA = exp(-2.3 * r) * (0.52 + 0.32 * wisps);
    float gas = arms * (0.94 + 0.82 * clumps + 0.58 * grit) * (1.32 - r);

    // 暗尘埃带：相位偏移 0.57 的暗带切出旋臂阴影
    float lanes = exp(7.0 * (cos(phase - 0.57 + 0.35 * grit) - 1.0));
    float dust = smoothstep(-0.1, 0.87, 0.75 * wisps + 0.68 * clumps + 0.45 * grit + lanes * 0.65);
    float clear = 1.0 - 0.91 * dust * smoothstep(0.045, 0.27, r);

    float knots = smoothstep(0.32, 1.06, clumps + 0.52 * grit) * arms;
    float fade = 1.0 - smoothstep(0.59, 1.0, r + 0.11 * wisps);

    float3 col = float3(0.0);
    col.r = max(0.0, gas + fogA) * clear * 0.78;
    col.g = (exp(-6.5 * r) * 1.3 + 0.18 * primary * exp(-3.0 * r)) * clear;
    col.b = knots * fade;
    return float4(col * fade, 0.5 + 0.52 * wisps);
}

half4 main(float2 fragCoord) {
    float2 res = u_res;
    float2 uv = fragCoord / res;
    float spin = u_time * 0.045;
    float2 disk = sdgDiskXY(fragCoord, res, spin);

    // ===== 深空底色 + 星云 =====
    float3 deep = float3(0.035, 0.03, 0.085);
    float3 col = deep;
    float neb = sdgFbm(uv * float2(3.0, 4.0) + float2(u_time * 0.01, 0.0));
    col += u_cSecondary * neb * 0.16 * (0.4 + 0.6 * u_energy);
    col += u_cPrimary * sdgFbm(uv * 2.0 - 5.0) * 0.09;

    // ===== 银河盘面 =====
    float4 g = sdgGalaxy(disk);
    float3 tint = mix(u_cPrimary, u_cSecondary, 0.04 + 0.83 * smoothstep(0.43, 0.79, length(disk)));
    float3 gc = tint * g.r * float3(0.67, 0.97, 1.0) * smoothstep(0.0, 0.30, length(disk));
    gc += u_cAccent * g.g * 0.65;
    gc += mix(u_cSecondary, float3(1.0, 0.16, 0.31), 0.71) * g.b * 1.1;

    // 亮核脉动（随 bass/energy/beat 呼吸）
    float core = exp(-length(disk) * 7.0);
    gc += (u_cAccent * 1.15 + float3(1.0, 0.95, 0.85) * 0.8) * core * (0.55 + 0.45 * u_bass + 0.35 * u_beat);
    gc += u_cAccent * exp(-length(disk) * 20.0) * (0.3 + 0.5 * u_energy);

    float mask = 1.0 - smoothstep(0.55, 1.02, length(disk));
    col += gc * mask * (0.85 + 0.35 * u_energy);

    // ===== 3 层视差星空 =====
    for (int i = 0; i < 3; i++) {
        float fi = float(i);
        float scale = 40.0 + fi * 30.0;
        float2 sp = fragCoord / res * float2(res.x / res.y, 1.0) * scale + fi * 37.0;
        float2 cell = floor(sp);
        float2 f = fract(sp) - 0.5;
        float h = sdgHash2(cell + fi * 13.0);
        float tw = 0.65 + 0.35 * sin(u_time * (1.3 + h * 2.0) + h * 31.0);
        float d = length(f - (float2(sdgHash2(cell + 7.0), sdgHash2(cell + 3.0)) - 0.5) * 0.7);
        float star = (1.0 - smoothstep(0.0, 0.055, d)) * step(0.86, h) * tw;
        float3 st = mix(float3(0.85, 0.9, 1.0), u_cAccent, h);
        col += st * star * (0.55 + 0.25 * fi);
    }

    // 横向镜头光晕 + 暗角
    col += u_cPrimary * 0.05 * exp(-abs(uv.y - 0.5) * 22.0) * u_energy;
    col *= 1.0 - 0.55 * smoothstep(0.65, 1.25, length((uv - 0.5) * float2(1.15, 1.0)));

    col = clamp(col, 0.0, 1.0);
    return half4(half3(col), 1.0);
}
"""

private data class SdgLinePoints(
    val pts: FloatArray,      // [x,y,charIdx,rnd] * n → 扁平数组
    val count: Int,
    val layout: TextLayoutResult,
    val text: String,
)

private const val SDG_TARGET_MAX = 3400

/** 把当前句歌词画到离屏小图，按 alpha 抽样得到粒子目标点 + 记录字符着色索引。
 *  坐标约定：nx, ny ∈ [-0.5, 0.5]，相对字形包围盒（不是相对 stage 像素）；
 *  调用方用 centerX + nx * boxW / centerY + ny * boxH 定位。 */
private fun sdgBuildTargets(
    text: String,
    widthPx: Int,
    measurer: TextMeasurer,
    density: Float = 2.75f,
): SdgLinePoints? {
    if (text.isBlank()) return null
    val fontSizePx = (28f * density).coerceIn(22f, 64f)
    val layout = measurer.measure(
        text = text,
        style = TextStyle(fontSize = fontSizePx.sp, fontWeight = FontWeight.Bold, color = Color.White),
    )
    val lw = layout.size.width.coerceAtLeast(1)
    val lh = layout.size.height.coerceAtLeast(1)
    // 离屏小位图：宽 480（或更小），保持字形宽高比
    val scale = min(1f, 480f / lw.toFloat())
    val bw = (lw * scale).toInt().coerceIn(8, 480)
    val bh = (lh * scale).toInt().coerceIn(8, 480)
    val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
    val ac = AndroidCanvas(bmp)
    ac.scale(bw.toFloat() / lw, bh.toFloat() / lh)
    val paint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        textSize = fontSizePx
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    ac.drawText(text, 0f, layout.firstBaseline + 0f, paint)
    bmp.setHasAlpha(true)

    val px = IntArray(bw * bh)
    bmp.getPixels(px, 0, bw, 0, 0, bw, bh)
    bmp.recycle()

    // 抽样密度：目标 ≤ SDG_TARGET_MAX 个粒子
    val area = bw * bh
    val step = max(2, sqrt(area.toFloat() / SDG_TARGET_MAX.toFloat()).toInt())
    val out = ArrayList<Float>(SDG_TARGET_MAX * 4)
    var i = 0
    var count = 0
    while (i < px.size && count < SDG_TARGET_MAX) {
        val a = (px[i] ushr 24) and 0xFF
        if (a > 96) {
            val gx = i % bw
            val gy = i / bw
            // 归一化到 [-0.5, 0.5] 的字形相对坐标（x 相对字形宽，y 相对字形高）
            val nx = gx.toFloat() / bw.toFloat() - 0.5f
            val ny = gy.toFloat() / bh.toFloat() - 0.5f
            val ci = (gx.toFloat() / bw.toFloat() * text.length).toInt().coerceIn(0, text.length - 1)
            val rnd = sdgFrac(i * 0.0137f)
            out.add(nx); out.add(ny); out.add(ci.toFloat()); out.add(rnd)
            count++
        }
        i += step
    }
    return SdgLinePoints(out.toFloatArray(), count, layout, text)
}

private fun sdgFrac(x: Float): Float {
    val f = x * 427.77f + 13.13f
    return f - floor(f)
}

/** 纯函数：节拍相位 0..1（借鉴 LyricEffectMath.beatPhase，周期随 BPM）。 */
private fun sdgBeatPhase(posMs: Long, bpm: Float = 120f): Float {
    val period = (60000f / bpm).toLong().coerceAtLeast(200L)
    return ((posMs % period).toFloat() / period.toFloat()).coerceIn(0f, 1f)
}

/** 纯函数：能量包络（无真实音频，用歌词逐词进度 + 节拍合成）。 */
private fun sdgEnergy(line: LyricLine?, posMs: Long): Float {
    val beat = sdgBeatPhase(posMs, 122f)
    val beatPulse = (exp((-beat * 5.5f).toDouble()).toFloat())
    val lp = if (line == null) 0f else LyricEffectMath.lineProgress(line, posMs)
    val sung = 0.55f + 0.35f * lp
    return (sung * 0.7f + beatPulse * 0.45f).coerceIn(0f, 1.4f)
}

/**
 * 星尘银河 —— 3D 螺旋银河盘面 GPU 背景 + 歌词字形采样的数千星尘粒子逐词凝聚。
 */
@Composable
fun StarDustGalaxyStage(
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
    val density = 2.75f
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
        val target = remember(idx, w, h) { runCatching { sdgBuildTargets(curText, w.toInt(), measurer) }.getOrNull() }
        val prevTarget = remember(idx, w, h) {
            runCatching { sdgBuildTargets(lines.getOrNull(idx - 1)?.text ?: "", w.toInt(), measurer) }.getOrNull()
        }
        val nextTarget = remember(idx, w, h) {
            runCatching { sdgBuildTargets(lines.getOrNull(idx + 1)?.text ?: "", w.toInt(), measurer) }.getOrNull()
        }

        val shader = remember { runCatching { RuntimeShader(SDG_AGSL) }.getOrNull() }
        val paint = remember { AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG) }

        val pal = cover.palette
        Canvas(Modifier.fillMaxSize()) {
            tick
            val posMs = posProvider()
            val timeSec = (posMs / 1000L).toFloat()

            val line = lines.getOrNull(idx)
            val lineLp = if (line == null) 0f else LyricEffectMath.lineProgress(line, posMs)
            val energy = sdgEnergy(line, posMs).coerceIn(0f, 1.2f)
            val bass = energy
            val mid = 0.5f + 0.5f * sin(timeSec * 1.7f)
            val treble = 0.4f + 0.6f * lineLp
            val beat = (1f - sdgBeatPhase(posMs, 122f)).coerceIn(0f, 1f)

            // ---- GPU 背景（失败则渐变回退） ----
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
                    shader.setFloatUniform("u_beatPhase", sdgBeatPhase(posMs, 122f))
                    shader.setFloatUniform("u_cPrimary", pal.primary.red, pal.primary.green, pal.primary.blue)
                    shader.setFloatUniform("u_cSecondary", pal.secondary.red, pal.secondary.green, pal.secondary.blue)
                    shader.setFloatUniform("u_cAccent", pal.accent.red, pal.accent.green, pal.accent.blue)
                    paint.shader = shader
                    drawIntoCanvas { it.nativeCanvas.drawRect(0f, 0f, size.width, size.height, paint) }
                    true
                }.getOrDefault(false)
            }
            if (!ok) {
                drawFallbackBackdrop(pal)
            }

            // ---- 上下句远景淡影（纯文字微光，无敌卡片框） ----
            sdgDrawEchoLine(
                pts = prevTarget, posMs = posMs, w = size.width, h = size.height,
                isWide = isWide, above = true, alphaMul = 0.20f * (1f - 0.35f * lineLp),
            )
            sdgDrawEchoLine(
                pts = nextTarget, posMs = posMs, w = size.width, h = size.height,
                isWide = isWide, above = false, alphaMul = 0.16f * (0.4f + 0.6f * lineLp),
            )

            // ---- 歌词星尘粒子 ----
            if (target != null && target.count > 0) {
                sdgDrawStarDust(
                    target = target,
                    posMs = posMs,
                    line = line,
                    w = size.width,
                    h = size.height,
                    isWide = isWide,
                    energy = energy,
                    pal = pal,
                    layout = target.layout,
                    effEnd = LyricStageMath.sweepEndMs(lines, idx),
                )
            } else if (lines.isNotEmpty() && line != null) {
                // 极端回退：画纯文字
                drawText(target?.layout ?: measurer.measure(line.text, TextStyle(fontSize = 28.sp, color = Color.White)))
            }
        }
    }
}

private fun DrawScope.drawFallbackBackdrop(pal: StagePalette) {
    drawRect(color = Color(0xFF0B0A18))
    drawRect(
        brush = androidx.compose.ui.graphics.Brush.radialGradient(
            listOf(pal.accent.copy(alpha = 0.25f), pal.primary.copy(alpha = 0.12f), Color.Transparent),
            center = Offset(size.width * 0.5f, size.height * 0.42f),
            radius = size.maxDimension * 0.6f,
        )
    )
}

/** 上一句 / 下一句的远景淡影：小一号、低透明度的纯文字微光（不带框）。 */
private fun DrawScope.sdgDrawEchoLine(
    pts: SdgLinePoints?,
    posMs: Long,
    w: Float,
    h: Float,
    isWide: Boolean,
    above: Boolean,
    alphaMul: Float,
) {
    if (pts == null || pts.count == 0) return
    val layout = pts.layout
    val lw = layout.size.width.toFloat().coerceAtLeast(1f)
    val lh = layout.size.height.toFloat().coerceAtLeast(1f)
    val fitScale = min(0.62f, (w * (if (isWide) 0.30f else 0.52f)) / lw)
    val boxW = lw * fitScale
    val boxH = lh * fitScale
    val cx = if (isWide) w * 0.36f else w * 0.5f
    val cy = if (above) h * 0.29f else h * 0.86f
    val drift = sin(posMs / 1300f) * 3f
    drawText(
        textLayoutResult = layout,
        color = Color(0xFFBFC6F2).copy(alpha = alphaMul.coerceIn(0f, 0.4f)),
        topLeft = Offset(cx - boxW / 2f, cy - boxH / 2f + drift),
        alpha = alphaMul.coerceIn(0f, 0.4f),
    )
    // 少量星尘微光点缀
    val seedN = min(pts.count, 160)
    for (i in 0 until seedN) {
        val bx = pts.pts[i * 4]
        val by = pts.pts[i * 4 + 1]
        val tw = 0.6f + 0.4f * sin(posMs / 400f + i * 1.7f)
        drawCircle(
            color = Color(0xFFD8E0FF).copy(alpha = alphaMul * 0.8f * tw),
            radius = 1.0f,
            center = Offset(cx + bx * boxW, cy + by * boxH + drift),
        )
    }
}

private fun DrawScope.sdgDrawStarDust(
    target: SdgLinePoints,
    posMs: Long,
    line: LyricLine?,
    w: Float,
    h: Float,
    isWide: Boolean,
    energy: Float,
    pal: StagePalette,
    layout: TextLayoutResult,
    effEnd: Long = line?.endMs ?: 0L,
) {
    val pts = target.pts
    val n = target.count
    val charCount = target.text.length.coerceAtLeast(1)

    // 当前句基准矩形：词句在画面中下方（横屏偏左），宽度自适应
    val maxTextW = w * (if (isWide) 0.52f else 0.86f)
    val lw = layout.size.width.toFloat().coerceAtLeast(1f)
    val lh = layout.size.height.toFloat().coerceAtLeast(1f)
    val fitScale = min(1f, maxTextW / lw)
    val boxW = lw * fitScale
    val boxH = lh * fitScale
    val centerX = if (isWide) w * 0.36f else w * 0.5f
    val centerY = if (isWide) h * 0.52f else h * 0.60f

    val timeSec = posMs / 1000f
    val beginMs = line?.beginMs ?: 0L

    // 逐词进度：每个字符所属词的已唱比例
    val segs = if (line != null) LyricStageMath.wordSegments(line) else emptyList()

    for (i in 0 until n) {
        val bx = pts[i * 4]
        val by = pts[i * 4 + 1]
        val ci = pts[i * 4 + 2].toInt().coerceIn(0, charCount - 1)
        val rnd = pts[i * 4 + 3]

        // 字符→词进度
        var wp = 0f
        if (segs.isNotEmpty()) {
            for (s in segs) {
                if (ci in s.startChar until s.endChar) {
                    wp = LyricEffectMath.wordProgress(LyricWord(s.startMs, s.durMs, s.text), posMs)
                    break
                }
            }
        } else if (line != null) {
            wp = LyricEffectMath.lineProgress(line, posMs)
        } else wp = 1f

        // 目标点（居中 + 缩放到舞台）—— nx/ny ∈ [-0.5, 0.5]，乘 boxW/boxH（不含 /2）
        val tx = centerX + bx * boxW
        val ty = centerY + by * boxH

        // 全局入场：本句开始后 0.4s 内从旋臂飞入
        val lineEnter = LyricStageMath.enterEnvelope(posMs, beginMs, 520L)
        // 逐词凝聚：字符进度 0→1 时从远处旋入并缀成字形
        val converge = wp.coerceIn(0f, 1f)

        // 粒子初态：从银河旋臂（画面中心和上方）螺旋坠落
        val ang0 = rnd * 6.28318f + timeSec * 0.35f
        val rad0 = (if (isWide) w * 0.42f else w * 0.52f) * (0.55f + 0.45f * rnd)
        val spiralX = centerX + cos(ang0) * rad0
        val spiralY = h * 0.36f + sin(ang0) * rad0 * 0.5f

        // easeOut 收束
        val e = 1f - (1f - converge) * (1f - converge)
        val px = spiralX + (tx - spiralX) * e
        val py = spiralY + (ty - spiralY) * e

        // 已唱：璀璨白金/暖金；未唱：半透明星砂轮廓
        val bright = (converge * 0.85f + lineEnter * 0.15f).coerceIn(0f, 1f)
        val sung = converge >= 0.999f
        val baseColor = if (sung) {
            Color(0xFFFFF3D0).copy(alpha = 0.95f)
        } else {
            Color(0xFFC8C6F5).copy(alpha = 0.30f + 0.40f * bright)
        }
        val twinkle = 0.75f + 0.25f * sin(timeSec * 3f + rnd * 40f)

        // 粒子大小：未唱轮廓细、已唱明显更大更亮（星砂凝字质感）
        val r = if (sung) 3.0f + 2.4f * rnd else 1.3f + 0.9f * rnd
        drawCircle(color = baseColor.copy(alpha = (baseColor.alpha * twinkle).coerceIn(0f, 1f)), radius = r * (0.8f + 0.5f * energy), center = Offset(px, py))
        // 已唱粒子的暖金微光 + 十字星芒（严格在字形笔画内）
        if (sung) {
            drawCircle(color = Color(0xFFFFD98A).copy(alpha = 0.30f * energy), radius = r * 2.2f, center = Offset(px, py))
            drawCircle(color = Color.White.copy(alpha = 0.55f * twinkle), radius = r * 0.42f, center = Offset(px, py))
            val ray = r * 1.9f
            drawLine(Color(0xFFFFF2C4).copy(alpha = 0.45f * twinkle), Offset(px - ray, py), Offset(px + ray, py), 0.9f)
            drawLine(Color(0xFFFFF2C4).copy(alpha = 0.45f * twinkle), Offset(px, py - ray), Offset(px, py + ray), 0.9f)
        }
    }

    // ---- 已唱高亮层：清晰文字本体（保证可读性）+ 扫光 ----
    val textLeft = centerX - boxW / 2f
    val textTop = centerY - boxH / 2f
    // 大范围平滑径向暗晕（无硬边）：用圆形径向渐变铺满全屏（不用 drawOval，
    // 否则椭圆轮廓本身就是一条硬边）；半径取到屏幕角，边缘 alpha 平滑归零。
    val hr = kotlin.math.hypot(w, h) * 0.62f
    drawCircle(
        brush = Brush.radialGradient(
            0f to Color(0x99060A18), 0.45f to Color(0x55060A18), 0.72f to Color(0x1A060A18), 1f to Color.Transparent,
            center = Offset(centerX, centerY), radius = hr,
        ),
        radius = hr,
        center = Offset(centerX, centerY),
    )
    // 未唱文字：清晰的淡银蓝
    drawText(
        textLayoutResult = layout,
        color = Color(0xFFC7D4F5).copy(alpha = 0.85f),
        topLeft = Offset(textLeft, textTop),
    )
    // 已唱文字：整句文字按整句 progress clipRect 裁切（逐词扫白）
    // 373：用真实字形像素边界算裁切宽（不用「字数比例 × 整宽」）
    val sweep = if (line != null) LyricStageMath.sweepOverallProgress(line, posMs, effEnd) else 1f
    val fracX = if (line != null && lw > 0f)
        (sweepPixelX(line, posMs, effEnd, layout, 0f) / lw).coerceIn(0f, 1f) else sweep
    val clipW = boxW * fracX
    if (clipW > 0f) {
        clipRect(
            left = textLeft, top = textTop, right = textLeft + clipW, bottom = textTop + boxH
        ) {
            // 暗影底（让已唱字更跳）
            drawText(
                textLayoutResult = layout,
                color = Color(0xCC060A18),
                topLeft = Offset(textLeft + 2f, textTop + 2f),
            )
            drawText(
                textLayoutResult = layout,
                color = Color(0xFFFFF8E0),
                topLeft = Offset(textLeft, textTop),
            )
        }
    }
    // 金色光晕描边（层叠 alpha）
    if (sweep > 0.05f) {
        drawText(
            textLayoutResult = layout,
            color = Color(0xFFFFC97A).copy(alpha = 0.16f * energy),
            topLeft = Offset(textLeft - 2f, textTop - 2f),
        )
    }
}
