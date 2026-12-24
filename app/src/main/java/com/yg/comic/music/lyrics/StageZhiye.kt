// Ported from Zilux2 (AGPL-3.0) — original: web/src/ui/zhiye.ts, zhiyeSettings.ts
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tan

// --- 纸页 (zhiye) —— 原版 zhiyeScene / ZHIYE_DEFAULTS 的直译 --------------------------------
// 一张「会呼吸的纸」：墨字一行行动起来 —— 每句歌词的每个字在 3D 世界里有一个散位（hx/hy/hSize/hAlpha），
// 唱到这句时字从散位飞起（fly ≤ 520ms，easeOutCubic）→ 落座成一行（seatTilt 行内抖动 + rollRange 整行
// 绕锚点滚转）→ 唱过变干（WET_SWELL 湿墨鼓起过渡到干墨）→ 下一句来临时前一句逐字散回散位
// （RELEASE_STAGGER 逐字错开 fade）。镜头在一条螺旋上走（黄金角 2.39996 rad），换句时 cubic-bezier
// 平滑推到下一句锚点，还有 followAmp 唱句跟随 + idleDrift 慢漂移 + camSway 手持晃动 + 换句 pulse 缩放。
// 背景默认「封面色」：把封面平均色当纸色，按亮度 contrast 推墨色（INK 43,38,32 / INK_LIGHT 236,231,220）。
// 空白字位另外填 ~density*15*4 个随机汉字散字（filler）当「浮尘」，各自有寿命、spin、drift，
// 到寿命就本地重生（respawnFiller）。

// ---- 常量（ZHIYE_DEFAULTS） ----
private const val ZY_FOLLOW_AMP = 0.34f
private const val ZY_IDLE_DRIFT = 0.55f
private const val ZY_CAM_SWAY = 0.32f
private const val ZY_CAM_SWAY_SPEED = 0.3f
private const val ZY_CAMERA_MOVE_MS = 1000f
private const val ZY_CAMERA_ZOOM = 1.32f
private const val ZY_CURVE_X1 = 0.42f
private const val ZY_CURVE_Y1 = 0f
private const val ZY_CURVE_X2 = 0.22f
private const val ZY_CURVE_Y2 = 1f
private const val ZY_DENSITY = 2f
private const val ZY_LIFE_SEC = 12f
private const val ZY_DRIFT_SCALE = 1f
private const val ZY_SPIN_SCALE = 1f
private const val ZY_SIZE_SCALE = 1f
private const val ZY_DEPTH_SCALE = 1f
private const val ZY_SEAT_TILT = 7f
private const val ZY_LINE_TILT = 0f
private const val ZY_ROLL_RANGE = 16f
private const val ZY_ROLL_FOLLOW = 1f
private const val ZY_CAMERA_LEAD = 620f
private const val ZY_IDLE_DISPERSE_MS = 3200f
private const val ZY_PAPER_STRENGTH = 1f

private const val ZY_FOCAL = 900f
private const val ZY_Z_MIN = -1100f
private const val ZY_Z_MAX = 1700f
private const val ZY_MIN_DRAWN_PX = 9f
private const val ZY_FLY_DUR = 520f
private const val ZY_WET_SWELL = 0.055f
private const val ZY_WET_DRY_MS = 520f
private const val ZY_PRESS_SQUEEZE = 0.035f
private const val ZY_PRESS_MS = 90f
private const val ZY_RELEASE_DUR = 1200f
private const val ZY_RELEASE_STAGGER = 46f
private const val ZY_IDLE_RELEASE_DUR = 2600f
private const val ZY_IDLE_RELEASE_STAGGER = 96f
private const val ZY_GHOST_LIMIT = 8
private const val ZY_GHOST_ALPHA = 0.088f
private const val ZY_EDGE_FADE_PX = 48f

// 墨色（RGB 三元组，用于 alpha 拼接）
private const val ZY_INK = 43
private const val ZY_INK_G = 38
private const val ZY_INK_B = 32
private const val ZY_INK_LIGHT = 236

private const val ZY_GOLDEN = 2.399963229728653

private fun zyClamp(v: Float, a: Float, b: Float): Float = if (v < a) a else if (v > b) b else v
private fun zyLerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
private fun zySmooth(t: Float): Float = t * t * (3f - 2f * t)

/** 原版 hash(a,b,c)：FNV-style 混洗 → 0..1。 */
private fun zyHash(a: Int, b: Int, c: Int): Float {
    var h = (a * 0x9e3779b1.toInt()) xor (b * 0x85ebca6b.toInt()) xor (c * 0xc2b2ae35.toInt())
    h = h xor (h ushr 15)
    h *= 0x2545f491.toInt()
    h = h xor (h ushr 13)
    return ((h.toLong() and 0xFFFFFFFFL).toFloat()) / 4294967296f
}

// ---- 数据结构 ----
private data class ZyAnchor(
    val x: Float,
    val y: Float,
    val z: Float,
    val yaw: Float,
    val roll: Float,
)

private class ZyEntry(
    var ch: String,
    var line: Int,
    var order: Int,
    var hSize: Float,
    var hAlpha: Float,
    var hRot: Float,
    var hx: Float,
    var hy: Float,
    var z: Float,
    var driftAmp: Float,
    var driftPhase: Float,
    var spinW: Float,
    var spinAmp: Float,
    var spinAX: Float,
    var spinWX: Float,
    var spinAY: Float,
    var spinWY: Float,
    var bornAt: Float,
    var lifeMs: Float,
    var fadeInMs: Float,
    var fadeOutMs: Float,
    // 落座后几何
    var sx: Float = 0f,
    var sy: Float = 0f,
    var sSize: Float = 64f,
    var sRot: Float = 0f,
    // 逐字时轴
    var startMs: Float = 0f,
    var endMs: Float = 0f,
    var flyLead: Float = 150f,
    var releaseAt: Float = 0f,
    var releaseDur: Float = 720f,
    var idleDissolve: Boolean = false,
)
private data class ZyPose(
    var x: Float = 0f,
    var y: Float = 0f,
    var size: Float = 0f,
    var rot: Float = 0f,
    var rotX: Float = 0f,
    var rotY: Float = 0f,
    var alpha: Float = 0f,
    var seated: Float = 0f,
    var active: Boolean = false,
)

