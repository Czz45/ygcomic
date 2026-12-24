// Ported from Zilux2 (AGPL-3.0) — original: web/src/ui/flowScene.ts + flowMotion.ts +
// flowMg.ts + collage/{timeline,press,artwork}.ts (精简直译，Android Compose Canvas 版)
package com.yg.comic.music.lyrics

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

// --- 拼合 (flow) —— 原版 FLOW_DEFAULTS 直译 ---------------------------------------------
// intensity 1 / cameraDrift 1 / cameraParallax .6 / mgLayers 3 / mgMix .65 / mgDensity 1 /
// mgScale 1 / mgOpacity .8 / mgStagger .65 / sizeScale 1 / glyphMotion 1 / glyphSettleStretch .5 /
// contentCurve [.215,.61,.355,1] / exitCurve [.65,0,.35,1] / cameraCurve [.42,0,.58,1] /
// cameraZoomCurve [.42,0,.58,1] / glyphFadeSeconds .3 / ghostDrift .18 / holdFade .45 /
// specks 0 / keywordGlow 0 / wholeLineLyrics false / inversion false / showBlocks true /
// showDecor true / showCornerMarks true / text 'lyrics' / background 'lyrics'.
//
// 原版要点：
//  - 每句一份「版」(Spread)：入场的 flowAngle 方向滑入（SLIDE_TRAVEL .55 画幅），
//    换版由临界阻尼弹簧 spreadTrack 接手位置与速度（B 推 A 走）；
//  - 逐字进场走 letterPose 七种字形 + 退场六种手势（按 spreadExitStyle(seed) 选一种）；
//  - 几何背景（流水纹/网点/几何块）按 row.ids 选择 drawFlowMg 变体；
//  - 全局 flowDrift 慢波漂移 + layerPose 视差层（art depth = 1-.32*parallax, type = 1+.10*parallax）；
//  - zoomAt(t) = 1 + intensity*.14*cameraZoomCurve(t/endTime) 整首慢推近；
//  - 签名签名：flowCurveValue = cubic-bezier 二分反解 (32 迭代, 1e-7)。

private const val FLOW_SLIDE_TRAVEL = 0.55f
private const val FLOW_SPREAD_RATE = 2.35f

/** 原版 flowCurveValue：cubic-bezier(x1,y1,x2,y2) → 进度（x 单调，二分反解 32 次）。 */
internal fun flowCurveValue(
    curve: FloatArray,
    progress: Float,
): Float {
    val p = progress.coerceIn(0f, 1f)
    if (p <= 0f) return 0f
    if (p >= 1f) return 1f
    val x1 = curve.getOrElse(0) { 0.215f }
    val y1 = curve.getOrElse(1) { 0.61f }
    val x2 = curve.getOrElse(2) { 0.355f }
    val y2 = curve.getOrElse(3) { 1f }
    fun curveX(t: Float): Float {
        val u = 1f - t
        return 3f * u * u * t * x1 + 3f * u * t * t * x2 + t * t * t
    }
    fun curveY(t: Float): Float {
        val u = 1f - t
        return 3f * u * u * t * y1 + 3f * u * t * t * y2 + t * t * t
    }
    var lo = 0f
    var hi = 1f
    var t = p
    for (i in 0 until 32) {
        val guess = curveX(t)
        if (abs(guess - p) < 1e-7f) break
        if (guess < p) lo = t else hi = t
        t = (lo + hi) * 0.5f
    }
    return curveY(t)
}

/** 原版 flowHash：字符串 → 32 位散列（djb2 风格，stable 跨进程）。 */
internal fun flowHash(text: String): Int {
    var h = -2128831035 // 0x811C9DC5
    for (c in text) {
        h = h xor c.code
        h *= 16777619
    }
    return h
}

/** 原版 sample(seed, i, salt) → 0..1 的确定性伪随机（float 版）。 */
private fun flowSample(seed: Int, index: Int, salt: Int): Float {
    val x = (seed xor (index * 0x9E3779B9.toInt()) xor (salt * 0x85EBCA6B.toInt()))
    var u = x
    u = u xor (u ushr 16)
    u *= 0x7FEB352D
    u = u xor (u ushr 15)
    u *= -0x7B935975
    u = u xor (u ushr 16)
    return (u and 0xFFFFFF) / 16777216f
}

