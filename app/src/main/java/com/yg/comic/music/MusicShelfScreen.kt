package com.yg.comic.music

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yg.comic.data.BookRepository
import com.yg.comic.data.MusicTrackEntity
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 书架第 4 个 tab：本地音乐歌单。
 * 独立页签，不污染书架书籍网格。撑几百首（LazyColumn + DB 分页流）。
 */
@Composable
fun MusicShelfScreen(
    repo: BookRepository,
    bottomClearance: androidx.compose.ui.unit.Dp,
    onOpenLyrics: () -> Unit = {},
) {
    val context = LocalContext.current
    val controller = remember { MusicController.get(context) }
    val state by controller.state.collectAsStateWithLifecycle()
    val tracks by repo.musicTracks.collectAsStateWithLifecycle(initialValue = emptyList())
    val scope = rememberCoroutineScope()

    var scanning by remember { mutableStateOf(false) }
    var scanMsg by remember { mutableStateOf<String?>(null) }
    var showClearConfirm by remember { mutableStateOf(false) }

    // 装载队列（让控制器知道歌单全貌，即使还没点播也能正确 next/prev）
    LaunchedEffect(tracks) {
        controller.setQueueOnly(tracks)
    }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                scanning = true
                scanMsg = "扫描中…"
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                }
                val start = (tracks.maxOfOrNull { it.sortIndex } ?: -1) + 1
                val found = runCatching { MusicScanner.scan(context, uri, start) }.getOrDefault(emptyList())
                if (found.isNotEmpty()) {
                    // 同一文件夹若之前扫过，先清掉旧的再插，避免重复
                    repo.deleteMusicFolders(listOf(uri.toString()))
                    repo.addMusicTracks(found)
                    scanMsg = "已添加 ${found.size} 首"
                } else {
                    scanMsg = "该文件夹未找到音频文件"
                }
                scanning = false
            }
        }
    }

    Scaffold(containerColor = Color.Transparent) { _ ->
        Column(Modifier.fillMaxSize()) {
            SmallTopAppBar(
                title = if (tracks.isEmpty()) "音乐" else "音乐 · ${tracks.size} 首",
                actions = {
                    if (state.hasTrack) {
                        IconButton(onClick = onOpenLyrics) {
                            Icon(Icons.Filled.Lyrics, contentDescription = "歌词页")
                        }
                    }
                    IconButton(onClick = { folderPicker.launch(null) }) {
                        Icon(Icons.Filled.CreateNewFolder, contentDescription = "添加歌曲文件夹")
                    }
                    if (tracks.isNotEmpty()) {
                        IconButton(onClick = { showClearConfirm = true }) {
                            Icon(Icons.Filled.DeleteSweep, contentDescription = "清空歌单")
                        }
                    }
                },
            )

            if (tracks.isEmpty()) {
                EmptyMusic(scanning, scanMsg, onAdd = { folderPicker.launch(null) })
            } else {
                LazyColumn(
                    state = rememberLazyListState(),
                    modifier = Modifier.fillMaxSize(),
                    // 底部留出迷你播放器条 + tab 栏高度，避免遮住最后几首
                    contentPadding = PaddingValues(
                        top = 4.dp,
                        bottom = bottomClearance + if (state.hasTrack) 68.dp else 8.dp,
                    ),
                ) {
                    itemsIndexed(tracks, key = { _, t -> t.id }) { index, track ->
                        MusicRow(
                            track = track,
                            index = index,
                            isCurrent = state.hasTrack && state.current?.id == track.id,
                            playing = state.playing && state.current?.id == track.id,
                            onPlay = { controller.playQueue(context, tracks, index) },
                            onDelete = { scope.launch { repo.deleteMusicTrack(track.id) } },
                        )
                    }
                }
            }
        }
    }

    OverlayDialog(
        show = showClearConfirm,
        title = "清空歌单",
        summary = "将移除全部 ${tracks.size} 首歌（不删除手机上的原文件）。",
        onDismissRequest = { showClearConfirm = false },
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton(text = "取消", onClick = { showClearConfirm = false }, modifier = Modifier.weight(1f))
            TextButton(
                text = "清空",
                onClick = {
                    scope.launch {
                        controller.stop()
                        repo.clearMusicTracks()
                    }
                    showClearConfirm = false
                },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun MusicRow(
    track: MusicTrackEntity,
    index: Int,
    isCurrent: Boolean,
    playing: Boolean,
    onPlay: () -> Unit,
    onDelete: () -> Unit,
) {
        val primary = MiuixTheme.colorScheme.primary
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onPlay)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(24.dp).clip(RoundedCornerShape(4.dp)),
                contentAlignment = Alignment.Center,
            ) {
                if (isCurrent) {
                    Icon(
                        if (playing) Icons.Filled.GraphicEq else Icons.Filled.Pause,
                        contentDescription = null, tint = primary, modifier = Modifier.size(18.dp),
                    )
                } else {
                    Text(
                        "${index + 1}",
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    track.title,
                    style = MiuixTheme.textStyles.body1,
                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (isCurrent) primary else MiuixTheme.colorScheme.onSurface,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                val subBits = buildList {
                    if (track.artist.isNotBlank()) add(track.artist)
                    if (track.durationMs > 0) add(fmtDuration(track.durationMs))
                }
                if (subBits.isNotEmpty()) {
                    Text(
                        subBits.joinToString(" · "),
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            IconButton(onClick = onDelete) {
                Icon(
                    Icons.Filled.Close, contentDescription = "删除",
                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }

@Composable
private fun EmptyMusic(scanning: Boolean, scanMsg: String?, onAdd: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            Icons.Filled.LibraryMusic, contentDescription = null,
            tint = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.5f),
            modifier = Modifier.size(72.dp),
        )
        Spacer(Modifier.height(16.dp))
        Text("歌单还是空的", style = MiuixTheme.textStyles.title4)
        Spacer(Modifier.height(8.dp))
        Text(
            if (scanning) (scanMsg ?: "扫描中…") else "选一个歌曲文件夹，会自动递归扫描里面的音频",
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.height(24.dp))
        TextButton(text = if (scanning) "扫描中…" else "添加歌曲文件夹", onClick = onAdd, enabled = !scanning)
    }
}

internal fun fmtDuration(ms: Long): String {
    val totalSec = ms / 1000
    val m = totalSec / 60
    val s = totalSec % 60
    return "%d:%02d".format(m, s)
}
