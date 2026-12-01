package com.yg.comic.anime

/**
 * 324：播放页（Play entry）必须全屏铺满，不消费系统栏 inset；目录/剧集/加载内容消费系统栏 inset。
 * 这个不变式在转场与进出全程恒定——inset 不随播放态变化，避免整页重排与上下黑边。
 */
internal fun animeEntryConsumesSystemBarsInset(isPlayEntry: Boolean): Boolean = !isPlayEntry