// --- 版的类型 ---

private data class FlowMove(
    val flowAngle: Float,
    val cameraMotion: String, // "slide" | "rotation"
    val rotationSign: Float,
    val zoom: Float,
    val zoomEnd: Float,
)

private data class FlowSpread(
    val id: String,
    val index: Int,
    val chars: List<FlowChar>,
    val start: Float,
    val end: Float,
    val until: Float,
    val lead: Float,
    val move: FlowMove,
    val page: Int,
    val card: Boolean,
)

private data class FlowChar(
    val ch: String,
    val wordIndex: Int,
    val start: Long,
    val end: Long,
)

private const val FLOW_DIRECTIONS = 8

/** 原版 applyFlowMotion（简化：mixed 方向按 seed 选 8 向 + rotation 随机）。 */
private fun flowMoveFor(id: String, seed: String): FlowMove {
    val h = flowHash("$seed:$id:motion")
    val dir = ((h and 0x7FFFFFFF) % 12)
    if (dir >= 10) {
        val sign = if (dir == 10) 1f else -1f
        return FlowMove(flowAngle = 0f, cameraMotion = "rotation", rotationSign = sign, zoom = 1.04f, zoomEnd = 1.32f)
    }
    val angles = floatArrayOf(
        0f, PI.toFloat(), PI.toFloat() / 2f, -PI.toFloat() / 2f,
        PI.toFloat() / 4f, PI.toFloat() * 3f / 4f, -PI.toFloat() / 4f, -PI.toFloat() * 3f / 4f,
    )
    return FlowMove(flowAngle = angles[dir % 8], cameraMotion = "slide", rotationSign = 0f, zoom = 0.72f, zoomEnd = 1f)
}

/** 原版 moveFor 的 flowAngle 用于入场方向（rotation 时 0）。 */
private fun flowEntryAngle(move: FlowMove): Float =
    if (move.cameraMotion == "rotation") 0f else move.flowAngle

/**
 * 原版 buildSpreads 精简：把歌词行变成「版」。
 *  - 行得字幕时长：start = beginMs/1000 → until = 下一句 start（无→end）
 *  - 一首歌的 3 段式时间轴里前奏空档补空版（card=false, chars=空）；
 *  - 末段补一张 credit 卡（card=true）。
 */
private fun buildFlowSpreads(
    lines: List<LyricLine>,
    durationMs: Long,
    songKey: String,
    seed: String,
): List<FlowSpread> {
    val out = ArrayList<FlowSpread>(lines.size + 4)
    if (lines.isEmpty()) {
        val end = max(1f, durationMs / 1000f)
        return listOf(
            FlowSpread(
                id = "$songKey/card", index = 0, chars = emptyList(), start = 0f, end = end,
                until = end, lead = 0f, move = flowMoveFor("$songKey/card", seed), page = 0, card = true,
            )
        )
    }
    // 字幕行：把 words 拼成 chars；无逐词时整行按起止均值排字。
    var prevEnd = 0f
    for (i in lines.indices) {
        val l = lines[i]
        val start = l.beginMs / 1000f
        val nextStart = lines.getOrNull(i + 1)?.beginMs?.let { it / 1000f }
        val end = (l.endMs / 1000f).coerceAtLeast(start + 0.4f)
        val until = nextStart ?: max(end, durationMs / 1000f)
        // 空档插版（原版 interlude 6.4s 段）
        if (start - prevEnd > 3.4f && out.isNotEmpty()) {
            var t = prevEnd
            while (t < start - 0.25f) {
                val e = min(t + 6.4f, start)
                val id = "$songKey/$i-gap-${out.size}"
                out += FlowSpread(
                    id = id, index = out.size, chars = emptyList(), start = t, end = e, until = e,
                    lead = 0f, move = flowMoveFor(id, seed), page = out.size, card = false,
                )
                t = e
            }
        }
        val chars = flowCharsOf(l)
        val id = "$songKey/$i"
        val gap = if (i == 0) 0f else start - (lines[i - 1].beginMs / 1000f)
        val lead = if (i == 0) 0f else min(1.15f, min(max(0.3f, gap * 0.72f), gap * 0.92f))
        out += FlowSpread(
            id = id, index = out.size, chars = chars, start = start, end = end, until = until,
            lead = lead, move = flowMoveFor(id, seed), page = out.size, card = false,
        )
        prevEnd = max(prevEnd, end + 0.55f)
    }
    val dur = max(1f, durationMs / 1000f)
    val start = max(prevEnd, dur - 5f)
    val id = "$songKey/card"
    out += FlowSpread(
        id = id, index = out.size, chars = emptyList(), start = start, end = max(start + 4f, dur),
        until = max(start + 4f, dur), lead = 0f, move = flowMoveFor(id, seed), page = out.size, card = true,
    )
    return out
}

