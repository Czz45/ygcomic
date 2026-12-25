// Ported from Zilux2 (AGPL-3.0) — original: web/src/ui/candyPalette.ts, candySky.ts,
// candyMurals.ts, candyTheatre.ts, candyPrint.ts, candyEdition.ts, candyJewels.ts, candyMotion.ts
package com.yg.comic.music.lyrics

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AColor
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

private const val CD_CREAM = 0xFFFFFDF3.toInt()
private const val CD_WHITE = 0xFFFFFFFF.toInt()

/** candyPalette.ts:4-64 — HSL→ARGB + 6 组色相预设 + 9 色色板。 */
private fun cdHsl(h: Float, s: Float, l: Float): Int {
    val hh = ((h % 360f) + 360f) % 360f / 360f
    val ss = s.coerceIn(0f, 1f)
    val ll = l.coerceIn(0f, 1f)
    if (ss <= 0f) {
        val v = (ll * 255f).toInt().coerceIn(0, 255)
        return AColor.argb(255, v, v, v)
    }
    val q = if (ll < 0.5f) ll * (1f + ss) else ll + ss - ll * ss
    val p = 2f * ll - q
    fun hue2rgb(t0: Float): Float {
        var t = t0
        if (t < 0f) t += 1f
        if (t > 1f) t -= 1f
        return when {
            t < 1f / 6f -> p + (q - p) * 6f * t
            t < 0.5f -> q
            t < 2f / 3f -> p + (q - p) * (2f / 3f - t) * 6f
            else -> p
        }
    }
    return AColor.argb(
        255,
        (hue2rgb(hh + 1f / 3f) * 255f).toInt().coerceIn(0, 255),
        (hue2rgb(hh) * 255f).toInt().coerceIn(0, 255),
        (hue2rgb(hh - 1f / 3f) * 255f).toInt().coerceIn(0, 255),
    )
}

private val CD_HUES = listOf(
    listOf(342f, 22f, 198f, 266f),
    listOf(188f, 221f, 340f, 263f),
    listOf(264f, 313f, 182f, 215f),
    listOf(32f, 352f, 163f, 322f),
    listOf(326f, 280f, 30f, 206f),
    listOf(213f, 171f, 312f, 254f),
)

private data class CdPalette(
    val paper: Int, val base: Int, val fruit: Int, val milk: Int, val v: Int,
    val shade: Int, val syrup: Int, val jelly: Int, val ink: Int,
) {
    val key: String get() = "$paper-$base-$fruit-$milk-$v-$shade-$syrup-$jelly-$ink"
}

/** candyPalette.ts paletteFor(index, choice, art, seed) — choice4 从封面主色推导 hue。 */
private fun cdPalette(index: Int, choice: Int, cover: StageCoverArt): CdPalette {
    val sat = 0.73f
    val hue: Float
    val a: Float
    val b: Float
    val c: Float
    val shadow: Float
    if (choice in 0..3) {
        val hs = CD_HUES[choice]
        hue = hs[0]; a = hs[1]; b = hs[2]; c = hs[3]; shadow = c
    } else if (choice == 4) {
        val cp = cover.palette.primary
        val rgb = AColor.rgb((cp.red * 255f).toInt(), (cp.green * 255f).toInt(), (cp.blue * 255f).toInt())
        val hsv = FloatArray(3)
        AColor.colorToHSV(rgb, hsv)
        hue = hsv[0]; a = (hue + 34f) % 360f; b = (hue + 162f) % 360f
        c = (hue + 224f) % 360f; shadow = hue - 19f
    } else {
        val hs = CD_HUES[Math.floorMod(index, CD_HUES.size)]
        hue = hs[0]; a = hs[1]; b = hs[2]; c = hs[3]; shadow = c
    }
    return CdPalette(
        paper = cdHsl(hue, sat, 0.895f),
        base = cdHsl(hue, sat, 0.772f),
        fruit = cdHsl(a, sat + 0.03f, 0.827f),
        milk = cdHsl(b, sat - 0.06f, 0.797f),
        v = cdHsl(c, sat - 0.13f, 0.712f),
        shade = cdHsl(shadow, 0.38f, 0.455f),
        syrup = cdHsl(hue, sat, 0.562f),
        jelly = cdHsl(if (choice == 4) a else c, sat - 0.04f, 0.596f),
        ink = cdHsl(shadow, 0.37f, 0.315f),
    )
}

private fun cdPaint(color: Int, style: Paint.Style = Paint.Style.FILL): Paint =
    Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; this.style = style }

