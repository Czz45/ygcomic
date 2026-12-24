// Ported/adapted from Zilux2 (AGPL-3.0) — original: web/src/ui/moonfallStage.ts,
// moonfallCamera.ts, moonfallPalette.ts, moonfallScore.ts, moonfallSettings.ts
// Adapted to Jetpack Compose + AGSL RuntimeShader (no textures, procedural only):
// night sky / giant moon (phase = song progress) on GPU, 3D spiral golden stairway
// projection + lyric sweep on the native Canvas.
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import android.graphics.Paint as AndroidPaint
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

// ───────────────────────────────────────────────────────────────────────────────
// 月落星阶 (MOON_STAIRWAY) —— 巨月当空 / 3D 螺旋金阶推进 / 逐词扫光 + 星尘升月
// ───────────────────────────────────────────────────────────────────────────────

private const val MS_TAU = 6.2831853f
private const val MS_N = 80                 // moonfallStage N=80
private const val MS_PITCH = 2.11f          // moonfallStage pitch
private const val MS_WORLD_IMAGES = 48f     // worldLength
private const val MS_ORBIT_PERIOD = 52f + 15.6f

// 月金配色 (moonfall palettes[0] 月金: gold 255,211,108 / pale 255,243,190)
private val MS_GOLD = Color(0xFFFFD36C)
private val MS_PALE = Color(0xFFFFF3BE)
private val MS_INK_BLUE = Color(0xFF77A4F8)
private val MS_AMBER = Color(0xFFE7A63D)

private fun msMix(a: Color, b: Color, t: Float): Color {
    val k = t.coerceIn(0f, 1f)
    return Color(
        red = a.red + (b.red - a.red) * k,
        green = a.green + (b.green - a.green) * k,
        blue = a.blue + (b.blue - a.blue) * k,
        alpha = a.alpha + (b.alpha - a.alpha) * k,
    )
}

private fun msHash(seed: Int, salt: Int): Float {
    var x = seed * 374761393 + salt * 668265263
    x = (x xor (x ushr 13)) * 1274126177
    x = x xor (x ushr 16)
    return ((x ushr 8) and 0xFFFFFF) / 16777216f
}

// ── AGSL：深邃星空 + 巨月球面 + 月相（Lambert 晨昏线）+ 月晕 + 体积雾光霭 ──────