private fun flowCharsOf(l: LyricLine): List<FlowChar> {
    val out = ArrayList<FlowChar>(l.text.length)
    if (l.words.isNotEmpty()) {
        val full = l.text
        var cursor = 0
        for ((wi, w) in l.words.withIndex()) {
            val from = full.indexOf(w.text, cursor)
            val st = if (from >= 0) from else cursor
            for (k in st until (st + w.text.length).coerceAtMost(full.length)) {
                out += FlowChar(full[k].toString(), wi, w.startMs, w.startMs + w.durMs)
            }
            cursor = st + w.text.length
        }
        if (out.size < full.length) {
            // 词没覆盖的余字补上（均分时间）
            val span = (l.endMs - l.beginMs).coerceAtLeast(1L)
            for (k in out.size until full.length) {
                val t = l.beginMs + span * k / full.length
                out += FlowChar(full[k].toString(), 0, t, t + span / full.length)
            }
        }
        return out
    }
    val n = l.text.length.coerceAtLeast(1)
    val span = (l.endMs - l.beginMs).coerceAtLeast(1L)
    for (k in 0 until l.text.length) {
        val t0 = l.beginMs + span * k / n
        val t1 = l.beginMs + span * (k + 1) / n
        out += FlowChar(l.text[k].toString(), 0, t0, t1)
    }
    return out
}

/** 原版 spreadAt：二分找当前版。 */
private fun flowSpreadAt(plan: List<FlowSpread>, time: Float): Int {
    var first = 0
    var last = plan.size
    while (first + 1 < last) {
        val mid = (first + last) shr 1
        if (plan[mid].start <= time) first = mid else last = mid
    }
    return first
}

/** 原版 handoffSpan。 */
private fun flowHandoffSpan(plan: List<FlowSpread>, index: Int): Float {
    if (index < 0 || index >= plan.size) return 0f
    val row = plan[index]
    val next = plan.getOrNull(index + 1) ?: return 0f
    val gap = max(0.08f, row.until - row.start)
    return min(1.05f, max(0.24f, gap * 0.58f))
}

/** 原版 spreadActive：当前版 + 还处在退场过渡里的旧版。 */
private fun flowSpreadActive(plan: List<FlowSpread>, time: Float): List<Int> {
    val at = flowSpreadAt(plan, time)
    val active = ArrayList<Int>()
    active += at
    var i = at - 1
    while (i >= 0) {
        val row = plan[i]
        if (time > row.until + 1.06f) break
        if (time < row.until + flowHandoffSpan(plan, i)) active.add(0, i)
        i--
    }
    return active
}

// --- 临界阻尼弹簧：spreadTrack 的纯数学部分（原版逐行直译） ---

private data class SpringTurn(
    val time: Float,
    val fromX: Float,
    val fromY: Float,
    val targetX: Float,
    val targetY: Float,
    val velocityX: Float,
    val velocityY: Float,
    val rate: Float,
)

private data class SpringState(val x: Float, val y: Float, val vx: Float, val vy: Float)

