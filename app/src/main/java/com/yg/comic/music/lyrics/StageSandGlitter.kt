// Ported/adapted from Zilux2 (AGPL-3.0) — original: web/src/ui/sandglintStage.ts,
// web/src/ui/sandglint/{fluid.glsl,flakes.glsl,lens.glsl,motes.glsl,settings.ts,score.ts}
// Adapted to Jetpack Compose + AGSL RuntimeShader (no textures, procedural only).
package com.yg.comic.music.lyrics

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint as AndroidPaint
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
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

// ───────────────────────────────────────────────────────────────────────────────
// 流麻闪粉 (SAND_GLITTER) —— AGSL 流体颜料 + 闪粉粒子 + 歌词逐词凝彩、唱尽化砂
// ───────────────────────────────────────────────────────────────────────────────

private const val SG_TAU = 6.2831853f

// 5 色颜料板（sandglint settings palettes[0] 原彩）
private val SG_PAINT = arrayOf(
    Color(0xFFFF7511), Color(0xFF1C40FF), Color(0xFFFF2113),
    Color(0xFF0EFF8E), Color(0xFF7513FF),
)

private fun sgHash(seed: Int, salt: Int): Float {
    var x = seed * 374761393 + salt * 668265263
    x = (x xor (x ushr 13)) * 1274126177
    x = x xor (x ushr 16)
    return ((x ushr 8) and 0xFFFFFF) / 16777216f
}

private fun sgMix(a: Color, b: Color, t: Float): Color {
    val k = t.coerceIn(0f, 1f)
    return Color(
        red = a.red + (b.red - a.red) * k,
        green = a.green + (b.green - a.green) * k,
        blue = a.blue + (b.blue - a.blue) * k,
        alpha = a.alpha + (b.alpha - a.alpha) * k,
    )
}

private val SG_AGSL = """
const float PI = 3.14159265;

uniform float2 u_res;
uniform float u_time;
uniform float u_bass;
uniform float u_mid;
uniform float u_treble;
uniform float u_energy;
uniform float u_beat;
uniform float u_lineProg;
uniform float u_transition;
uniform float3 u_cPrimary;
uniform float3 u_cSecondary;
uniform float3 u_cAccent;

float hash21(float2 p) {
    float3 q = fract(float3(p.x, p.y, p.x) * float3(0.1031, 0.1030, 0.0973));
    q += dot(q, q.yzx + 33.33);
    return fract((q.x + q.y) * q.z);
}

float vnoise(float2 p) {
    float2 i = floor(p);
    float2 f = fract(p);
    float2 u = f * f * (3.0 - 2.0 * f);
    float a = hash21(i);
    float b = hash21(i + float2(1.0, 0.0));
    float c = hash21(i + float2(0.0, 1.0));
    float d = hash21(i + float2(1.0, 1.0));
    return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
}

float fbm(float2 p) {
    float s = 0.0;
    float a = 0.5;
    for (int i = 0; i < 4; i++) {
        s += a * vnoise(p);
        p = p * 2.03 + float2(11.7, 5.3);
        a *= 0.5;
    }
    return s;
}

float2 flowVec(float2 p, float t) {
    float a = fbm(p * 1.4 + float2(t * 0.11, -t * 0.07));
    float b = fbm(p * 1.4 + float2(5.2 - t * 0.09, 1.3 + t * 0.13));
    return float2(cos(a * 6.2831), sin(b * 6.2831)) * (0.4 + 0.6 * u_energy);
}

// 流体颜料：双层 domain warping + 色带 + 透镜焦散
half4 main(float2 fragCoord) {
    float2 res = u_res;
    float2 uv = fragCoord / res;
    float asp = res.x / res.y;
    float2 p = float2((uv.x - 0.5) * asp, uv.y - 0.5) * 3.0;
    float t = u_time;

    // 双层域扭曲
    float2 q = p + 0.28 * flowVec(p, t);
    float2 r = q + 0.22 * float2(fbm(q * 1.7 + t * 0.05), fbm(q * 1.7 - t * 0.04 + 3.1));

    float n1 = fbm(r * 1.1 + float2(t * 0.06, 0.0));
    float n2 = fbm(r * 2.7 + float2(0.0, t * 0.09) + 4.4);
    float n3 = fbm(r * 5.1 - float2(t * 0.03, 0.0) + 8.8);

    // 深底
    float3 deep = float3(0.016, 0.020, 0.038);
    float3 ink = deep;

    // 色带：五色颜料在流场里翻涌
    float band = n1 * 1.25 + n2 * 0.55;
    float k = fract(band * 2.4 + 0.1);
    float3 cA = mix(u_cPrimary, u_cSecondary, smoothstep(0.0, 0.5, k));
    float3 cB = mix(u_cSecondary, u_cAccent, smoothstep(0.5, 1.0, k));
    float3 paint = mix(cA, cB, smoothstep(0.3, 0.72, fract(band * 2.4 + 0.35)));

    float stream = smoothstep(0.45, 0.78, n2 + 0.22 * n1);
    ink = mix(ink, paint * (0.55 + 0.85 * n3), stream * (0.66 + 0.34 * u_energy));
    ink += float3(0.02, 0.035, 0.10) * smoothstep(0.0, 0.06, stream) * smoothstep(0.16, 0.06, stream);

    // 流体焦散亮纹（lens 内部）
    float caust = pow(max(0.0, 1.0 - abs(n3 - 0.5) * 2.4), 6.0);
    ink += paint * caust * (0.25 + 0.5 * u_beat);

    // 流麻壳体椭圆透镜折射边缘高光
    float2 lp = float2((uv.x - 0.5) * 1.0, (uv.y - 0.5) * 1.05);
    float rr = length(lp * float2(1.05, 1.0));
    float rim = smoothstep(0.49, 0.44, rr) * smoothstep(0.24, 0.47, rr);
    ink += float3(0.55, 0.62, 0.78) * rim * 0.16;
    float rimHot = pow(max(0.0, 1.0 - abs(rr - 0.465) * 26.0), 3.0);
    ink += mix(float3(1.0), u_cAccent, 0.45) * rimHot * (0.28 + 0.22 * u_energy);

    // 边缘压暗
    ink *= 1.0 - 0.42 * smoothstep(0.42, 0.92, length(lp * float2(0.92, 1.0)));

    // 节拍泛光
    ink += float3(0.06, 0.04, 0.08) * u_beat * 0.5;

    // 转场闪白（换句）
    ink += float3(0.6, 0.5, 0.3) * u_transition * 0.13;

    return half4(half3(clamp(ink, 0.0, 1.0)), 1.0);
}
"""