private data class ZyWorld(
    val anchors: List<ZyAnchor>,
    val entries: List<ZyEntry>,          // line >= 0 的句字（按行分组）
    val lineEntries: List<List<ZyEntry>>,
    val fillers: List<ZyEntry>,           // line = -1 的散字
    val lineWidths: FloatArray,
    val reachX: Float,
    val reachY: Float,
)

private data class ZyLineSlot(
    val x: Float,
    val y: Float,
    val size: Float,
    val rot: Float,
)

private data class ZyTiming(val start: Float, val end: Float)

/** 把一句按逐词时间轴拆成「逐字」时间（和原版 timingOf 等价）。 */
private fun zyCharWindows(line: LyricLine, next: LyricLine?, w: Float, h: Float): List<ZyTiming> {
    val text = line.text.filter { !it.isWhitespace() }
    val n = text.length
    if (n == 0) return emptyList()
    val span = if (line.endMs > line.beginMs) (line.endMs - line.beginMs).toFloat()
    else if (next != null && next.beginMs > line.beginMs) (next.beginMs - line.beginMs).toFloat()
    else max(400f, n * 260f)
    val out = ArrayList<ZyTiming>(n)
    val segs = LyricStageMath.wordSegments(line)
    if (segs.isNotEmpty()) {
        var cursor = 0
        var ok = true
        for (s in segs) {
            val cs = s.text.filter { !it.isWhitespace() }
            if (cs.isEmpty()) continue
            // 与 text 对齐校验：只要错位就整体兜底
            if (cursor + cs.length > n || text.substring(cursor, cursor + cs.length) != cs) { ok = false; break }
            for (i in cs.indices) {
                val s0 = s.startMs + s.durMs * i / cs.length
                val s1 = s.startMs + s.durMs * (i + 1) / cs.length
                out.add(ZyTiming(s0.toFloat(), s1.toFloat()))
            }
            cursor += cs.length
        }
        if (ok && out.size == n) return out
        out.clear()
    }
    for (i in 0 until n) {
        out.add(ZyTiming(line.beginMs + span * i / n, line.beginMs + span * (i + 1) / n))
    }
    return out
}

/** 原版 rollOf(i)：整行绕锚点的滚转（弧度）。 */
private fun zyRollOf(i: Int): Float = ((zyHash(i, 97, 7) - 0.5f) * 2f) * ZY_ROLL_RANGE * (PI.toFloat() / 180f)

/** 原版 anchorOf。 */
private fun zyAnchorOf(i: Int, radius: Float, depth: Float, spread: Float): ZyAnchor {
    val angle = i * ZY_GOLDEN.toFloat() + zyHash(i, 3, 1) * 0.8f
    val r = min(spread * 2.6f, radius)
    val yaw = (zyHash(i, 71, 5) - 0.5f) * 1.12f
    return ZyAnchor(
        x = cos(angle) * r,
        y = sin(angle) * r * 0.72f,
        z = depth,
        yaw = yaw,
        roll = zyRollOf(i),
    )
}

private fun zyGapWeight(gapMs: Float): Float =
    max(0.1f, min(1f, kotlin.math.ln(1f + max(0f, gapMs) / 700f) / kotlin.math.ln(2f) / 3f))

private fun zyAnchorStep(gapMs: Float, spread: Float): Float = spread * 0.66f * zyGapWeight(gapMs)

// ---- 文字宽度估算（原版用 canvas 探针 100px 量，Kotlin 用 measurer 量） ----

/** 量一个字在「探针字号 100」下的墨迹宽（原版 probe=100 -> widths）。 */
private fun zyProbeWidth(measurer: TextMeasurer, density: Float, ch: String): Float {
    val style = TextStyle(fontSize = (100f / density).sp, fontWeight = FontWeight.Medium)
    val lay = measurer.measure(AnnotatedString(ch), style)
    return max(lay.size.width.toFloat() * density, 1f)
}

/** 原版 seatLayout：把一行字的 x 位置按字号排开（unit 归一 → size）。 */
private fun zySeatLayout(
    entries: List<ZyEntry>,
    anchor: ZyAnchor,
    widths: FloatArray,
    _unused: Float,
): List<ZyLineSlot> {
    if (entries.isEmpty()) return emptyList()
    val n = entries.size
    val probe = 100f
    val depthFactor = ZY_FOCAL / max(180f, ZY_FOCAL + anchor.z)
    val gapRatio = 0.02f
    var unitSum = 0f
    for (i in 0 until n) unitSum += widths[i] / probe
    unitSum += gapRatio * (n - 1)
    val size = zyClamp(96f * ZY_CAMERA_ZOOM * ZY_SIZE_SCALE / depthFactor, 20f, 280f)
    val gap = size * gapRatio
    val lineRad = ZY_LINE_TILT * (PI.toFloat() / 180f)
    val tiltRad = ZY_SEAT_TILT * (PI.toFloat() / 180f)
    var cursor = anchor.x - unitSum * size / 2f
    val out = ArrayList<ZyLineSlot>(n)
    val cosL = cos(lineRad)
    val sinL = sin(lineRad)
    for (i in 0 until n) {
        val glyphWidth = (widths[i] / probe) * size
        val x = cursor + glyphWidth / 2f
        cursor += glyphWidth + gap
        val jitter = (zyHash(entries[i].line, i, 53) - 0.5f) * tiltRad
        val rot = lineRad + jitter
        val dx = x - anchor.x
        out.add(ZyLineSlot(anchor.x + dx * cosL, anchor.y + dx * sinL, size, rot))
    }
    return out
}

/** 整行落座后：把 anchor 的 roll 叠加到每个 slot 上（绕 anchor 转 axisAng）。 */
private fun zyRollSlots(slots: List<ZyLineSlot>, anchor: ZyAnchor): List<ZyLineSlot> {
    val finalRoll = anchor.roll * zyClamp(ZY_ROLL_FOLLOW, 0f, 1f)
    val axis = anchor.roll + finalRoll
    val ca = cos(axis)
    val sa = sin(axis)
    return slots.map { s ->
        val dx = s.x - anchor.x
        val dy = s.y - anchor.y
        ZyLineSlot(
            x = anchor.x + dx * ca - dy * sa,
            y = anchor.y + dx * sa + dy * ca,
            size = s.size,
            rot = s.rot + finalRoll,
        )
    }
}

