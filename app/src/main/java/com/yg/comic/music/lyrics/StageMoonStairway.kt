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
        // 球面法线 → 光照方向随月相相位（u_phase: 0=满月, 越大越缺）
        float phaseAng = u_phase;
        float3 lightDir = normalize(float3(sin(phaseAng), -0.22, cos(phaseAng)));
        float3 nrm = float3(md2.x, md2.y, z);
        float lam = max(dot(nrm, lightDir), 0.0);
        lam = pow(lam, 0.8);
        // 保留一点环境光：暗部仍能看出月面纹理（月亮始终是画面视觉中心）
        lam = max(lam, 0.16 + 0.10 * (1.0 - rl));

        float surf = moonSurface(md2);
        float3 moonLit = mix(float3(1.0, 0.86, 0.42), float3(1.0, 0.98, 0.88), surf);
        moonLit *= (0.55 + 0.65 * surf);

        float sun = lam;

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

// ── 3D 螺旋金阶的数学（自建透视相机：标准针孔投影 sx=cx+x/z*focal, sy=cy-y/z*focal） ──

private class MstarCam(
    val x: Float, val y: Float, val z: Float,
    val yaw: Float, val pitch: Float,
    val focal: Float, val cx: Float, val cy: Float,
) {
    // 世界 → 相机（view）坐标 [right, up, forward]
    fun view(X: Float, Y: Float, Z: Float): FloatArray {
        val dx = X - x
        val dy = Y - y
        val dz = Z - z
        val cs = cos(yaw); val sn = sin(yaw)
        val side = cs * dx - sn * dz
        val forward0 = cs * dz + sn * dx
        val k = cos(pitch); val s = sin(pitch)
        val up = k * dy - s * forward0
        val fwd = s * dy + k * forward0
        return floatArrayOf(side, up, fwd)
    }

    // 返回 [sx, sy, scale, depth]
    fun projectView(a: Float, b: Float, depth: Float): FloatArray {
        val d = max(0.06f, depth)
        val scale = focal / d
        return floatArrayOf(cx + a * scale, cy - b * scale, scale, depth)
    }

    fun project(X: Float, Y: Float, Z: Float): FloatArray {
        val v = view(X, Y, Z)
        return projectView(v[0], v[1], v[2])
    }
}

// 月落星阶的稀疏视图状态（从帧内参数+时间推的场景常量）
private class MstarScene(
    val cam: MstarCam,
    val turn: Float,          // helix 旋转相位（弧度）
    val time: Float,          // 秒
    val camStep: Float,       // 相机沿螺旋走过的步数
)

// 场景常量：螺旋阶梯几何（自建，非原版俯仰相机）
//  - 每步绕螺旋轴转 2π/MS_N，高度每步 MS_PITCH/MS_N，半径 ~0.55..0.95
//  - 相机永远在「下一段台阶的下方」，朝前上方看（pitch 约 28°），沿螺旋缓步爬升
//  - 这样近处台阶大、远处台阶小且密 —— 一条螺旋金阶盘旋上升到巨月前方
private const val MS_STEP_Y = 0.06f          // 每步升高（世界单位）: 一圈 80 步 = 4.8 高
private const val MS_TURNS = 1.9f           // 画多少圈
private const val MS_STEPS = (MS_N * MS_TURNS).toInt()   // 每圈 80 步
private const val MS_R_IN = 0.30f           // 内缘半径
private const val MS_R_OUT = 0.80f          // 外缘基准半径
private const val MS_CAM_Z = -4.0f          // 相机在螺旋轴前方的固定距离
private const val MS_CAM_PITCH = 0.25f

private fun msRadius(q: Float): Float =
    MS_R_OUT + 0.10f * cos(q * (MS_TAU / MS_N) * 2f)

private fun msBuildScene(
    posMs: Long, curIndex: Int, lineProgress: Float, w: Float, h: Float, durationMs: Long,
): MstarScene {
    val t = posMs / 1000f
    // 相机沿螺旋轴缓慢爬升：每秒 0.45 世界单位（=7.5 步/秒） + 逐句小推
    val camStep = t * 7.5f + lineProgress * 2.0f
    val camY = camStep * MS_STEP_Y + 1.0f
    val cam = MstarCam(
        x = 0f, y = camY, z = MS_CAM_Z,
        yaw = 0f,                                // 朝 +z，正对螺旋轴
        pitch = MS_CAM_PITCH,
        focal = h * 0.62f, cx = w * 0.5f, cy = h * 0.60f,
    )
    return MstarScene(cam = cam, turn = 0f, time = t, camStep = camStep)
}

// 阶梯高度场
private fun msStepY(q: Float): Float = q * MS_STEP_Y