private fun cdBitmap(w: Float, h: Float): Bitmap =
    Bitmap.createBitmap(max(1, w.toInt()), max(1, h.toInt()), Bitmap.Config.ARGB_8888)

private fun cdRoundRect(c: AndroidCanvas, x: Float, y: Float, w: Float, h: Float, r: Float, paint: Paint) {
    c.drawRoundRect(RectF(x, y, x + w, y + h), r, r, paint)
}

/** candyMurals.ts:67-104 mural(25) — 12 个半透明对话气泡 + 三白点 + 粉彩渐变天空。 */
private fun cdMuralBitmap(w: Int, h: Int, p: CdPalette): Bitmap {
    val bmp = cdBitmap(w.toFloat(), h.toFloat())
    val c = AndroidCanvas(bmp)
    val sky = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(0f, 0f, w * 0.35f, h.toFloat(), intArrayOf(p.fruit, p.paper, p.milk), null, Shader.TileMode.CLAMP)
    }
    c.drawPaint(sky)
    // candySky 中心柔光 + 两色团柔和扩散
    val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(w * 0.52f, h * 0.44f, w * 0.75f, CD_WHITE, 0x00FFFFFF, Shader.TileMode.CLAMP)
    }
    c.drawPaint(glow)
    val s = w / 1450f
    val tones = intArrayOf(p.base, p.fruit, p.milk, p.v, CD_WHITE)
    for (j in 0 until 12) {
        val bx = w / 2f + (-996f + j * 193f) * s
        val by = h * 0.42f + (-40f + sin(j * 2.1f) * 461f) * s
        val rot = (sin(j * 0.2f))
        c.save()
        c.translate(bx, by)
        c.rotate(Math.toDegrees(rot.toDouble()).toFloat())
        c.scale(s, s)
        val fill = cdPaint(tones[j % 4] and 0x00FFFFFF or 0x95000000.toInt())
        cdRoundRect(c, -156f, -93f, 312f, 186f, 71f, fill)
        val tail = Path().apply {
            moveTo(-64f, 80f)
            quadTo(-69f, 117f, -107f, 136f)
            quadTo(-25f, 127f, -4f, 80f)
            close()
        }
        c.drawPath(tail, fill)
        val dot = cdPaint(0xBAFFFFFF.toInt())
        for (k in -1..1) c.drawCircle(k * 63f, 0f, 16f, dot)
        c.restore()
    }
    // candySky 两层 hash 网格闪烁光点（静态底，另在帧里叠动态 sparkle）
    var seed = 1337
    fun rnd(): Float {
        seed = seed * 1103515245 + 12345
        return ((seed ushr 16) and 0x7FFF) / 32767f
    }
    val starPaint = cdPaint(0xD8FFFFFF.toInt())
    for (i in 0 until 42) {
        val x = rnd() * w
        val y = rnd() * h
        c.drawCircle(x, y, (1f + rnd() * 2.6f) * (w / 1080f), starPaint)
    }
    return bmp
}

