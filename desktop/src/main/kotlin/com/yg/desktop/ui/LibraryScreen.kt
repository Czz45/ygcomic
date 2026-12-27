package com.yg.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.LibraryBooks
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yg.desktop.AppState
import com.yg.desktop.LibraryTab
import com.yg.desktop.Screen
import com.yg.desktop.model.LocalTrack
import com.yg.desktop.model.ShelfBook
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun LibraryScreen(state: AppState) {
    val colors = MiuixTheme.colorScheme
    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 32.dp, end = 32.dp, top = 28.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("资源库", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = colors.onBackground)
                Spacer(Modifier.height(5.dp))
                Text("小说与本地音乐 · 数据只保存在这台电脑", fontSize = 13.sp, color = colors.onBackgroundVariant)
            }
            PrimaryButton("去找书", onClick = { state.navigate(Screen.Search) }, icon = Icons.Filled.Search)
        }

        Row(
            modifier = Modifier
                .padding(horizontal = 32.dp, vertical = 6.dp)
                .clip(CircleShape)
                .background(colors.surfaceVariant)
                .padding(4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            LibraryTab.entries.forEach { tab ->
                val selected = state.libraryTab == tab
                val count = when (tab) {
                    LibraryTab.ALL -> state.books.size + state.tracks.size
                    LibraryTab.NOVEL -> state.books.size
                    LibraryTab.MUSIC -> state.tracks.size
                }
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (selected) colors.surfaceContainer else Color.Transparent)
                        .clickable { state.libraryTab = tab }
                        .padding(horizontal = 18.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = tab.label,
                        fontSize = 14.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (selected) colors.primary else colors.onSurfaceSecondary,
                    )
                    if (count > 0) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = count.toString(),
                            fontSize = 12.sp,
                            color = if (selected) colors.primary.copy(alpha = 0.72f) else colors.onSurfaceVariantSummary,
                        )
                    }
                }
            }
        }

        when (state.libraryTab) {
            LibraryTab.ALL -> AllLibraryTab(state)
            LibraryTab.NOVEL -> NovelsTab(state)
            LibraryTab.MUSIC -> MusicTab(state)
        }
    }
}

@Composable
private fun AllLibraryTab(state: AppState) {
    if (state.books.isEmpty() && state.tracks.isEmpty()) {
        EmptyLibrary(state)
        return
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 168.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 32.dp, end = 32.dp, top = 14.dp, bottom = 28.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        if (state.books.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                SectionHeader(
                    title = "书架",
                    subtitle = "${state.books.size} 本",
                    action = "找书",
                    onAction = { state.navigate(Screen.Search) },
                )
            }
            items(state.books, key = { it.id }) { book ->
                BookCard(state, book)
            }
        }
        if (state.tracks.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                SectionHeader(
                    title = "本地音乐",
                    subtitle = "${state.tracks.size} 首",
                    action = if (state.tracks.size > 4) "查看全部" else "打开音乐",
                    onAction = { state.navigate(Screen.Music) },
                )
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.tracks.take(4).forEach { track ->
                        EmbeddedMusicRow(state, track)
                    }
                }
            }
        }
    }
}

@Composable
private fun NovelsTab(state: AppState) {
    val colors = MiuixTheme.colorScheme
    if (state.books.isEmpty()) {
        Column(
            modifier = Modifier.fillMaxSize().padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(
                modifier = Modifier.size(76.dp).clip(RoundedCornerShape(24.dp)).background(colors.tertiaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.LibraryBooks, contentDescription = null, tint = colors.primary, modifier = Modifier.size(36.dp))
            }
            Spacer(Modifier.height(18.dp))
            Text("书架还是空的", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = colors.onBackground)
            Spacer(Modifier.height(8.dp))
            Text(
                "去「找书」搜索并打开一本小说，它会自动加入资源库，下次启动还能接着读。",
                fontSize = 13.sp,
                color = colors.onBackgroundVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(20.dp))
            PrimaryButton("去找书", onClick = { state.navigate(Screen.Search) }, icon = Icons.Filled.Search)
        }
        return
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 168.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 32.dp, end = 32.dp, top = 18.dp, bottom = 28.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        items(state.books, key = { it.id }) { book ->
            BookCard(state, book)
        }
    }
}

@Composable
private fun MusicTab(state: AppState) {
    val colors = MiuixTheme.colorScheme
    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("本地音乐 · ${state.tracks.size} 首", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = colors.onBackground)
                Spacer(Modifier.height(2.dp))
                Text("导入本机音乐文件夹，点击即播；播完最后一首自动回到第一首", fontSize = 12.sp, color = colors.onBackgroundVariant)
            }
            SoftButton("导入文件夹", onClick = { chooseMusicFolder(state) }, icon = Icons.Filled.FolderOpen)
        }
        MusicTrackList(state, Modifier.weight(1f))
    }
}

