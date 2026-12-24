// Ported from Zilux2 (AGPL-3.0) — original: web/src/ui/roomScene.ts, roomSettings.ts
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

// --- 房间 (room) —— 原版 roomScene / DEFAULT_ROOM_SETTINGS 的直译 --------------------------------
// 薄荷绿纵深空间：背景竖向渐变 (#a9e0cd → #57bf9f, bgAngle 53°) + 中心 glow + 白色长条地毯
// （从脚下铺向远处，横向织纹随世界坐标滚动）+ 散落词：每句歌词拆成词、按 3D 投影散在
// 「正对镜头」的平面上（近大远小），镜头水平正视、随正在唱的那句平滑往前推（lineGap 5.6，
// pullChance .34 → 有 34% 概率改为「拉」pullDistance 9.4），换句时画面滚转 rollMin 6°~rollMax 13°。
// FOV_Y 50°, focusDepth 7.6, camHeight 0.9, spreadX .335, areaTop .275, areaBottom .01,
// depthSpread 1, rotation 4.2°, neighborLines 1, entrance 320ms。
// 逐词三态：unsungOpacity .92 / sungOpacity .98 / activeOpacity 1；color #fff9f2 / sung #fffdfa / active #ffffff。

private const val RM_FOV_Y = 0.8726646f           // 50° in rad
private const val RM_FOCUS_DEPTH = 7.6f
private const val RM_CAM_HEIGHT = 0.9f
private const val RM_LINE_GAP = 5.6f
private const val RM_CREEP = 0.5f
private const val RM_PULL_CHANCE = 0.34f
private const val RM_PULL_DISTANCE = 9.4f
private const val RM_ROLL_MIN = 6f
private const val RM_ROLL_MAX = 13f
private const val RM_SPREAD_X = 0.335f
private const val RM_AREA_TOP = 0.275f
private const val RM_AREA_BOTTOM = 0.01f
private const val RM_DEPTH_SPREAD = 1f
private const val RM_ROTATION = 4.2f
private const val RM_NEIGHBOR = 1
private const val RM_ENTRANCE_MS = 320f
private const val RM_FOG_NEAR = 6f
private const val RM_FOG_FAR = 34f
private const val RM_WORD_MAX_FRAC = 0.18f
private const val RM_WORD_MIN_FRAC = 0.046f
private const val RM_WINDOW_BEFORE = 1
private const val RM_WINDOW_AFTER = 4

private const val RM_BG_TOP = 0xFFA9E0CD.toInt()
private const val RM_BG_BOTTOM = 0xFF57BF9F.toInt()
private const val RM_RUG_COLOR = 0xFFFAF6F0.toInt()
private const val RM_COLOR = 0xFFFFF9F2.toInt()
private const val RM_SUNG = 0xFFFFFDFA.toInt()
private const val RM_ACTIVE = 0xFFFFFFFF.toInt()
private const val RM_GLOW = 0xFFFFFFFF.toInt()

private fun rmClamp(v: Float, a: Float, b: Float): Float = if (v < a) a else if (v > b) b else v
private fun rmSmoothstep(e0: Float, e1: Float, x: Float): Float {
    val t = rmClamp((x - e0) / (e1 - e0), 0f, 1f)
    return t * t * (3f - 2f * t)
}
private fun rmMulberry32(seed: Int): (() -> Float) {
    var a = seed
    return {
        a += 0x6D2B79F5
        var t = a
        t = (t xor (t ushr 15)) * (t or 1)
        t = t xor (t + ((t xor (t ushr 7)) * (t or 61)))
        ((t xor (t ushr 14)).toLong() and 0xFFFFFFFFL).toFloat() / 4294967296f
    }
}
private fun rmHashSeed(s: String): Int {
    var h = -2128831035
    for (c in s) { h = h xor c.code; h *= 16777619 }
    return h
}
private fun rmMixHex(a: Int, b: Int, t: Float): Int {
    val k = rmClamp(t, 0f, 1f)
    val ar = (a ushr 16) and 0xFF; val ag = (a ushr 8) and 0xFF; val ab = a and 0xFF
    val br = (b ushr 16) and 0xFF; val bg = (b ushr 8) and 0xFF; val bb = b and 0xFF
    return (0xFF shl 24) or ((ar + (br - ar) * k).toInt() shl 16) or ((ag + (bg - ag) * k).toInt() shl 8) or (ab + (bb - ab) * k).toInt()
}
private fun rmAlpha(hex: Int, alpha: Float): Color = Color(hex).copy(alpha = rmClamp(alpha, 0f, 1f))