// ---- 世界构建（buildWorld） ----


private fun zyBuildWorld(
    lines: List<LyricLine>,
    w: Float,
    h: Float,
    measurer: TextMeasurer,
    density: Float,
): ZyWorld {
    val nowMs = 0f
    val n = lines.size
    val minSide = min(w, h)
    val spread = max(360f, minSide * 0.62f)
    val anchors = ArrayList<ZyAnchor>(n)
    val lineEntries = ArrayList<ArrayList<ZyEntry>>(n)
    val lineWidths = FloatArray(n)

    var spiral = min(spread * 2.6f, 150f + zyHash(0, 5, 2) * 90f)
    val depthSpan = 560f * ZY_DEPTH_SCALE
    var depthNow = (zyHash(0, 61, 4) - 0.5f) * 240f * ZY_DEPTH_SCALE

    for (i in 0 until n) {
        if (i > 0) {
            val gap = (lines[i].beginMs - lines[i - 1].beginMs).toFloat()
            spiral = min(spread * 2.6f, spiral + zyAnchorStep(gap, spread))
            val t = i.toFloat() / max(1f, (n - 1).toFloat())
            val td = t * t
            depthNow = zyClamp(
                depthNow + (zyHash(i, 61, 4) - 0.5f) * 2f * depthSpan * 0.62f * td,
                -depthSpan, depthSpan,
            )
        }
        val anchor = zyAnchorOf(i, spiral, depthNow, spread)
        anchors.add(anchor)

        val text = lines[i].text.filter { !it.isWhitespace() }
        val chars = text.toList()
        val windows = zyCharWindows(lines[i], lines.getOrNull(i + 1), w, h)
        val ents = ArrayList<ZyEntry>(chars.size)
        val around = max(80f, minSide * 0.22f)

        for (order in chars.indices) {
            val ch = chars[order].toString()
            val angle = zyHash(i, order, 11) * (2f * PI.toFloat())
            val radius = 40f + zyHash(i, order, 13) * around
            val hSize = 26f + zyHash(i, order, 23) * 30f
            val hx = anchor.x + cos(angle) * radius
            val hy = anchor.y + sin(angle) * radius * 0.7f
            val hAlpha = 0.16f + zyHash(i, order, 29) * 0.22f
            val hRot = (zyHash(i, order, 31) - 0.5f) * 0.42f
            val z = anchor.z + (if (order == 0) 0f else (zyHash(i, order, 41) - 0.5f) * 90f)
            val driftAmp = 22f + zyHash(i, order, 43) * 34f
            val driftPhase = zyHash(i, order, 47) * (2f * PI.toFloat())
            val flyLead = 150f + zyHash(i, order, 37) * 120f
            val e = ZyEntry(
                ch = ch, line = i, order = order,
                hSize = hSize, hAlpha = hAlpha, hRot = hRot,
                hx = hx, hy = hy, z = z,
                driftAmp = driftAmp, driftPhase = driftPhase,
                spinW = 0.00018f + zyHash(i, order, 59) * 0.0003f,
                spinAmp = (0.05f + zyHash(i, order, 61) * 0.22f) * ZY_SPIN_SCALE,
                spinAX = (0.2f + zyHash(i, order, 67) * 0.55f) * ZY_SPIN_SCALE,
                spinWX = 0.0004f + zyHash(i, order, 71) * 0.0007f,
                spinAY = (0.22f + zyHash(i, order, 73) * 0.6f) * ZY_SPIN_SCALE,
                spinWY = 0.00033f + zyHash(i, order, 79) * 0.0008f,
                bornAt = nowMs, lifeMs = 1e9f, fadeInMs = 0f, fadeOutMs = 0f,
            )
            e.flyLead = flyLead
            if (windows.size == chars.size) {
                e.startMs = windows[order].start
                e.endMs = windows[order].end
            } else {
                val span = max(1f, (LyricStageMath.effectiveEndMs(lines, i) - lines[i].beginMs).toFloat())
                e.startMs = lines[i].beginMs + span * order / max(1, chars.size)
                e.endMs = lines[i].beginMs + span * (order + 1) / max(1, chars.size)
            }
            ents.add(e)
        }

        // 落座几何：量探针宽 → seatLayout → 叠 roll
        val widths = FloatArray(ents.size) { k -> zyProbeWidth(measurer, density, ents[k].ch) }
        val slots0 = zySeatLayout(ents, anchor, widths, 0f)
        val slots = zyRollSlots(slots0, anchor)
        var minX = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        for (k in ents.indices) {
            val e = ents[k]
            if (k < slots.size) {
                e.sx = slots[k].x
                e.sy = slots[k].y
                e.sSize = slots[k].size
                e.sRot = slots[k].rot
                minX = min(minX, slots[k].x)
                maxX = max(maxX, slots[k].x)
            }
        }
        lineWidths[i] = if (maxX > minX) (maxX - minX) else 240f

        // 散句释放时间
        var sungEnd = 0f
        for (e in ents) sungEnd = max(sungEnd, e.endMs)
        val idleAt = (if (sungEnd > 0f) sungEnd else lines[i].beginMs + 1200f) + ZY_IDLE_DISPERSE_MS
        val nextAt = lines.getOrNull(i + 1)?.beginMs?.toFloat() ?: Float.MAX_VALUE
        val releaseAt = min(nextAt, idleAt)
        val idleDissolve = releaseAt == idleAt && idleAt < nextAt
        for (e in ents) {
            e.releaseAt = releaseAt
            e.idleDissolve = idleDissolve
            e.releaseDur = if (idleDissolve) min(1500f, e.order * ZY_IDLE_RELEASE_STAGGER)
            else min(720f, e.order * ZY_RELEASE_STAGGER)
        }
        lineEntries.add(ents)
    }

    // 散字 fillers
    val reachX = max(940f, max(w, h) * 1.16f)
    val reachY = max(640f, h * 1.02f)
    val cellsX = 15
    val cellsZ = 4
    val perCell = max(1, min(3, Math.round(ZY_DENSITY)))
    val cellW = reachX * 2f / cellsX
    val cellD = (ZY_Z_MAX - ZY_Z_MIN) / cellsZ
    val fillers = ArrayList<ZyEntry>()
    var seed = 1
    for (ix in 0 until cellsX) {
        for (iz in 0 until cellsZ) {
            for (k in 0 until perCell) {
                seed += 1
                val r = zyHash(seed, 7, 3)
                val r2 = zyHash(seed, 11, 5)
                val r3 = zyHash(seed, 13, 9)
                val hSize = 22f + r3 * 32f
                val e = ZyEntry(
                    ch = "字",
                    line = -1, order = seed,
                    hSize = hSize,
                    hAlpha = 0.1f + r2 * 0.18f,
                    hRot = (r - 0.5f) * 0.6f,
                    hx = -reachX + (ix + 0.15f + r * 0.7f) * cellW,
                    hy = (r2 - 0.5f) * 2f * reachY,
                    z = ZY_Z_MIN + (iz + r) * cellD,
                    driftAmp = (30f + r3 * 58f) * ZY_DRIFT_SCALE,
                    driftPhase = r2 * (2f * PI.toFloat()),
                    spinW = 0.00018f + r * 0.0003f,
                    spinAmp = (0.05f + r2 * 0.22f) * ZY_SPIN_SCALE,
                    spinAX = (0.2f + r3 * 0.55f) * ZY_SPIN_SCALE,
                    spinWX = 0.0004f + r * 0.0007f,
                    spinAY = (0.22f + r2 * 0.6f) * ZY_SPIN_SCALE,
                    spinWY = 0.00033f + r3 * 0.0008f,
                    bornAt = nowMs - r * 9000f,
                    lifeMs = ZY_LIFE_SEC * 1000f * (0.7f + r2 * 0.6f),
                    fadeInMs = 600f + r3 * 700f,
                    fadeOutMs = 1400f + r * 900f,
                    sSize = hSize,
                    sRot = 0f,
                )
                e.startMs = Float.MAX_VALUE
                e.endMs = Float.MAX_VALUE
                fillers.add(e)
            }
        }
    }

    return ZyWorld(anchors, lineEntries.flatten(), lineEntries, fillers, lineWidths, reachX, reachY)
}

