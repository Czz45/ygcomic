package com.yg.comic.music.lyrics

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 封面提取出的舞台色板（全部 Color 化，供舞台氛围光/色块使用）。 */
data class StagePalette(
    val primary: Color,
    val secondary: Color,
    val accent: Color,
    val deep: Color,
    val glow: Color,
)

val DefaultStagePalette: StagePalette = StagePalette(
    primary = Color(0xFF7C5CFF),
    secondary = Color(0xFF4CC9F0),
    accent = Color(0xFFFFB86C),
    deep = Color(0xFF171327),
    glow = Color(0xFF9B7BFF),
)

data class StageCoverArt(
    val crisp: ImageBitmap?,
    val blurred: ImageBitmap?,
    val palette: StagePalette,
    val loaded: Boolean = false,
)

private val stageCoverHttp: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()
}

/** 把封面字节解码成舞台用的小图 + 96×96 采样像素；在线封面与内嵌封面共用。 */
private fun decodeStageCoverPixels(bytes: ByteArray): Pair<Bitmap, IntArray>? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sample = 1
    while (bounds.outWidth / sample > 1024 || bounds.outHeight / sample > 1024) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
    val crisp = if (max(decoded.width, decoded.height) > 512) {
        val ratio = 512f / max(decoded.width, decoded.height)
        Bitmap.createScaledBitmap(
            decoded,
            (decoded.width * ratio).roundToInt().coerceAtLeast(1),
            (decoded.height * ratio).roundToInt().coerceAtLeast(1),
            true,
        )
    } else decoded
    val thumb = Bitmap.createScaledBitmap(decoded, 96, 96, true)
    val pixels = IntArray(96 * 96)
    thumb.getPixels(pixels, 0, 96, 0, 0, 96, 96)
    return crisp to pixels
}

/**
 * 封面高清小图（最大 512px，供 AM 大卡/黑胶标签）+ 96×96 三趟盒式模糊缓存背景图 + 四色调色板。
 * 按 trackUri 只在曲目切换时在 IO/Default 线程各算一次；绝不在绘制帧里做模糊。
 */
@Composable
fun rememberStageCoverArt(context: Context, trackUri: String?, coverUrl: String? = null): StageCoverArt {
    val state by produceState(
        initialValue = StageCoverArt(null, null, DefaultStagePalette),
        key1 = trackUri,
        key2 = coverUrl,
    ) {
        if (trackUri.isNullOrBlank() && coverUrl.isNullOrBlank()) {
            value = StageCoverArt(null, null, DefaultStagePalette, loaded = true)
            return@produceState
        }
        val loadedArt = withContext(Dispatchers.IO) {
            runCatching {
                val remote = coverUrl?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                val localCover = coverUrl?.takeIf {
                    it.startsWith("file://") || it.startsWith("content://") || it.startsWith("/")
                }
                if (remote != null) {
                    val bytes = runCatching {
                        val req = Request.Builder()
                            .url(remote)
                            .header("User-Agent", "Mozilla/5.0")
                            .build()
                        stageCoverHttp.newCall(req).execute().use { resp ->
                            if (resp.isSuccessful) resp.body?.bytes() else null
                        }
                    }.getOrNull()
                    if (bytes != null && bytes.isNotEmpty()) {
                        decodeStageCoverPixels(bytes)?.let { return@runCatching it }
                    }
                } else if (localCover != null) {
                    val bytes = runCatching {
                        val uri = Uri.parse(localCover)
                        when {
                            uri.scheme == "file" -> uri.path?.let { java.io.File(it).readBytes() }
                            uri.scheme == "content" ->
                                context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                            else -> java.io.File(localCover).readBytes()
                        }
                    }.getOrNull()
                    if (bytes != null && bytes.isNotEmpty()) {
                        decodeStageCoverPixels(bytes)?.let { return@runCatching it }
                    }
                }
                if (trackUri.isNullOrBlank() || Uri.parse(trackUri).scheme == "kugou") {
                    return@runCatching null
                }
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context, Uri.parse(trackUri))
                    val bytes = retriever.embeddedPicture ?: return@runCatching null
                    decodeStageCoverPixels(bytes)
                } finally {
                    runCatching { retriever.release() }
                }
            }.getOrNull()
        }
        if (loadedArt == null) {
            value = StageCoverArt(null, null, DefaultStagePalette, loaded = true)
        } else {
            val (crispBmp, pixels96) = loadedArt
            val art = withContext(Dispatchers.Default) {
                val blurredPixels = LyricStageMath.boxBlurArgb(pixels96, 96, 96, radius = 9, passes = 3)
                val blurBmp = Bitmap.createBitmap(blurredPixels, 96, 96, Bitmap.Config.ARGB_8888)
                    .asImageBitmap()
                val swatch = LyricStageMath.paletteFromPixels(pixels96, count = 4)
                val boosted = swatch.map { LyricStageMath.boostVibrancy(it, minSat = 0.45f) }
                val p0 = boosted.getOrElse(0) { 0xFF7C5CFF.toInt() }
                val p1 = boosted.getOrElse(1) { p0 }
                val p2 = boosted.getOrElse(2) { p1 }
                val r = ((p0 shr 16) and 0xFF) * 0.28f
                val g = ((p0 shr 8) and 0xFF) * 0.28f
                val b = (p0 and 0xFF) * 0.28f
                val deep = (0xFF shl 24) or (r.roundToInt().coerceIn(0, 255) shl 16) or
                    (g.roundToInt().coerceIn(0, 255) shl 8) or b.roundToInt().coerceIn(0, 255)
                val pal = StagePalette(
                    primary = Color(p0),
                    secondary = Color(p1),
                    accent = Color(p2),
                    deep = Color(deep),
                    glow = Color(LyricStageMath.boostVibrancy(p0, minSat = 0.5f)),
                )
                Triple(blurBmp, pal, Unit)
            }
            value = StageCoverArt(crispBmp.asImageBitmap(), art.first, art.second, loaded = true)
        }
    }
    return state
}