/** 一个散落的词：世界坐标 nx/ny → 归一化屏幕偏移；投影用 camHeight 平面。 */
private data class RmWord(
    val text: String,
    val startMs: Long,
    val endMs: Long,
    val nx: Float,
    val ny: Float,
    val sizeFrac: Float,
    val depth: Float,
    val rot: Float,
    val entMs: Float,
    val entDelayMs: Float,
    val entDx: Float,
    val entDy: Float,
    val entRot: Float,
)

private data class RmLine(
    val timeMs: Long,
    val durationMs: Long,
    val z: Float,
    val words: List<RmWord>,
)

private data class RmLayout(
    val lines: List<RmLine>,
    val rolls: List<Float>,
    val camPath: List<Float>,
)

/** 把一句拆成 token（英文串聚合 / 中文逐字），带 start/end 毫秒。 */
private fun rmTokenize(line: LyricLine): List<Triple<String, Long, Long>> {
    val out = ArrayList<Triple<String, Long, Long>>()
    val segs = LyricStageMath.wordSegments(line)
    if (segs.isNotEmpty()) {
        for (s in segs) {
            val txt = s.text.trim()
            if (txt.isNotEmpty()) out.add(Triple(txt, s.startMs, s.startMs + s.durMs))
        }
        if (out.isNotEmpty()) return out
    }
    // 无逐词：按字符，时间均分整句
    val raw = line.text.trim()
    val span = (LyricStageMath.effectiveEndMs(listOf(line), 0) - line.beginMs).coerceAtLeast(600L)
    val tokens = ArrayList<String>()
    var buf = StringBuilder()
    for (c in raw) {
        if (c.isLetterOrDigit() || c == '\'' || c == '’' || c == '-') buf.append(c)
        else { if (buf.isNotEmpty()) { tokens.add(buf.toString()); buf = StringBuilder() }; if (!c.isWhitespace()) tokens.add(c.toString()) }
    }
    if (buf.isNotEmpty()) tokens.add(buf.toString())
    val total = tokens.sumOf { it.length.coerceAtLeast(1) }.coerceAtLeast(1)
    var acc = 0
    for (tok in tokens) {
        val st = line.beginMs + span * acc / total
        acc += tok.length.coerceAtLeast(1)
        val en = line.beginMs + span * acc / total
        out.add(Triple(tok, st, en))
    }
    return out
}