// ---- 逐帧状态（跨帧持有） ----
private class ZyMotion {
    var camSeg: Int = Int.MIN_VALUE
    var camFromX: Float = 0f
    var camFromY: Float = 0f
    var camFromZ: Float = 0f
    var camFromYaw: Float = 0f
    var camFromRoll: Float = 0f
    var camStartLyric: Float = 0f

    var curX: Float = 0f
    var curY: Float = 0f
    var curZ: Float = 0f
    var curYaw: Float = 0f
    var curRoll: Float = 0f

    var followOffX: Float = 0f
    var followOffY: Float = 0f
    var followVX: Float = 0f
    var followVY: Float = 0f
    var followStamp: Float = Float.NaN

    var lastLineIndex: Int = -2
    var lastNowMs: Float = Float.NaN
    var started: Boolean = false
}

private fun zyCubicSolveX(p: Float, x1: Float, x2: Float): Float {
    // 找 u 使 cubic-bezier(x1,x2) 的 x(u)=p（二分 16 次，原版一样）
    var lo = 0f
    var hi = 1f
    for (k in 0 until 16) {
        val mid = (lo + hi) * 0.5f
        val xv = 3f * (1 - mid) * (1 - mid) * mid * x1 + 3f * (1 - mid) * mid * mid * x2 + mid * mid * mid
        if (xv < p) lo = mid else hi = mid
    }
    return (lo + hi) * 0.5f
}

private fun zyEase(p: Float): Float {
    val u = zyCubicSolveX(zyClamp(p, 0f, 1f), ZY_CURVE_X1, ZY_CURVE_X2)
    val y1 = ZY_CURVE_Y1
    val y2 = ZY_CURVE_Y2
    return 3f * (1 - u) * (1 - u) * u * y1 + 3f * (1 - u) * u * u * y2 + u * u * u
}

/** 原版 cubic-bezier 导数（16 次二分求 u，取 dy/dx 限幅）。 */
private fun zyCurveSlope(p: Float): Float {
    val x1 = ZY_CURVE_X1
    val x2 = ZY_CURVE_X2
    val y1 = ZY_CURVE_Y1
    val y2 = ZY_CURVE_Y2
    var lo = 0f
    var hi = 1f
    for (k in 0 until 16) {
        val mid = (lo + hi) * 0.5f
        val xv = 3f * (1 - mid) * (1 - mid) * mid * x1 + 3f * (1 - mid) * mid * mid * x2 + mid * mid * mid
        if (xv < p) lo = mid else hi = mid
    }
    val u = (lo + hi) * 0.5f
    val dx = 3f * (1 - u) * (1 - u) * x1 + 6f * (1 - u) * u * (x2 - x1) + 3f * u * u * (1 - x2)
    val dy = 3f * (1 - u) * (1 - u) * y1 + 6f * (1 - u) * u * (y2 - y1) + 3f * u * u * (1 - y2)
    return if (dx <= 1e-4f) 1f else zyClamp(dy / dx, 0.35f, 2f)
}

/** 原版 staticPose（不参与演唱的散字）。 */
private fun zyStaticPose(e: ZyEntry, now: Float, out: ZyPose): ZyPose {
    out.x = e.hx + e.driftAmp * sin(now * 0.00038f + e.driftPhase)
    out.y = e.hy + e.driftAmp * 0.7f * cos(now * 0.00031f + e.driftPhase * 1.3f)
    out.size = e.hSize
    out.rot = e.hRot
    out.rotX = 0f
    out.rotY = 0f
    out.alpha = e.hAlpha * 0.8f
    out.seated = 0f
    out.active = false
    return out
}