@Composable
private fun EmptyLibrary(state: AppState) {
    val colors = MiuixTheme.colorScheme
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier.size(80.dp).clip(RoundedCornerShape(26.dp)).background(colors.tertiaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.LibraryBooks, contentDescription = null, tint = colors.primary, modifier = Modifier.size(38.dp))
        }
        Spacer(Modifier.height(18.dp))
        Text("资源库是空的", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = colors.onBackground)
        Spacer(Modifier.height(8.dp))
        Text(
            "先用 Rust 书源引擎找一本小说，或者导入本地音乐文件夹。\n阅读进度和曲库都会自动保存在本机。",
            fontSize = 13.sp,
            color = colors.onBackgroundVariant,
            textAlign = TextAlign.Center,
            lineHeight = 20.sp,
        )
        Spacer(Modifier.height(22.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PrimaryButton("去找书", onClick = { state.navigate(Screen.Search) }, icon = Icons.Filled.Search)
            SoftButton("导入音乐文件夹", onClick = { chooseMusicFolder(state) }, icon = Icons.Filled.FolderOpen)
        }
    }
}

@Composable
private fun SectionHeader(title: String, subtitle: String, action: String? = null, onAction: (() -> Unit)? = null) {
    val colors = MiuixTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = colors.onBackground)
        Spacer(Modifier.width(8.dp))
        Text(subtitle, fontSize = 12.sp, color = colors.onBackgroundVariant)
        Spacer(Modifier.weight(1f))
        if (action != null && onAction != null) {
            TextAction(text = action, onClick = onAction)
        }
    }
}

@Composable
private fun BookCard(state: AppState, book: ShelfBook) {
    val colors = MiuixTheme.colorScheme
    Card(
        onClick = { state.openReader(book) },
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, colors.dividerLine, RoundedCornerShape(20.dp)),
        cornerRadius = 20.dp,
        insideMargin = PaddingValues(10.dp),
        colors = CardDefaults.defaultColors(
            color = colors.surfaceContainer,
            contentColor = colors.onSurfaceContainer,
        ),
        pressFeedbackType = top.yukonga.miuix.kmp.utils.PressFeedbackType.Sink,
        showIndication = true,
    ) {
        Box(Modifier.fillMaxWidth()) {
            CoverImage(
                url = book.coverUrl,
                title = book.title,
                modifier = Modifier.fillMaxWidth().aspectRatio(0.72f),
                cornerRadius = 12,
            )
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(26.dp)
                    .clip(CircleShape)
                    .background(Color(0x99000000))
                    .clickable { state.removeBook(book) },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = "移除",
                    tint = Color.White,
                    modifier = Modifier.size(15.dp),
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = book.title,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            lineHeight = 20.sp,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = book.author.ifBlank { "未知作者" },
            fontSize = 12.sp,
            color = colors.onSurfaceVariantSummary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(7.dp))
        val progress = if (book.chapterTitle.isNotBlank()) "已读到 ${book.chapterTitle}" else "尚未开始阅读"
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = progress,
                fontSize = 11.sp,
                color = if (book.chapterTitle.isNotBlank()) colors.primary else colors.onSurfaceVariantSummary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(6.dp))
            Tag(text = "小说")
        }
    }
}

@Composable
private fun EmbeddedMusicRow(state: AppState, track: LocalTrack) {
    val colors = MiuixTheme.colorScheme
    val isCurrent = state.player.currentTrack?.path == track.path
    val isPlaying = isCurrent && state.player.playing
    Card(
        onClick = { state.playOrToggle(track) },
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, if (isCurrent) colors.primary.copy(alpha = 0.45f) else colors.dividerLine, RoundedCornerShape(18.dp)),
        cornerRadius = 18.dp,
        insideMargin = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        colors = CardDefaults.defaultColors(
            color = if (isCurrent) colors.tertiaryContainer else colors.surfaceContainer,
            contentColor = colors.onSurfaceContainer,
        ),
        pressFeedbackType = top.yukonga.miuix.kmp.utils.PressFeedbackType.Sink,
        showIndication = true,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(if (isCurrent) colors.primary else colors.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (isPlaying) Icons.Filled.MusicNote else Icons.Filled.PlayArrow,
                    contentDescription = null,
                    tint = if (isCurrent) Color.White else colors.onSurfaceSecondary,
                    modifier = Modifier.size(21.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isCurrent) colors.primary else colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = track.artist.ifBlank { "本地音乐" },
                    fontSize = 12.sp,
                    color = colors.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = if (isCurrent && state.player.playing) "播放中" else "点击播放",
                fontSize = 12.sp,
                color = if (isCurrent) colors.primary else colors.onSurfaceVariantSummary,
            )
        }
    }
}