private val MS_AGSL = """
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
uniform float u_phase;
uniform float u_moonX;
uniform float u_moonY;
uniform float u_moonR;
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
        p = p * 2.03 + float2(17.3, 9.1);
        a *= 0.5;
    }
    return s;
}

// 星点层：每格最多一颗确定性星，闪烁
float starLayer(float2 uv, float scale, float seed, float t) {
    float2 g = uv * scale;
    float2 id = floor(g);
    float2 f = fract(g) - 0.5;
    float h = hash21(id + seed);
    float h2 = hash21(id + seed + 19.7);
    float2 pos = float2(h - 0.5, h2 - 0.5) * 0.72;
    float d = length(f - pos);
    float tw = 0.6 + 0.4 * sin(t * (1.5 + h * 3.0) + h2 * 40.0);
    float size = 0.045 + 0.10 * h2;
    return smoothstep(size, 0.0, d) * tw * (0.35 + 0.65 * h);
}

// 月球表面：月海暗斑 + 环形山坑纹
float moonSurface(float2 sp) {
    float n1 = fbm(sp * 3.2 + float2(4.0, 1.3));
    float n2 = fbm(sp * 8.4 + float2(11.0, 5.0));
    float mare = smoothstep(0.42, 0.66, n1);
    float crater = smoothstep(0.72, 0.92, n2) * 0.45;
    float fine = vnoise(sp * 26.0) * 0.10;
    return 0.82 - mare * 0.38 - crater * 0.20 - fine;
}

// 月相遮罩：cos(phase) 决定明暗交界（月相随歌曲进度从娥眉走向圆满）
float lunarMask(float2 sp, float phase) {
    float x = sp.x;
    float k = cos(phase);
    // 明暗交界在 |x| < |k| 区间内是一条椭圆弧
    float edge = k;
    float lit;
    if (k >= 0.0) {
        lit = smoothstep(edge - 0.06, edge + 0.06, x);
    } else {
        lit = 1.0 - smoothstep(edge - 0.06, edge + 0.06, x);
    }
    // 边缘羽化
    return mix(lit, 1.0, 0.0);
}

half4 main(float2 fragCoord) {
    float2 res = u_res;
    float2 uv = fragCoord / res;
    float asp = res.x / res.y;
    // 以屏幕单位做星空（y 向上）
    float2 p = float2((uv.x - 0.5) * asp, uv.y - 0.5);
    float t = u_time;

    // 夜空底色：深蓝~靛 (moonfall sky 01041b)
    float3 sky = float3(0.008, 0.020, 0.085);
    float3 high = float3(0.016, 0.040, 0.16);
    float vert = smoothstep(0.0, 1.0, uv.y);
    float3 col = mix(sky, high, vert * 0.75);

    // 银河带：斜向星云 fbm
    float2 bandUV = float2(p.x * 1.25 + p.y * 0.35, p.y * 2.0 - p.x * 0.5);
    float neb = fbm(bandUV * 1.8 + float2(t * 0.012, 0.0));
    float neb2 = fbm(bandUV * 4.2 - float2(0.0, t * 0.02) + 7.0);
    float band = smoothstep(0.34, 0.78, neb) * (0.45 + 0.55 * neb2);
    float3 nebCol = mix(u_cSecondary * 0.55, u_cAccent * 0.4, neb2);
    col += nebCol * band * (0.30 + 0.25 * u_energy);

    // 多层视差星野
    float s1 = starLayer(p, 62.0, 1.0, t * 1.15);
    float s2 = starLayer(p + 0.37, 148.0, 7.0, t * 0.85);
    float s3 = starLayer(p * 1.0 + float2(0.61, 0.23), 290.0, 13.0, t * 1.4);
    float stars = s1 * 0.95 + s2 * 0.55 + s3 * 0.32;
    col += float3(0.74, 0.82, 1.0) * stars;

    // 淡流星：偶发斜线
    float mt = fract(t * 0.11);
    float mline = smoothstep(0.0, 0.004, mt) * smoothstep(0.03, 0.0, mt);
    float md = abs((p.x - 0.25) * 1.1 - (p.y + 0.22) * 0.9);
    float mstreak = md < 0.004 ? smoothstep(0.004, 0.0, md) : 0.0;
    float mmask = smoothstep(-0.25, 0.18, t * 0.11 - floor(t * 0.11));
    col += float3(0.8, 0.9, 1.0) * mstreak * mline * mmask * 0.7;

    // ── 巨月 ────────────────────────────────────────────────────────────────
    float2 mc = float2((u_moonX - 0.5) * asp, u_moonY - 0.5);
    float2 md2 = (p - mc) / max(u_moonR, 0.0001);
    float r2 = dot(md2, md2);
    float rl = length(md2);

    // 月晕：层层散射
    float halo = exp(-rl * 2.6) * 0.55 + exp(-rl * 1.2) * 0.16;
    float3 haloCol = mix(u_cAccent, float3(0.5, 0.7, 1.0), 0.55);
    col += haloCol * halo * (0.42 + 0.34 * u_bass + 0.18 * u_beat);

    // 月面（球面法线光照）
    if (rl < 1.0) {
        float z = sqrt(max(0.0, 1.0 - r2));
        // 球面法线 → 光照方向随月相相位
        float phaseAng = u_phase;
        float3 lightDir = normalize(float3(sin(phaseAng), -0.22, cos(phaseAng)));
        float3 nrm = float3(md2.x, md2.y, z);
        float lam = max(dot(nrm, lightDir), 0.0);
        lam = pow(lam, 0.8);

        float surf = moonSurface(md2);
        float3 moonLit = mix(float3(1.0, 0.86, 0.42), float3(1.0, 0.98, 0.88), surf);
        moonLit *= (0.55 + 0.65 * surf);

        // 月相遮罩（明暗交界）
        float mlit = lunarMask(float2(md2.x, md2.y), u_phase);
        float sun = lam * mlit;

        float rim = pow(1.0 - z, 3.0);
        float3 moonCol = moonLit * sun;
        moonCol += float3(1.0, 0.95, 0.75) * rim * sun * 0.55;
        // 未照到的月面留一点暗蓝
        moonCol += float3(0.02, 0.05, 0.14) * (1.0 - sun);

        float aa = smoothstep(1.0, 0.985, rl);
        col = mix(col, moonCol, aa);
        col += moonCol * 0.30 * halo * aa;
    }

    // 地平线光霭 + 体积月雾
    float horizon = exp(-abs(uv.y - 0.90) * 7.0) * 0.55;
    float mist = fbm(float2(p.x * 2.1, uv.y * 3.4 - t * 0.05)) * horizon;
    col += float3(0.12, 0.20, 0.44) * mist * (0.6 + 0.5 * u_energy);

    // 底部暗角压暗 + 换句冲击波亮环
    float vig = 1.0 - 0.5 * smoothstep(0.42, 1.1, length(p * float2(1.0, 0.9)));
    col *= vig;
    col += float3(0.5, 0.42, 0.3) * u_transition * 0.10;

    return half4(half3(clamp(col, 0.0, 1.0)), 1.0);
}
"""