/** 原版 respawnFiller：散字换字换位换寿命。 */
private fun zyRespawnFiller(e: ZyEntry, now: Float, world: ZyWorld) {
    e.hSize = 22f + zyRand(e, 3) * 32f
    e.hAlpha = 0.1f + zyRand(e, 5) * 0.18f
    e.hRot = (zyRand(e, 7) - 0.5f) * 0.6f
    e.hx = (zyRand(e, 11) * 2f - 1f) * world.reachX
    e.hy = (zyRand(e, 13) * 2f - 1f) * world.reachY
    e.z = ZY_Z_MIN + zyRand(e, 17) * (ZY_Z_MAX - ZY_Z_MIN)
    e.driftAmp = (30f + zyRand(e, 19) * 58f) * ZY_DRIFT_SCALE
    e.driftPhase = zyRand(e, 23) * (2f * PI.toFloat())
    e.bornAt = now
    e.lifeMs = ZY_LIFE_SEC * 1000f * (0.7f + zyRand(e, 29) * 0.6f)
    e.fadeInMs = 600f + zyRand(e, 31) * 700f
    e.fadeOutMs = 1400f + zyRand(e, 37) * 900f
    e.sSize = e.hSize
}

/** 伪随机（用 entry 自带数取哈希）—— 重生时喂不同盐即可。 */
private var zyRandSalt = 0
private fun zyRand(e: ZyEntry, salt: Int): Float {
    zyRandSalt += 1
    return zyHash(e.order * 31 + zyRandSalt, salt, 17)
}

// ---- poseOf（原版主姿态机）：散字 / 飞 / 坐 / 散开 ----
private fun zyPoseOf(e: ZyEntry, ms: Float, now: Float, world: ZyWorld, out: ZyPose): ZyPose {
    if (e.line < 0) {
        // 散字：寿命到就重生
        if (ms - e.bornAt > e.lifeMs) zyRespawnFiller(e, now, world)
        val age = ms - e.bornAt
        val env = zyClamp(min(age / e.fadeInMs, (e.lifeMs - age) / e.fadeOutMs), 0f, 1f)
        val drift = e.driftAmp * sin(now * 0.00078f + e.driftPhase) + e.driftAmp * 0.45f * sin(now * 0.00033f + e.driftPhase * 2.7f)
        val driftY = e.driftAmp * 0.72f * cos(now * 0.00061f + e.driftPhase * 1.3f) + e.driftAmp * 0.3f * cos(now * 0.00024f + e.driftPhase * 1.9f)
        out.x = e.hx + drift
        out.y = e.hy + driftY
        out.size = e.hSize
        out.rot = e.hRot + e.spinAmp * sin(now * e.spinW * 6.2831853f + e.driftPhase * 3.1f)
        out.rotX = e.spinAX * sin(now * e.spinWX + e.driftPhase * 1.7f)
        out.rotY = e.spinAY * cos(now * e.spinWY + e.driftPhase * 2.3f)
        out.alpha = e.hAlpha * env
        out.seated = 0f
        out.active = false
        return out
    }

    // 句字：释放阶段
    if (ms >= e.releaseAt + e.releaseDur) {
        if (e.idleDissolve) {
            out.alpha = 0f
            out.seated = 1f
            out.active = false
            return out
        }
    }
    if (ms >= e.releaseAt && ms < e.releaseAt + e.releaseDur) {
        // 从「当前坐姿」起散
        val raw = (ms - e.releaseAt) / e.releaseDur
        val t = zySmooth(raw)
        val fromX = e.sx
        val fromY = e.sy
        val fromSize = e.sSize
        val fromRot = e.sRot
        val fromAlpha = 0.92f
        val lift = sin(raw * PI.toFloat()) * fromSize * 0.06f
        out.x = fromX + (e.hx - fromX) * t
        out.y = fromY + (e.hy - fromY) * t - lift
        out.size = fromSize + (e.hSize - fromSize) * t
        out.rot = fromRot + (e.hRot - fromRot) * t
        out.rotX = 0f
        out.rotY = 0f
        out.alpha = (fromAlpha + (e.hAlpha - fromAlpha) * t) * (if (e.idleDissolve) 1f - t else 1f)
        out.seated = 1f - t
        out.active = true
        return out
    }
    if (ms < e.startMs + ZY_FLY_DUR && ms >= e.startMs - e.flyLead) {
        // 飞行中
        val flyStart = e.startMs - e.flyLead
        val raw = zyClamp((ms - flyStart) / (e.startMs - flyStart + ZY_FLY_DUR), 0f, 1f)
        val eo = 1f - (1f - raw).pow(4)
        val growBase = 1f - (1f - raw).pow(3)
        val grow = growBase + if (raw > 0.55f) sin((raw - 0.55f) / 0.45f * PI.toFloat()) * 0.045f else 0f
        val targetSize = e.sSize * (1f + ZY_WET_SWELL - ZY_PRESS_SQUEEZE)
        out.x = e.hx + (e.sx - e.hx) * eo
        out.y = e.hy + (e.sy - e.hy) * eo
        out.size = e.hSize + (targetSize - e.hSize) * grow
        out.rot = e.hRot + (e.sRot - e.hRot) * eo.pow(0.85f)
        out.rotX = 0f
        out.rotY = 0f
        out.alpha = e.hAlpha + (0.97f - e.hAlpha) * growBase
        out.seated = eo
        out.active = true
        return out
    }
    if (ms < e.startMs) {
        // 还没轮到自己飞 → 散位
        out.x = e.hx + e.driftAmp * sin(now * 0.00038f + e.driftPhase)
        out.y = e.hy + e.driftAmp * 0.7f * cos(now * 0.00031f + e.driftPhase * 1.3f)
        out.size = e.hSize
        out.rot = e.hRot
        out.rotX = 0f
        out.rotY = 0f
        out.alpha = e.hAlpha
        out.seated = 0f
        out.active = false
        return out
    }
    // 落座后
    val since = ms - e.startMs - ZY_FLY_DUR
    val breathe = min(1f, since / 320f)
    val phase = e.driftPhase
    out.x = e.sx
    out.y = e.sy + sin(now * 0.0011f + phase) * e.sSize * 0.02f * breathe
    val dry = 1f - zyClamp(since / ZY_WET_DRY_MS, 0f, 1f)
    val press = 1f - zyClamp(since / ZY_PRESS_MS, 0f, 1f)
    out.size = e.sSize * (1f + ZY_WET_SWELL * dry * dry - ZY_PRESS_SQUEEZE * press)
    out.rot = e.sRot
    out.rotX = 0f
    out.rotY = 0f
    val sung = zyClamp((ms - e.endMs) / 260f, 0f, 1f)
    val live = zyClamp((ms - e.startMs) / 180f, 0f, 1f) * (1f - sung)
    out.alpha = 0.92f - 0.06f * sung + 0.04f * live + 0.02f * press
    out.seated = 1f
    out.active = true
    return out
}