/** placeLine 的简化移植：随机撒点避免重叠（6 轮，失败缩 baseFrac）。 */
private fun rmPlaceLine(
    tokens: List<Triple<String, Long, Long>>,
    seed: Int,
    width: Float,
    height: Float,
    measurer: TextMeasurer,
    density: Float,
): List<RmWord> {
    if (tokens.isEmpty()) return emptyList()
    val areaHalfW = RM_SPREAD_X * width
    val top = -RM_AREA_TOP * height
    val bottom = -RM_AREA_BOTTOM * height
    val areaHeight = kotlin.math.max(1f, bottom - top)
    val pad = height * 0.03f
    val rowsNeeded = if (tokens.size <= 4) 1 else if (tokens.size <= 8) 2 else 3
    val sizeCap = (areaHeight / rowsNeeded - pad) / 1.16f
    var baseFrac = rmClamp((0.42f / tokens.size.toFloat().pow(0.6f)), RM_WORD_MIN_FRAC, RM_WORD_MAX_FRAC)
    baseFrac = minOf(baseFrac, sizeCap / height)

    repeat(6) { attempt ->
        val random = rmMulberry32((seed + attempt * 0x9e3779b1).toInt())
        val boxes = ArrayList<FloatArray>()
        val result = ArrayList<RmWord>()
        var failed = false
        for (tok in tokens) {
            val sizeFrac = baseFrac * (0.94f + random() * 0.12f)
            var sizePx = sizeFrac * height
            val mw = measurer.measure(AnnotatedString(tok.first), TextStyle(fontSize = (sizePx / density).sp)).size.width.toFloat()
            var textWidth = mw + sizePx * 0.06f
            val maxWidth = width * 0.82f
            if (textWidth > maxWidth) { val sc = maxWidth / textWidth; sizePx *= sc; textWidth = maxWidth }
            val textHeight = sizePx * 1.16f
            val halfW = kotlin.math.max(1f, kotlin.math.min(areaHalfW - textWidth / 2f, areaHalfW * 0.96f))
            val usableTop = top + textHeight / 2f
            val usableBottom = bottom - textHeight / 2f
            var box: FloatArray? = null
            for (tries in 0 until 700) {
                val cx = (random() * 2f - 1f) * kotlin.math.max(0f, halfW)
                val span = kotlin.math.max(1f, usableBottom - usableTop)
                val cy = usableTop + random() * span
                val cand = floatArrayOf(cx, cy, textWidth + pad * 1.2f, textHeight + pad)
                var overlap = false
                for (p in boxes) {
                    if (abs(p[0] - cand[0]) < (p[2] + cand[2]) / 2f && abs(p[1] - cand[1]) < (p[3] + cand[3]) / 2f) { overlap = true; break }
                }
                if (!overlap) { box = cand; break }
            }
            if (box == null) { failed = true; break }
            boxes.add(box)
            result.add(
                RmWord(
                    text = tok.first, startMs = tok.second, endMs = tok.third,
                    nx = box[0] / width, ny = box[1] / height, sizeFrac = sizePx / height,
                    depth = (random() * 1.6f - 0.7f) * RM_DEPTH_SPREAD,
                    rot = (random() * 2f - 1f) * RM_ROTATION,
                    entMs = (200f + random() * 220f) * kotlin.math.max(0.001f, RM_ENTRANCE_MS / 320f),
                    entDelayMs = random() * 70f,
                    entDx = (random() * 2f - 1f) * 30f, entDy = (random() * 2f - 1f) * 24f,
                    entRot = (random() * 2f - 1f) * 3.2f,
                )
            )
        }
        if (!failed) return result
        baseFrac *= 0.86f
    }
    // 兜底均匀铺开
    val count = kotlin.math.max(1, tokens.size)
    return tokens.mapIndexed { i, tok ->
        RmWord(tok.first, tok.second, tok.third, (i.toFloat() / (count - 1).coerceAtLeast(1) - 0.5f) * 0.72f, 0f,
            RM_WORD_MIN_FRAC, 0f, 0f, RM_ENTRANCE_MS, i * 40f, 0f, 18f, 0f)
    }
}

/** 构建整首歌的 room 布局：cameraPath（每句 z）+ rolls（每句滚转角）。 */
private fun rmBuildLayout(
    lines: List<LyricLine>,
    width: Float,
    height: Float,
    measurer: TextMeasurer,
    density: Float,
): RmLayout {
    val songKey = "${lines.size}"
    val pathRandom = rmMulberry32(rmHashSeed("$songKey::camera"))
    var camPath = 0f
    val cameraPath = lines.mapIndexed { index, _ ->
        if (index > 0) camPath += if (pathRandom() < RM_PULL_CHANCE) RM_PULL_DISTANCE else -RM_LINE_GAP
        camPath
    }
    val rollRandom = rmMulberry32(rmHashSeed("$songKey::roll"))
    val rolls = lines.mapIndexed { index, _ ->
        if (index == 0) 0f
        else {
            val direction = if (rollRandom() < 0.5f) -1f else 1f
            val rollMin = RM_ROLL_MIN * Math.PI.toFloat() / 180f
            val rollMax = kotlin.math.max(rollMin, RM_ROLL_MAX * Math.PI.toFloat() / 180f)
            direction * (rollMin + rollRandom() * (rollMax - rollMin))
        }
    }
    val out = lines.mapIndexed { index, line ->
        val toks = rmTokenize(line)
        RmLine(
            timeMs = line.beginMs,
            durationMs = kotlin.math.max(300L, LyricStageMath.effectiveEndMs(lines, index) - line.beginMs),
            z = (cameraPath.getOrElse(index) { 0f }) - RM_FOCUS_DEPTH,
            words = rmPlaceLine(toks, rmHashSeed("$songKey#$index"), width, height, measurer, density),
        )
    }
    return RmLayout(out, rolls, cameraPath)
}