private fun springSample(turn: SpringTurn, time: Float): SpringState {
    val dt = max(0f, time - turn.time)
    val dx = turn.fromX - turn.targetX
    val dy = turn.fromY - turn.targetY
    val sx = turn.velocityX + turn.rate * dx
    val sy = turn.velocityY + turn.rate * dy
    val decay = exp(-turn.rate * dt)
    return SpringState(
        x = turn.targetX + (dx + sx * dt) * decay,
        y = turn.targetY + (dy + sy * dt) * decay,
        vx = (turn.velocityX - turn.rate * sx * dt) * decay,
        vy = (turn.velocityY - turn.rate * sy * dt) * decay,
    )
}

private fun springEntryTurn(row: FlowSpread): SpringTurn {
    val a = flowEntryAngle(row.move)
    val dirX = cos(a)
    val dirY = sin(a)
    return SpringTurn(
        time = row.start, fromX = -dirX, fromY = -dirY, targetX = 0f, targetY = 0f,
        velocityX = FLOW_SPREAD_RATE * dirX, velocityY = FLOW_SPREAD_RATE * dirY, rate = FLOW_SPREAD_RATE,
    )
}

private fun flowSpreadExitAngle(plan: List<FlowSpread>, index: Int): Float {
    val row = plan.getOrNull(index) ?: return 0f
    val next = plan.getOrNull(index + 1) ?: return row.move.flowAngle
    if (next.move.cameraMotion == "rotation") return row.move.flowAngle
    return next.move.flowAngle
}

/** 原版 spreadTrack → (x, y, vx, vy)。 */
private fun flowSpreadTrack(plan: List<FlowSpread>, index: Int, time: Float): SpringState {
    val row = plan.getOrNull(index) ?: return SpringState(0f, 0f, 0f, 0f)
    val entry = springEntryTurn(row)
    if (time < row.start) return SpringState(entry.fromX, entry.fromY, 0f, 0f)
    val next = plan.getOrNull(index + 1)
    if (next == null || time < row.until) return springSample(entry, time)
    val boundary = springSample(entry, row.until)
    val a = flowSpreadExitAngle(plan, index)
    val exit = SpringTurn(
        time = row.until, fromX = boundary.x, fromY = boundary.y,
        targetX = cos(a), targetY = sin(a),
        velocityX = boundary.vx, velocityY = boundary.vy, rate = FLOW_SPREAD_RATE,
    )
    return springSample(exit, time)
}

/** 原版 spreadExit：0→1，临界阻尼从静止起步（旋转运镜版的退场推力）。 */
private fun flowSpreadExit(plan: List<FlowSpread>, index: Int, time: Float): Float {
    val row = plan.getOrNull(index) ?: return 0f
    if (plan.getOrNull(index + 1) == null) return 0f
    val dt = time - row.until
    if (dt <= 0f) return 0f
    val rt = FLOW_SPREAD_RATE * dt
    return 1f - (1f + rt) * exp(-rt)
}

// --- 连续漂移（flowDrift） + 视差（layerPose） ---

private data class DriftPose(val x: Float, val y: Float, val scale: Float, val rotation: Float)

private fun flowDrift(seed: String, time: Float, w: Float, h: Float, intensity: Float, amount: Float = 1f): DriftPose {
    fun phase(k: Int): Float = PI.toFloat() * 2f * (flowHash("$seed:drift:$k") and 0x7FFFFFFF) / 2147483647f
    val s = intensity * amount
    return DriftPose(
        x = w * 0.034f * s * (sin(time * 0.47f + phase(0)) * 0.62f + sin(time * 0.81f + phase(1)) * 0.38f),
        y = h * 0.040f * s * (sin(time * 0.41f + phase(2)) * 0.62f + sin(time * 0.73f + phase(3)) * 0.38f),
        scale = 1f + 0.055f * s * (sin(time * 0.31f + phase(6)) * 0.6f + sin(time * 0.53f + phase(7)) * 0.4f),
        rotation = 0.065f * s * (sin(time * 0.37f + phase(4)) * 0.64f + sin(time * 0.59f + phase(5)) * 0.36f),
    )
}

private fun layerPose(p: DriftPose, depth: Float, w: Float, h: Float): DriftPose = DriftPose(
    x = w * 0.5f + (p.x - w * 0.5f) * depth,
    y = h * 0.5f + (p.y - h * 0.5f) * depth,
    scale = 1f + (p.scale - 1f) * depth,
    rotation = p.rotation * depth,
)