// ── 3D 螺旋金阶的数学（moonfallStage: stepY/radius/orbit + moonfallCamera projection） ──

private class MstarCam(
    val x: Float, val y: Float, val z: Float,
    val yaw: Float, val pitch: Float, val roll: Float,
    val f: Float, val cx: Float, val cy: Float,
) {
    // moonfallCamera.view: 世界坐标 → 相机坐标（a=side, b=up, depth）
    fun view(X: Float, Y: Float, Z: Float): FloatArray {
        val dx = X - x
        val dy = Y - y
        val dz = Z - z
        val cs = cos(yaw); val sn = sin(yaw)
        val side = cs * dx - sn * dz
        val forward = cs * dz + sn * dx
        val k = cos(pitch); val s = sin(pitch)
        val up = k * dy - s * forward
        val depth = s * dy + k * forward
        val cb = cos(roll); val sb = sin(roll)
        return floatArrayOf(cb * side - sb * up, sb * side + cb * up, depth)
    }

    // projectView → [sx, sy, scale, depth]
    fun projectView(a: Float, b: Float, depth: Float): FloatArray {
        val scale = f / max(0.09f, depth)
        return floatArrayOf(cx + a * scale, cy + b * scale, scale, depth)
    }

    fun project(X: Float, Y: Float, Z: Float): FloatArray {
        val v = view(X, Y, Z)
        return projectView(v[0], v[1], v[2])
    }
}

// 月落星阶的稀疏视图状态（从帧内参数+时间推的场景常量）
private class MstarScene(
    val cam: MstarCam,
    val turn: Float,          // helix 旋转相位
    val travel: Float,        // 阶梯整体推进（步数偏移）
    val time: Float,          // 秒
    val helixZ: Float,
)

// 构造螺旋相机：按 moonfallStage 原版 createDescent（stairsOnly）默认参数
// 相机固定在螺旋中轴上，沿 Y 轴匀速下降并始终抬头（pitch=90°）看前方的金阶。
private fun msBuildScene(
    posMs: Long, curIndex: Int, lineProgress: Float, w: Float, h: Float, durationMs: Long,
): MstarScene {
    val t = posMs / 1000f
    val turn = t * 4f * (PI.toFloat() / 180f)           // settings.spin = 4°/s
    val helixZ = 0f
    val camY = -1.82f + t * 0.21f                       // axialSpeed = 0.0035 * 60%
    val unit = min(h, w / 1.6f)                         // 原版 unit = min(H, W / 1.6)
    val cam = MstarCam(
        x = 0f, y = camY, z = 0f,
        yaw = 0f, pitch = PI.toFloat() / 2f, roll = 0f,
        f = 1.32f * unit, cx = w * 0.5f, cy = h * 0.49f,
    )
    return MstarScene(cam = cam, turn = turn, travel = 0f, time = t, helixZ = helixZ)
}

// 阶梯高度场（moonfallStage.stepY）
private fun msStepY(q: Float, waveT: Float): Float {
    val wave = waveT                       // 原版速度 100%：wave = t * speed * 0.01 = t
    return (q * MS_PITCH) / MS_N +
        0.65f * (0.116f * sin(0.142f * q - 1.46f * wave) + 0.027f * sin(0.327f * q + 0.91f * wave))
}

// 阶梯半径（moonfallStage.radius）
private fun msRadius(q: Float, phase: Float): Float {
    return 0.455f + (0.6f + 0.048f * cos(2f * q * (MS_TAU / MS_N) - phase) +
        0.036f * sin(q * (MS_TAU / MS_N) * 3f + phase * 2f))
}

