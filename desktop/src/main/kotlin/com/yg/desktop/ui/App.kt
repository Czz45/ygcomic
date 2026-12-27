package com.yg.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.LibraryBooks
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yg.comic.shared.ui.AdaptiveWidthProvider
import com.yg.comic.shared.ui.AppWidthClass
import com.yg.desktop.AppState
import com.yg.desktop.Screen
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.Surface
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun App(state: AppState) {
    YgTheme {
        AdaptiveWidthProvider(modifier = Modifier.fillMaxSize()) { widthClass ->
            val colors = MiuixTheme.colorScheme
            val useSideRail = widthClass == AppWidthClass.Expanded
            Box(Modifier.fillMaxSize().background(colors.surface)) {
                if (state.screen == Screen.Reader) {
                    ReaderScreen(state)
                } else {
                    Row(Modifier.fillMaxSize()) {
                        if (useSideRail) SideRail(state)
                        Column(Modifier.weight(1f).fillMaxHeight()) {
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                when (state.screen) {
                                    Screen.Library -> LibraryScreen(state)
                                    Screen.Search -> SearchScreen(state)
                                    Screen.Music -> MusicScreen(state)
                                    Screen.Settings -> SettingsScreen(state)
                                    Screen.About -> AboutScreen(state)
                                    Screen.Reader -> Unit
                                }
                            }
                            if (state.player.currentTrack != null) {
                                NowPlayingBar(state)
                            }
                            if (!useSideRail) BottomTabBar(state)
                        }
                    }
                }

                ToastOverlay(state)

                if (state.openingBook) {
                    Box(
                        modifier = Modifier.fillMaxSize().background(Color(0x33000000)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(24.dp),
                            color = colors.surfaceContainer,
                            shadowElevation = 8.dp,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 24.dp, vertical = 20.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CircularProgressIndicator(size = 22.dp, strokeWidth = 2.5.dp)
                                Spacer(Modifier.width(14.dp))
                                Text("正在获取详情与目录…", fontSize = 14.sp, color = colors.onSurface)
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class NavItem(val screen: Screen, val label: String, val icon: ImageVector)

private val navItems = listOf(
    NavItem(Screen.Library, "资源库", Icons.Filled.LibraryBooks),
    NavItem(Screen.Search, "找书", Icons.Filled.Search),
    NavItem(Screen.Music, "音乐", Icons.Filled.MusicNote),
    NavItem(Screen.Settings, "设置", Icons.Filled.Settings),
)

@Composable
private fun SideRail(state: AppState) {
    val colors = MiuixTheme.colorScheme
    Column(
        modifier = Modifier
            .width(220.dp)
            .fillMaxHeight()
            .background(colors.surfaceContainer)
            .padding(horizontal = 14.dp, vertical = 20.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(colors.primary),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.Book, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
            }
            Spacer(Modifier.width(10.dp))
            Column {
                Text("万象阅读", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
                Text("PC Preview", fontSize = 11.sp, color = colors.onSurfaceVariantSummary, letterSpacing = 0.6.sp)
            }
        }

        Spacer(Modifier.height(26.dp))

        navItems.forEach { item ->
            val selected = isNavSelected(state.screen, item.screen)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 3.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(if (selected) colors.tertiaryContainer else Color.Transparent)
                    .clickable { state.navigate(item.screen) }
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = item.icon,
                    contentDescription = null,
                    tint = if (selected) colors.primary else colors.onSurfaceVariantSummary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(11.dp))
                Text(
                    text = item.label,
                    fontSize = 14.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (selected) colors.primary else colors.onSurface,
                )
            }
        }

        Spacer(Modifier.weight(1f))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(colors.surfaceVariant)
                .padding(12.dp),
        ) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF22C55E)),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("本地运行", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = colors.onSurface)
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "Rust 书源引擎 · ${state.sources.size} 个内置源",
                    fontSize = 11.sp,
                    color = colors.onSurfaceVariantSummary,
                    lineHeight = 16.sp,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.dividerLine))
    }
}