// --- 配色（原版 paletteFor，默认 background/text='lyrics' 用 cover 色） ---

private data class FlowPalette(
    val paper: Color,
    val inks: List<Color>,
    val blockA: Color,
    val blockB: Color,
    val blockC: Color,
    val accent: Color,
    val contrast: Color,
)

private fun flowPalette(cover: StageCoverArt): FlowPalette {
    val p = cover.palette
    val colors = listOf(p.primary, p.secondary, p.accent, p.glow)
    val a = colors[0]
    val b = colors[1]
    val c = colors[2]
    val paper = flowMix(a, Color(0xFF08070C), 0.83f)
    // 原版 text='lyrics' → mix(cover color, bright? '#15131c':'#fffaf3', .69)
    val bright = luminance(paper) > 0.51f
    val base = colors.map { flowMix(it, if (bright) Color(0xFF15131C) else Color(0xFFFFFAF3), 0.69f) }
    val contrast = if (bright) Color(0xFF110E17) else Color(0xFFFFFBEE)
    val inks = base.map { if (abs(luminance(paper) - luminance(it)) < 0.42f) flowMix(it, contrast, 0.76f) else it }
    return FlowPalette(paper, inks, a, b, c, b, contrast)
}

private fun luminance(c: Color): Float = (c.red * 0.2126f + c.green * 0.7152f + c.blue * 0.0722f)

private fun flowMix(a: Color, b: Color, t: Float): Color {
    val k = t.coerceIn(0f, 1f)
    return Color(
        red = a.red + (b.red - a.red) * k,
        green = a.green + (b.green - a.green) * k,
        blue = a.blue + (b.blue - a.blue) * k,
        alpha = a.alpha + (b.alpha - a.alpha) * k,
    )
}

/** 原版 flowHash(id) 的首位数字 → 该版逐字退场手势（0..5）。 */
private fun flowExitStyle(seed: Int): Int {
    val s = flowSample(seed, 0, 101)
    return (s * 6f).toInt().coerceIn(0, 5)
}

/** 原版 typeset：量宽算每字字号倍率与横坐标（归一化）。 */
private fun flowTypeset(
    row: FlowSpread,
    w: Float,
    h: Float,
    scale: Float,
    measure: (String) -> Float,
): List<FlowCharLayout> {
    val letters = row.chars
    if (letters.isEmpty()) return emptyList()
    val seed = flowHash(row.id)
    val focus = (seed and 0x7FFFFFFF) % letters.size
    val focusWord = letters[focus].wordIndex
    var x = 0f
    val units = ArrayList<FlowCharLayout>(letters.size)
    for (i in letters.indices) {
        val g = letters[i]
        val size = if (g.wordIndex == focusWord) 1f else 0.6f + 0.17f * flowSample(row.index * 997 + i, 0, 77)
        val width = measure(g.ch) * size
        if (i > 0 && flowSample(row.index * 997 + i, 0, 31) > 0.5f) x += 0.32f
        val center = x + width * 0.5f
        x += width + 0.015f
        units += FlowCharLayout(g, center, size, i)
    }
    val strength = flowSample(seed, 0, 55)
    val maxSize = min(h * (0.142f + 0.13f * strength * strength), w * 0.196f)
    val sz = min(maxSize * scale, w * 0.76f / max(0.1f, x))
    return units.map { it.copy(x = (it.center - x / 2f) * sz, size = it.size * sz) }
}

private data class FlowCharLayout(
    val g: FlowChar,
    val center: Float,
    val size: Float,
    val index: Int,
    val x: Float = 0f,
    val y: Float = 0f,
)

// --- 主舞台 ---