/** candyPrint.ts:8-69 candyType — 糖壳 3D 渐变字，缓存为 Bitmap。 */
private fun cdTypeBitmap(text: String, flavor: Int, p: CdPalette): Bitmap {
    val size = 192f
    val ascii = text.all { it.code < 128 }
    val face = Typeface.create(if (ascii) "sans-serif-black" else "sans-serif", Typeface.BOLD)
    val probe = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = face; textSize = size }
    val tw = max(42f, probe.measureText(text))
    val cw = min(3072f, tw + 112f)
    val ch = size + 132f
    val bmp = cdBitmap(cw, ch)
    val c = AndroidCanvas(bmp)
    c.scale(cw / (tw + 112f), 1f)
    c.translate((tw + 112f) / 2f, ch / 2f - 6f)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = face
        textSize = size
        textAlign = Paint.Align.CENTER
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    val fm = paint.fontMetrics
    val y = when {
        text.any { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' } -> size * 0.34f
        text.any { !it.isLetterOrDigit() && !it.isWhitespace() } -> size * 0.36f
        else -> (fm.ascent - fm.descent) / 2f
    }
    val sideColor = if (flavor == 1) p.jelly else p.syrup
    val glaze = if (flavor == 0) intArrayOf(CD_WHITE, CD_WHITE, CD_CREAM, p.fruit)
    else intArrayOf(CD_WHITE, if (flavor == 1) p.milk else p.base, sideColor, sideColor)
    fun grad(vararg colors: Int): LinearGradient =
        LinearGradient(-28f, -size * 0.48f + y, 16f, size * 0.51f + y, colors, null, Shader.TileMode.CLAMP)
    fun stroke(color: Int, width: Float, dy: Float = 0f, dx: Float = 0f) {
        paint.style = Paint.Style.STROKE
        paint.shader = null
        paint.color = color
        paint.strokeWidth = width
        c.drawText(text, dx, y + dy, paint)
    }
    fun stroke(sh: Shader, width: Float, dy: Float = 0f, dx: Float = 0f) {
        paint.style = Paint.Style.STROKE
        paint.shader = sh
        paint.strokeWidth = width
        c.drawText(text, dx, y + dy, paint)
    }
    // 1) 投影（setShadowLayer 只作用于第一笔）
    paint.setShadowLayer(11f, 0f, 9f, p.ink and 0x00FFFFFF or 0x70000000)
    stroke(p.ink, 32f, 20f, 11f)
    paint.clearShadowLayer()
    // 2) 侧面挤出（6 层对角渐变）
    val side = grad(p.shade, sideColor, p.shade, p.ink)
    var d = 18f
    while (d > 0f) {
        stroke(side, 30f, d, d * 0.56f)
        d -= 3f
    }
    // 3) 壳层
    stroke(if (flavor == 1) p.milk else p.base, 29f, 11f, 6f)
    stroke(sideColor, 29f, 7f, 4f)
    stroke(CD_CREAM, 29f)
    stroke(grad(p.shade, p.ink, p.shade), 18f, 1f)
    stroke(sideColor, 11f, 2f, 1f)
    // 4) 高光细线 + glaze 填充
    stroke(if (flavor == 0) CD_WHITE else CD_CREAM, 4f, -1.5f, -1f)
    val glazeShader = grad(*glaze)
    stroke(glazeShader, 2f)
    paint.style = Paint.Style.FILL
    paint.shader = glazeShader
    c.drawText(text, 0f, y, paint)
    // 5) source-atop 斜向玻璃反光带
    val layer = c.saveLayer(0f, 0f, cw, ch, null)
    val shine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(0f, -92f + y, 0f, 58f + y, intArrayOf(0x00FFFFFF, 0x68FFFFFF, 0x00FFFFFF), null, Shader.TileMode.CLAMP)
        xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)
    }
    c.drawRect(-tw / 2f - 40f, -98f + y, tw / 2f + 40f, 52f + y, shine)
    c.restoreToCount(layer)
    return bmp
}

/** candyTheatre.ts:60-77 badge(25) — 奶白胶囊牌 + 内部高光渐变 + 小尾巴。 */
private fun cdBadgeBitmap(w: Float, h: Float, rowIdx: Int, p: CdPalette): Bitmap {
    val bmp = cdBitmap(w, h)
    val c = AndroidCanvas(bmp)
    val u = h / 280f
    val sx = u
    val tr = max(1f, u * 84f)
    // 阴影
    cdRoundRect(c, 12f * u, 18f * u, w - 24f * u, 209f * u, tr, cdPaint(p.shade and 0x00FFFFFF or 0x88000000.toInt()))
    // 奶白底
    cdRoundRect(c, 12f * u, 7f * u, w - 24f * u, 209f * u, tr, cdPaint(CD_CREAM))
    // 内部粉彩高光
    val flavor = p.fruit // colors[(n%4)+1] 简化取主果色
    val gloss = LinearGradient(
        22f * u, 17f * u, w - 22f * u, 205f * u,
        intArrayOf(CD_WHITE, flavor, p.milk, CD_WHITE), null, Shader.TileMode.CLAMP,
    )
    cdRoundRect(c, 22f * u, 17f * u, w - 44f * u, 188f * u, max(1f, u * 76f), cdPaint(0).apply { shader = gloss })
    // 小尾巴
    val tx = (if (rowIdx % 2 == 1) 0.77f else 0.23f) * w
    c.save()
    c.translate(tx, 186f * u)
    c.scale(if (rowIdx % 2 == 1) -sx else sx, u)
    val tail = Path().apply {
        moveTo(-24f, 0f)
        quadTo(-15f, 41f, -54f, 80f)
        quadTo(30f, 62f, 66f, 0f)
        close()
    }
    c.drawPath(tail, cdPaint(CD_WHITE))
    c.restore()
    return bmp
}