// ---- 镜头（camera）：换句走 cubic-bezier，唱句跟随用临界阻尼弹簧，idleDrift 慢漂移 ----

private fun zyDriftAt(timeMs: Float): FloatArray {
    val amp = zyClamp(ZY_IDLE_DRIFT, 0f, 2f) * 34f
    val sec = timeMs / 1000f
    val dx = amp * (sin(sec * 0.19f + 6.1f) * 0.62f + sin(sec * 0.41f + 2.7f) * 0.38f)
    val dy = amp * 0.55f * (sin(sec * 0.23f + 4.3f) * 0.6f + sin(sec * 0.33f + 1.9f) * 0.4f)
    return floatArrayOf(dx, dy)
}

private fun zyDriftWeightAt(world: ZyWorld, i: Int, timeMs: Float): Float {
    if (i < 0 || i >= world.lineEntries.size) return 0f
    val s = world.lineEntries[i].firstOrNull()?.startMs ?: return 0f
    val e = world.lineEntries[i].lastOrNull()?.endMs ?: return 0f
    if (e <= s) return 0f
    val raw = zyClamp((timeMs - s) / (e - s), 0f, 1f)
    val rise = min(1f, raw / 0.25f)
    val fall = min(1f, (1f - raw) / 0.25f)
    return zySmooth(rise) * zySmooth(fall)
}

/** 原版 followAt：取当前句头尾字的座位中点，按 camYaw 的投影差算目标偏移，限幅后按 followAmp 增益。 */
private fun zyFollowTarget(
    world: ZyWorld, i: Int, timeMs: Float,
    camX: Float, camY: Float, camZ: Float, camYaw: Float, effZoom: Float,
    w: Float, h: Float,
): FloatArray {
    val ents = world.lineEntries.getOrNull(i) ?: return floatArrayOf(0f, 0f)
    if (ents.isEmpty()) return floatArrayOf(0f, 0f)
    val first = ents.first()
    val last = ents.last()
    val span = max(1f, (last.endMs - first.startMs))
    val raw = zyClamp((timeMs - first.startMs) / span, 0f, 1f)
    val t = zySmooth(raw)
    val cx = zyLerp(first.sx, last.sx, t)
    val cy = zyLerp(first.sy, last.sy, t)
    val anchor = world.anchors.getOrNull(i) ?: return floatArrayOf(0f, 0f)
    val dz = anchor.z - camZ
    val scale = max(0.08f, effZoom * ZY_FOCAL / max(140f, ZY_FOCAL + dz))
    val yawShift = dz * tan(camYaw)
    val targetX = cx - yawShift - camX
    val targetY = cy - camY
    val amp = zyClamp(ZY_FOLLOW_AMP, 0f, 1f)
    val gain = if (amp <= 0.02f) 0f else min(1f, 0.6f + 1.2f * amp)
    val maxX = w * 0.42f / scale
    val maxY = h * 0.2f / scale
    val fx = zyClamp(targetX, -maxX, maxX) * gain
    val fy = zyClamp(targetY, -maxY, maxY) * gain
    return floatArrayOf(fx, fy)
}

/** 原版 smoothDamp（临界阻尼弹簧）单步。 */
private fun zySpringStep(current: Float, target: Float, velocity: Float, fdt: Float, soft: Float): FloatArray {
    val omega = 2f / max(0.0001f, soft)
    val x = omega * fdt
    val decay = 1f / (1f + x + 0.48f * x * x + 0.235f * x * x * x)
    val change = current - target
    val temp = (velocity + omega * change) * fdt
    return floatArrayOf(target + (change + temp) * decay, (velocity - omega * temp) * decay)
}


// ---- 主 draw：每帧算镜头 → 逐字姿态 → 3D 投影 → 旋转矩阵画字 ----

/** 3D 投影（原版 drawEntry 的 Kotlin 版）：返回 null 表示不画。out[0]=sx out[1]=sy out[2]=size out[3]=alpha */
private fun zyProject(
    p: ZyPose, z: Float,
    viewX: Float, viewY: Float, camZ: Float,
    cosYaw: Float, sinYaw: Float, zoom: Float, effZoom: Float,
    w: Float, h: Float, line: Int,
): FloatArray? {
    val dx = p.x - viewX
    val dy = p.y - viewY
    val dz = z - camZ
    val cx = dx * cosYaw - dz * sinYaw
    val cz = dx * sinYaw + dz * cosYaw
    val denom = ZY_FOCAL + cz
    if (denom < 110f) return null
    val scale = zoom * effZoom * (ZY_FOCAL / denom)
    val sx = w / 2f + cx * scale
    val sy = h / 2f + dy * scale
    val size = p.size * scale
    if (size < ZY_MIN_DRAWN_PX) return null
    if (sx < -w * 0.4f || sx > w * 1.4f || sy < -h * 0.4f || sy > h * 1.4f) return null
    if (line < 0 && size > 300f) return null
    val sizeFade = min(1f, (size - ZY_MIN_DRAWN_PX) / ZY_MIN_DRAWN_PX)
    val edgeFade = zyClamp(min(sx, w - sx) / ZY_EDGE_FADE_PX, 0f, 1f) * zyClamp(min(sy, h - sy) / ZY_EDGE_FADE_PX, 0f, 1f)
    val nearFade = if (denom < 360f) zyClamp((denom - 110f) / 250f, 0f, 1f) else 1f
    var alpha = p.alpha * nearFade * sizeFade * edgeFade
    if (line < 0) {
        val depth = cz
        if (depth > 600f) alpha *= 0.82f
        if (depth > -760f && depth < -80f) alpha *= 0.72f
    }
    if (alpha <= 0.004f) return null
    return floatArrayOf(sx, sy, size, alpha)
}

/**
 * 画一格字：rot 是平面内旋转（原版 rot），rotX/rotY 是绕 x/y 的小倾斜。
 * Compose 没有 3D 矩阵，用 2×2 近似：倾斜时把 x 缩放 cos(rotY) 并把 y 缩放 cos(rotX)，再 rotate(rot)。
 */