@Composable
fun FlowPortStage(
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
    Box(modifier = modifier.fillMaxSize()) {
        StageBackdrop(cover = cover, posProvider = posProvider, scrimTopAlpha = 0.30f, scrimBottomAlpha = 0.80f)
        val measurer = rememberTextMeasurer()
        val density = LocalDensity.current

        var activeIndex by remember(lines) { mutableIntStateOf(curIndex) }
        LaunchedEffect(curIndex) { activeIndex = curIndex.coerceIn(0, (lines.size - 1).coerceAtLeast(0)) }

        var tickNs by remember { mutableLongStateOf(0L) }
        LaunchedEffect(Unit) { while (true) withFrameNanos { tickNs = it } }

        val songKey = (trackTitle + "|" + trackArtist).hashCode()
        val seed = songKey.toString(36)
        val plan = remember(lines, songKey) { buildFlowSpreads(lines, durationMs, "$songKey", seed) }
        val palette = remember(cover) { flowPalette(cover) }
        val fontPx = with(density) { if (isWide) 30.sp.toPx() else 26.sp.toPx() }
        val style = remember(fontPx) {
            TextStyle(fontSize = fontPx.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 0.sp)
        }

        Canvas(
            Modifier.fillMaxSize().pointerInput(plan, activeIndex) {
                detectTapGestures { off ->
                    if (lines.isNotEmpty()) {
                        val idx = (activeIndex + if (off.y < size.height * 0.5f) -1 else 1)
                            .coerceIn(0, lines.lastIndex)
                        onSeek(idx)
                    }
                }
            }
        ) {
            if (plan.isEmpty()) return@Canvas
            val w = size.width
            val h = size.height
            val t = posProvider() / 1000f
            val at = flowSpreadAt(plan, t)
            val active = flowSpreadActive(plan, t)

            val drift = flowDrift("flow-drift:$songKey", t, w, h, 1f, 1f)
            val artDepth = 0.808f // 1-.32*.6
            val typeDepth = 1.06f  // 1+.10*.6

            for (i in active) {
                val row = plan[i]
                val track = flowSpreadTrack(plan, i, t)
                val zoomAt = 1f + 0.14f * flowCurveValue(FLOW_CAMERA_ZOOM, (t / max(1f, plan.last().until)).coerceIn(0f, 1f))
                val baseX = w * 0.5f + w * FLOW_SLIDE_TRAVEL * track.x + drift.x
                val baseY = h * 0.5f + h * FLOW_SLIDE_TRAVEL * track.y + drift.y
                val baseScale = zoomAt * drift.scale
                val baseRot = drift.rotation
                val typePose = layerPose(DriftPose(baseX, baseY, baseScale, baseRot), typeDepth, w, h)
                val artPose = layerPose(DriftPose(baseX, baseY, baseScale, baseRot), artDepth, w, h)

                // 剪裁式淡出：退出窗口内的版按 handoffSpan 缩放 alpha
                val exitStart = row.until
                val exitT = ((t - exitStart) / max(0.001f, flowHandoffSpan(plan, i))).coerceIn(0f, 1f)
                val tail = flowCurveValue(FLOW_EXIT_CURVE, exitT)
                val rowAlpha = (1f - tail).coerceIn(0f, 1f)

                // 几何背景层（每版按 row.index 选一个几何变体：用简单几何块/网点/条纹）
                if (rowAlpha > 0.001f && !row.card) {
                    drawFlowGeometryLayer(artPose, row, palette, w, h, t)
                }

                // 歌词字
                if (row.chars.isNotEmpty() && rowAlpha > 0.001f) {
                    drawFlowLetters(plan, i, row, typePose, palette, style, measurer, w, h, t, rowAlpha)
                } else if (row.card) {
                    drawFlowCredits(typePose, trackTitle, trackArtist, palette, style, measurer, w, h, t, rowAlpha)
                }
            }
            // 顶部/底部暗角：StageBackdrop 已处理
        }
    }
}

private val FLOW_CONTENT_CURVE = floatArrayOf(0.215f, 0.61f, 0.355f, 1f)
private val FLOW_EXIT_CURVE = floatArrayOf(0.65f, 0f, 0.35f, 1f)
private val FLOW_CAMERA_CURVE = floatArrayOf(0.42f, 0f, 0.58f, 1f)
private val FLOW_CAMERA_ZOOM = floatArrayOf(0.42f, 0f, 0.58f, 1f)

