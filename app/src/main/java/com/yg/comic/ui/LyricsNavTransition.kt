package com.yg.comic.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import coil3.BitmapImage
import coil3.imageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.allowHardware
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * 播放器进入/退出转场：单层壳（圆钮外壳整件展开）。
 *
 * 任意一帧只存在一份目标页内容节点：NavHost 目标 destination 本身就是壳，
 * 外轮廓用圆形 Shape 从右下圆钮实测中心扩到覆盖整屏；不额外叠一份页面。
 *
 * 壳的视觉直接在目标节点里随半径同步放大：圆钮外壳（外描边 + 包围环 + 旋转封面 + 暂停角标）
 * 从 50dp 原大小按同一倍率放大，封面跟着变大；中段开始目标页内容淡入接替封面，
 * 外壳描边随放大淡出，最终圆覆盖全屏只剩真实页面。退出时同一进度反向收缩。
 */

internal const val LYRICS_REVEAL_DURATION_MS = 420

/** 圆心到矩形四角的最大距离：progress=1 时圆必须完整覆盖整屏。 */
internal fun maxRevealRadius(size: Size, center: Offset): Float {
    val dx = maxOf(center.x, size.width - center.x).coerceAtLeast(0f)
    val dy = maxOf(center.y, size.height - center.y).coerceAtLeast(0f)
    return hypot(dx, dy)
}

/** 半径插值：progress=0 时恰好等于圆钮半径，1 时覆盖全屏。 */
internal fun revealRadius(
    size: Size,
    center: Offset,
    buttonRadiusPx: Float,
    progress: Float,
): Float {
    val p = progress.coerceIn(0f, 1f)
    val start = buttonRadiusPx.coerceAtLeast(0f)
    val end = maxOf(maxRevealRadius(size, center), start)
    return start + (end - start) * p
}

/** 壳视觉与目标页的交接曲线：先看见圆壳整件长大，随后页面在壳上交叉淡入、壳淡出。 */
private const val SHELL_SWAP_START = 0.22f
private const val SHELL_SWAP_END = 0.78f

internal fun shellVisualAlpha(progress: Float): Float =
    1f - smoothStep(SHELL_SWAP_START, SHELL_SWAP_END, progress.coerceIn(0f, 1f))

internal fun shellContentAlpha(progress: Float): Float =
    smoothStep(SHELL_SWAP_START, SHELL_SWAP_END, progress.coerceIn(0f, 1f))

private fun smoothStep(edge0: Float, edge1: Float, x: Float): Float {
    if (edge1 <= edge0) return if (x < edge0) 0f else 1f
    val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/** 以本地坐标 center 为圆心、radius 为半径的圆形裁切 Shape。 */
internal class CircularRevealShape(
    private val center: Offset,
    private val radius: Float,
) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline.Generic = Outline.Generic(
        Path().apply {
            val r = radius.coerceAtLeast(0f)
            addOval(Rect(center.x - r, center.y - r, center.x + r, center.y + r))
        },
    )
}

/**
 * 单层壳展开容器：直接包住目标页内容（唯一内容节点）。
 * 圆壳视觉在节点内部按同一 progress 放大、封面淡出、页面淡入。
 */
@Composable
internal fun SingleShellReveal(
    progress: Float,
    buttonBounds: Rect?,
    coverArt: String?,
    coverBitmap: ImageBitmap?,
    playing: Boolean,
    rotation: Float,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val p = progress.coerceIn(0f, 1f)
    val density = LocalDensity.current
    val context = LocalContext.current
    val defaultRadius = with(density) { FLOATING_MUSIC_BUTTON_DP.dp.toPx() / 2f }
    var topLeft by remember { mutableStateOf(Offset.Zero) }
    var rootSize by remember { mutableStateOf(IntSize.Zero) }
    // 圆壳放大后封面会铺满整屏：小圆钮按 50dp 解码的图直接拉大会糊成马赛克，
    // 这里单独按 1024 取一次高清封面缓存在壳里；加载完成前仍用圆钮原图的 AsyncImage 兜底。
    var shellCover by remember(coverArt, coverBitmap) { mutableStateOf(coverBitmap) }
    LaunchedEffect(coverArt, coverBitmap) {
        if (!coverArt.isNullOrBlank()) {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    val request = ImageRequest.Builder(context)
                        .data(coverArt)
                        .size(1024, 1024)
                        .allowHardware(false)
                        // 圆钮 AsyncImage 按 50dp 解码过同一 URL；跳过高清请求命中内存里的 50dp 小图缓存，
                        // 从磁盘缓存重新按 1024 解码，否则放大后还是马赛克。
                        .memoryCachePolicy(CachePolicy.DISABLED)
                        .build()
                    (context.imageLoader.execute(request).image as? BitmapImage)
                        ?.bitmap
                        ?.asImageBitmap()
                }.getOrNull()
            }
            if (loaded != null) shellCover = loaded
        } else {
            shellCover = coverBitmap
        }
    }
    val bounds = buttonBounds
    val localCenter = bounds?.center?.minus(topLeft)
    val buttonRadius = bounds?.width?.div(2f) ?: defaultRadius
    val areaReady = localCenter != null && rootSize.width > 0 && rootSize.height > 0
    val areaSize = Size(rootSize.width.toFloat(), rootSize.height.toFloat())
    val endRadius = if (areaReady && localCenter != null) {
        maxOf(maxRevealRadius(areaSize, localCenter), buttonRadius)
    } else buttonRadius
    val shellScale = if (buttonRadius > 0f) {
        if (areaReady && localCenter != null) {
            revealRadius(areaSize, localCenter, buttonRadius, p) / buttonRadius
        } else {
            1f + (endRadius / buttonRadius - 1f) * p
        }
    } else 1f

    Box(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { coords ->
                topLeft = coords.boundsInRoot().topLeft
                if (rootSize != coords.size) rootSize = coords.size
            }
            .graphicsLayer {
                clip = true
                val center = localCenter ?: Offset(size.width, size.height)
                val r = if (areaReady) {
                    revealRadius(Size(size.width, size.height), center, buttonRadius, p)
                } else {
                    buttonRadius * p
                }
                shape = CircularRevealShape(center = center, radius = r)
            },
    ) {
        // 圆钮同款外壳整件放大（先画在底层）：描边/包围环/封面/角标一起缩放；
        // 加载出高清封面后切 crisp 图，避免整件放大时源图只有 50dp 分辨率而糊掉。
        if (bounds != null && p < 0.999f) {
            val alpha = shellVisualAlpha(p)
            if (alpha > 0.002f && bounds.width > 0) {
                val buttonSizeDp = with(density) { bounds.width.toDp() }
                val left = bounds.left - topLeft.x
                val top = bounds.top - topLeft.y
                Box(
                    modifier = Modifier
                        .offset { IntOffset(left.roundToInt(), top.roundToInt()) }
                        .size(buttonSizeDp)
                        .graphicsLayer {
                            scaleX = shellScale
                            scaleY = shellScale
                            this.alpha = alpha
                        },
                ) {
                    FloatingMusicShellVisual(
                        coverArt = coverArt,
                        crisp = shellCover,
                        playing = playing,
                        rotation = rotation,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        // 目标页：画在外壳之上，与壳交叉淡入；alpha=1 时完全盖住外壳，单层壳裁剪由外层同一圆形负责。
        val contentAlpha = if (p >= 0.999f) 1f else shellContentAlpha(p)
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = contentAlpha },
        ) {
            content()
        }
    }
}