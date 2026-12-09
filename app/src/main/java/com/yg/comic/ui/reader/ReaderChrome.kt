package com.yg.comic.ui.reader

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack

/**
 * 阅读器控制栏的「随页面取色」方案。
 *
 * 原则：控制栏永远比当前页面**更极端**一点，靠明暗差 + 1dp 亮边框 + 大投影把自己托起来，
 * 让它在浅色漫画页和深色小说页上都能一眼分出来，而不是一块固定的死黑。
 * - 浅色页面（白底漫画、浅色主题）：板子压到接近墨黑，对比最清晰。
 * - 深色页面（黑底阅读、深色主题）：板子比页面**稍浅**一点，靠边框和阴影和页面分离。
 */
data class ReaderChromeTint(
    val container: Color,
    val border: Color,
    val content: Color,
    val shadow: Color,
    val pageLuminance: Float = 0.5f,
)

/**
 * 按**页面底色**取色的版本：控制栏不反色，而是走同色系「浮起一层」。
 *
 * 之前浅色页面一律压成墨黑，在护眼绿/米黄这类有色纸面上就像贴了一块黑板，非常突兀。
 * 现在：浅纸面 → 把纸面色提亮成同色浅板，靠更深的描边 + 重投影和纸面分开；
 * 深纸面 → 把纸面色提亮一档，依旧是同色系，不再是一块凭空的黑。
 */
fun readerChromeTintFor(pageColor: Color): ReaderChromeTint {
    val l = luminanceOf(pageColor)
    return if (l >= 0.5f) {
        ReaderChromeTint(
            container = lerp(pageColor, Color.White, 0.62f).copy(alpha = 0.97f),
            border = lerp(pageColor, Color.Black, 0.55f).copy(alpha = 0.55f),
            content = lerp(pageColor, Color.Black, 0.80f),
            shadow = Color(0x66000000),
            pageLuminance = l,
        )
    } else {
        ReaderChromeTint(
            container = lerp(pageColor, Color.White, 0.14f).copy(alpha = 0.97f),
            border = Color(0x4DFFFFFF),
            content = Color(0xFFF2F4F7),
            shadow = Color(0xCC000000),
            pageLuminance = l,
        )
    }
}

/** sRGB 近似亮度（0=纯黑，1=纯白）。 */
fun luminanceOf(color: Color): Float =
    0.2126f * color.red + 0.7152f * color.green + 0.0722f * color.blue

fun readerChromeTint(pageLuminance: Float): ReaderChromeTint {
    val l = pageLuminance.coerceIn(0f, 1f)
    return if (l >= 0.55f) {
        // 浅色页面：板子明显更深
        ReaderChromeTint(
            container = Color(0xF70E1014),
            border = Color(0x2BFFFFFF),
            content = Color(0xFFF6F7F9),
            shadow = Color(0xA6000000),
            pageLuminance = l,
        )
    } else {
        // 深色页面：板子比页面浅一档
        val lift = (l + 0.16f).coerceIn(0.12f, 0.26f)
        ReaderChromeTint(
            container = Color(lift * 1.00f, lift * 1.06f, lift * 1.16f, 0.97f),
            border = Color(0x4DFFFFFF),
            content = Color(0xFFF2F4F7),
            shadow = Color(0xCC000000),
            pageLuminance = l,
        )
    }
}

/** 顶部：和底栏同语言的悬浮胶囊（带返回、书名、右侧动作）。 */
@Composable
fun ReaderTopChrome(
    tint: ReaderChromeTint,
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val shape = RoundedCornerShape(26.dp)
    Row(
        modifier
            .fillMaxWidth()
            .height(52.dp)
            .shadow(16.dp, shape, clip = false, ambientColor = tint.shadow, spotColor = tint.shadow)
            .clip(shape)
            .background(tint.container)
            .border(1.dp, tint.border, shape)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack, modifier = Modifier.size(44.dp)) {
            Icon(Icons.Filled.ArrowBack, contentDescription = "返回", tint = tint.content)
        }
        Text(
            title, color = tint.content, fontSize = 15.sp, fontWeight = FontWeight.Medium,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.weight(1f),
        )
        actions()
    }
}

