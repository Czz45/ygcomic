// Ported from Zilux2 (AGPL-3.0) — original: web/src/ui/pixelWorld.ts, pixelCrossing.ts, pixelRoute.ts, pixelScore.ts, pixelLand.ts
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
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

// --- 像素旅途 (pixel journey) —— 原版 pixelWorld / pixelCrossing 的像素纵深化直译 ----------------
// 三景色（落日海港 / 森林暮色 / 星河旅途）：天空渐变 + 太阳/月亮 + 远山 + 地面 + 路。
// 歌词按「路牌 / 台阶」铺在路面上，逐词点亮；小狐（pixelFoxPose）沿路赶路。
// 原版布局常数：world X 递增；step 宽度 = 字宽；台阶 (ledge) 在字下；小狐跟在当前字旁。

private const val PX_INK = 0xFF211C42
private const val PX_CREAM = 0xFFFFF6D8
private const val PX_GOLD = 0xFFFFCB56
private const val PX_SHADOW = 0xFF1C1A38

/** 每个歌词步（step）的几何：字在这条世界 x 上落台阶。 */
private data class PxStep(
    val index: Int,
    val time: Long,
    val end: Long,
    val text: String,
    val x: Float,
    val y: Float,
    val z: Float,
    val width: Float,
    val size: Float,
    val rowIndex: Int,
    val rowStart: Long,
)

private data class PxLayout(
    val steps: List<PxStep>,
)

private fun pxHash(seed: Int): Float {
    var x = seed
    x = x * 374761393 + 668265263
    x = (x xor (x ushr 13)) * 1274126177
    x = x xor (x ushr 16)
    return ((x ushr 8) and 0xFFFFFF) / 16777216f
}

/**
 * 把当前行的字符拆成 step：每字一个（无逐词时按整句均分时间），
 * 每个 step 给一个世界 x（单调递增）、y（路面波动）、z（前后）。
 */
private fun pxBuildSteps(
    lines: List<LyricLine>,
    w: Float,
    h: Float,
    measurer: TextMeasurer,
    density: Float,
): PxLayout {
    val steps = ArrayList<PxStep>()
    val unit = min(h * 0.164f, w * 0.106f).coerceAtLeast(24f)
    var cursorX = 0f
    for ((li, line) in lines.withIndex()) {
        val lineEnd = LyricStageMath.effectiveEndMs(lines, li)
        val chars = ArrayList<Pair<String, Long>>()
        val segs = LyricStageMath.wordSegments(line)
        if (segs.isNotEmpty()) {
            for (s in segs) {
                val cs = s.text.filter { !it.isWhitespace() }
                for (i in cs.indices) {
                    chars.add(cs[i].toString() to (s.startMs + s.durMs * i / cs.length))
                }
            }
        } else {
            val cs = line.text.filter { !it.isWhitespace() }
            val span = (LyricStageMath.effectiveEndMs(lines, li) - line.beginMs).coerceAtLeast(1L)
            for (i in cs.indices) {
                chars.add(cs[i].toString() to (line.beginMs + span * i / cs.length))
            }
        }
        if (chars.isEmpty()) continue
        val n = chars.size
        // 每个字的宽：字的测量宽度 / 平均（按 unit 换算成相对步长）
        val baseFont = unit * 0.86f
        val stepLen = baseFont * 0.92f
        for ((j, c) in chars.withIndex()) {
            val tx = cursorX
            cursorX += stepLen
            val y = 0.48f * sin(tx * 0.31f) + 0.22f * sin(tx * 0.72f) + 0.07f * sin(tx * 1.6f)
            val z = 0.31f * sin(tx * 0.29f) + 0.105f * sin(tx * 0.62f)
            steps.add(
                PxStep(
                    index = steps.size,
                    time = c.second,
                    end = if (j + 1 < n) chars[j + 1].second else lineEnd,
                    text = c.first,
                    x = tx,
                    y = y,
                    z = z,
                    width = stepLen / unit,
                    size = 1f,
                    rowIndex = li,
                    rowStart = line.beginMs,
                ),
            )
        }
        cursorX += stepLen * 1.6f // 行间隔
    }
    return PxLayout(steps)
}

