package com.yg.comic.ui.anime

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