private fun isNavSelected(current: Screen, target: Screen): Boolean =
    current == target || (target == Screen.Settings && current == Screen.About)

/** 窗口窄于 840dp 时（平板竖屏 / 手机宽度 / 拉窄的 PC 窗口）切到底部标签栏，不再使用左侧栏。 */
@Composable
private fun BottomTabBar(state: AppState) {
    val colors = MiuixTheme.colorScheme
    Column(Modifier.fillMaxWidth().background(colors.surfaceContainer)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.dividerLine))
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)) {
            navItems.forEach { item ->
                val selected = isNavSelected(state.screen, item.screen)
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(16.dp))
                        .background(if (selected) colors.tertiaryContainer else Color.Transparent)
                        .clickable { state.navigate(item.screen) }
                        .padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        imageVector = item.icon,
                        contentDescription = null,
                        tint = if (selected) colors.primary else colors.onSurfaceVariantSummary,
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = item.label,
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (selected) colors.primary else colors.onSurface,
                    )
                }
            }
        }
    }
}

@Composable
private fun NowPlayingBar(state: AppState) {
    val track = state.player.currentTrack ?: return
    val colors = MiuixTheme.colorScheme
    val duration = state.player.durationMs
    var dragFraction by remember { mutableStateOf<Float?>(null) }
    val fraction = dragFraction ?: if (duration > 0) {
        (state.player.positionMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surfaceContainer),
    ) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.dividerLine))
        Row(
            modifier = Modifier.fillMaxWidth().height(78.dp).padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.tertiaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.MusicNote, contentDescription = null, tint = colors.primary)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.width(210.dp)) {
                Text(
                    text = track.title,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                val subtitle = state.player.error
                    ?: track.artist.ifBlank { "本地音乐" }
                Text(
                    text = subtitle,
                    fontSize = 12.sp,
                    color = if (state.player.error != null) colors.error else colors.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(12.dp))
            IconButton(onClick = { state.previousTrack() }) {
                Icon(Icons.Filled.SkipPrevious, contentDescription = "上一首", tint = colors.onSurfaceSecondary)
            }
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(colors.primary)
                    .clickable { state.togglePlay() },
                contentAlignment = Alignment.Center,
            ) {
                if (state.player.preparing) {
                    InfiniteProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = Color.White,
                        size = 18.dp,
                        strokeWidth = 2.dp,
                        orbitingDotSize = 2.dp,
                    )
                } else {
                    Icon(
                        imageVector = if (state.player.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = if (state.player.playing) "暂停" else "播放",
                        tint = Color.White,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
            IconButton(onClick = { state.nextTrack() }) {
                Icon(Icons.Filled.SkipNext, contentDescription = "下一首", tint = colors.onSurfaceSecondary)
            }
            Spacer(Modifier.width(6.dp))
            Text(
                formatDuration(dragFraction?.let { (it * duration).toLong() } ?: state.player.positionMs),
                fontSize = 11.sp,
                color = colors.onSurfaceVariantSummary,
            )
            Slider(
                value = fraction,
                onValueChange = { dragFraction = it },
                onValueChangeFinished = {
                    val target = dragFraction
                    if (target != null && duration > 0) {
                        state.player.seekTo((target * duration).toLong())
                    }
                    dragFraction = null
                },
                enabled = duration > 0,
                modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
            )
            Text(formatDuration(duration), fontSize = 11.sp, color = colors.onSurfaceVariantSummary)
        }
    }
}

@Composable
private fun ToastOverlay(state: AppState) {
    val message = state.toast
    if (message != null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            Box(
                modifier = Modifier
                    .padding(bottom = if (state.player.currentTrack != null) 96.dp else 30.dp)
                    .clip(CircleShape)
                    .background(Color(0xE61F1F1F)),
            ) {
                Text(
                    text = message,
                    color = Color.White,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                )
            }
        }
    }
}