/**
 * 房间 (room)：原版 roomScene 的薄荷绿纵深空间直译。
 * 背景竖向渐变 + 中心 glow + 长条白地毯（横向织纹随世界坐标滚动）+ 3D 投影的散落词
 * （每句拆词 randomly 撒在正对镜头的平面上，近大远小；逐词按唱到时间浮现、滚入、点亮），
 * 镜头水平正视、随当前句 z 推进（lineGap 5.6 / pullChance 34% 拉回 9.4），换句滚转 6~13°。
 * 词用 TextMeasurer 量宽 + drawText 画（裸字，无卡片框）。
 */
@Composable
fun RoomPortStage(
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
        val layout = remember(lines, w, h, density) { rmBuildLayout(lines, w, h, measurer, density) }
        // 状态在 draw 作用域用 remember 保存（跨帧阻尼）
        val state = remember { RmMotionState() }
        Canvas(Modifier.fillMaxSize()) {
            tick
            drawRoomScene(w, h, layout, posProvider(), measurer, density, state)
        }
    }
}

/** 跨帧的平滑状态（damp）：镜头 z、滚转、每行 alpha、每词 pop。 */
private class RmMotionState {
    var camZ: Float = Float.NaN
    var camRoll: Float = 0f
    var lastPositionMs: Long = Long.MIN_VALUE
    var lastNowNanos: Long = 0L
    val lineAlpha = HashMap<Int, Float>()
    val wordPop = HashMap<String, Float>()
}

/** 把世界坐标投影到屏幕（roomScene.projectWorld）。 */
private fun RmProject(
    wx: Float, wy: Float, wz: Float,
    camX: Float, camY: Float, camZ: Float,
    cosYaw: Float, sinYaw: Float, cosPitch: Float, sinPitch: Float,
    cosRoll: Float, sinRoll: Float,
    w: Float, h: Float,
): FloatArray {
    val dx = wx - camX
    val dy = wy - camY
    val dz = wz - camZ
    val y1 = dy * cosPitch - dz * sinPitch
    val z1 = dy * sinPitch + dz * cosPitch
    val x2 = dx * cosYaw - z1 * sinYaw
    val z2 = dx * sinYaw + z1 * cosYaw
    val depth = kotlin.math.max(0.05f, -z2)
    val focal = (h * 0.5f) / tan(RM_FOV_Y * 0.5f)
    val rx = focal * x2 / depth
    val ry = -focal * y1 / depth
    return floatArrayOf(
        w * 0.5f + rx * cosRoll - ry * sinRoll,
        h * 0.5f + rx * sinRoll + ry * cosRoll,
        depth,
    )
}