// 闪粉粒子种子表
private data class SgFlake(
    val bx: Float, val by: Float,          // 基础归一化位置
    val size: Float,                        // 半径 px（随屏幕缩放）
    val hue: Int,
    val spin: Float,
    val phase: Float,
    val drift: Float,
    val layer: Int,                         // 0 尖闪层 / 1 彩色金属层
)

private fun sgBuildFlakes(count: Int): List<SgFlake> {
    val out = ArrayList<SgFlake>(count)
    for (i in 0 until count) {
        val hx = sgHash(i * 17 + 3, 11)
        val hy = sgHash(i * 29 + 7, 23)
        val layer = if (i % 3 == 0) 0 else 1
        out.add(
            SgFlake(
                bx = hx,
                by = hy,
                size = if (layer == 0) 2.6f + sgHash(i, 41) * 5.0f else 1.6f + sgHash(i, 43) * 3.2f,
                hue = i % 5,
                spin = (sgHash(i, 53) - 0.5f) * 2.2f,
                phase = sgHash(i, 67) * SG_TAU,
                drift = 0.5f + sgHash(i, 79) * 1.2f,
                layer = layer,
            )
        )
    }
    return out
}

// 从字形位图采样目标点（归一化 0..1 于歌词渲染矩形内）
private fun sgSampleGlyphPoints(bmp: Bitmap, maxPoints: Int = 2200): FloatArray {
    val w = bmp.width
    val h = bmp.height
    if (w <= 0 || h <= 0) return FloatArray(0)
    val pixels = IntArray(w * h)
    bmp.getPixels(pixels, 0, w, 0, 0, w, h)
    // 随机确定性抽样：步进 3 行/3 列，取 alpha 阈值点
    val pts = ArrayList<Float>(maxPoints * 2)
    var seed = 12345
    val step = if (w * h > 40000) 2 else 1
    var y = 0
    while (y < h && pts.size < maxPoints * 2) {
        var x = 0
        while (x < w && pts.size < maxPoints * 2) {
            val a = (pixels[y * w + x] ushr 24) and 0xFF
            if (a > 110) {
                pts.add((x + 0.5f) / w)
                pts.add((y + 0.5f) / h)
            }
            x += step
        }
        y += step
    }
    return pts.toFloatArray()
}