/** candyJewels.ts — 程序化生成立体光泽糖果宝石（圆环/星星/气泡/珍珠）。 */
private fun cdJewelBitmap(kind: Int, color: Int, size: Int = 256): Bitmap {
    val bmp = cdBitmap(size.toFloat(), size.toFloat())
    val c = AndroidCanvas(bmp)
    val r = size * 0.43f
    val cx = size / 2f
    val cy = size / 2f
    val dark = AColor.argb(255, (AColor.red(color) * 0.55f).toInt(), (AColor.green(color) * 0.55f).toInt(), (AColor.blue(color) * 0.65f).toInt())
    when (kind) {
        0 -> { // hoop：多层径向渐变圆管 + 左上高光弧
            val outer = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = RadialGradient(cx - r * .28f, cy - r * .3f, r * 1.15f, intArrayOf(CD_WHITE, color, dark), null, Shader.TileMode.CLAMP) }
            c.drawCircle(cx, cy, r, outer)
            val hole = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = RadialGradient(cx + r * .12f, cy + r * .14f, r * .62f, 0x00000000, dark, Shader.TileMode.CLAMP) }
            c.drawCircle(cx, cy, r * 0.58f, hole)
            c.drawCircle(cx, cy, r * 0.58f, cdPaint(0x00000000).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) })
            val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; strokeWidth = r * 0.13f; strokeCap = Paint.Cap.ROUND
                shader = LinearGradient(cx - r, cy - r, cx + r, cy + r, 0xE0FFFFFF.toInt(), 0x20FFFFFF, Shader.TileMode.CLAMP)
            }
            c.drawArc(RectF(cx - r * .8f, cy - r * .8f, cx + r * .8f, cy + r * .8f), 188f, 115f, false, arc)
        }
        1 -> { // star：五角糖果星 + 光泽 + 可爱表情
            val path = Path()
            for (i in 0 until 10) {
                val ang = (-90 + i * 36) * PI.toFloat() / 180f
                val rad = if (i % 2 == 0) r else r * 0.48f
                val px = cx + cos(ang) * rad
                val py = cy + sin(ang) * rad
                if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            path.close()
            val starPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(cx - r, cy - r, cx + r, cy + r, intArrayOf(0xFFFFFFFF.toInt(), color, dark), null, Shader.TileMode.CLAMP)
            }
            c.drawPath(path, starPaint)
            c.drawCircle(cx - r * .18f, cy - r * .04f, r * .05f, cdPaint(0xAA553366.toInt()))
            c.drawCircle(cx + r * .18f, cy - r * .04f, r * .05f, cdPaint(0xAA553366.toInt()))
            val smile = Path().apply {
                moveTo(cx - r * .12f, cy + r * .10f)
                quadTo(cx, cy + r * .22f, cx + r * .12f, cy + r * .10f)
            }
            c.drawPath(smile, cdPaint(0xAA553366.toInt()).apply { style = Paint.Style.STROKE; strokeWidth = r * .035f; strokeCap = Paint.Cap.ROUND })
        }
        2 -> { // bubble/ball：高光球
            val ball = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(cx - r * .32f, cy - r * .34f, r * .08f, intArrayOf(CD_WHITE, color, dark), null, Shader.TileMode.CLAMP)
            }
            c.drawCircle(cx, cy, r, ball)
            c.drawCircle(cx - r * .34f, cy - r * .36f, r * .13f, cdPaint(0xB0FFFFFF.toInt()))
        }
        else -> { // pearl：小光珠
            val ball = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(cx - r * .3f, cy - r * .3f, r * .1f, intArrayOf(CD_WHITE, color, dark), null, Shader.TileMode.CLAMP)
            }
            c.drawCircle(cx, cy, r, ball)
        }
    }
    return bmp
}

private fun cdSparkle(c: AndroidCanvas, x: Float, y: Float, r: Float, color: Int) {
    val path = Path().apply {
        moveTo(x, y - r)
        quadTo(x + r * .12f, y - r * .12f, x + r, y)
        quadTo(x + r * .12f, y + r * .12f, x, y + r)
        quadTo(x - r * .12f, y + r * .12f, x - r, y)
        quadTo(x - r * .12f, y - r * .12f, x, y - r)
        close()
    }
    c.drawPath(path, cdPaint(color))
}

private data class CdGlyph(
    val text: String,
    val onset: Long,
    val end: Long,
    val flavor: Int,
    val bitmap: ImageBitmap,
    val unitW: Float,
    val unitH: Float,
    val space: Float,
    var x: Float = 0f,
    var y: Float = 0f,
    var rot: Float = 0f,
    var row: Int = 0,
)