/**
 * 像素旅途 (pixel journey)：原版 pixelWorld 的三景色纵深 + 歌词路牌台阶 + 小狐赶路。
 * 天空用 LyricStageMath.pixelSkyColors 三段渐变（8s 交叉），远山/地面/路用 PixelBiome 色板，
 * 当前句歌词按字建台阶逐词点亮（唱过的字变金、正在唱的字弹一下并带 glow），
 * 小狐用 pixelFoxPose 反相交替迈步、尾巴摆、每 4.8s 一跳。
 */
@Composable
fun PixelPortStage(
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
        val layout = remember(lines, w, h, density) {
            pxBuildSteps(lines, w, h, measurer, density)
        }
        Canvas(Modifier.fillMaxSize()) {
            tick
            val posMs = posProvider()
            val sky = LyricStageMath.pixelSkyColors(posMs, durationMs)
            val biome = LyricStageMath.pixelBiomeAt(posMs, durationMs)
            val pose = LyricStageMath.pixelFoxPose(posMs)
            val ww = size.width
            val hh = size.height
            drawPxScene(ww, hh, sky, biome, pose, posMs, durationMs, layout, idx, measurer, density, trackTitle, trackArtist)
        }
    }
}

/** 画整个像素场景：天空 → 日月 → 远山 → 地面 → 路 → 台阶歌词 → 小狐 → 翻译。 */
private fun DrawScope.drawPxScene(
    w: Float,
    h: Float,
    sky: IntArray,
    biome: LyricStageMath.PixelBiome,
    pose: LyricStageMath.PixelFoxPose,
    posMs: Long,
    durationMs: Long,
    layout: PxLayout,
    curIndex: Int,
    measurer: TextMeasurer,
    density: Float,
    trackTitle: String,
    trackArtist: String,
) {
    // 1) 天空三段渐变（占上 62%）
    drawRect(
        brush = Brush.verticalGradient(
            listOf(Color(sky[0]), Color(sky[1]), Color(sky[2])),
            startY = 0f,
            endY = h * 0.64f,
        ),
    )
    // 2) 太阳 / 月亮
    val sunX = w * 0.78f
    val sunY = h * 0.20f
    drawCircle(Color(biome.sunArgb).copy(alpha = 0.22f), min(w, h) * 0.10f, Offset(sunX, sunY))
    drawCircle(Color(biome.sunArgb), min(w, h) * 0.058f, Offset(sunX, sunY))

    // 3) 远山（两座锯齿剪影）
    val farPath = Path().apply {
        moveTo(0f, h * 0.60f)
        lineTo(w * 0.20f, h * 0.44f)
        lineTo(w * 0.36f, h * 0.54f)
        lineTo(w * 0.60f, h * 0.38f)
        lineTo(w * 0.82f, h * 0.52f)
        lineTo(w, h * 0.46f)
        lineTo(w, h * 0.66f)
        lineTo(0f, h * 0.66f)
        close()
    }
    drawPath(farPath, Color(biome.mountainFarArgb))
    val nearPath = Path().apply {
        moveTo(0f, h * 0.62f)
        lineTo(w * 0.26f, h * 0.50f)
        lineTo(w * 0.50f, h * 0.58f)
        lineTo(w * 0.74f, h * 0.47f)
        lineTo(w, h * 0.56f)
        lineTo(w, h * 0.66f)
        lineTo(0f, h * 0.66f)
        close()
    }
    drawPath(nearPath, Color(biome.mountainNearArgb).copy(alpha = 0.72f))

    // 4) 地面 + 路（像素带）
    drawRect(Color(biome.groundArgb), topLeft = Offset(0f, h * 0.64f), size = Size(w, h * 0.36f))
    drawRect(Color(biome.roadArgb), topLeft = Offset(0f, h * 0.76f), size = Size(w, h * 0.12f))
    // 路沿：滚动像素点（随 posMs）
    val scroll = (posMs / 55f) % 60f
    var rx = -scroll
    while (rx < w) {
        drawRect(Color(biome.accentArgb).copy(alpha = 0.45f), Offset(rx, h * 0.872f), Size(18f, 4f))
        rx += 60f
    }
    // 星星（星河旅途段才画，其它段也有极淡的颗粒）
    val starCount = if (biome == LyricStageMath.PixelBiome.STARFIELD) 70 else 26
    for (i in 0 until starCount) {
        val sx = pxHash(9000 + i * 17) * w
        val sy = pxHash(5000 + i * 13) * h * 0.42f
        val a = 0.25f + 0.55f * abs(sin((posMs / 900f) + i * 1.7f))
        drawRect(Color(0xFFE8ECFF).copy(alpha = a * 0.7f), Offset(sx, sy), Size(2f, 2f))
    }

    // 5) 台阶歌词：只在当前行附近画 3 行（前一行淡、当前亮、后一行淡）
    val steps = layout.steps
    if (steps.isNotEmpty()) {
        val curSteps = steps.filter { it.rowIndex == curIndex }
        val prevSteps = steps.filter { it.rowIndex == curIndex - 1 }
        val nextSteps = steps.filter { it.rowIndex == curIndex + 1 }
        drawPxRow(prevSteps, posMs, w, h, 0.30f, false, measurer, density)
        drawPxRow(nextSteps, posMs, w, h, 0.30f, false, measurer, density)
        drawPxRow(curSteps, posMs, w, h, 1f, true, measurer, density)
    } else {
        // 无歌词：显示标题字牌
        drawPxTitle(w, h, trackTitle, trackArtist, posMs)
    }

    // 6) 小狐（在路面上，按 pixelFoxPose 迈步）
    drawPxFox(w, h, pose, posMs)
}