private fun DrawScope.zyDrawGlyph(
    measurer: TextMeasurer, density: Float, ch: String,
    sx: Float, sy: Float, sizePx: Float, rot: Float, rotX: Float, rotY: Float, alpha: Float,
    inkR: Int, inkG: Int, inkB: Int,
) {
    if (sizePx < 1f || alpha <= 0.004f) return
    val style = TextStyle(
        fontSize = (sizePx / density).sp,
        fontWeight = FontWeight.Medium,
        color = Color(inkR, inkG, inkB, 255),
    )
    val lay = measurer.measure(AnnotatedString(ch), style)
    val cxa = cos(rotX)
    val cya = cos(rotY)
    val dx = -lay.size.width / 2f * cya
    val dy = -lay.size.height / 2f * cxa
    rotate(rot * 180f / PI.toFloat(), pivot = Offset(sx, sy)) {
        drawText(lay, topLeft = Offset(sx + dx, sy + dy), alpha = alpha.coerceIn(0f, 1f))
    }
}

/** 画一层字（给定的 pose list 与深度），先按深度排序（远的先画）。 */
private fun DrawScope.zyDrawEntries(
    items: List<ZyEntry>, poses: List<ZyPose>,
    viewX: Float, viewY: Float, camZ: Float, cosYaw: Float, sinYaw: Float,
    zoom: Float, effZoom: Float, w: Float, h: Float,
    measurer: TextMeasurer, density: Float, inkR: Int, inkG: Int, inkB: Int,
) {
    val idx = ArrayList<Int>(items.size)
    for (i in items.indices) idx.add(i)
    idx.sortBy { i ->
        // 原版深度 = dx*sin(yaw) + dz*cos(yaw)，越小越远，先画
        val e = items[i]
        val dx = poses[i].x - viewX
        val dz = e.z - camZ
        dx * sinYaw + dz * cosYaw
    }
    for (i in idx) {
        val e = items[i]
        val p = poses[i]
        val pr = zyProject(p, e.z, viewX, viewY, camZ, cosYaw, sinYaw, zoom, effZoom, w, h, e.line) ?: continue
        zyDrawGlyph(measurer, density, e.ch, pr[0], pr[1], pr[2], p.rot, p.rotX, p.rotY, pr[3], inkR, inkG, inkB)
    }
}


// ---- 整场 draw ----

/**
 * 纸页舞台（原版 zhiyeScene）。
 * `playing` 为 false 时画面冻结（tick 不再推进）；tap 回传当前句。
 */
@Composable
fun ZhiyeStage(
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
        val world = remember(lines, w, h, density) { zyBuildWorld(lines, w, h, measurer, density) }
        val motion = remember { ZyMotion() }
        Canvas(Modifier.fillMaxSize()) {
            tick
            val posMs = posProvider().toFloat()
            zyDrawFrame(
                world = world, motion = motion, lyricMs = posMs,
                nowMs = tick / 1_000_000f,
                w = w, h = h, measurer = measurer, density = density,
                cover = cover, trackTitle = trackTitle, trackArtist = trackArtist,
                idxNow = idx,
            )
        }
    }
}

