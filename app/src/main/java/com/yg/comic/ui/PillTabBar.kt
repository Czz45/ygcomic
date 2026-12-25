package com.yg.comic.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.captionBarIgnoringVisibility
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.yg.comic.music.lyrics.rememberStageCoverArt
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.glass.GlassNavigationBar
import top.yukonga.miuix.kmp.glass.GlassNavigationItem
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal fun glassTabBottomMarginDp(navigationBarDp: Float, captionBarDp: Float): Float {
    val systemBottom = maxOf(navigationBarDp, captionBarDp)
    return when {
        systemBottom <= 16f -> 20f
        systemBottom >= 28f -> systemBottom
        else -> 12f + systemBottom
    }
}

internal const val FLOATING_MUSIC_BUTTON_DP = 50f
internal const val FLOATING_MUSIC_GAP_DP = 10f

/** 胶囊宽度：4 tab 时占满可用宽度，3 tab 时保持 75% 比例；有右侧独立圆钮时先扣掉其宽度与间距。 */
internal fun pillTabCapsuleWidth(maxWidth: Dp, tabCount: Int, endSlotWidth: Dp = 0.dp): Dp {
    val available = (maxWidth - endSlotWidth - FLOATING_MUSIC_GAP_DP.dp).coerceAtLeast(0.dp)
    return if (tabCount == 3) {
        (available * .75f).coerceIn(minOf(144.dp, available), available)
    } else {
        available
    }
}

/** 封面按钮状态绑定：有曲目才显示封面，播放中才显示暂停角标。 */
internal fun floatingMusicButtonState(hasTrack: Boolean, playing: Boolean): Pair<Boolean, Boolean> =
    hasTrack to (hasTrack && playing)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PillTabBar(
    tabs: List<Tab>,
    currentRoute: String,
    backdrop: Backdrop?,
    onSelect: (Tab) -> Unit,
    modifier: Modifier = Modifier,
    endSlot: (@Composable () -> Unit)? = null,
    endSlotWidth: Dp = 0.dp,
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
            val barWidth = pillTabCapsuleWidth(maxWidth, tabs.size, if (endSlot != null) endSlotWidth else 0.dp)
            Row(
                modifier = Modifier.padding(bottom = bottomMargin),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(FLOATING_MUSIC_GAP_DP.dp),
            ) {
                GlassNavigationBar(
                    items = items,
                    selectedIndex = selectedIndex,
                    onSelect = { index -> onSelect(tabs[index]) },
                    backdrop = backdrop,
                    defaultWindowInsetsPadding = false,
                    modifier = Modifier.width(barWidth),
                    height = 50.dp,
                )
                if (endSlot != null) {
                    Box(modifier = Modifier.size(endSlotWidth)) { endSlot() }
                }
            }
        }
    }
}

/** 右下角独立圆形音乐封面按钮：有曲目显示专辑封面，无曲目显示音乐图标；播放中显示小角标。 */
@Composable
internal fun FloatingMusicCoverButton(
    trackUri: String?,
    playing: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val art = rememberStageCoverArt(context, trackUri)
    val (hasCover, showPlayingBadge) = floatingMusicButtonState(art.crisp != null, playing)
    val size = FLOATING_MUSIC_BUTTON_DP.dp
    val label = if (showPlayingBadge) "音乐播放中，打开歌词页" else "打开音乐播放器"
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(
                brush = Brush.linearGradient(
                    listOf(
                        MiuixTheme.colorScheme.primaryContainer,
                        MiuixTheme.colorScheme.surfaceContainerHigh,
                    ),
                ),
            )
            .border(1.dp, MiuixTheme.colorScheme.outline.copy(alpha = 0.55f), CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        if (hasCover && art.crisp != null) {
            Image(
                bitmap = art.crisp,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(size).clip(CircleShape),
            )
        } else {
            Icon(
                imageVector = Icons.Filled.LibraryMusic,
                contentDescription = null,
                tint = MiuixTheme.colorScheme.onSurface,
                modifier = Modifier.size(24.dp),
            )
        }
        if (showPlayingBadge) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(MiuixTheme.colorScheme.primary)
                    .border(1.5.dp, MiuixTheme.colorScheme.background, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = null,
                    tint = MiuixTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(11.dp),
                )
            }
        }
    }
}
