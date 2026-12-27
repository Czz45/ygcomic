package com.yg.comic.ui.anime

import com.yg.comic.shared.ui.AppBreakpoints
import kotlinx.serialization.Serializable
import top.yukonga.miuix.kmp.nav.core.NavKey

/**
 * 321：番剧页的导航路由。目录（含详情/剧集列表）与播放页各占一个 entry，
 * 进/出播放页的整页容器展开交给 Miuix NavTransitions.Expansion（与书架阅读器同一套）。
 */
@Serializable
internal sealed interface AnimeWatchRoute : NavKey {
    @Serializable data object Catalog : AnimeWatchRoute
    @Serializable data class Play(val key: String) : AnimeWatchRoute
}

/**
 * 328：导航初始栈。书架直达播放时把真实 Play 放进栈里，第一帧栈顶就是 Play，
 * 避免 327 那种"首帧空 Catalog → 白屏"。
 */
internal fun animeInitialRouteStack(openDirectlyToPlay: Boolean, shelfKey: String?): List<AnimeWatchRoute> =
    buildList {
        add(AnimeWatchRoute.Catalog)
        if (openDirectlyToPlay && shelfKey != null) add(AnimeWatchRoute.Play(shelfKey))
    }

/** 328：直达模式意外落到 Catalog（top 非 Play）时的兜底——必须渲染加载态+返回书架，不能空白。 */
internal fun animeDirectFallbackShown(openDirectlyToPlay: Boolean, shelfKey: String?, playing: Boolean): Boolean =
    openDirectlyToPlay && shelfKey != null && !playing

/** 328：退出是否需要无条件回书架（书架直达模式下即使一集都没加载也要能返回）。 */
internal fun animeExitReturnsToShelf(openDirectlyToPlay: Boolean, shelfKey: String?, episodeLoaded: Boolean): Boolean =
    (openDirectlyToPlay && shelfKey != null) || (shelfKey != null && episodeLoaded)

/**
 * 329：书架直达播放是否走"单页直达"（直接渲染 AnimeWatchPane，完全不进内层 NavDisplay / 中间页）。
 * 只要是从书架直达播放就必须为 true，与 episode 是否加载无关。
 */
internal fun animeDirectEarlyReturn(openDirectlyToPlay: Boolean, shelfKey: String?): Boolean =
    openDirectlyToPlay && shelfKey != null

/**
 * 331/343：番剧播放页左右两栏仅在「平板横屏」启用。
 * 手机横屏（最短边仍 <600dp）保持单栏，避免转横屏时分支变化重建播放器；
 * 平板竖屏也不分栏（用户要求竖屏不分两边），只有横屏才左播放器 / 右信息。
 */
internal val ANIME_WIDE_MIN_DP: Int = AppBreakpoints.MediumMinWidth.value.toInt()
internal const val ANIME_WIDE_PLAYER_WEIGHT = 0.6f
internal const val ANIME_WIDE_CONTENT_WEIGHT = 0.4f
internal fun animeIsLandscape(widthDp: Int, heightDp: Int): Boolean = widthDp > heightDp
internal fun animeUsesWideTwoColumn(widthDp: Int, isLandscape: Boolean): Boolean =
    widthDp >= ANIME_WIDE_MIN_DP && isLandscape

/**
 * 332/343 平板视界：最短边 ≥600dp 且非书架直达时进入平板专用分支。
 * 分支内部再按方向处理：横屏列表/详情为左右两栏，播放时独占整屏（不再保留左侧首页）；
 * 竖屏平板改走单列，不再分成左右两栏。
 */
internal const val ANIME_TABLET_LIST_WEIGHT = 0.34f
internal fun animeTabletTwoPane(widthDp: Int, shelfKey: String?, openDirectlyToPlay: Boolean): Boolean =
    widthDp >= ANIME_WIDE_MIN_DP && shelfKey == null && !openDirectlyToPlay