private fun DrawScope.drawRoomScene(
    w: Float,
    h: Float,
    layout: RmLayout,
    posMs: Long,
    measurer: TextMeasurer,
    density: Float,
    st: RmMotionState,
) {
    val now = System.nanoTime()
    val dt = if (st.lastNowNanos == 0L) 0.016f else rmClamp((now - st.lastNowNanos) / 1e9f, 0.001f, 0.08f)
    st.lastNowNanos = now

    val lines = layout.lines
    if (lines.isEmpty()) return

    // ---- 当前行（行间间奏停在上一句）----
    var index = 0
    if (lines.isNotEmpty()) {
        index = 0
        var lo = 0; var hi = lines.size - 1
        while (lo <= hi) { val mid = (lo + hi) ushr 1; if (lines[mid].timeMs <= posMs) { index = mid; lo = mid + 1 } else hi = mid - 1 }
    }
    var focus = index
    fun firstWordStart(i: Int): Long = lines.getOrNull(i)?.words?.firstOrNull()?.startMs ?: lines.getOrNull(i)?.timeMs ?: 0L
    while (focus > 0 && posMs < firstWordStart(focus) - 60) focus -= 1

    val line = lines[focus]
    val progress = rmClamp((posMs - line.timeMs) / kotlin.math.max(360L, line.durationMs).toFloat(), 0f, 1f)
    val creep = rmSmoothstep(0f, 1f, progress) * RM_CREEP
    val targetZ = line.z + RM_FOCUS_DEPTH - creep
    val targetRoll = layout.rolls.getOrElse(focus) { 0f }
    val snap = st.camZ.isNaN() || abs(posMs - st.lastPositionMs) > 1500
    if (snap) { st.camZ = targetZ; st.camRoll = targetRoll }
    else {
        st.camZ += (targetZ - st.camZ) * (1f - kotlin.math.exp(-3.4f * dt))
        st.camRoll += (targetRoll - st.camRoll) * (1f - kotlin.math.exp(-3.6f * dt))
    }
    val camZ = st.camZ
    st.lastPositionMs = posMs

    // ---- 手持晃动（确定性多频正弦）----
    val shakeT = now * 0.000000001f
    val wob = { a: Float, b: Float, c: Float -> sin(shakeT * a) * 0.58f + sin(shakeT * b + 1.3f) * 0.29f + sin(shakeT * c + 2.6f) * 0.13f }
    val shakeAmp = 1f
    val shakeX = wob(0.61f, 1.37f, 2.53f) * 0.055f * shakeAmp
    val shakeY = wob(0.73f, 1.61f, 2.91f) * 0.038f * shakeAmp
    val shakeRoll = wob(0.94f, 2.21f, 3.61f) * 0.0075f * shakeAmp
    val shakeYaw = wob(0.83f, 1.97f, 3.11f) * 0.013f * shakeAmp
    val shakePitch = wob(0.67f, 1.79f, 3.37f) * 0.0095f * shakeAmp

    val camRollEff = st.camRoll + shakeRoll
    val cosRoll = cos(camRollEff); val sinRoll = sin(camRollEff)
    val cosYaw = cos(shakeYaw); val sinYaw = sin(shakeYaw)
    val cosPitch = cos(shakePitch); val sinPitch = sin(shakePitch)
    val camX = shakeX; val camY = RM_CAM_HEIGHT + shakeY; val camZeff = camZ

    // ---- 背景：竖向渐变 + 中心 glow ----
    drawRect(
        brush = Brush.verticalGradient(
            listOf(Color(RM_BG_TOP), Color(rmMixHex(RM_BG_TOP, RM_BG_BOTTOM, 0.55f)), Color(RM_BG_BOTTOM)),
            startY = 0f, endY = h,
        ),
    )
    drawRect(
        brush = Brush.radialGradient(
            listOf(Color.White.copy(alpha = 0.3f * 0.2f), Color.Transparent),
            center = Offset(w * 0.5f, h * 0.36f), radius = kotlin.math.max(w, h) * 0.6f,
        ),
    )

    // ---- 地毯（白色梯形，横向织纹滚动）----
    drawRoomRug(w, h, camX, camY, camZeff, cosYaw, sinYaw, cosPitch, sinPitch, cosRoll, sinRoll, posMs)

    // ---- 逐词 3D 投影 ----
    val focal = (h * 0.5f) / tan(RM_FOV_Y * 0.5f)
    val planeUnit = RM_FOCUS_DEPTH / focal
    val activeProgress = progress
    val windowStart = kotlin.math.max(0, focus - RM_NEIGHBOR - 1)
    val windowEnd = kotlin.math.min(lines.size - 1, focus + RM_NEIGHBOR + RM_WINDOW_AFTER)

    for (i in windowStart..windowEnd) {
        val ln = lines[i]
        val depth = camZeff - ln.z
        val distance = i - focus
        val base: Float = when {
            distance == 0 -> 1f
            distance > 0 -> {
                val anticipation = rmSmoothstep(0.66f, 1f, activeProgress)
                kotlin.math.max(0.02f, 0.1f * 0.4f.pow(distance - 1)) * anticipation
            }
            else -> kotlin.math.max(0f, 0.18f * 0.38f.pow(-distance - 1))
        }
        val fog = rmSmoothstep(RM_FOG_FAR, RM_FOG_NEAR, depth)
        val targetAlpha = base * fog
        val prev = st.lineAlpha[i] ?: targetAlpha
        val smoothed = prev + (targetAlpha - prev) * (1f - kotlin.math.exp(-6.5f * dt))
        st.lineAlpha[i] = smoothed

        for (word in ln.words) {
            val wordDepth = depth + word.depth
            val nearFade = rmSmoothstep(4.2f, 6.4f, wordDepth)
            val fade = smoothed * nearFade
            if (wordDepth <= 1.2f || fade <= 0.012f) continue

            val entrance = rmClamp((posMs - word.startMs - word.entDelayMs) / word.entMs, 0f, 1f)
            if (entrance <= 0f) continue
            val ease = 1f - (1f - entrance).pow(3)
            val state = when {
                distance < 0 -> 1
                distance == 0 -> when { posMs >= word.endMs -> 1; posMs >= word.startMs -> 2; else -> 0 }
                else -> 0
            }
            val key = "${i}:${word.text}:${word.nx}"
            val popPrev = st.wordPop[key] ?: 0f
            val pop = popPrev + ((if (state == 2) 1f else 0f) - popPrev) * (1f - kotlin.math.exp(-14f * dt))
            st.wordPop[key] = pop

            val enterScale = 1f + 0.22f * (1f - ease)
            val scale = (RM_FOCUS_DEPTH / wordDepth) * enterScale * (1f + pop * 0.05f)
            val seedPhase = word.nx * 41.7f + word.ny * 23.3f
            val floatX = sin(now * 0.00000042f + seedPhase) * 2.4f
            val floatY = sin(now * 0.00000061f + seedPhase * 1.7f) * 3.2f
            val proj = RmProject(
                word.nx * w * planeUnit,
                RM_CAM_HEIGHT - word.ny * h * planeUnit,
                ln.z - word.depth,
                camX, camY, camZeff, cosYaw, sinYaw, cosPitch, sinPitch, cosRoll, sinRoll, w, h,
            )
            val x = proj[0] + floatX + word.entDx * (1f - ease)
            val y = proj[1] + floatY + word.entDy * (1f - ease)
            val stateAlpha = if (state == 2) 1f else if (state == 1) 0.98f else 0.92f
            val alpha = rmClamp(fade * stateAlpha * ease, 0f, 1f)
            if (alpha <= 0.004f) continue

            val fontPx = word.sizeFrac * h * scale
            if (fontPx < 2f) continue
            val colInt = when (state) { 2 -> RM_ACTIVE; 1 -> RM_SUNG; else -> RM_COLOR }
            val style = TextStyle(fontSize = (fontPx / density).sp, fontWeight = FontWeight.Black, color = Color(colInt))
            val lay = measurer.measure(AnnotatedString(word.text), style)
            val angle = word.rot + word.entRot * (1f - ease) + camRollEff * (180f / Math.PI.toFloat())
            // 旋转后用 drawText topLeft 居中
            rotate(angle, pivot = Offset(x, y)) {
                if (state == 2) {
                    drawText(lay, color = Color(RM_GLOW).copy(alpha = 0.20f * alpha), topLeft = Offset(x - lay.size.width / 2f, y - lay.size.height / 2f))
                }
                drawText(lay, color = Color(colInt), topLeft = Offset(x - lay.size.width / 2f, y - lay.size.height / 2f), alpha = alpha)
            }
        }
    }

    // ---- 暗角 ----
    drawRect(
        brush = Brush.radialGradient(
            listOf(Color.Transparent, Color.Black.copy(alpha = 0.42f)),
            center = Offset(w * 0.5f, h * 0.52f), radius = kotlin.math.max(w, h) * 0.78f,
        ),
    )
}