// 投一个螺旋台阶点：q=步号，r=半径，dy=加高，da=角度偏移
private fun msOrbit(sc: MstarScene, q: Float, r: Float, dy: Float = 0f, da: Float = 0f): FloatArray {
    val a = q * (MS_TAU / MS_N) + sc.turn + da
    return sc.cam.project(r * cos(a), msStepY(q, sc.time) + dy, sc.helixZ - r * sin(a))
}

private fun DrawScope.msFillPoly(pts: List<FloatArray>, color: Color) {
    if (pts.size < 3) return
    val path = Path()
    path.moveTo(pts[0][0], pts[0][1])
    for (i in 1 until pts.size) path.lineTo(pts[i][0], pts[i][1])
    path.close()
    drawPath(path, color)
}

private fun DrawScope.msLine(a: FloatArray, b: FloatArray, w: Float, color: Color) {
    if (color.alpha <= 0.01f) return
    drawLine(color, Offset(a[0], a[1]), Offset(b[0], b[1]), strokeWidth = max(0.6f, w))
}

// 原版 moonfallStage 的 smooth(a,b,t): x=clamp((t-a)/(b-a)) 的 smoothstep
private fun msSmooth(a: Float, b: Float, t: Float): Float {
    val x = ((t - a) / (b - a)).coerceIn(0f, 1f)
    return x * x * (3f - 2f * x)
}

// 画 3D 螺旋金阶（moonfallStage drawTread 的简化高还原版）
// 原版 alpha/shade: alpha = smooth(0.16,0.53,min(a,b,mid).depth) * smooth(7.5,2.2,mid.depth)
//                   shade = alpha * (0.54 + 0.46*near) * base(52%) * 0.01
private fun DrawScope.msDrawStairway(
    sc: MstarScene, w: Float, h: Float, energy: Float, beat: Float,
    gold: Color, pale: Color, amber: Color, inkBlue: Color,
) {
    // 阶梯半径的相位（原版 radius() 用 time 的 sin 项，简化为 0）
    val rad = MS_TAU / MS_N

    data class Tread(val q: Float, val depth: Float, val a: FloatArray, val b: FloatArray,
                     val mid: FloatArray, val main: Boolean, val alpha: Float)

    val list = ArrayList<Tread>(110)
    // 原版 stairsOnly: axisStart = floor((shaftY * N) / pitch) - 68，台阶按绝对步号流式铺开
    val baseQ = floor((sc.cam.y * MS_N) / MS_PITCH) - 8f
    for (k in -2..46) {
        val q = baseQ + k
        val r = msRadius(q, sc.turn * 0.5f)
        val a = msOrbit(sc, q, 0.455f)
        val b = msOrbit(sc, q, r)
        val mid = msOrbit(sc, q, 0.82f)
        val minD = min(min(a[3], b[3]), mid[3])
        // 原版 alpha（stairsOnly 分支；entrance 项默认 1）
        val alpha = msSmooth(0.16f, 0.53f, minD) * msSmooth(7.5f, 2.2f, mid[3])
        if (alpha < 0.002f) continue
        val n = ((q.toInt() % MS_N) + MS_N) % MS_N
        list.add(Tread(q, mid[3], a, b, mid, n % 5 == 0, alpha))
    }
    list.sortByDescending { it.depth }

    for (tr in list) {
        val q = tr.q
        val r = msRadius(q, sc.turn * 0.5f)
        val a = tr.a; val b = tr.b; val mid = tr.mid
        val alpha = tr.alpha
        // shade: near 用深度反推（原版 near = clamp((focus[3]-mid[3])*0.61+0.66)）
        val near = ((1.6f - tr.depth) * 0.61f + 0.66f).coerceIn(0f, 1f)
        val shade = alpha * (0.54f + 0.46f * near) * 0.52f

        // 主阶金线宽（原版 w = min(h*4, mid[2]*0.00352) * line(90%)）
        val lw = min(h * 4f, mid[2] * 0.00352f) * 0.90f

        // 原版还带角度偏移 z 的上下沿点 A/B（主面用）
        val zAng = rad * 0.78f
        val A = msOrbit(sc, q, 0.455f, 0f, zAng)
        val B = msOrbit(sc, q, r, 0f, zAng)

        val downY = (msStepY(q + 1f, sc.time) - msStepY(q, sc.time)) * 0.84f
        val L = msOrbit(sc, q, 0.455f, downY)
        val R = msOrbit(sc, q, r, downY)

        // 1) 踏面: [a,b,B,A] 玻璃面色
        if (tr.main) {
            msFillPoly(listOf(a, b, B, A), Color(0xFF173B7C).copy(alpha = shade * 1.4f))
        } else {
            msFillPoly(listOf(a, b, B, A), Color(0xFF0F2559).copy(alpha = shade * 0.8f))
        }
        // 2) 立面 riser: [b,B,R,?] 简化用 [b,B,R]
        msFillPoly(listOf(b, B, R), Color(0xFFA78241).copy(alpha = shade * 0.52f))
        // 3) 踏下台阶面 [a,b,R,L]
        msFillPoly(listOf(a, b, R, L), Color(0xFF443F41).copy(alpha = shade * 0.55f))

        // 4) L→R 边缘 （amber）
        msLine(L, R, lw * 0.47f, amber.copy(alpha = shade * 0.64f))
        // 5) 竖向边 a→L, b→R（pale）
        msLine(a, L, lw * 0.8f, pale.copy(alpha = shade))
        msLine(b, R, lw * 0.8f, pale.copy(alpha = shade))
        // 6) b→B gold, A→B pale
        msLine(b, B, lw * 0.68f, gold.copy(alpha = shade * 0.75f))
        msLine(A, B, lw * 0.5f, pale.copy(alpha = shade * 0.63f))

        // 7) 前缘主金线: 内→外（主阶更粗）
        if (tr.main) {
            val inner = msOrbit(sc, q, 0.455f - 0.015f)
            val outer = msOrbit(sc, q, r + 0.082f)
            msLine(inner, outer, lw * 2.02f, pale.copy(alpha = shade))
            // 波珠 + 辉光
            val beadR = 0.465f + (r - 0.05f - 0.465f) * (0.5f + 0.5f * sin(sc.time * 1.67f - q * 0.16f))
            val runner = msOrbit(sc, q, beadR)
            drawCircle(pale.copy(alpha = shade * 0.94f), lw * 1.48f, Offset(runner[0], runner[1]))
            drawCircle(gold.copy(alpha = shade * 0.25f), lw * 5f, Offset(runner[0], runner[1]))
            drawCircle(pale.copy(alpha = shade), lw * 1.84f, Offset(outer[0], outer[1]))
            drawCircle(pale.copy(alpha = shade), lw * 1.31f, Offset(inner[0], inner[1]))
        } else {
            val inner = msOrbit(sc, q, 0.455f - 0.055f)
            val outer = msOrbit(sc, q, r + 0.013f)
            msLine(inner, outer, lw * 1.46f, pale.copy(alpha = shade * 0.92f))
            // 外沿点光
            drawCircle(pale.copy(alpha = shade * 0.9f), lw * 0.9f, Offset(outer[0], outer[1]))
        }

        // 波峰闪光（原版 crest → glint）
        val wave = (MS_TAU * q) / (0.49f * 105f) - sc.time * 0.017f * 100f
        val crest = (0.5f + 0.5f * sin(wave)).pow(10f * 100f / 95f)
        if (crest > 0.05f) {
            drawCircle(pale.copy(alpha = 0.30f * crest * alpha), lw * 5f, Offset(mid[0], mid[1]))
        }
    }
}

