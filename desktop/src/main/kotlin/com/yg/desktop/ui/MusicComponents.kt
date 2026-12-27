package com.yg.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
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
import java.io.File
import javax.swing.JFileChooser
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

fun chooseMusicFolder(state: AppState) {
    runCatching {
        val chooser = JFileChooser().apply {
            fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
            dialogTitle = "选择音乐文件夹"
            isAcceptAllFileFilterUsed = false
        }
        if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
            chooser.selectedFile?.let { state.importMusicFolder(it) }
        }
    }.onFailure { state.showToast("无法打开文件夹选择器：${it.message}") }
}

@Composable
fun MusicTrackList(state: AppState, modifier: Modifier = Modifier) {
    val colors = MiuixTheme.colorScheme
    val tracks = state.tracks
    if (tracks.isEmpty()) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(32.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .background(colors.tertiaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.MusicNote, contentDescription = null, tint = colors.primary, modifier = Modifier.size(34.dp))
                }
                Spacer(Modifier.height(18.dp))
                Text("还没有本地音乐", fontSize = 19.sp, fontWeight = FontWeight.SemiBold, color = colors.onBackground)
                Spacer(Modifier.height(8.dp))
                Text(
                    "导入一个音乐文件夹，支持 mp3 / flac / wav / m4a / aac / ogg / opus。\nPC 预览版先把本地播放跑通，酷狗在线曲库后续再接。",
                    fontSize = 13.sp,
                    color = colors.onBackgroundVariant,
                    textAlign = TextAlign.Center,
                    lineHeight = 20.sp,
                )
                Spacer(Modifier.height(20.dp))
                PrimaryButton("导入音乐文件夹", onClick = { chooseMusicFolder(state) }, icon = Icons.Filled.FolderOpen)
            }
        }
        return
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 32.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        itemsIndexed(tracks, key = { _, track -> track.path }) { _, track ->
            val current = state.player.currentTrack
            val isCurrent = current?.path == track.path
            val isPlaying = isCurrent && state.player.playing
            val folder = File(track.path).parentFile?.name.orEmpty()
            Card(
                onClick = { state.playOrToggle(track) },
                modifier = Modifier
                    .fillMaxWidth()
                    .border(
                        width = 1.dp,
                        color = if (isCurrent) colors.primary.copy(alpha = 0.45f) else colors.dividerLine,
                        shape = RoundedCornerShape(16.dp),
                    ),
                cornerRadius = 16.dp,
                insideMargin = PaddingValues(horizontal = 16.dp, vertical = 11.dp),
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
                        when {
                            isCurrent && state.player.preparing -> InfiniteProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = Color.White,
                                size = 18.dp,
                                strokeWidth = 2.dp,
                                orbitingDotSize = 2.dp,
                            )
                            else -> Icon(
                                imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                contentDescription = if (isPlaying) "暂停" else "播放",
                                tint = if (isCurrent) Color.White else colors.onSurfaceSecondary,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = track.title,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isCurrent) colors.primary else colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(2.dp))
                        val subtitle = listOf(track.artist.ifBlank { "未知歌手" }, folder)
                            .filter { it.isNotBlank() }
                            .joinToString(" · ")
                        Text(
                            text = subtitle,
                            fontSize = 12.sp,
                            color = colors.onSurfaceVariantSummary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (isCurrent && state.player.error != null) {
                        Text(
                            text = state.player.error ?: "",
                            fontSize = 11.sp,
                            color = colors.error,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 10.dp),
                        )
                    }
                    IconButton(onClick = { state.removeTrack(track) }) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = "移除",
                            tint = colors.onSurfaceVariantSummary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}