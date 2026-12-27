package com.yg.comic.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.yg.comic.music.lyrics.StageCoverArt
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
internal fun pillTabCapsuleWidth(
    maxWidth: Dp,
    tabCount: Int,
    endSlotWidth: Dp = 0.dp,
    endSlotGap: Dp = if (endSlotWidth > 0.dp) FLOATING_MUSIC_GAP_DP.dp else 0.dp,
): Dp {
    val available = (maxWidth - endSlotWidth - endSlotGap).coerceAtLeast(0.dp)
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
    endSlotVisible: Boolean = endSlot != null,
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
            // 播放器出现 / 收起时，圆钮槽宽与间距一起缓动：胶囊宽度同步伸缩，绝不突然跳位或重建。
            val slotMotion = tween<Dp>(durationMillis = 380, easing = FastOutSlowInEasing)
            val animatedSlotWidth by animateDpAsState(
                targetValue = if (endSlot != null && endSlotVisible) endSlotWidth else 0.dp,
                animationSpec = slotMotion,
                label = "musicSlotWidth",
            )
            val animatedGap by animateDpAsState(
                targetValue = if (endSlot != null && endSlotVisible) FLOATING_MUSIC_GAP_DP.dp else 0.dp,
                animationSpec = slotMotion,
                label = "musicSlotGap",
            )
            val barWidth = pillTabCapsuleWidth(
                maxWidth = maxWidth,
                tabCount = tabs.size,
                endSlotWidth = if (endSlot != null) animatedSlotWidth else 0.dp,
                endSlotGap = if (endSlot != null) animatedGap else 0.dp,
            )
            Row(
                modifier = Modifier.padding(bottom = bottomMargin),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(animatedGap),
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
                    Box(
                        modifier = Modifier
                            .width(animatedSlotWidth)
                            .height(FLOATING_MUSIC_BUTTON_DP.dp)
                            .clipToBounds(),
                        contentAlignment = Alignment.Center,
                    ) {
                        androidx.compose.animation.AnimatedVisibility(
                            visible = endSlotVisible,
                            enter = fadeIn(tween(240, delayMillis = 60)) + scaleIn(
                                initialScale = 0.72f,
                                animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow),
                            ),
                            exit = fadeOut(tween(160)) + scaleOut(
                                targetScale = 0.78f,
                                animationSpec = tween(180),
                            ),
                        ) {
                            endSlot()
                        }
                    }
                }
            }
        }
    }
}

/**
 * 右下角独立圆形播放器：外层一圈实体包围环 + 内嵌圆形封面；播放中封面匀速旋转（暂停保留角度，不重置）。
 * 旋转角度由 AppRoot 统一下发，转场展开时的圆壳沿用同一角度，不会在点开瞬间跳回 0°。
 */
@Composable
internal fun FloatingMusicCoverButton(
    trackUri: String?,
    playing: Boolean,
    rotation: Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    coverArt: String? = null,
    isAudiobook: Boolean = false,
    art: StageCoverArt? = null,
) {
    val context = LocalContext.current
    // 本地音乐读内嵌专辑图；听书直接用书封 URL / 本地路径。
    // 转场壳与圆钮共用 AppRoot 预加载好的 art，避免点开瞬间封面异步重载而闪白。
    val fallback = rememberStageCoverArt(
        context,
        if (art == null && coverArt.isNullOrBlank()) trackUri else null,
    )
    val actualArt = art ?: fallback
    val hasCover = !coverArt.isNullOrBlank() || actualArt.crisp != null
    val (_, showPlayingBadge) = floatingMusicButtonState(hasCover, playing)
    val size = FLOATING_MUSIC_BUTTON_DP.dp
    val label = when {
        isAudiobook && showPlayingBadge -> "听书播放中，打开听书页"
        isAudiobook -> "打开听书页"
        showPlayingBadge -> "音乐播放中，打开歌词页"
        else -> "打开音乐播放器"
    }
    Box(
        modifier = modifier
            .size(size)
            .shadow(5.dp, CircleShape, clip = false)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        FloatingMusicShellVisual(
            coverArt = coverArt,
            crisp = actualArt.crisp,
            playing = playing,
            rotation = rotation,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/**
 * 圆钮外壳视觉本体（不含点击/尺寸约束）：外描边 + 实体包围环 + 旋转封面 + 播放角标。
 * 右下角圆钮和单层壳展开转场共用同一套视觉，保证放大前后像素一致。
 */
@Composable
internal fun FloatingMusicShellVisual(
    coverArt: String?,
    crisp: androidx.compose.ui.graphics.ImageBitmap?,
    playing: Boolean,
    rotation: Float,
    modifier: Modifier = Modifier,
) {
    val hasCover = !coverArt.isNullOrBlank() || crisp != null
    val showPlayingBadge = hasCover && playing
    val ringColor = MiuixTheme.colorScheme.primary
    val surface = MiuixTheme.colorScheme.surfaceContainerHigh
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(surface)
            .border(1.5.dp, ringColor.copy(alpha = 0.72f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        // 外圈与封面之间留出 4dp 实体包围环，并加一条细分隔线，避免封面直接顶到边缘。
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(4.dp)
                .clip(CircleShape)
                .background(MiuixTheme.colorScheme.surfaceContainerHigh)
                .border(1.dp, MiuixTheme.colorScheme.outline.copy(alpha = 0.38f), CircleShape)
                .padding(1.dp)
                .clip(CircleShape)
                .background(
                    Brush.linearGradient(
                        listOf(
                            MiuixTheme.colorScheme.primaryContainer,
                            MiuixTheme.colorScheme.surfaceContainerHigh,
                        ),
                    ),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { rotationZ = rotation }
                    .clip(CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (crisp != null) {
                    Image(
                        bitmap = crisp,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else if (!coverArt.isNullOrBlank()) {
                    AsyncImage(
                        model = coverArt,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Filled.LibraryMusic,
                        contentDescription = null,
                        tint = MiuixTheme.colorScheme.onSurface,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }
        if (showPlayingBadge) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(17.dp)
                    .clip(CircleShape)
                    .background(MiuixTheme.colorScheme.primary)
                    .border(1.5.dp, MiuixTheme.colorScheme.surface, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = null,
                    tint = MiuixTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(10.dp),
                )
            }
        }
    }
}