/**
 * 封面一次性模糊图 + 深色遮罩 + 慢速流光光晕舞台背景。
 * posProvider 只在 Canvas draw 阶段读取，不触发重组。
 */
@Composable
fun StageBackdrop(
    cover: StageCoverArt,
    posProvider: () -> Long,
    modifier: Modifier = Modifier,
    scrimTopAlpha: Float = 0.46f,
    scrimBottomAlpha: Float = 0.82f,
) {
    Canvas(modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val blurred = cover.blurred
        if (blurred != null) {
            val bw = blurred.width.toFloat()
            val bh = blurred.height.toFloat()
            val scale = max(w / bw, h / bh)
            val dw = bw * scale
            val dh = bh * scale
            drawImage(
                image = blurred,
                srcOffset = androidx.compose.ui.unit.IntOffset.Zero,
                srcSize = androidx.compose.ui.unit.IntSize(blurred.width, blurred.height),
                dstOffset = androidx.compose.ui.unit.IntOffset(((w - dw) / 2f).roundToInt(), ((h - dh) / 2f).roundToInt()),
                dstSize = androidx.compose.ui.unit.IntSize(dw.roundToInt(), dh.roundToInt()),
                filterQuality = FilterQuality.Medium,
            )
        } else {
            drawRect(brush = Brush.linearGradient(listOf(cover.palette.deep, Color(0xFF101018), cover.palette.primary.copy(alpha = 0.35f))))
        }
        drawRect(
            brush = Brush.verticalGradient(
                0f to Color(0xFF0B0B12).copy(alpha = scrimTopAlpha),
                0.45f to Color(0xFF0B0B12).copy(alpha = min(scrimTopAlpha, scrimBottomAlpha)),
                1f to Color(0xFF0B0B12).copy(alpha = scrimBottomAlpha),
            )
        )
        // 慢速漂移的两团主色光晕
        val t = posProvider().toFloat() * 0.00016f
        val gx1 = w * (0.28f + 0.16f * kotlin.math.sin(t))
        val gy1 = h * (0.24f + 0.10f * kotlin.math.cos(t * 1.3f))
        val gx2 = w * (0.74f + 0.14f * kotlin.math.cos(t * 0.8f + 1.7f))
        val gy2 = h * (0.68f + 0.12f * kotlin.math.sin(t * 0.9f))
        val glowR1 = max(w, h) * 0.48f
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(cover.palette.glow.copy(alpha = 0.34f), Color.Transparent),
                center = Offset(gx1, gy1),
                radius = glowR1,
            ),
            radius = glowR1,
            center = Offset(gx1, gy1),
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(cover.palette.secondary.copy(alpha = 0.24f), Color.Transparent),
                center = Offset(gx2, gy2),
                radius = glowR1 * 0.9f,
            ),
            radius = glowR1 * 0.9f,
            center = Offset(gx2, gy2),
        )
    }
}