/** 画一行台阶歌词：每个字一个台阶（ledge），逐词点亮。 */
private fun DrawScope.drawPxRow(
    steps: List<PxStep>,
    posMs: Long,
    w: Float,
    h: Float,
    alphaMul: Float,
    isCurrent: Boolean,
    measurer: TextMeasurer,
    density: Float,
) {
    if (steps.isEmpty()) return
    val unit = min(h * 0.164f, w * 0.106f).coerceAtLeast(24f)
    // 小狐的「世界 x」＝ 当前正在唱的字；镜头跟着它往前
    val curWx = steps.lastOrNull { it.time <= posMs }?.x ?: steps.first().x
    // 台阶水平居中排版：把当前字落在屏幕 x=0.42w
    val baseWorldX = curWx
    for (s in steps) {
        val rel = s.x - baseWorldX
        // 屏幕：随相对距离衰减（越远越小）
        val focal = 7.9f
        val depth = max(1.6f, focal + rel * 0.55f)
        val sc = unit * focal / depth
        val sx = w * 0.42f + rel * sc * 0.20f
        val sy = h * 0.60f + s.y * 0.05f * h - s.z * 0.02f * h
        if (sx < -sc * 2f || sx > w + sc * 2f) continue
        val live = posMs >= s.time
        val recentMs = posMs - s.time
        val hit = if (live) (1f - smoothstep01(recentMs / 295f)).coerceIn(0f, 1f) else 0f
        // 台阶（ledge）：字下面一条平台
        val ledgeW = sc * 0.92f
        val ledgeTh = sc * 0.16f
        drawRect(Color(PX_SHADOW).copy(alpha = 0.62f * alphaMul), Offset(sx - ledgeW / 2f, sy + sc * 0.42f), Size(ledgeW, ledgeTh))
        val ledgeCol = if (live) Color(PX_GOLD) else Color(0xFFA6A2DB).copy(alpha = 0.62f)
        drawRect(ledgeCol.copy(alpha = alphaMul * if (live) 1f else 0.7f), Offset(sx - ledgeW / 2f, sy + sc * 0.42f + ledgeTh), Size(ledgeW, ledgeTh * 0.55f))
        // 字：逐字画（当前字弹一下 + glow）
        val fontPx = sc * 0.95f
        val style = TextStyle(
            fontSize = (fontPx / density).sp,
            fontWeight = FontWeight.ExtraBold,
            color = Color(PX_CREAM),
        )
        val lay = measurer.measure(AnnotatedString(s.text), style)
        val bounce = if (live && hit > 0f) 1f + hit * 0.16f else 1f
        val y = sy - sc * 0.16f - hit * sc * 0.10f
        if (live && isCurrent && hit > 0.01f) {
            drawCircle(Color(0xFFFFB856).copy(alpha = 0.20f * hit * alphaMul), sc * 0.8f, Offset(sx, y + fontPx * 0.5f))
        }
        drawText(
            textLayoutResult = lay,
            color = if (live) Color(PX_CREAM) else Color(PX_CREAM).copy(alpha = 0.55f),
            topLeft = Offset(sx - lay.size.width / 2f, y - lay.size.height / 2f),
            alpha = alphaMul * (if (live) 1f else 0.62f),
        )
        // 唱过 + 当前 → 金色高亮
        if (live) {
            drawText(
                textLayoutResult = lay,
                color = Color(PX_GOLD),
                topLeft = Offset(sx - lay.size.width / 2f, y - lay.size.height / 2f),
                alpha = alphaMul * 0.34f * (if (isCurrent) 1f else 0.6f),
            )
        }
    }
}