// 投一个螺旋台阶点：q=步号，r=半径，dy=加高，da=角度偏移
private fun msOrbit(sc: MstarScene, q: Float, r: Float, dy: Float = 0f, da: Float = 0f): FloatArray {
    val a = q * (MS_TAU / MS_N) + sc.turn + da
    return sc.cam.project(r * cos(a), msStepY(q) + dy, r * sin(a))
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

// 画 3D 螺旋金阶：3D 透视投影（针孔），按深度从远到近（画家算法）。
// 每条台阶：4 点四边形踏面（暖金高光）+ 立面厚度（暗金古铜 #7A5A24）+ 前沿发光金线。
private fun DrawScope.msDrawStairway(
    sc: MstarScene, w: Float, h: Float, energy: Float, beat: Float,
    gold: Color, pale: Color, amber: Color, inkBlue: Color,
) {
    data class Tread(
        val q: Float, val depth: Float,
        val a: FloatArray, val b: FloatArray,       // 上表面 内缘 / 外缘（踏面后沿）
        val nearA: FloatArray, val nearB: FloatArray, // 上表面 前缘 内 / 外
        val riseA: FloatArray, val riseB: FloatArray, // 立面 下缘 内 / 外
        val lit: Float,
    )

    val list = ArrayList<Tread>(240)
    val baseQ = sc.camStep
    val firstQ = floor(baseQ) - 12f
    val lastDepth = 26f
    for (k in 0 until 240) {
        val q = firstQ + k
        val r = msRadius(q)
        val rIn = MS_R_IN
        val a = msOrbit(sc, q, rIn)
        val b = msOrbit(sc, q, r)
        if (a[3] < 0.05f || b[3] < 0.05f) continue
        if (a[3] > lastDepth || b[3] > lastDepth) continue
        val nearA = msOrbit(sc, q + 0.86f, rIn)
        val nearB = msOrbit(sc, q + 0.86f, r)
        val downY = -0.030f
        val riseA = msOrbit(sc, q + 0.86f, rIn, downY)
        val riseB = msOrbit(sc, q + 0.86f, r, downY)
        val depth = (a[3] + b[3]) * 0.5f
        val lit = (1f - (depth / 14f)).coerceIn(0.15f, 1f)
        list.add(Tread(q, depth, a, b, nearA, nearB, riseA, riseB, lit))
    }
    list.sortByDescending { it.depth }

    for (tr in list) {
        val depth = tr.depth
        // 近处亮、远处熄（雾化到星空里）
        val fog = (1f - msSmooth(8f, 22f, depth)).coerceIn(0f, 1f)
        val nearFade = msSmooth(0.15f, 0.5f, depth)
        val alpha = fog * nearFade * (0.55f + 0.45f * tr.lit) * (0.85f + 0.15f * energy)
        if (alpha < 0.003f) continue
        val scale = (tr.a[2] + tr.b[2]) * 0.5f
        val lw = (scale * 0.0055f).coerceIn(1.0f, 8f)

        // 1) 踏面：暖金高光面（从上表面四角 [a, b, nearB, nearA]）
        val slab = (1f - tr.lit * 0.55f)
        val faceCol = Color(
            red = (0.92f - 0.30f * slab).coerceIn(0f, 1f),
            green = (0.68f - 0.30f * slab).coerceIn(0f, 1f),
            blue = (0.28f - 0.16f * slab).coerceIn(0f, 1f),
            alpha = (0.70f * alpha).coerceIn(0f, 1f),
        )
        msFillPoly(listOf(tr.a, tr.b, tr.nearB, tr.nearA), faceCol)

        // 2) 立面（厚度）：暗金古铜 #7A5A24
        val riser = Color(0xFF7A5A24).copy(alpha = (0.80f * alpha).coerceIn(0f, 1f))
        msFillPoly(listOf(tr.nearA, tr.nearB, tr.riseB, tr.riseA), riser)
        val riserDark = Color(0xFF3C2B10).copy(alpha = (0.55f * alpha).coerceIn(0f, 1f))
        msFillPoly(listOf(tr.riseA, tr.riseB, tr.nearB, tr.nearA), riserDark)

        // 3) 前沿发光金线（前缘 内→外）
        msLine(tr.nearA, tr.nearB, lw * 1.5f, pale.copy(alpha = (0.95f * alpha).coerceIn(0f, 1f)))
        drawCircle(pale.copy(alpha = (0.85f * alpha).coerceIn(0f, 1f)), lw * 1.1f, Offset(tr.nearB[0], tr.nearB[1]))
        // 4) 踏面后沿细线（淡金）
        msLine(tr.a, tr.b, lw * 0.7f, amber.copy(alpha = (0.55f * alpha).coerceIn(0f, 1f)))
        // 5) 内侧竖边（内缘上下）
        msLine(tr.a, tr.nearA, lw * 0.6f, amber.copy(alpha = (0.45f * alpha).coerceIn(0f, 1f)))
        // 6) 立面底边
        msLine(tr.riseA, tr.riseB, lw * 0.5f, amber.copy(alpha = (0.35f * alpha).coerceIn(0f, 1f)))

        // 7) 辉光（节拍脉动）
        if (tr.lit > 0.65f) {
            val glowR = lw * (9f + 6f * beat)
            drawCircle(gold.copy(alpha = (0.10f * alpha * (0.5f + 0.5f * beat)).coerceIn(0f, 1f)), glowR, Offset(tr.nearB[0], tr.nearB[1]))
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
    var fs = if (isWide) h * 0.108f else 44f * density
    val approx = txt.length * fs * 1.02f
    val maxW = w * 0.88f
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
    val cy = h * (if (isWide) 0.60f else 0.64f)
    return MsLineLayout(txt, layout, Offset(cx - lw / 2f, cy - lh / 2f), fs)
}

private fun DrawScope.msDrawLyrics(
    line: LyricLine, lay: MsLineLayout, posMs: Long,
    gold: Color, pale: Color, accent: Color,
    effEnd: Long = line.endMs,
) {
    val lr = lay.result
    val lw = lr.size.width.toFloat()
    val ox = lay.topLeft.x
    val oy = lay.topLeft.y
    val sung = LyricStageMath.sweepOverallProgress(line, posMs, effEnd)

    // 373：真实字形像素边界（不再是 字数比例×整宽）
    val fracX = if (lw > 0f) (sweepPixelX(line, posMs, effEnd, lr, 0f) / lw).coerceIn(0f, 1f) else sung

    // (0) 无硬边椭圆：文字本体用柔黑投影保证可读（Compose 的 drawText 没有 shadow，
    //     改用 nativeCanvas + Paint.setShadowLayer 画英文/中文文字不可行——文字由 Compose 排版，
    //     所以给文字下方铺一层大幅、极柔的径向暗晕，半径远大于字宽且外圈 alpha 平滑到 0）
    val cxp = ox + lw / 2f
    val cy = oy + lr.size.height / 2f
    val rx = lw * 1.55f + lay.fontSizePx * 2.4f
    val ry = lr.size.height * 1.55f + lay.fontSizePx * 1.2f
    drawOval(
        Brush.radialGradient(
            0f to Color(0xCC050814), 0.45f to Color(0x66050814), 0.75f to Color(0x22050814), 1f to Color.Transparent,
            center = Offset(cxp, cy), radius = max(rx, ry),
        ),
        topLeft = Offset(cxp - rx, cy - ry),
        size = androidx.compose.ui.geometry.Size(rx * 2f, ry * 2f),
    )

    // (1) 未唱：月白
    drawText(textLayoutResult = lr, color = Color(0xFFB8C4DC).copy(alpha = 0.82f), topLeft = lay.topLeft)

    // (2) 已唱：暖金白高亮（clipRect 裁到已唱字符区间），与未唱拉开明显色差
    val clipX = ox + lw * fracX
    if (sung > 0f) {
        clipRect(left = 0f, top = 0f, right = clipX, bottom = 0f + 99999f) {
            drawText(textLayoutResult = lr, color = gold.copy(alpha = 0.30f), topLeft = Offset(ox, oy + 2f))
            drawText(textLayoutResult = lr, color = Color(0xFFFFE8A3), topLeft = lay.topLeft)
            drawText(textLayoutResult = lr, color = Color(0xFFFFF6D8), topLeft = lay.topLeft)
        }
    }

    // (3) 扫描光带：正在唱的那个字符处一条竖向微亮光条
    val sweepX = ox + lw * fracX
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

            // 月相：songProg 0→1 → 相位 0.9→0 rad → 凸月逐渐圆满（始终大部分照亮）
            val songProg = if (durationMs > 0L) (posMs.toFloat() / durationMs).coerceIn(0f, 1f) else lp
            val phase = ((1f - songProg) * 0.9f).toFloat()
            val moonX = (if (isWide) 0.52f else 0.50f).toFloat()
            val moonY = (if (isWide) 0.30f else 0.30f).toFloat()
            // u_moonR 是"屏幕高度单位"：0.25 * 2560 = 640px = 0.40w（竖屏要求）。
            // 横屏（2560x1600）沿用 0.40 → 640px = 0.25w，视觉大小相当。
            val moonR = (if (isWide) 0.40f else 0.25f).toFloat()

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
                msDrawLyrics(curLine, layout, posMs, gold, pale, pal.accent,
                    effEnd = LyricStageMath.sweepEndMs(lines, idx))
            }

            // 5) 底部曲名小字（极小、低透明、去 .wav 扩展名）
            if (trackTitle.isNotBlank()) {
                val title = trackTitle.removeSuffix(".wav")
                val st = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium)
                val tr = measurer.measure(AnnotatedString(title), st)
                drawText(tr, color = pale.copy(alpha = 0.35f), topLeft = Offset(24f, size.height - tr.size.height - 24f))
            }
        }
    }
}