private data class CdToken(
    val text: String,
    val onset: Long,
    val end: Long,
    val flavor: Int,
    val x: Float,
    val y: Float,
    val rot: Float,
    val row: Int,
    val bitmap: ImageBitmap,
    val drawW: Float,
    val drawH: Float,
)

private data class CdRowCard(
    val x: Float,
    val y: Float,
    val rot: Float,
    val w: Float,
    val h: Float,
    val bitmap: ImageBitmap,
    val onset: Long,
)

private data class CdPage(
    val tokens: List<CdToken>,
    val cards: List<CdRowCard>,
    val em: Float,
)

private fun cdHash(seed: Int, salt: Int): Float {
    var x = seed * 374761393 + salt * 668265263
    x = (x xor (x ushr 13)) * 1274126177
    x = x xor (x ushr 16)
    return ((x ushr 8) and 0xFFFFFF) / 16777216f
}

/** candyMotion.ts:21-25 bounce(t, strength) — 保留原版阻尼弹性公式。 */
private fun cdBounce(t: Float, strength: Float): Float {
    val x = t.coerceIn(0f, 1f)
    val wave = (cos(11.5f * x) + 0.448f * sin(11.5f * x)) * exp(-5.15f * x).toFloat() * (1f - ((x - 0.64f) / 0.36f).coerceIn(0f, 1f))
    val calm = (1f - x) * (1f - x) * (1f - x)
    return (1f - calm - strength * (wave - calm)).coerceIn(0.05f, 1.35f)
}

private fun cdTokenize(line: LyricLine): List<Triple<String, Long, Long>> {
    val begin = line.beginMs
    val end = (line.endMs - begin).coerceAtLeast(120L) + begin
    if (line.words.isNotEmpty()) {
        return line.words.filter { it.text.isNotBlank() }.map {
            Triple(it.text, it.startMs, (it.startMs + it.durMs).coerceAtMost(end + 2000L))
        }
    }
    val raw = line.text.trim()
    if (raw.isEmpty()) return emptyList()
    // 英文按空格断词，中文按字/词断；标点并到前一词
    val parts = ArrayList<String>()
    val sb = StringBuilder()
    for (ch in raw) {
        if (ch.isWhitespace()) {
            if (sb.isNotEmpty()) { parts.add(sb.toString()); sb.clear() }
        } else if (ch.code > 127) {
            if (sb.isNotEmpty()) { parts.add(sb.toString()); sb.clear() }
            parts.add(ch.toString())
        } else {
            sb.append(ch)
            if (ch == ',' || ch == '.' || ch == '!' || ch == '?' || ch == ';') {
                parts.add(sb.toString()); sb.clear()
            }
        }
    }
    if (sb.isNotEmpty()) parts.add(sb.toString())
    if (parts.isEmpty()) return emptyList()
    val totalLen = parts.sumOf { it.length.coerceAtLeast(1) }.toFloat()
    var acc = 0f
    return parts.map { t ->
        val s0 = begin + (acc / totalLen * (end - begin)).toLong()
        acc += t.length.coerceAtLeast(1)
        val s1 = begin + (acc / totalLen * (end - begin)).toLong()
        Triple(t, s0, s1.coerceAtLeast(s0 + 1L))
    }
}