/**
 * 当前句索引只在「索引变化」时更新一次，posMs 每帧推进不引起整页重组。
 */
@Composable
fun rememberCurrentLineIndex(lines: List<LyricLine>, posProvider: () -> Long): Int {
    if (lines.isEmpty()) return -1
    val latestPos by rememberUpdatedState(posProvider)
    var index by remember(lines) {
        mutableIntStateOf(indexAtBinary(lines, latestPos()).coerceAtLeast(0))
    }
    LaunchedEffect(lines) {
        snapshotFlow { latestPos() }.collect { p ->
            val i = indexAtBinary(lines, p)
            if (i != index) index = i
        }
    }
    return index
}

fun indexAtBinary(lines: List<LyricLine>, positionMs: Long): Int {
    if (lines.isEmpty()) return -1
    var lo = 0
    var hi = lines.size - 1
    var ans = -1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        if (lines[mid].beginMs <= positionMs) {
            ans = mid
            lo = mid + 1
        } else hi = mid - 1
    }
    return ans
}

/**
 * 双遍裁切扫光歌词（drawWithCache 缓存 TextLayoutResult + Brush，每帧只在 draw 阶段重绘裁切矩形）。
 * 逐词模式按词进度映射字符位置，普通 LRC 按句进度线性扫光。
 */
@Composable
fun SweepLyricText(
    text: String,
    style: TextStyle,
    sweepProvider: () -> Float,
    modifier: Modifier = Modifier,
    unsungColor: Color = Color.White.copy(alpha = 0.42f),
    sungColors: List<Color> = listOf(Color.White, Color(0xFFD8F3FF)),
    textAlign: TextAlign = TextAlign.Center,
    drawEdgeBar: Boolean = true,
    // 373：可选「真实字形像素比例」提供器（0..1，按字符边界像素算出的裁切比例）。
    // 传了就用它当裁切右边界（替代 sweepProvider 的字数比例），保证亮条落在真实字缝上。
    pixelFracProvider: ((androidx.compose.ui.text.TextLayoutResult) -> Float)? = null,
) {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val maxWidthPx = with(density) { maxWidth.toPx().roundToInt() }.coerceAtLeast(32)
        val resolvedStyle = remember(style, unsungColor, textAlign) {
            style.copy(color = unsungColor, textAlign = textAlign)
        }
        val layout = remember(measurer, text, resolvedStyle, maxWidthPx) {
            measurer.measure(AnnotatedString(text), resolvedStyle, constraints = Constraints(maxWidth = maxWidthPx))
        }
        val hDp = with(density) { layout.size.height.toDp() }
        val latestSweep = rememberUpdatedState(sweepProvider)
        val latestPixelFrac = rememberUpdatedState(pixelFracProvider)
        Box(
            Modifier
                .fillMaxWidth()
                .height(hDp)
                .drawWithCache {
                    val brush = Brush.horizontalGradient(sungColors)
                    val edgeBrush = Brush.verticalGradient(
                        listOf(Color.White.copy(alpha = 0f), Color.White.copy(alpha = 0.9f), Color.White.copy(alpha = 0f))
                    )
                    val layoutW = layout.size.width.toFloat()
                    val x0 = when (textAlign) {
                        TextAlign.Center -> ((size.width - layoutW) / 2f).coerceAtLeast(0f)
                        TextAlign.End -> (size.width - layoutW).coerceAtLeast(0f)
                        else -> 0f
                    }
                    onDrawBehind {
                        // 第一遍：未唱暗色底字
                        drawText(textLayoutResult = layout, color = unsungColor, topLeft = Offset(x0, 0f))
                        val frac = latestSweep.value().coerceIn(0f, 1f)
                        val pixelFrac = latestPixelFrac.value?.invoke(layout)?.coerceIn(0f, 1f)
                        if (frac > 0.001f) {
                            val useFrac = pixelFrac ?: frac
                            val right = (x0 + layoutW * useFrac).coerceIn(0f, size.width)
                            clipRect(left = 0f, top = 0f, right = right, bottom = size.height) {
                                drawText(textLayoutResult = layout, brush = brush, topLeft = Offset(x0, 0f))
                            }
                            if (drawEdgeBar && frac in 0.005f..0.995f && right > x0 + 1f) {
                                drawRoundRect(
                                    brush = edgeBrush,
                                    topLeft = Offset(right - 1.dp.toPx(), size.height * 0.08f),
                                    size = Size(2.dp.toPx(), size.height * 0.84f),
                                    cornerRadius = CornerRadius(4f, 4f),
                                )
                            }
                        }
                    }
                }
        )
    }
}

