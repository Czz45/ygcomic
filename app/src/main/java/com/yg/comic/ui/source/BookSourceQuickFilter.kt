package com.yg.comic.ui.source

/**
 * 312：书源顶部快速筛选的纯判定，方便单测。
 *
 * @param status 该源的网站检测状态：null=未检测，0=检测中，1=通网，2=不通，3=存疑
 * @param quickFilter 0=全部，1=可用（通网），2=失效（不通）
 */
internal fun quickFilterMatches(status: Int?, quickFilter: Int): Boolean = when (quickFilter) {
    1 -> status == 1
    2 -> status == 2
    else -> true
}