/** 底部第一条：横向胶囊（翻章 / 进度 / 页码）。 */
@Composable
fun ReaderChromeCapsule(
    tint: ReaderChromeTint,
    modifier: Modifier = Modifier,
    height: Int = 54,
    content: @Composable RowScope.() -> Unit,
) {
    val shape = RoundedCornerShape((height / 2).dp)
    Row(
        modifier
            .fillMaxWidth()
            .height(height.dp)
            .shadow(20.dp, shape, clip = false, ambientColor = tint.shadow, spotColor = tint.shadow)
            .clip(shape)
            .background(tint.container)
            .border(1.dp, tint.border, shape)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/** 底部第二条：跟随的圆形小按钮，与胶囊同材质、同边框、同投影逻辑。 */
@Composable
fun ReaderChromeCircle(
    tint: ReaderChromeTint,
    onClick: (() -> Unit)?,
    contentDescription: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val shape = CircleShape
    Box(
        modifier
            .size(46.dp)
            .shadow(10.dp, shape, clip = false, ambientColor = tint.shadow, spotColor = tint.shadow)
            .clip(shape)
            .background(tint.container)
            .border(1.dp, tint.border, shape),
        contentAlignment = Alignment.Center,
    ) {
        IconButton(
            onClick = { onClick?.invoke() },
            enabled = onClick != null,
            modifier = Modifier.fillMaxSize(),
        ) { content() }
    }
}

/**
 * 细进度线（替代 Miuix 默认蓝色滑条）：2dp 白色轨道 + 4dp 白色圆点，拖动/点击可跳页。
 */
@Composable
fun ReaderProgressLine(
    fraction: Float,
    tint: ReaderChromeTint,
    modifier: Modifier = Modifier,
    onScrub: ((Float) -> Unit)? = null,
) {
    var widthPx by remember { mutableFloatStateOf(1f) }
    val f = fraction.coerceIn(0f, 1f)
    val gestures = if (onScrub == null) Modifier else Modifier
        .pointerInput(Unit) {
            detectTapGestures { off ->
                onScrub?.invoke((off.x / widthPx).coerceIn(0f, 1f))
            }
        }
        .pointerInput(Unit) {
            detectHorizontalDragGestures { change, _ ->
                onScrub?.invoke((change.position.x / widthPx).coerceIn(0f, 1f))
            }
        }
    Canvas(
        modifier
            .fillMaxWidth()
            .height(18.dp)
            .onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
            .then(gestures),
    ) {
        val cy = size.height / 2f
        val trackW = 2.dp.toPx()
        drawLine(Color(0x38FFFFFF), Offset(0f, cy), Offset(size.width, cy), trackW, StrokeCap.Round)
        drawLine(Color(0xE6FFFFFF), Offset(0f, cy), Offset(size.width * f, cy), trackW, StrokeCap.Round)
        drawCircle(tint.content, radius = 4.dp.toPx(), center = Offset(size.width * f, cy))
    }
}

/**
 * 分段选择（翻页方向 / 字重 / 简繁 / 翻页动画等共用）。
 *
 * 选中态不再用品牌蓝实心块：改成「onSurface 实心 + surface 文字」，明暗主题自动反转，
 * 和阅读器整体的中性调子一致；未选中是描边浅底，一眼能看出选的是哪格。
 */
@Composable
fun ReaderSegRow(
    label: String,
    labels: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text(label, fontSize = MiuixTheme.textStyles.body2.fontSize, color = MiuixTheme.colorScheme.onSurface)
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth()) {
            labels.forEachIndexed { i, text ->
                val on = i == selected
                Box(
                    Modifier
                        .weight(1f)
                        .padding(horizontal = 2.dp)
                        .height(38.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (on) MiuixTheme.colorScheme.onSurface else MiuixTheme.colorScheme.surfaceVariant)
                        .border(
                            1.dp,
                            if (on) Color.Transparent else MiuixTheme.colorScheme.onSurface.copy(alpha = 0.10f),
                            RoundedCornerShape(12.dp),
                        )
                        .clickable { onSelect(i) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text, maxLines = 1, fontSize = 12.sp,
                        color = if (on) MiuixTheme.colorScheme.surface else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        }
    }
}

/** 底部胶囊中间那块「章 · 页」文字 + 细进度线。 */
@Composable
fun ReaderCapsuleCenter(
    label: String,
    fraction: Float,
    tint: ReaderChromeTint,
    modifier: Modifier = Modifier,
    onScrub: ((Float) -> Unit)? = null,
) {
    Column(modifier.padding(horizontal = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            label, color = tint.content, fontSize = 12.sp, maxLines = 1,
            overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        ReaderProgressLine(fraction = fraction, tint = tint, modifier = Modifier.fillMaxWidth(), onScrub = onScrub)
    }
}

