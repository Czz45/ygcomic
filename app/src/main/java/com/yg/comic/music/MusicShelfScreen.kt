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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.yg.comic.data.BookRepository
import com.yg.comic.data.MusicTrackEntity
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 资源库「音乐」标签里的本地音乐面板。
 * 只展示本地歌曲，不混进资源库「全部」；支持直接点播、删除单曲、清空、添加文件夹。
 */
@Composable
fun LocalMusicPane(
    repo: BookRepository,
    bottomClearance: androidx.compose.ui.unit.Dp,
    onAddFolder: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val controller = remember { MusicController.get(context) }
    val state by controller.state.collectAsStateWithLifecycle()
    val tracks by repo.musicTracks.collectAsStateWithLifecycle(initialValue = emptyList())
    val scope = rememberCoroutineScope()
    var showClearConfirm by remember { mutableStateOf(false) }

    // 尚未播放任何内容时，把本地歌单装进队列，方便迷你播放器/下一首直接工作。
    LaunchedEffect(tracks) {
        val s = controller.state.value
        if (!s.hasTrack && !s.isAudiobook) controller.setQueueOnly(tracks)
        MusicDownloadManager.backfillMissing(context, repo, tracks)
    }

    Column(modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 10.dp, top = 6.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    if (tracks.isEmpty()) "本地音乐" else "本地音乐 · ${tracks.size} 首",
                    style = MiuixTheme.textStyles.title4,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "不混入全部 · 播完最后一首回到第一首",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TextButton(text = "添加文件夹", onClick = onAddFolder)
            if (tracks.isNotEmpty()) {
                TextButton(text = "清空", onClick = { showClearConfirm = true })
            }
        }

        if (tracks.isEmpty()) {
            Box(Modifier.fillMaxSize().weight(1f)) {
                EmptyMusic(scanning = false, scanMsg = null, onAdd = onAddFolder)
            }
        } else {
            LazyColumn(
                state = rememberLazyListState(),
                modifier = Modifier.fillMaxSize().weight(1f),
                contentPadding = PaddingValues(
                    top = 4.dp,
                    bottom = bottomClearance + if (state.hasTrack && !state.isAudiobook) 72.dp else 12.dp,
                ),
            ) {
                itemsIndexed(tracks, key = { _, t -> t.id }) { index, track ->
                    MusicRow(
                        track = track,
                        index = index,
                        isCurrent = state.hasTrack && state.current?.id == track.id,
                        playing = state.playing && state.current?.id == track.id,
                        onPlay = { controller.playQueue(context, tracks, index) },
                        onDelete = {
                            MusicDownloadManager.deleteDownloadedFile(context, track)
                            scope.launch { repo.deleteMusicTrack(track.id) }
                        },
                    )
                }
            }
        }
    }

    OverlayDialog(
        show = showClearConfirm,
        title = "清空本地音乐",
        summary = "将移除全部 ${tracks.size} 首歌（下载到本地的音频一并删除，手选文件夹原文件保留）。",
        onDismissRequest = { showClearConfirm = false },
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton(text = "取消", onClick = { showClearConfirm = false }, modifier = Modifier.weight(1f))
            TextButton(
                text = "清空",
                onClick = {
                    scope.launch {
                        controller.stop()
                        tracks.forEach { MusicDownloadManager.deleteDownloadedFile(context, it) }
                        repo.clearMusicTracks()
                    }
                    showClearConfirm = false
                },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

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
    var showKugou by remember { mutableStateOf(false) }

    // 装载队列（让控制器知道歌单全貌，即使还没点播也能正确 next/prev）。
    // 听书占用 controller 时绝不覆盖：只有当前完全没有已装载曲目才装载本地歌单。
    LaunchedEffect(tracks) {
        val s = controller.state.value
        if (!s.hasTrack && !s.isAudiobook) controller.setQueueOnly(tracks)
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

    if (showKugou) {
        com.yg.comic.music.kugou.KugouMusicScreen(
            bottomClearance = bottomClearance,
            onBack = { showKugou = false },
            onOpenLyrics = onOpenLyrics,
        )
    } else {
    Scaffold(containerColor = Color.Transparent) { _ ->
        Column(Modifier.fillMaxSize()) {
            SmallTopAppBar(
                title = if (tracks.isEmpty()) "音乐" else "音乐 · ${tracks.size} 首",
                actions = {
                    if (state.hasTrack && !state.isAudiobook) {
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

            Card(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                onClick = { showKugou = true },
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Filled.MusicNote,
                        contentDescription = null,
                        tint = MiuixTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp),
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("酷狗概念版 · 在线曲库", style = MiuixTheme.textStyles.body1, fontWeight = FontWeight.SemiBold)
                        Text(
                            "搜索在线歌曲、官方歌词与评论；每日自动领取 VIP",
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    Icon(
                        Icons.Filled.ChevronRight,
                        contentDescription = null,
                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }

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
internal fun MusicRow(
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
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier.size(44.dp).clip(RoundedCornerShape(8.dp))
                    .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.07f)),
                contentAlignment = Alignment.Center,
            ) {
                val cover = MusicDownloadManager.coverModel(track)
                if (!cover.isNullOrBlank()) {
                    AsyncImage(
                        model = cover,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        Icons.Filled.MusicNote,
                        contentDescription = null,
                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.size(22.dp),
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