// 金阶上飘升的星尘（逐词点亮时从字上飞升飘向月亮）
private fun DrawScope.msDrawStarDust(
    sc: MstarScene, posMs: Long, w: Float, h: Float, energy: Float,
    gold: Color, pale: Color, moonX: Float, moonY: Float,
) {
    val t = posMs / 1000f
    val count = 70
    for (i in 0 until count) {
        val seed = msHash(i * 23 + 5, 91)
        val v = msHash(i * 31 + 11, 47)
        // 从金阶底部飞升向月亮（左→右向月心）
        val prog = (t * (0.12f + 0.22f * seed) + v) % 1f
        val x = w * (0.12f + 0.76f * seed) + (moonX - w * 0.5f) * prog * 0.5f
        val y = h * (0.95f - prog * 0.80f)
        val a = (sin(prog * PI.toFloat()).coerceAtLeast(0f)) * (0.55f + 0.35f * energy)
        val r = (1.0f + 2.0f * v) * (0.6f + 0.6f * sin(t * 2f + i))
        drawCircle(pale.copy(alpha = a * 0.85f), r, Offset(x, y))
        drawCircle(gold.copy(alpha = a * 0.4f), r * 2.4f, Offset(x, y))
    }
}

// ── 歌词层：巨型暖金/月白 + 逐词 clip 扫光 + 蒙版暗晕衬底 ──────────────────────

