package com.yg.comic.ui.anime

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import com.yg.comic.anime.CoverRect
import kotlin.math.roundToInt

/**
 * 312：播放页封面处理（两件纯视觉的事，都不碰播放/换源/书架逻辑）。
 *
 * ① AnimePlayerBackdrop：用当前番剧封面做一层压暗的模糊大图当播放器背景，替掉纯黑。
 *    模糊只在换封面时算一次（先缩到极小再放大），结果 remember 缓存，不逐帧重算。
 * ② AnimeCoverIntro：进播放页时封面从略小放大到铺满播放器区域并淡出，接上后面的画面，
 *    避免「硬切」。
 */

/** 模糊采样后的小图宽度：越小越糊、越省。 */
private const val BLUR_SAMPLE_WIDTH = 18

/** 缓存模糊结果的输出最大宽度，避免超大图占内存。 */
private const val BLUR_MAX_WIDTH = 720

/**
 * 一次性「模糊」：把图缩到很小再放大回原尺寸，得到低成本高斯感，之后只使用这张缓存图。
 * 纯函数，方便单测。
 */
internal fun blurSampleSize(w: Int, h: Int, target: Int): Pair<Int, Int> {
    if (w <= 0 || h <= 0) return 1 to 1
    val t = target.coerceAtLeast(1)
    val scale = t.toFloat() / maxOf(w, h).toFloat()
    return (w * scale).toInt().coerceAtLeast(1) to (h * scale).toInt().coerceAtLeast(1)
}

/** 封面放大进度 p∈[0,1] → 缩放倍数：0.72 起，1.0 落。 */
internal fun coverIntroScale(p: Float): Float = 0.72f + 0.28f * p.coerceIn(0f, 1f)

/** 封面放大进度 p∈[0,1] → 透明度：前 55% 不透明，后 45% 淡出到 0。 */
internal fun coverIntroAlpha(p: Float): Float {
    val q = p.coerceIn(0f, 1f)
    return if (q < 0.55f) 1f else (1f - (q - 0.55f) / 0.45f).coerceIn(0f, 1f)
}

/** 315：封面飞行单轴线性插值（起点→终点，p 夹紧到 [0,1]）。纯函数，便于单测。 */
internal fun coverFlightLerp(from: Float, to: Float, p: Float): Float =
    from + (to - from) * p.coerceIn(0f, 1f)

/**
 * 317：整页展开时的统一缩放倍数——起点宽度贴合卡片宽度、终点铺满整屏，按 p 线性过渡。
 * 只用「宽度比」做统一缩放，保证页面内容（封面在内）不变形；卡片太窄时夹到最小值避免 0。
 */
internal fun pageShellScale(originWidth: Float, fullWidth: Float, p: Float): Float {
    val q = p.coerceIn(0f, 1f)
    if (fullWidth <= 1f) return 1f
    val start = (originWidth / fullWidth).coerceIn(0.05f, 1f)
    return start + (1f - start) * q
}

/** 317：整页展开时的位移——从卡片左上角相对整屏左上角的偏移，按 p 线性回收到 0。 */
internal fun pageShellTranslation(fromOffset: Float, p: Float): Float =
    fromOffset * (1f - p.coerceIn(0f, 1f))

/** 317：找不到卡片时的降级——整页从 0.92 倍轻微放大到 1.0。 */
internal fun fallbackShellScale(p: Float): Float = 0.92f + 0.08f * p.coerceIn(0f, 1f)

/** 319：整页壳圆角随进度插值——p=0 时=卡片圆角，p=1（铺满）时=0；退出反向。纯函数，便于单测。 */
internal fun shellCornerRadius(corner: Dp, p: Float): Dp = corner * (1f - p.coerceIn(0f, 1f))

/** 326：播放器背景底色的选型——有模糊封面时压深黑（保证前景可读），没封面时回退主题面底色，避免展开时露出黑块被当成黑边。纯函数便于单测。 */
internal fun backdropUsesBlack(hasCover: Boolean): Boolean = hasCover

/** 在 IO 线程解码 + 缩小放大一次成模糊位图；失败返回 null（退化为黑底）。 */
internal fun decodeBlurredCover(url: String): ImageBitmap? = runCatching {
    val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
    conn.connectTimeout = 8_000
    conn.readTimeout = 8_000
    conn.requestMethod = "GET"
    val src = conn.inputStream.use { android.graphics.BitmapFactory.decodeStream(it) }
        ?: return@runCatching null
    val (sw, sh) = blurSampleSize(src.width, src.height, BLUR_SAMPLE_WIDTH)
    val small = android.graphics.Bitmap.createScaledBitmap(src, sw, sh, true)
    val outW = src.width.coerceIn(1, BLUR_MAX_WIDTH)
    val outH = (outW.toFloat() / src.width.toFloat() * src.height.toFloat()).toInt().coerceAtLeast(1)
    val upscaled = android.graphics.Bitmap.createScaledBitmap(small, outW, outH, true)
    src.recycle()
    small.recycle()
    upscaled.asImageBitmap()
}.getOrNull()