// 每帧绘制参数（从一个词的状态推出）
private data class SgWordLay(
    val text: String,
    val index: Int,
    val startMs: Long,
    val durMs: Long,
    val charStart: Int,
    val charEnd: Int,
    val scale: Float,       // 相对整句字号
)

@Composable
fun SandGlitterStage(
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
        if (playing) while (true) withFrameNanos { tick = it }
    }

    val shader = remember { runCatching { android.graphics.RuntimeShader(SG_AGSL) }.getOrNull() }
    val shaderPaint = remember { AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG) }
    val flakes = remember { sgBuildFlakes(520) }

    val pal = cover.palette
    val pPrim = pal.primary
    val pSec = pal.secondary
    val pAcc = pal.accent

    BoxWithConstraints(modifier.fillMaxSize()) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()

        // 当前句文字布局（字号 / 折行），remember 缓存
        val curLine = lines.getOrNull(idx)
        val density = LocalDensity.current.density
        val layout = remember(idx, w, h, curLine?.text, density) {
            sgMeasureLine(curLine, w, h, measurer, isWide, density)
        }

        // 当前句字形采样点（离屏 Bitmap 抽样）——只算一次
        val glyphPts = remember(idx, w, h, curLine?.text) {
            sgSampleForLayout(layout)
        }

        Canvas(
            Modifier.fillMaxSize().pointerInput(Unit) {
                detectTapGestures { onSeek(idx) }
            }
        ) {
            tick
            val posMs = posProvider()
            val tSec = posMs / 1000f

            // 合成音效驱动量（无麦克风；用歌词状态+节拍模拟）
            val lineDur = if (curLine != null) (curLine.endMs - curLine.beginMs).coerceAtLeast(1L) else 1L
            val lp = if (curLine != null) ((posMs - curLine.beginMs).toFloat() / lineDur).coerceIn(0f, 1f) else 0f
            val beatPhase = (posMs % 480L).toFloat() / 480f
            val beat = exp(-beatPhase * 5f) * (if (playing) 1f else 0.35f)
            val bass = (0.35f + 0.65f * lp).coerceIn(0f, 1f) * (0.6f + 0.4f * beat)
            val mid = (0.4f + 0.5f * sin(tSec * 1.7f) * 0.5f + 0.3f * lp).coerceIn(0f, 1f)
            val treble = (0.3f + 0.5f * abs(sin(tSec * 2.9f))).coerceIn(0f, 1f)
            val energy = (0.3f + 0.6f * lp + 0.3f * beat).coerceIn(0f, 1f)
            // 换句转场：行开始 0.7s 内 1→0
            val trans = if (curLine != null) {
                (1f - ((posMs - curLine.beginMs).toFloat() / 700f).coerceIn(0f, 1f))
            } else 0f

            // 1) AGSL 流体颜料背景
            var ok = false
            if (shader != null) {
                ok = runCatching {
                    shader.setFloatUniform("u_res", size.width, size.height)
                    shader.setFloatUniform("u_time", tSec)
                    shader.setFloatUniform("u_bass", bass)
                    shader.setFloatUniform("u_mid", mid)
                    shader.setFloatUniform("u_treble", treble)
                    shader.setFloatUniform("u_energy", energy)
                    shader.setFloatUniform("u_beat", beat)
                    shader.setFloatUniform("u_lineProg", lp)
                    shader.setFloatUniform("u_transition", trans)
                    shader.setFloatUniform("u_cPrimary", pPrim.red, pPrim.green, pPrim.blue)
                    shader.setFloatUniform("u_cSecondary", pSec.red, pSec.green, pSec.blue)
                    shader.setFloatUniform("u_cAccent", pAcc.red, pAcc.green, pAcc.blue)
                    shaderPaint.shader = shader
                    drawIntoCanvas { it.nativeCanvas.drawRect(0f, 0f, size.width, size.height, shaderPaint) }
                    true
                }.getOrDefault(false)
            }
            if (!ok) {
                // 回退：线性氛围渐变，绝不让页面崩
                drawRect(
                    brush = Brush.linearGradient(
                        listOf(pal.deep, pPrim.copy(alpha = 0.6f), pSec.copy(alpha = 0.5f), pal.deep),
                        start = Offset(0f, 0f), end = Offset(size.width, size.height),
                    ),
                    size = size,
                )
            }

            // 2) 闪粉粒子层（随流体旋涡缓缓流动 + 伪 3D 翻面高光）
            sgDrawFlakes(flakes, size.width, size.height, tSec, energy, beat)

            // 3) 歌词层：未唱=彩砂颗粒挂字形，已唱=珠光金点亮
            if (curLine != null && layout != null) {
                sgDrawLyrics(curLine, layout, glyphPts, posMs, lp, size.width, size.height, pPrim, pSec, pAcc,
                    effEnd = LyricStageMath.sweepEndMs(lines, idx))
            }

            // 4) 前景虚焦 bokeh 光斑
            sgDrawBokeh(size.width, size.height, tSec)
        }
    }
}