private class MsLineLayout(
    val text: String,
    val result: TextLayoutResult,
    val topLeft: Offset,
    val fontSizePx: Float,
)

private fun msMeasureLine(
    line: LyricLine?, w: Float, h: Float, measurer: TextMeasurer, density: Float, isWide: Boolean,
): MsLineLayout? {
    if (line == null) return null
    val txt = line.text
    if (txt.isBlank()) return null
    var fs = h * (if (isWide) 0.130f else 0.088f)
    val approx = txt.length * fs * 1.02f
    val maxW = w * 0.84f
    if (approx > maxW) fs *= maxW / approx
    val style = TextStyle(
        fontSize = (fs / density).sp,
        fontWeight = FontWeight.Black,
        lineHeight = (fs * 1.18f / density).sp,
    )
    val layout = measurer.measure(AnnotatedString(txt), style, maxLines = 2)
    val lw = layout.size.width.toFloat()
    val lh = layout.size.height.toFloat()
    val cx = w * 0.5f
    val cy = h * (if (isWide) 0.56f else 0.62f)
    return MsLineLayout(txt, layout, Offset(cx - lw / 2f, cy - lh / 2f), fs)
}

private fun DrawScope.msDrawLyrics(
    line: LyricLine, lay: MsLineLayout, posMs: Long,
    gold: Color, pale: Color, accent: Color,
) {
    val lr = lay.result
    val lw = lr.size.width.toFloat()
    val ox = lay.topLeft.x
    val oy = lay.topLeft.y
    val sung = LyricStageMath.sweepOverallProgress(line, posMs)

    // (0) 柔和暗色光晕衬底（不是圆角框）——保证文字对比度
    val cxp = ox + lw / 2f
    val cy = oy + lr.size.height / 2f
    drawCircle(
        Brush.radialGradient(
            listOf(Color(0xAA020920), Color(0x88020920), Color.Transparent),
            center = Offset(cxp, cy), radius = max(lw * 0.62f, lay.fontSizePx * 2.2f),
        ),
        radius = max(lw * 0.62f, lay.fontSizePx * 2.2f), center = Offset(cxp, cy),
    )

    // (1) 未唱：月白半透明
    drawText(textLayoutResult = lr, color = pale.copy(alpha = 0.32f), topLeft = lay.topLeft)

    // (2) 已唱：暖金高光（clipRect 裁到已唱字符区间）
    val clipX = ox + lw * sung
    if (sung > 0f) {
        clipRect(left = 0f, top = 0f, right = clipX, bottom = 0f + 99999f) {
            drawText(textLayoutResult = lr, color = gold.copy(alpha = 0.28f), topLeft = Offset(ox, oy + 2f))
            drawText(textLayoutResult = lr, color = gold.copy(alpha = 0.45f), topLeft = Offset(ox - 1f, oy))
            drawText(textLayoutResult = lr, color = gold.copy(alpha = 0.45f), topLeft = Offset(ox + 1f, oy))
            drawText(textLayoutResult = lr, color = Color(0xFFFFF6D8), topLeft = lay.topLeft)
            drawText(textLayoutResult = lr, color = pale.copy(alpha = 0.85f), topLeft = Offset(ox, oy - 1.5f))
        }
    }

    // (3) 扫描光带：正在唱的那个字符处一条竖向微亮光条
    val sweepX = ox + lw * sung
    if (sung > 0.001f && sung < 0.999f) {
        drawRect(
            Brush.horizontalGradient(
                listOf(Color.Transparent, gold.copy(alpha = 0.22f), Color.Transparent),
                startX = sweepX - lay.fontSizePx * 0.8f, endX = sweepX + lay.fontSizePx * 0.8f,
            ),
            topLeft = Offset(sweepX - lay.fontSizePx * 0.8f, oy),
            size = androidx.compose.ui.geometry.Size(lay.fontSizePx * 1.6f, lr.size.height.toFloat()),
        )
    }
}