private fun DrawScope.zyDrawFrame(
    world: ZyWorld,
    motion: ZyMotion,
    lyricMs: Float,
    nowMs: Float,
    w: Float,
    h: Float,
    measurer: TextMeasurer,
    density: Float,
    cover: StageCoverArt,
    trackTitle: String,
    trackArtist: String,
    idxNow: Int,
) {
    val anchors = world.anchors
    if (anchors.isEmpty()) {
        drawRect(Color(0xFFF6F0E4))
        return
    }
    val n = anchors.size

    // ---- 墨色：纸色用 palette.deep（封面平均暗色）→ 亮度推墨色 ----
    var inkR = 43
    var inkG = 38
    var inkB = 32
    var paperR = 246
    var paperG = 240
    var paperB = 228
    if (cover.loaded) {
        paperR = (cover.palette.deep.red * 255f).toInt().coerceIn(20, 250)
        paperG = (cover.palette.deep.green * 255f).toInt().coerceIn(20, 250)
        paperB = (cover.palette.deep.blue * 255f).toInt().coerceIn(20, 250)
        val lum = 0.299f * paperR + 0.587f * paperG + 0.114f * paperB
        if (lum <= 128f) { inkR = 236; inkG = 231; inkB = 220 }
    }

    // ---- 换句时间点：beginOf(i) = lineEntries[i][0].startMs，lineEndOf(i) = 最后字 endMs ----
    fun beginOf(i: Int): Float = world.lineEntries.getOrNull(i)?.firstOrNull()?.startMs ?: 0f
    fun lineEndOf(i: Int): Float = world.lineEntries.getOrNull(i)?.lastOrNull()?.endMs ?: 0f
    fun leadOf(i: Int): Float = if (i > 0) zyClamp(ZY_CAMERA_LEAD, 240f, max(240f, (beginOf(i) - beginOf(i - 1)) * 0.55f)) else 60000f

    // camSeg：最后一个 lyricMs + 0.5 >= 该段开始时刻（startOf = max(begin - lead, 上一句 end)）的 i
    var camSeg = 0
    for (i in 1 until n) {
        val startOfI = max(beginOf(i) - leadOf(i), lineEndOf(i - 1))
        if (lyricMs + 0.5f >= startOfI) camSeg = i
    }
    if (motion.camSeg == Int.MIN_VALUE) {
        motion.camFromX = anchors[0].x; motion.camFromY = anchors[0].y; motion.camFromZ = anchors[0].z
        motion.camFromYaw = anchors[0].yaw; motion.camFromRoll = anchors[0].roll
        motion.camSeg = camSeg
        motion.camStartLyric = lyricMs
    }
    if (camSeg != motion.camSeg) {
        motion.camFromX = motion.curX; motion.camFromY = motion.curY; motion.camFromZ = motion.curZ
        motion.camFromYaw = motion.curYaw; motion.camFromRoll = motion.curRoll
        motion.camSeg = camSeg
        motion.camStartLyric = lyricMs
    }
    val ta = anchors[camSeg.coerceIn(0, n - 1)]
    val ct = zyClamp((lyricMs - motion.camStartLyric) / ZY_CAMERA_MOVE_MS, 0f, 1f)
    val ce = zyEase(ct)
    val camX = zyLerp(motion.camFromX, ta.x, ce)
    val camY = zyLerp(motion.camFromY, ta.y, ce)
    val camZ = zyLerp(motion.camFromZ, ta.z, ce)
    val camYaw = zyLerp(motion.camFromYaw, ta.yaw, ce)
    val camRollRaw = zyLerp(motion.camFromRoll, ta.roll, ce)
    motion.curX = camX; motion.curY = camY; motion.curZ = camZ
    motion.curYaw = camYaw; motion.curRoll = camRollRaw
    val camRoll = camRollRaw * zyClamp(ZY_ROLL_FOLLOW, 0f, 1f)

    // 换句 pulse 缩放 + 呼吸
    val arrivedAt = if (idxNow >= 0) beginOf(idxNow) else 0f
    val since = max(0f, lyricMs - arrivedAt)
    val pulseRaw = min(1f, since / 260f)
    val pulse = zySmooth(pulseRaw)
    var zoom = 1f + 0.028f * pulse * exp(-max(0f, since - 260f) / 820f)
    val sinceLine = max(0f, lyricMs - beginOf(idxNow.coerceIn(0, n - 1)))
    zoom *= 1f + (0.010f * exp(-sinceLine / 1400f) + 0.0035f * sin(nowMs * 0.00021f)) * ZY_PAPER_STRENGTH

    // 唱句跟随（临界阻尼弹簧）
    if (motion.followStamp.isNaN()) motion.followStamp = nowMs
    val fdt = zyClamp((nowMs - motion.followStamp) / 1000f, 0.004f, 0.1f)
    motion.followStamp = nowMs
    val eqEffZoom = 1f
    val ft = zyFollowTarget(world, camSeg, lyricMs, camX, camY, camZ, camYaw, eqEffZoom, w, h)
    val soft = zyClamp(ZY_CAMERA_MOVE_MS / 1000f * 0.34f / zyCurveSlope(zyClamp(ct, 0f, 1f)), 0.10f, 0.6f)
    run {
        val sx = zySpringStep(motion.followOffX, ft[0], motion.followVX, fdt, soft)
        motion.followOffX = sx[0]; motion.followVX = sx[1]
        val sy = zySpringStep(motion.followOffY, ft[1], motion.followVY, fdt, soft)
        motion.followOffY = sy[0]; motion.followVY = sy[1]
    }

    // drift 权重：本段与上一段的 driftWeightAt 混合（原版按 camW）
    val dwPrev = zyDriftWeightAt(world, camSeg - 1, lyricMs)
    val dwCur = zyDriftWeightAt(world, camSeg, lyricMs)
    val driftW = zyClamp(dwPrev * (1f - ce) + dwCur * ce, 0f, 1f)
    val drift = zyDriftAt(lyricMs)
    var viewX = camX + motion.followOffX + drift[0] * driftW
    var viewY = camY + motion.followOffY + drift[1] * driftW

    // 手持晃动（screen px 幅度换算回 world）
    val effZoom = 1f
    if (ZY_CAM_SWAY > 0.001f) {
        val swayScale = max(0.12f, effZoom * ZY_FOCAL / max(180f, ZY_FOCAL + camZ))
        val ampPx = ZY_CAM_SWAY * 64f
        val pace = 0.18f + ZY_CAM_SWAY_SPEED * 1.4f
        val st = (lyricMs / 1000f) * pace
        viewX += (sin(st * 0.61f + 1.7f) * 0.4f + sin(st * 1.13f + 0.9f) * 0.34f + sin(st * 2.31f + 4.1f) * 0.18f + sin(st * 3.77f + 0.6f) * 0.08f) * ampPx / swayScale
        viewY += (sin(st * 0.53f + 3.3f) * 0.38f + sin(st * 0.97f + 2.1f) * 0.34f + sin(st * 2.07f + 1.2f) * 0.2f + sin(st * 3.31f + 5.4f) * 0.08f) * ampPx * 0.72f / swayScale
    }

    // ---- 背景：纸色 ----
    drawRect(Color(paperR, paperG, paperB, 255))

    // ---- 整层滚转（-camRoll）+ 所有字 ----
    withTransform({
        if (abs(camRoll) > 0.0005f) {
            rotate(-camRoll * 180f / PI.toFloat(), pivot = Offset(w / 2f, h / 2f))
        }
    }) {
        val cosYaw = cos(camYaw)
        val sinYaw = sin(camYaw)
        val pose = ZyPose()
        val ents = ArrayList<ZyEntry>()
        val poses = ArrayList<ZyPose>()
        for (f in world.fillers) {
            zyPoseOf(f, lyricMs, nowMs, world, pose)
            ents.add(f); poses.add(pose.copy())
        }
        for (li in max(0, idxNow - 1)..min(n - 1, idxNow + 1)) {
            val le = world.lineEntries.getOrNull(li) ?: continue
            for (e in le) {
                zyPoseOf(e, lyricMs, nowMs, world, pose)
                ents.add(e); poses.add(pose.copy())
            }
        }
        zyDrawEntries(
            items = ents, poses = poses,
            viewX = viewX, viewY = viewY, camZ = camZ,
            cosYaw = cosYaw, sinYaw = sinYaw,
            zoom = zoom, effZoom = effZoom, w = w, h = h,
            measurer = measurer, density = density,
            inkR = inkR, inkG = inkG, inkB = inkB,
        )
    }

    // ---- 页眉（曲名 · 歌手） ----
    if (trackTitle.isNotBlank()) {
        val hs = max(10f, min(14f, w * 0.0095f))
        val st = TextStyle(
            fontSize = (hs / density).sp, fontWeight = FontWeight.Medium,
            color = Color(inkR, inkG, inkB, 255),
        )
        val label = trackTitle + (if (trackArtist.isNotBlank()) " · " + trackArtist else "")
        val lay = measurer.measure(AnnotatedString(label), st)
        drawText(lay, topLeft = Offset(w / 2f - lay.size.width / 2f, hs * 1.4f), alpha = 0.18f)
    }
}