// 测量一行：返回 (TextLayoutResult, 左上角, 字号, 折行) 用简单结构
private data class SgLineLayout(
    val text: String,
    val result: TextLayoutResult,
    val topLeft: Offset,
    val fontSizePx: Float,
)

private fun sgMeasureLine(
    line: LyricLine?,
    w: Float,
    h: Float,
    measurer: TextMeasurer,
    isWide: Boolean,
    density: Float = 2.75f,
): SgLineLayout? {
    if (line == null) return null
    val txt = line.text
    if (txt.isBlank()) return null
    val base = h * (if (isWide) 0.135f else 0.092f)
    var fs = base
    // 限宽，超宽缩字号
    val approx = txt.length * fs * 1.02f
    val maxW = w * 0.86f
    if (approx > maxW) fs *= maxW / approx
    val style = TextStyle(
        fontSize = (fs / density).sp,
        fontWeight = FontWeight.Black,
    )
    val layout = measurer.measure(AnnotatedString(txt), style, maxLines = 2)
    val lw = layout.size.width.toFloat()
    val lh = layout.size.height.toFloat()
    val cx = w * 0.5f
    val cy = h * (if (isWide) 0.50f else 0.47f)
    return SgLineLayout(
        text = txt,
        result = layout,
        topLeft = Offset(cx - lw / 2f, cy - lh / 2f),
        fontSizePx = fs,
    )
}

// 用离屏小位图把整句画出来、按 alpha 抽样字形点；坐标归一化到 layout 区域
private fun sgSampleForLayout(layout: SgLineLayout?): FloatArray {
    if (layout == null) return FloatArray(0)
    val lr = layout.result
    val w = lr.size.width.coerceAtLeast(1)
    val h = lr.size.height.coerceAtLeast(1)
    // 小尺寸采样（宽 ~360）
    val scale = min(1f, 360f / w)
    val bw = max(1, (w * scale).toInt())
    val bh = max(1, (h * scale).toInt())
    val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
    val cv = AndroidCanvas(bmp)
    val p = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG)
    p.color = android.graphics.Color.WHITE
    p.textSize = (layout.fontSizePx * scale).coerceAtLeast(6f)
    p.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    // 多行：按原行宽比例手动逐行画
    val text = layout.text
    val lineCount = lr.lineCount
    // 用 TextLayoutResult 的真实基线把每一行画到离屏位图，避免手算 y 漂移错行
    for (li in 0 until lineCount) {
        val s = lr.getLineStart(li)
        val e = lr.getLineEnd(li, visibleEnd = true)
        val seg = text.substring(s.coerceIn(0, text.length), e.coerceIn(0, text.length)).trimEnd('\n')
        if (seg.isEmpty()) continue
        val baseline = lr.getLineBaseline(li) * scale
        cv.drawText(seg, 0f, baseline, p)
    }
    val arr = sgSampleGlyphPoints(bmp, 2200)
    bmp.recycle()
    return arr
}