/** candyEdition.ts compose + candyPrint.ts typeset + candyTheatre.ts badge(25) 组合。 */
private fun cdCompose(
    line: LyricLine,
    lineIndex: Int,
    mode: Int,
    w: Float,
    h: Float,
    p: CdPalette,
    cache: MutableMap<String, ImageBitmap>,
): CdPage {
    val cues = cdTokenize(line)
    if (cues.isEmpty()) return CdPage(emptyList(), emptyList(), 1f)
    val flavorSeq = intArrayOf(2, 0, 1, 0, 0, 2)
    val raw = cues.mapIndexed { k, (txt, onset, end) ->
        val flavor = flavorSeq[(k + lineIndex) % flavorSeq.size]
        val key = "T:${p.key}:$flavor:$txt"
        val bmp = cache.getOrPut(key) { cdTypeBitmap(txt, flavor, p).asImageBitmap() }
        val scale = if (k == 0) 1.16f else 1f + 0.085f * cos(k * 2.2f + lineIndex)
        CdGlyph(
            text = txt, onset = onset, end = end, flavor = flavor, bitmap = bmp,
            unitW = bmp.width / 192f * scale, unitH = bmp.height / 192f * scale, space = 0.33f,
        )
    }
    val widthOf: (List<CdGlyph>) -> Float =
        { row -> row.sumOf { it.unitW.toDouble() + it.space.toDouble() }.toFloat() }
    val total = widthOf(raw)
    val n = min(5, max(2, kotlin.math.ceil(total / 4.85f).toInt()))
    val rows = ArrayList<List<CdGlyph>>()
    var cursor = 0
    for (j in 0 until n) {
        val left = raw.drop(cursor)
        if (j == n - 1 || left.size <= 1) { rows.add(left); break }
        val desired = widthOf(left) / (n - j)
        var best = 0
        var cost = Float.POSITIVE_INFINITY
        var ww = 0f
        for (k in 0 until left.size - 1) {
            ww += left[k].unitW + (if (k > 0) left[k].space else 0f)
            val c = abs(ww - desired) + (if (left[k].onset == left[k + 1].onset) 1.5f else 0f)
            if (c < cost) { cost = c; best = k + 1 }
            if (ww > desired + 2f) break
        }
        if (best == 0) { rows.add(left); break }
        rows.add(left.subList(0, best))
        cursor += best
    }
    val step = 2.23f
    val spanOfRow = ArrayList<Float>()
    rows.forEachIndexed { j, row ->
        val sign = if (j % 2 == 1) 1f else -1f
        val y0 = ((rows.size - 1) * 0.5f - j) * step
        val x0 = when (mode) {
            25 -> sign * 1.41f
            30 -> sign * 1.41f
            28 -> 0f
            38 -> sign * 0.75f
            40 -> -sign * 1.41f
            else -> sign * 0.68f
        }
        val tilt = when (mode) {
            25 -> -sign * 0.065f
            24 -> 0.108f
            28 -> -0.077f
            30 -> -sign * 0.065f
            38 -> sign * 0.13f
            else -> sign * 0.05f
        }
        spanOfRow.add(widthOf(row))
        var pen = -widthOf(row) / 2f
        row.forEachIndexed { k, g ->
            if (k > 0) pen += g.space
            val d = pen + g.unitW / 2f
            pen += g.unitW
            g.x = x0 + d * cos(tilt)
            g.y = y0 + d * sin(tilt)
            g.rot = tilt
            g.row = j
        }
    }
    // 适配屏幕：整组 + 牌宽完整落入 86% 屏宽、40% 屏高
    val maxRowSpan = (spanOfRow.maxOrNull() ?: 2f) + 1.12f
    val totalHeight = (rows.size - 1) * step + 2.2f
    val em = min(min(w * 0.86f / maxRowSpan, h * 0.40f / totalHeight), w * 0.135f)
    val cx = w / 2f
    val cy = h * 0.46f
    val tokens = ArrayList<CdToken>()
    val cards = ArrayList<CdRowCard>()
    for (j in rows.indices) {
        val row = rows[j]
        val tilt = row.first().rot
        val x1 = row.first().x - row.first().unitW / 2f
        val x2 = row.last().x + row.last().unitW / 2f
        val cardX = cx + ((x1 + x2) / 2f) * em
        val cardY = cy + ((row.first().y + row.last().y) / 2f) * em - 0.092f * (1.6875f * em * 1.27f)
        val cardW = ((x2 - x1) / max(0.8f, cos(tilt)) + 1.12f) * em
        val cardH = max(row.maxOf { it.unitH }, 1.6875f) * 1.27f * em
        val cacheKey = "B:${p.key}:$j:${cardW.toInt()}:${cardH.toInt()}"
        val badge = cache.getOrPut(cacheKey) { cdBadgeBitmap(cardW, cardH, j, p).asImageBitmap() }
        cards.add(CdRowCard(cardX, cardY, tilt, cardW, cardH, badge, row.first().onset))
        for (g in row) {
            tokens.add(
                CdToken(
                    text = g.text, onset = g.onset, end = g.end, flavor = g.flavor,
                    x = cx + g.x * em, y = cy + g.y * em, rot = tilt, row = j,
                    bitmap = g.bitmap, drawW = (g.unitW + 112f / 192f) * em, drawH = g.unitH * em,
                )
            )
        }
    }
    if (cache.size > 90) cache.clear()
    return CdPage(tokens, cards, em)
}

private fun DrawScope.cdDrawScaled(
    bmp: ImageBitmap, cx: Float, cy: Float, dw: Float, dh: Float, alpha: Float = 1f,
) {
    drawImage(
        bmp,
        dstOffset = IntOffset((cx - dw / 2f).toInt(), (cy - dh / 2f).toInt()),
        dstSize = IntSize(dw.toInt().coerceAtLeast(1), dh.toInt().coerceAtLeast(1)),
        alpha = alpha,
    )
}