/** 无歌词时：像素标题牌。 */
private fun DrawScope.drawPxTitle(w: Float, h: Float, title: String, artist: String, posMs: Long) {
    if (title.isBlank()) return
    val fs = min(w * 0.058f, h * 0.055f).coerceAtLeast(16f)
    drawRect(
        Color(0xFF0E1220).copy(alpha = 0.72f),
        topLeft = Offset(w * 0.15f, h * 0.44f),
        size = Size(w * 0.70f, fs * 1.8f),
    )
    drawRect(
        Color(PX_GOLD).copy(alpha = 0.6f),
        topLeft = Offset(w * 0.15f, h * 0.44f + fs * 1.8f),
        size = Size(w * 0.70f, 2f),
    )
    if (artist.isNotBlank()) {
        drawRect(Color(0xFFFFF6D8).copy(alpha = 0.35f), Offset(w * 0.18f, h * 0.44f + fs * 2.0f), Size(fs * 2.5f, 1f))
    }
}

/** 小狐：像素方块拼，在路面居中偏左，按 pixelFoxPose 迈步/摆手/跳。 */
private fun DrawScope.drawPxFox(
    w: Float,
    h: Float,
    pose: LyricStageMath.PixelFoxPose,
    posMs: Long,
) {
    val u = min(w, h) * 0.012f
    val foxX = w * 0.16f
    val foxY = h * 0.80f - pose.jumpHeightPx * u + pose.bodyBobPx * u * 0.6f
    // 地面影子
    drawOval(
        Color(0xFF171439).copy(alpha = 0.45f),
        topLeft = Offset(foxX - 2f * u, h * 0.86f),
        size = Size(22f * u, 4f * u),
    )
    // 身体
    drawRect(Color(0xFFF5A24B), Offset(foxX, foxY - 20f * u), Size(28f * u, 22f * u))
    drawRect(Color(0xFFFFD7A0), Offset(foxX + 4f * u, foxY - 14f * u), Size(16f * u, 10f * u))
    // 耳朵（带 earTilt）
    val earShift = pose.earTilt * u * 0.3f
    drawRect(Color(0xFFE07A2A), Offset(foxX + 2f * u + earShift, foxY - 28f * u), Size(7f * u, 9f * u))
    drawRect(Color(0xFFE07A2A), Offset(foxX + 18f * u - earShift, foxY - 28f * u), Size(7f * u, 9f * u))
    // 眼睛
    drawRect(Color(0xFF23140A), Offset(foxX + 10f * u, foxY - 14f * u), Size(4f * u, 4f * u))
    drawRect(Color(0xFF23140A), Offset(foxX + 20f * u, foxY - 14f * u), Size(4f * u, 4f * u))
    // 腿（按 legAngleA/B 前后交替）
    val legA = pose.legAngleA / 90f * 3f * u
    val legB = pose.legAngleB / 90f * 3f * u
    drawRect(Color(0xFFE07A2A), Offset(foxX + 4f * u + legA, foxY + 2f * u), Size(5f * u, 8f * u))
    drawRect(Color(0xFFE07A2A), Offset(foxX + 19f * u + legB, foxY + 2f * u), Size(5f * u, 8f * u))
    // 尾巴（按 tailSwing 上下摆动）
    val tailDy = pose.tailSwing * u * 0.25f
    drawRect(Color(0xFFF5A24B), Offset(foxX - 8f * u, foxY - 10f * u + tailDy), Size(10f * u, 6f * u))
}