private fun DrawScope.sgDrawFlakes(
    flakes: List<SgFlake>,
    w: Float, h: Float, tSec: Float, energy: Float, beat: Float,
) {
    // 解析 curl 旋涡向量场（curl-noise 近似：sin/cos 叠加）
    for (f in flakes) {
        val ph = f.phase + tSec * f.drift * 0.32f
        val swirlX = sin((f.by * 5.0f + tSec * 0.13f) * 1.31f + f.by * 2.1f) + cos(f.bx * 4.7f - tSec * 0.18f)
        val swirlY = cos((f.bx * 4.3f + tSec * 0.11f) * 1.17f) + sin(f.by * 5.3f + tSec * 0.21f)
        val x = ((f.bx + swirlX * 0.030f + sin(ph) * 0.012f) % 1f + 1f) % 1f * w
        val y = ((f.by + swirlY * 0.030f + cos(ph * 0.8f) * 0.012f) % 1f + 1f) % 1f * h

        // 伪 3D 翻面高光：法线倾角随时间旋转
        val ang = tSec * f.spin * 1.9f + f.phase
        val cosA = cos(ang)
        val spec = max(0f, cosA).pow(24f)
        val glint = max(0f, cosA - 0.78f) / 0.22f

        val baseCol = when (f.hue) {
            0 -> Color(0xFFFFD36B)
            1 -> Color(0xFFFF8ED4)
            2 -> Color(0xFF7BE8FF)
            3 -> Color(0xFFB68CFF)
            else -> Color(0xFFEAF2FF)
        }
        val a = (if (f.layer == 0) 0.55f + 0.45f * spec else 0.34f + 0.50f * abs(cosA)).coerceIn(0f, 1f)
        val r = f.size * (1f + 0.25f * spec)

        // 彩色金属片底
        drawCircle(baseCol.copy(alpha = a * 0.72f), r, Offset(x, y))
        // 迎光爆闪
        if (spec > 0.05f) {
            drawCircle(Color.White.copy(alpha = (spec * 0.95f).coerceAtMost(1f)), r * 1.25f, Offset(x, y))
            // 4 芒十字星
            if (glint > 0.12f) {
                val len = r * (2.4f + 3.2f * glint)
                drawLine(
                    Color.White.copy(alpha = 0.9f * glint), Offset(x - len, y), Offset(x + len, y),
                    strokeWidth = 1.1f,
                )
                drawLine(
                    Color.White.copy(alpha = 0.9f * glint), Offset(x, y - len), Offset(x, y + len),
                    strokeWidth = 1.1f,
                )
            }
        }
        // 节拍轻微提亮
        if (beat > 0.4f && f.layer == 0) {
            drawCircle(Color(0xFFFFF3C0).copy(alpha = 0.15f * beat), r * 1.6f, Offset(x, y))
        }
        // energy 加速：往中央流场微吸
        if (energy > 0.8f) {
            drawCircle(Color(0xFFFFF8E0).copy(alpha = 0.06f), r * 0.5f, Offset(x, y))
        }
    }
}