data class VinylMotion(val angleDeg: Float, val armDeg: Float, val speedRatio: Float)

/**
 * 黑胶转速与唱臂状态：播放 33rpm（约 180°/s 视觉加速到 168°/s），暂停转速指数缓停，
 * 速度归零后 LaunchedEffect 退出循环不空转；唱臂角度跟随转速比缓动落下/抬起。
 */
@Composable
fun rememberVinylMotion(playing: Boolean): State<VinylMotion> {
    val state = remember {
        androidx.compose.runtime.mutableStateOf(VinylMotion(0f, -24f, 0f))
    }
    LaunchedEffect(playing) {
        var lastNanos = 0L
        var angle = state.value.angleDeg
        var speedRatio = state.value.speedRatio
        val targetRatio = if (playing) 1f else 0f
        while (true) {
            withFrameNanos { now ->
                val dt = if (lastNanos == 0L) 0.016f else ((now - lastNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                lastNanos = now
                speedRatio += (targetRatio - speedRatio) * (1f - exp(-dt * if (playing) 2.4f else 3.2f))
                if (!playing && speedRatio < 0.004f) speedRatio = 0f
                angle = (angle + 168f * speedRatio * dt) % 360f
                val armDeg = -24f + 30f * smoothstep01(speedRatio)
                state.value = VinylMotion(angle, armDeg, speedRatio)
            }
            if (!playing && speedRatio == 0f) break
        }
    }
    return state
}

fun smoothstep01(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    return x * x * (3f - 2f * x)
}

/** 在 DrawScope 里画居中裁切封面。 */
fun androidx.compose.ui.graphics.drawscope.DrawScope.drawCoverCropped(bitmap: ImageBitmap, dst: Rect) {
    val bw = bitmap.width.toFloat()
    val bh = bitmap.height.toFloat()
    val scale = max(dst.width / bw, dst.height / bh)
    val sw = dst.width / scale
    val sh = dst.height / scale
    val sx = (bw - sw) / 2f
    val sy = (bh - sh) / 2f
    drawImage(
        image = bitmap,
        srcOffset = androidx.compose.ui.unit.IntOffset(sx.roundToInt(), sy.roundToInt()),
        srcSize = androidx.compose.ui.unit.IntSize(sw.roundToInt().coerceAtLeast(1), sh.roundToInt().coerceAtLeast(1)),
        dstOffset = androidx.compose.ui.unit.IntOffset(dst.left.roundToInt(), dst.top.roundToInt()),
        dstSize = androidx.compose.ui.unit.IntSize(dst.width.roundToInt(), dst.height.roundToInt()),
        filterQuality = FilterQuality.Medium,
    )
}

/** 舞台歌词标准样式工厂。 */
fun stageLyricStyle(fontSize: Float, weight: FontWeight = FontWeight.Bold, letterSpacing: Float = 0.5f): TextStyle =
    TextStyle(
        fontSize = fontSize.sp,
        fontWeight = weight,
        letterSpacing = letterSpacing.sp,
        lineHeight = (fontSize * 1.28f).sp,
    )

/** 进度区间映射工具（把 ms 映射到 progress 相位）。 */
fun progressBetween(posMs: Long, startMs: Long, endMs: Long): Float {
    if (endMs <= startMs) return if (posMs >= startMs) 1f else 0f
    return ((posMs - startMs).toFloat() / (endMs - startMs).toFloat()).coerceIn(0f, 1f)
}

/** 行级/词级统一：某行处于当前或已过时返回已唱比例（供非当前行扫光或点亮）。 */
fun lineSungFraction(line: LyricLine, endMs: Long, posMs: Long): Float =
    LyricStageMath.sweepOverallProgress(line, posMs, endMs).coerceIn(0f, 1f)
