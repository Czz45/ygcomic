package com.yg.comic.anime

/**
 * 首页三档主数据源总开关。
 * - 默认走 AniCh（用户拍板）；偏好值写成 kazumi 则一键切回 301 现状（Kazumi 镜像 + bgm 兜底）。
 * - 搜索不走这里：搜索保持 bgm（硬要求），所以本策略只决定 Season/Popular/Schedule 三档。
 * - 纯函数，无 Android 依赖，JVM 可单测。
 */
internal object AniChSourcePolicy {
    const val KEY = "anime_primary_source"
    const val SOURCE_ANICH = "anich"
    const val SOURCE_KAZUMI = "kazumi"

    /** 原始偏好值 → 三档是否走 AniCh。未设置/空/未知值一律默认 AniCh。 */
    fun useAniCh(raw: String?): Boolean = when (raw?.trim()?.lowercase()) {
        SOURCE_KAZUMI -> false
        else -> true
    }
}