/** 换封面才重新解码；结果在组合里缓存，不随每帧重组重算。 */
@Composable
internal fun rememberBlurredCover(url: String?): ImageBitmap? {
    val key = url?.trim().orEmpty()
    var bmp by remember(key) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(key) {
        bmp = null
        if (key.isNotEmpty()) bmp = withContext(Dispatchers.IO) { decodeBlurredCover(key) }
    }
    return bmp
}

/** 播放器背景：模糊海报 + 自上而下的压暗渐变，保证前景控件可读。 */
@Composable
internal fun AnimePlayerBackdrop(cover: String?, modifier: Modifier = Modifier) {
    val bmp = rememberBlurredCover(cover)
    Box(modifier.fillMaxSize().background(if (backdropUsesBlack(bmp != null)) Color.Black else MiuixTheme.colorScheme.surfaceVariant)) {
        if (bmp != null) {
            Image(
                bitmap = bmp,
                contentDescription = null,
                modifier = Modifier.fillMaxSize().alpha(0.62f),
                contentScale = ContentScale.Crop,
            )
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(listOf(Color(0xB3000000), Color(0xE6000000))),
                ),
            )
        }
    }
}

/**
 * 进播放页的封面放大过渡：封面从 0.72 倍放大到铺满并淡出。
 * playKey 变化（换集/换剧）重新播放；p 到 1 后自身移除，不常驻遮挡画面。
 */
@Composable
internal fun AnimeCoverIntro(cover: String?, playKey: String, modifier: Modifier = Modifier) {
    if (cover.isNullOrBlank()) return
    val progress = remember(playKey) { Animatable(0f) }
    LaunchedEffect(playKey) {
        progress.snapTo(0f)
        progress.animateTo(1f, tween(durationMillis = 360, easing = FastOutSlowInEasing))
    }
    val p = progress.value
    if (p >= 1f) return
    val s = coverIntroScale(p)
    AsyncImage(
        model = cover,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier.fillMaxSize().graphicsLayer {
            scaleX = s
            scaleY = s
            alpha = coverIntroAlpha(p)
        },
    )
}

/**
 * 315：单层壳「封面飞行」。封面图从卡片实测矩形（origin，根坐标系）插值到播放器区域矩形
 * （target，根坐标系），图片本身跟着长，ContentScale.Crop 保证内容连续——不是把播放器黑框放大。
 * 只在最外层 Box 里画这一份节点，唱完一幕 p>=1 自身移除，期间不叠第二张图。
 * hostOrigin 是承载本覆盖层的外层 Box 在根坐标系里的左上角，用来把两端的根坐标换算成相对坐标。
 */
@Composable
internal fun AnimeCoverFlight(
    cover: String?,
    origin: CoverRect,
    target: Rect,
    hostOrigin: Offset,
    playKey: String,
    modifier: Modifier = Modifier,
) {
    if (cover.isNullOrBlank() || target.width <= 1f || target.height <= 1f) return
    val progress = remember(playKey) { Animatable(0f) }
    LaunchedEffect(playKey) {
        progress.snapTo(0f)
        progress.animateTo(1f, tween(durationMillis = 360, easing = FastOutSlowInEasing))
    }
    val p = progress.value
    if (p >= 1f) return
    val left = coverFlightLerp(origin.left - hostOrigin.x, target.left - hostOrigin.x, p)
    val top = coverFlightLerp(origin.top - hostOrigin.y, target.top - hostOrigin.y, p)
    val width = coverFlightLerp(origin.width, target.width, p)
    val height = coverFlightLerp(origin.height, target.height, p)
    // 末段淡出，交接给下面的真实播放器（与 311 观感一致）
    val fade = if (p > 0.82f) ((1f - p) / 0.18f).coerceIn(0f, 1f) else 1f
    val density = LocalDensity.current
    Box(
        modifier
            .offset { IntOffset(left.roundToInt(), top.roundToInt()) }
            .size(
                with(density) { width.coerceAtLeast(1f).toDp() },
                with(density) { height.coerceAtLeast(1f).toDp() },
            )
            .clip(RoundedCornerShape(10.dp))
            .graphicsLayer { alpha = fade },
    ) {
        AsyncImage(
            model = cover,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/**
 * 321：整页容器展开/收回已改用 Miuix NavDisplay + NavTransitions.Expansion
 * （见 AnimePane 的 AnimeWatchRoute 路由），这里的手写整页壳（AnimeWatchShell）已移除，
 * 避免与官方容器变换两套并存。上方的纯函数保留给单元测试与后续复用。
 */
@Composable
internal fun AnimeWatchShellRemovedPlaceholder() {
    // 故意留空：占位说明，勿删除本注释（便于追溯 321 移除手写壳）。
}