private fun DrawScope.cdDrawSparkles(w: Float, h: Float, ms: Long, color: Int) {
    for (i in 0 until 16) {
        val hx = cdHash(31 + i, 7)
        val hy = cdHash(31 + i, 19)
        val x = hx * w
        val y = ((hy + ms * 0.000008f * (0.4f + hx)) % 1f) * h
        val r = (3f + 6f * cdHash(31 + i, 29)) * (w / 1080f) * (0.7f + 0.3f * sin(ms / 420f + i))
        drawCircle(Color(color).copy(alpha = 0.75f), radius = r, center = Offset(x, y))
        drawLine(
            Color(0x99FFFFFF), Offset(x - r * 2f, y), Offset(x + r * 2f, y), strokeWidth = 1f,
        )
        drawLine(
            Color(0x99FFFFFF), Offset(x, y - r * 2f), Offset(x, y + r * 2f), strokeWidth = 1f,
        )
    }
}

/**
 * 糖果飞行 (CANDY)：Zilux2 mode=25「果汁对话」高保真原生移植。
 * 1:1 搬用 candyPalette 色板、mural(25) 对话气泡、candyType 糖壳渐变字、
 * edition(25) 左右错位微倾版式、badge(25) 奶白胶囊牌、bounce 入场动效与立体糖果宝石。
 */
@Composable
fun CandyStage(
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
    prefsStore: CandyPrefsStore,
) {
    val prefs by prefsStore.state.collectAsStateWithLifecycle()
    val idx = curIndex.coerceIn(0, (lines.size - 1).coerceAtLeast(0))
    val paletteKey = "${cover.palette.hashCode()}-${lines.size}"
    val p = remember(prefs.palette, paletteKey) { cdPalette(idx, prefs.palette, cover) }
    val cache = remember { mutableMapOf<String, ImageBitmap>() }
    val measurer = rememberTextMeasurer()
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(playing) {
        if (playing) while (true) withFrameNanos { tick = it }
    }
    BoxWithConstraints(
        modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { onSeek(idx) } },
    ) {
        val w = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val h = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val line = lines.getOrNull(idx)
        val mode = if (prefs.layout == 0) 25 + (idx % 4) else prefs.layout
        val page = remember(idx, w, h, mode, prefs.reveal, p.key, line?.text, line?.words?.size) {
            if (line == null) CdPage(emptyList(), emptyList(), 1f)
            else cdCompose(line, idx, mode, w, h, p, cache)
        }
        val mural = remember(w.toInt(), h.toInt(), p.key) { cdMuralBitmap(w.toInt(), h.toInt(), p).asImageBitmap() }
        val jewels = remember(p.key, w.toInt()) {
            listOf(
                cdJewelBitmap(0, 0xFF57B7FF.toInt()).asImageBitmap() to Triple(0.11f, 0.13f, 0.19f),
                cdJewelBitmap(1, 0xFFFF78C8.toInt()).asImageBitmap() to Triple(0.84f, 0.12f, 0.17f),
                cdJewelBitmap(2, 0xFF62C4FF.toInt()).asImageBitmap() to Triple(0.07f, 0.29f, 0.065f),
                cdJewelBitmap(0, 0xFF8E7BFF.toInt()).asImageBitmap() to Triple(0.88f, 0.79f, 0.15f),
                cdJewelBitmap(2, 0xFF63AAFF.toInt()).asImageBitmap() to Triple(0.11f, 0.77f, 0.13f),
            )
        }
        Canvas(Modifier.fillMaxSize()) {
            tick
            val ms = posProvider()
            cdDrawScaled(mural, w / 2f, h / 2f, w, h)
            cdDrawSparkles(w, h, ms, 0xAAFFFFFF.toInt())
            if (prefs.showJewels) {
                for ((i, entry) in jewels.withIndex()) {
                    val (bmp, pos) = entry
                    val floatY = sin(ms / 2100f + i * 1.7f).toFloat() * h * 0.012f * prefs.levity
                    val sz = w * pos.third
                    val cx = w * pos.first
                    val cy = h * pos.second + floatY
                    rotate(degrees = sin(ms / 3200f + i).toFloat() * 8f * prefs.levity, pivot = Offset(cx, cy)) {
                        cdDrawScaled(bmp, cx, cy, sz, sz)
                    }
                }
            }
            // 牌组（整行胶囊）
            for ((j, card) in page.cards.withIndex()) {
                val age = ms - card.onset
                val inTime = ((age + 67f) / 425f).coerceIn(0f, 1f)
                val pop = cdBounce(inTime, 0.72f * prefs.spring)
                val activeLift = page.tokens.filter { it.row == j && ms >= it.onset }
                    .maxOfOrNull { sin(PI.toFloat() * ((ms - it.onset) / 437f).coerceIn(0f, 1f)) } ?: 0f
                val alpha = (inTime * 3f).coerceIn(0f, 1f)
                if (alpha <= 0.01f) continue
                val sc = pop
                val cw = card.w * sc
                val ch = card.h * sc * (1f + activeLift * 0.06f * prefs.jelly)
                val cx = card.x
                val cy = card.y + (1f - pop) * (-0.29f * page.em) - page.em * 0.046f * activeLift * prefs.jelly
                val rot = Math.toDegrees(card.rot.toDouble()).toFloat() + (1f - pop) * (if (j % 2 == 1) 10.3f else -10.3f)
                rotate(degrees = rot, pivot = Offset(cx, cy)) {
                    cdDrawScaled(card.bitmap, cx, cy, cw, ch, alpha)
                }
            }
            // 糖壳 3D 字（逐词/逐字点亮，叠在牌上方）
            for (tk in page.tokens) {
                val age = ms - tk.onset
                val inTime = ((age + 67f) / 425f).coerceIn(0f, 1f)
                val pop = cdBounce(inTime, 0.72f * prefs.spring)
                val active = if (ms >= tk.onset && ms <= tk.end + 200L)
                    sin(PI.toFloat() * ((ms - tk.onset) / 437f).coerceIn(0f, 1f)) else 0f
                val alpha = (inTime * 3f).coerceIn(0f, 1f) * (if (ms < tk.onset - 250) 0.42f else 1f)
                if (alpha <= 0.01f) continue
                val lit = ms >= tk.onset
                val sc = pop * (1f + active * 0.06f * prefs.jelly)
                val dw = tk.drawW * sc
                val dh = tk.drawH * sc
                val cx = tk.x
                val cy = tk.y - page.em * 0.046f * active * prefs.jelly + (1f - pop) * (-0.29f * page.em)
                rotate(degrees = Math.toDegrees(tk.rot.toDouble()).toFloat(), pivot = Offset(cx, cy)) {
                    cdDrawScaled(tk.bitmap, cx, cy, dw, dh, alpha * (if (lit) 1f else 0.55f))
                }
            }
            // 中文翻译胶囊（candyPrint.ts:310-330 subtitle）
            val tr = line?.translation
            if (prefs.showTranslation && !tr.isNullOrBlank()) {
                cdDrawSubtitle(tr, w, h * 0.46f + page.em * 1.9f, p, measurer)
            }
        }
    }
}

