package com.yg.comic.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.captionBarIgnoringVisibility
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.glass.GlassNavigationBar
import top.yukonga.miuix.kmp.glass.GlassNavigationItem

internal fun glassTabBottomMarginDp(navigationBarDp: Float, captionBarDp: Float): Float {
    val systemBottom = maxOf(navigationBarDp, captionBarDp)
    return when {
        systemBottom <= 16f -> 20f
        systemBottom >= 28f -> systemBottom
        else -> 12f + systemBottom
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PillTabBar(
    tabs: List<Tab>,
    currentRoute: String,
    backdrop: Backdrop?,
    onSelect: (Tab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val selectedIndex = tabs.indexOfFirst { it.route == currentRoute }
    if (selectedIndex < 0) return
    val items = remember(tabs) {
        tabs.map { tab -> GlassNavigationItem(tab.icon, tab.label, tab.label) }
    }
    val navInsets = WindowInsets.navigationBarsIgnoringVisibility
    val captionInsets = WindowInsets.captionBarIgnoringVisibility
    val horizontalInsets = WindowInsets.displayCutout.union(navInsets).only(WindowInsetsSides.Horizontal)
    with(LocalDensity.current) {
        val bottomMargin = glassTabBottomMarginDp(navInsets.getBottom(this).toDp().value, captionInsets.getBottom(this).toDp().value).dp
        BoxWithConstraints(
            modifier.widthIn(max = 440.dp).padding(horizontal = 28.dp).windowInsetsPadding(horizontalInsets),
            contentAlignment = Alignment.BottomCenter,
        ) {
            val barWidth = if (tabs.size == 3) (maxWidth * .75f).coerceIn(minOf(144.dp, maxWidth), maxWidth) else maxWidth
            GlassNavigationBar(
                items = items,
                selectedIndex = selectedIndex,
                onSelect = { index -> onSelect(tabs[index]) },
                backdrop = backdrop,
                defaultWindowInsetsPadding = false,
                modifier = Modifier.width(barWidth).padding(bottom = bottomMargin),
                height = 50.dp,
            )
        }
    }
}