@Composable
fun MoonStairwayStage(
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
        if (playing) while (true) withFrameNanos { tick = it }
    }
    val shader = remember { runCatching { android.graphics.RuntimeShader(MS_AGSL) }.getOrNull() }
    val shaderPaint = remember { AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG) }

    val pal = cover.palette
    // 金/月白主要来自 cover.palette，缺省是月金
    val gold = msMix(MS_GOLD, pal.accent, 0.35f)
    val pale = msMix(MS_PALE, pal.secondary, 0.25f)
    val amber = msMix(MS_AMBER, pal.primary, 0.30f)
    val inkBlue = msMix(MS_INK_BLUE, pal.secondary, 0.30f)

    BoxWithConstraints(modifier.fillMaxSize()) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()

        val curLine = lines.getOrNull(idx)
        val layout = remember(idx, w, h, curLine?.text) {
            msMeasureLine(curLine, w, h, measurer, density, isWide)
        }

        Canvas(
            Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { onSeek(idx) } }
        ) {
            tick
            val posMs = posProvider()
            val tSec = posMs / 1000f

            val lineDur = if (curLine != null) (curLine.endMs - curLine.beginMs).coerceAtLeast(1L) else 1L
            val lp = if (curLine != null) ((posMs - curLine.beginMs).toFloat() / lineDur).coerceIn(0f, 1f) else 0f
            val beatPhase = (posMs % 470L).toFloat() / 470f
            val beat = exp(-beatPhase * 5f) * (if (playing) 1f else 0.35f)
            val bass = (0.35f + 0.65f * lp).coerceIn(0f, 1f) * (0.6f + 0.4f * beat)
            val mid = (0.4f + 0.4f * sin(tSec * 1.7f) + 0.3f * lp).coerceIn(0f, 1f)
            val treble = (0.3f + 0.5f * abs(sin(tSec * 2.9f))).coerceIn(0f, 1f)
            val energy = (0.3f + 0.6f * lp + 0.3f * beat).coerceIn(0f, 1f)
            val trans = if (curLine != null) {
                (1f - ((posMs - curLine.beginMs).toFloat() / 700f).coerceIn(0f, 1f))
            } else 0f

            // 月相：songProg → 180°（娥眉）→ 360°（满月）
            val songProg = if (durationMs > 0L) (posMs.toFloat() / durationMs).coerceIn(0f, 1f) else lp
            val phase = (-PI * 0.5f + songProg * PI).toFloat() // -90°..90° 光照角度
            val moonX = (if (isWide) 0.78f else 0.76f).toFloat()
            val moonY = (if (isWide) 0.26f else 0.18f).toFloat()
            val moonR = (if (isWide) 0.30f else 0.36f).toFloat()

            // 1) AGSL 星空+巨月背景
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
                    shader.setFloatUniform("u_phase", phase)
                    shader.setFloatUniform("u_moonX", moonX)
                    shader.setFloatUniform("u_moonY", moonY)
                    shader.setFloatUniform("u_moonR", moonR)
                    shader.setFloatUniform("u_cPrimary", pal.primary.red, pal.primary.green, pal.primary.blue)
                    shader.setFloatUniform("u_cSecondary", pal.secondary.red, pal.secondary.green, pal.secondary.blue)
                    shader.setFloatUniform("u_cAccent", pal.accent.red, pal.accent.green, pal.accent.blue)
                    shaderPaint.shader = shader
                    drawIntoCanvas { it.nativeCanvas.drawRect(0f, 0f, size.width, size.height, shaderPaint) }
                    true
                }.getOrDefault(false)
            }
            if (!ok) {
                drawRect(
                    Brush.verticalGradient(listOf(Color(0xFF01041B), Color(0xFF0B1C5A), Color(0xFF143050))),
                    size = size,
                )
            }

            // 2) 3D 螺旋金阶（原生透视）
            val sc = msBuildScene(posMs, idx, lp, size.width, size.height, durationMs)
            msDrawStairway(sc, size.width, size.height, energy, beat, gold, pale, amber, inkBlue)

            // 3) 星尘升月
            msDrawStarDust(sc, posMs, size.width, size.height, energy, gold, pale,
                moonX * size.width, moonY * size.height)

            // 4) 歌词（大号暖金/月白逐词扫光）
            if (curLine != null && layout != null) {
                msDrawLyrics(curLine, layout, posMs, gold, pale, pal.accent)
            }

            // 5) 底部曲名小字
            if (trackTitle.isNotBlank()) {
                val st = TextStyle(fontSize = (size.height * 0.030f / density).sp, fontWeight = FontWeight.Medium)
                val tr = measurer.measure(AnnotatedString(trackTitle), st)
                drawText(tr, color = pale.copy(alpha = 0.50f), topLeft = Offset(24f, size.height - tr.size.height - 24f))
            }
        }
    }
}