/** 画长条地毯（roomScene.drawRug 的简化直译）：白色梯形 + 滚动织纹 + 两侧缝线。 */
private fun DrawScope.drawRoomRug(
    w: Float, h: Float, camX: Float, camY: Float, camZ: Float,
    cosYaw: Float, sinYaw: Float, cosPitch: Float, sinPitch: Float, cosRoll: Float, sinRoll: Float,
    posMs: Long,
) {
    val rugNear = 1.3f
    val rugFar = 30f
    val rugBandGap = 1.1f
    val halfW = 0.95f
    val scroll = (posMs * 0.00018f) % rugBandGap
    val nearZ = camZ - rugNear
    val farZ = camZ - rugFar
    val nearY = RmProject(0f, 0f, nearZ, camX, camY, camZ, cosYaw, sinYaw, cosPitch, sinPitch, cosRoll, sinRoll, w, h)[1]
    val farY = RmProject(0f, 0f, farZ, camX, camY, camZ, cosYaw, sinYaw, cosPitch, sinPitch, cosRoll, sinRoll, w, h)[1]

    val leftNear = RmProject(-halfW, 0f, nearZ, camX, camY, camZ, cosYaw, sinYaw, cosPitch, sinPitch, cosRoll, sinRoll, w, h)
    val rightNear = RmProject(halfW, 0f, nearZ, camX, camY, camZ, cosYaw, sinYaw, cosPitch, sinPitch, cosRoll, sinRoll, w, h)
    val leftFar = RmProject(-halfW, 0f, farZ, camX, camY, camZ, cosYaw, sinYaw, cosPitch, sinPitch, cosRoll, sinRoll, w, h)
    val rightFar = RmProject(halfW, 0f, farZ, camX, camY, camZ, cosYaw, sinYaw, cosPitch, sinPitch, cosRoll, sinRoll, w, h)

    val body = Path().apply {
        moveTo(leftNear[0], leftNear[1]); lineTo(leftFar[0], leftFar[1])
        lineTo(rightFar[0], rightFar[1]); lineTo(rightNear[0], rightNear[1]); close()
    }
    drawPath(
        body,
        brush = Brush.verticalGradient(
            0f to Color(RM_RUG_COLOR).copy(alpha = 0f),
            0.12f to Color(RM_RUG_COLOR).copy(alpha = 0.34f),
            0.42f to Color(RM_RUG_COLOR).copy(alpha = 0.72f),
            1f to Color(RM_RUG_COLOR).copy(alpha = 0.92f),
            startY = farY, endY = nearY,
        ),
    )
    // 横向织纹
    val bandHalf = rugBandGap * 0.14f
    val bandBase = camZ - scroll
    val firstBand = kotlin.math.ceil(((bandBase - rugFar) / rugBandGap).toDouble()).toInt()
    val lastBand = kotlin.math.floor(((bandBase - rugNear) / rugBandGap).toDouble()).toInt()
    if (lastBand - firstBand in 1..400) {
        for (band in firstBand..lastBand) {
            val worldZ = band * rugBandGap + scroll
            val depthMid = camZ - worldZ
            val fog = rmSmoothstep(rugFar * 1.2f, rugFar * 0.32f, depthMid)
            val nearFade = rmSmoothstep(rugNear * 0.92f, rugNear * 1.9f, depthMid)
            val accent = if (band % 4 == 0) 1.6f else 1f
            val al = 0.24f * accent * fog * nearFade
            if (al <= 0.004f) continue
            val bfl = RmProject(-halfW, 0f, worldZ - bandHalf, camX, camY, camZ, cosYaw, sinYaw, cosPitch, sinPitch, cosRoll, sinRoll, w, h)
            val bfr = RmProject(halfW, 0f, worldZ - bandHalf, camX, camY, camZ, cosYaw, sinYaw, cosPitch, sinPitch, cosRoll, sinRoll, w, h)
            val bnr = RmProject(halfW, 0f, worldZ + bandHalf, camX, camY, camZ, cosYaw, sinYaw, cosPitch, sinPitch, cosRoll, sinRoll, w, h)
            val bnl = RmProject(-halfW, 0f, worldZ + bandHalf, camX, camY, camZ, cosYaw, sinYaw, cosPitch, sinPitch, cosRoll, sinRoll, w, h)
            val p = Path().apply {
                moveTo(bfl[0], bfl[1]); lineTo(bfr[0], bfr[1]); lineTo(bnr[0], bnr[1]); lineTo(bnl[0], bnl[1]); close()
            }
            drawPath(p, Color(rmMixHex(RM_RUG_COLOR, 0xFF7F9A8F.toInt(), 0.55f)).copy(alpha = al))
        }
    }
    // 两侧缝线
    for (side in intArrayOf(-1, 1)) {
        val x = side * (halfW - 0.13f)
        val eN = RmProject(x, 0f, nearZ, camX, camY, camZ, cosYaw, sinYaw, cosPitch, sinPitch, cosRoll, sinRoll, w, h)
        val eF = RmProject(x, 0f, farZ, camX, camY, camZ, cosYaw, sinYaw, cosPitch, sinPitch, cosRoll, sinRoll, w, h)
        drawLine(
            Color(rmMixHex(RM_RUG_COLOR, 0xFF7F9A8F.toInt(), 0.55f)).copy(alpha = 0.3f),
            Offset(eF[0], eF[1]), Offset(eN[0], eN[1]),
            strokeWidth = kotlin.math.max(1.4f, w * 0.002f),
        )
    }
}