/** 几何背景层：网点/条纹/几何块（按 seed 选一种）。 */
private fun DrawScope.drawFlowGeometryLayer(
    pose: DriftPose,
    row: FlowSpread,
    pal: FlowPalette,
    w: Float,
    h: Float,
    t: Float,
) {
    val seed = flowHash(row.id)
    val variant = (seed and 0x7FFFFFFF) % 4
    val u = min(w, h)
    translate(left = pose.x - w * 0.5f, top = pose.y - h * 0.5f) {
        rotate(degrees = pose.rotation * 180f / PI.toFloat(), pivot = Offset(w * 0.5f, h * 0.5f)) {
            scale(pose.scale, pose.scale, pivot = Offset(w * 0.5f, h * 0.5f)) {
                val alpha = 0.30f
                when (variant) {
                    0 -> { // 网点
                        val cols = 8
                        val rows = 12
                        for (cy in 0 until rows) for (cx in 0 until cols) {
                            val fx = (cx + 0.5f) / cols * w
                            val fy = (cy + 0.5f) / rows * h
                            val r = (u * 0.006f) * (0.6f + 0.4f * sin(t * 0.8f + cx * 0.4f + cy * 0.7f))
                            drawCircle(pal.inks[0].copy(alpha = alpha), r, Offset(fx, fy))
                        }
                    }
                    1 -> { // 条纹
                        for (k in 0 until 10) {
                            val yy = h * (k / 10f)
                            drawLine(
                                pal.inks[0].copy(alpha = alpha * 0.7f),
                                Offset(0f, yy), Offset(w, yy + h * 0.04f), strokeWidth = u * 0.003f,
                            )
                        }
                    }
                    2 -> { // 大几何块
                        val bx = w * 0.5f + cos(t * 0.2f) * w * 0.2f
                        val by = h * 0.5f + sin(t * 0.24f) * h * 0.16f
                        drawRect(
                            pal.blockA.copy(alpha = alpha * 0.6f),
                            topLeft = Offset(bx - u * 0.25f, by - u * 0.18f),
                            size = androidx.compose.ui.geometry.Size(u * 0.5f, u * 0.36f),
                        )
                    }
                    3 -> { // 十字同心线
                        for (k in 0 until 5) {
                            val rr = u * (0.10f + k * 0.07f)
                            drawCircle(
                                pal.inks[0].copy(alpha = alpha * 0.5f),
                                rr, Offset(w * 0.5f, h * 0.5f),
                                style = androidx.compose.ui.graphics.drawscope.Stroke(u * 0.002f),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 画一版的逐字歌词：入场、退场手势、呼吸/轻摆（原版 press.draw 的逐字部分精简）。 */
private fun DrawScope.drawFlowLetters(
    plan: List<FlowSpread>,
    rowIdx: Int,
    row: FlowSpread,
    pose: DriftPose,
    pal: FlowPalette,
    style: TextStyle,
    measurer: TextMeasurer,
    w: Float,
    h: Float,
    t: Float,
    rowAlpha: Float,
) {
    val seed = flowHash(row.id)
    val unit = 112f
    // 量字宽（用单位字号量，再按 typeset 倍率缩）
    val measure: (String) -> Float = { s ->
        val res = measurer.measure(AnnotatedString(s), style.copy(fontSize = unit.sp))
        res.size.width.toFloat() / unit
    }
    val typeset = flowTypeset(row, w, h, 1f, measure)
    if (typeset.isEmpty()) return
    val exitStart = row.until
    val leaveSpan = flowHandoffSpan(plan, rowIdx).takeIf { it > 0f } ?: 0.24f
    val exitT = ((t - exitStart) / leaveSpan).coerceIn(0f, 1f)
    val n = typeset.size

    translate(left = pose.x - w * 0.5f, top = pose.y - h * 0.5f) {
        rotate(degrees = pose.rotation * 180f / PI.toFloat(), pivot = Offset(w * 0.5f, h * 0.5f)) {
            scale(pose.scale, pose.scale, pivot = Offset(w * 0.5f, h * 0.5f)) {
                for (i in 0 until n) {
                    val lay = typeset[i]
                    val g = lay.g
                    val age = t - g.start / 1000f
                    if (age < 0f) continue
                    val settle = max(0.34f, min(1.05f, max(0.34f, (g.end - g.start) / 1000f) + 0.5f * 0.28f))
                    val progress = (age / settle).coerceIn(0f, 1f)
                    val phase = 1f - (1f - progress) * (1f - progress) // easeOutQuad
                    val order = if (n > 1) i.toFloat() / (n - 1) else 0f
                    val depart = if (exitT > 0f) ((exitT - order * 0.45f) / 0.55f).coerceIn(0f, 1f) else 0f
                    val blow = if (exitT > 0f) flowCurveValue(FLOW_EXIT_CURVE, depart) else 0f

                    // 入场：从上方偏下（flow 的入场方向）滑入 + 放大
                    val enterOff = 1f - phase
                    val enterX = cos(row.move.flowAngle + 0.42f * i) * w * 0.10f * enterOff
                    val enterY = sin(row.move.flowAngle + 0.42f * i) * h * 0.10f * enterOff
                    // 呼吸（sin）与轻摆
                    val breath = (sin(t * 0.84f + i * 0.9f) * h * 0.0085f + sin(t * 1.37f + i * 0.37f) * h * 0.0034f) * progress
                    val sway = sin(t * 0.61f + i * 0.63f) * w * 0.0058f

                    // 退场手势（6 种之一）：
                    val a = flowSpreadExitAngle(plan, rowIdx) // 用共享镜头退场方向
                    val dx = cos(a)
                    val dy = sin(a)
                    val exitDist = w * 0.30f * blow * (0.82f + 0.18f * flowSample(seed, i + 1, 53))
                    val exitX = dx * exitDist
                    val exitY = dy * exitDist

                    val tx = lay.x + enterX + sway + exitX
                    val ty = lay.y + enterY + breath + exitY
                    val sc = lay.size / unit

                    val shot = measurer.measure(AnnotatedString(g.ch), style.copy(fontSize = unit.sp))
                    // 用 drawText + scale 实现每字字号
                    val scaleAmt = sc * (0.85f + 0.15f * phase)
                    val width = shot.size.width.toFloat()
                    val height = shot.size.height.toFloat()
                    translate(left = tx - width * scaleAmt * 0.5f, top = ty - height * scaleAmt * 0.5f) {
                        scale(scaleAmt, scaleAmt, pivot = Offset(width * 0.5f, height * 0.5f)) {
                            val alpha = (1f - blow) * rowAlpha
                            if (alpha > 0.01f) {
                                drawText(
                                    textLayoutResult = shot,
                                    color = pal.inks[g.wordIndex % pal.inks.size].copy(alpha = alpha),
                                    topLeft = Offset.Zero,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun DrawScope.drawFlowCredits(
    pose: DriftPose,
    title: String,
    artist: String,
    pal: FlowPalette,
    style: TextStyle,
    measurer: TextMeasurer,
    w: Float,
    h: Float,
    t: Float,
    rowAlpha: Float,
) {
    translate(left = pose.x - w * 0.5f, top = pose.y - h * 0.5f) {
        rotate(degrees = pose.rotation * 180f / PI.toFloat(), pivot = Offset(w * 0.5f, h * 0.5f)) {
            scale(pose.scale, pose.scale, pivot = Offset(w * 0.5f, h * 0.5f)) {
                val tx = title.ifBlank { "♪" }
                val by = listOf(artist).filter { it.isNotBlank() }.joinToString(" · ")
                val titleRes = measurer.measure(
                    AnnotatedString(tx),
                    style.copy(fontSize = (h * 0.055f).sp),
                )
                drawText(
                    textLayoutResult = titleRes,
                    color = pal.inks[0].copy(alpha = rowAlpha),
                    topLeft = Offset((w - titleRes.size.width) * 0.5f, h * 0.5f - titleRes.size.height),
                )
                if (by.isNotBlank()) {
                    val byRes = measurer.measure(AnnotatedString(by), style.copy(fontSize = (h * 0.028f).sp))
                    drawText(
                        textLayoutResult = byRes,
                        color = pal.inks[0].copy(alpha = rowAlpha * 0.8f),
                        topLeft = Offset((w - byRes.size.width) * 0.5f, h * 0.5f + titleRes.size.height * 0.2f),
                    )
                }
            }
        }
    }
}
