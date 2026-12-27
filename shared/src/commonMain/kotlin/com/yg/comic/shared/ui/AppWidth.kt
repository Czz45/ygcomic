package com.yg.comic.shared.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 手机、平板和 PC 共用同一套宽度断点，不再按设备类型各写一套布局。
 *
 * - Compact  (< 600dp): 手机竖屏，单栏
 * - Medium   (600–839dp): 平板竖屏，单栏、不拆左右
 * - Expanded (>= 840dp): 平板横屏 / PC 宽屏，允许侧栏或双栏，不做三栏
 */
enum class AppWidthClass {
    Compact,
    Medium,
    Expanded,
}

object AppBreakpoints {
    val CompactMaxWidth = 599.99.dp
    val MediumMinWidth = 600.dp
    val MediumMaxWidth = 839.99.dp
    val ExpandedMinWidth = 840.dp
}

fun appWidthClassFor(width: Dp): AppWidthClass = when {
    width < AppBreakpoints.MediumMinWidth -> AppWidthClass.Compact
    width < AppBreakpoints.ExpandedMinWidth -> AppWidthClass.Medium
    else -> AppWidthClass.Expanded
}

/** 根据实际可用宽度回调当前宽度档位；窗口/分屏尺寸变化时会自动重组。 */
@Composable
fun AdaptiveWidthProvider(
    modifier: Modifier = Modifier,
    content: @Composable (AppWidthClass) -> Unit,
) {
    BoxWithConstraints(modifier) {
        content(appWidthClassFor(maxWidth))
    }
}