private fun DrawScope.sgDrawLyrics(
    line: LyricLine,
    layout: SgLineLayout,
    pts: FloatArray,
    posMs: Long,
    lp: Float,
    w: Float, h: Float,
    pPrim: Color, pSec: Color, pAcc: Color,
    effEnd: Long = line.endMs,
) {
    val lr = layout.result
    val lw = lr.size.width.toFloat()
    val lh = lr.size.height.toFloat()
    val ox = layout.topLeft.x
    val oy = layout.topLeft.y
    val sung = LyricStageMath.sweepOverallProgress(line, posMs, effEnd)
    val sungChars = (line.text.length * sung).toInt().coerceIn(0, line.text.length)

    // 已唱比例按像素裁切（373：真实字形边界像素，不再是字数比例）
    val fracX = if (lw > 0f) (sweepPixelX(line, posMs, effEnd, lr, 0f) / lw).coerceIn(0f, 1f) else sung
    val clipX = ox + lw * fracX

    // (a) 未唱：奶油白填充 + 一圈细窄深蓝紫描边（在亮青/深紫流体上都清清楚楚）
    val nc = drawContext.canvas.nativeCanvas
    val strkPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        style = AndroidPaint.Style.STROKE
        strokeWidth = layout.fontSizePx.coerceAtMost(lh * 0.28f) * 0.07f
        strokeJoin = AndroidPaint.Join.ROUND
        color = android.graphics.Color.argb(0x8F, 0x18, 0x12, 0x33)
    }
    // 用 nativeCanvas 描边整句：按 TextLayoutResult 的行基线逐行画
    for (li in 0 until lr.lineCount) {
        val s = lr.getLineStart(li)
        val e = lr.getLineEnd(li, visibleEnd = true)
        val seg = line.text.substring(s.coerceIn(0, line.text.length), e.coerceIn(0, line.text.length)).trimEnd('\n')
        if (seg.isEmpty()) continue
        strkPaint.textSize = layout.fontSizePx
        nc.drawText(seg, ox + lr.getLineLeft(li), oy + lr.getLineBaseline(li), strkPaint)
    }
    drawText(
        textLayoutResult = lr,
        color = Color(0xFFFFF8E7),
        topLeft = layout.topLeft,
    )
    // 已唱：高饱和珠光白 + 暖金叠光（clip 只画已唱区）
    if (sung > 0f) {
        clipRect(left = 0f, top = 0f, right = clipX, bottom = h.toFloat()) {
            // 外发光层
            drawText(
                textLayoutResult = lr,
                color = Color(0xFFFFE9A8).copy(alpha = 0.30f),
                topLeft = Offset(ox, oy + 1.5f),
            )
            drawText(
                textLayoutResult = lr,
                color = Color(0xFFFFD37A).copy(alpha = 0.45f),
                topLeft = layout.topLeft,
            )
            // 主体暖金珠光
            drawText(
                textLayoutResult = lr,
                color = Color(0xFFFFE9A8),
                topLeft = layout.topLeft,
            )
            drawText(
                textLayoutResult = lr,
                color = Color(0xFFFFFCEC),
                topLeft = layout.topLeft,
            )
            // 金色高光带（贴顶）
            drawText(
                textLayoutResult = lr,
                color = Color(0xFFFFE18A).copy(alpha = 0.55f),
                topLeft = Offset(ox, oy - 2f),
            )
        }
    }

    // (b) 彩砂颗粒挂在字形上：未唱在轮廓，已唱收紧点亮
    if (pts.isNotEmpty()) {
        val n = pts.size / 2
        val fph = posMs / 1000f
        for (i in 0 until n) {
            val ux = pts[i * 2]
            val uy = pts[i * 2 + 1]
            val px = ox + ux * lw
            val py = oy + uy * lh
            // 呼吸抖动
            val jx = sin(fph * 2.3f + i * 0.71f) * (1.3f + 1.6f * (1f - lp))
            val jy = cos(fph * 1.9f + i * 0.53f) * (1.3f + 1.6f * (1f - lp))
            val isSung = ux * line.text.length <= sungChars
            if (isSung) {
                // 唱到的颗粒：珠光金 + 收缩到字形
                val r = 0.8f + 1.0f * (0.5f + 0.5f * sin(fph * 6f + i))
                drawCircle(Color(0xFFFFF3C0).copy(alpha = 0.9f), r, Offset(px + jx * 0.15f, py + jy * 0.15f))
            } else {
                // 未唱：砂粒只做字缘星尘，弱化（不得盖住未唱字字芯）
                val ch = 0.55f + 0.45f * sin(fph * 3.1f + i * 1.3f)
                val col = if (i % 3 == 0) pAcc else if (i % 3 == 1) Color(0xFFDDEBFF) else pSec
                drawCircle(col.copy(alpha = 0.10f + 0.10f * ch), 0.5f + 0.4f * ch, Offset(px + jx, py + jy))
            }
        }
    }

    // (c) 唱完退场：台词颗粒化砂飘散（用 lp 接近 1 的尾巴）
    val fadeOut = LyricStageMath.smoothStep(0.86f, 1f, lp)
    if (fadeOut > 0.01f && pts.isNotEmpty()) {
        val n = min(pts.size / 2, 420)
        for (i in 0 until n) {
            val ux = pts[i * 2]
            val uy = pts[i * 2 + 1]
            val scatter = fadeOut * (30f + 120f * (0.4f + 0.6f * sgHash(i, 5)))
            val dir = sgHash(i, 17) * SG_TAU
            val px = ox + ux * lw + cos(dir) * scatter
            val py = oy + uy * lh + sin(dir) * scatter - 36f * fadeOut
            val a = (1f - fadeOut).coerceIn(0f, 1f) * 0.7f
            if (a > 0.02f) {
                drawCircle(pAcc.copy(alpha = a), 1.2f, Offset(px, py))
            }
        }
    }
}

private fun DrawScope.sgDrawBokeh(w: Float, h: Float, tSec: Float) {
    // 前景虚焦 bokeh 光斑
    for (i in 0 until 14) {
        val hx = sgHash(i * 11 + 2, 5)
        val hy = sgHash(i * 13 + 9, 19)
        val drift = (tSec * (0.014f + 0.01f * hx)) % 1f
        val x = hx * w + sin(tSec * 0.4f + i) * 26f
        val y = ((hy + drift) % 1f) * h
        val r = (18f + 36f * hy) * (if (i % 4 == 0) 1.4f else 1f)
        drawCircle(Color.White.copy(alpha = 0.055f + 0.03f * hx), r, Offset(x, y))
        drawCircle(Color(0xFFFFE4B0).copy(alpha = 0.03f), r * 0.55f, Offset(x, y))
    }
}
