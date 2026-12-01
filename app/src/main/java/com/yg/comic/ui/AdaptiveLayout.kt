package com.yg.comic.ui

/** 330：>=600dp 视为宽屏（平板/手机横屏），底部导航改左侧栏、内容按宽屏布局。 */
internal const val WIDE_LAYOUT_MIN_DP = 600

internal fun isWideLayout(widthDp: Int): Boolean = widthDp >= WIDE_LAYOUT_MIN_DP