private fun DrawScope.cdDrawSubtitle(
    text: String,
    w: Float,
    centerY: Float,
    p: CdPalette,
    measurer: TextMeasurer,
) {
    val fs = (w * 0.032f).coerceIn(11f, 18f)
    val style = TextStyle(fontSize = (fs / (w / 1080f)).sp, fontWeight = FontWeight.Bold)
    val layout = measurer.measure(AnnotatedString(text), style)
    val padX = fs * 1.4f
    val boxW = min(w * 0.86f, layout.size.width + padX * 2f)
    val boxH = fs * 2.0f
    val left = (w - boxW) / 2f
    val top = centerY.coerceIn(0f, size.height - boxH - 16f) - boxH / 2f
    val r = androidx.compose.ui.geometry.CornerRadius(boxH / 2f, boxH / 2f)
    drawRoundRect(
        color = Color(p.ink),
        topLeft = Offset(left, top), size = Size(boxW, boxH), cornerRadius = r,
    )
    drawRoundRect(
        color = Color(CD_CREAM),
        topLeft = Offset(left + 1.5f, top + 1.5f), size = Size(boxW - 3f, boxH - 3f),
        cornerRadius = androidx.compose.ui.geometry.CornerRadius((boxH - 3f) / 2f, (boxH - 3f) / 2f),
        style = androidx.compose.ui.graphics.drawscope.Stroke(2.5f),
    )
    drawText(
        textLayoutResult = layout, color = Color(CD_CREAM),
        topLeft = Offset((w - layout.size.width) / 2f, top + (boxH - layout.size.height) / 2f),
    )
}
