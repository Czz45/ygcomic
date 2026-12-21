package com.yg.comic.ui.reader

import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yg.comic.data.BookRepository
import com.yg.comic.data.MusicTrackEntity
import com.yg.comic.data.SettingsStore
import com.yg.comic.music.MusicController
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 听书播放器：听书源（bookSourceType=1）书籍的 AUDIOBOOK 阅读页。
 *
 * 结构：顶部标题栏 → 「正在播放」大卡片（章节名 + 进度条 + 上一章/播放暂停/下一章）
 *        → 下面整本目录列表（点任意一章切换播放）。
 * 播放内核复用 App 级单例 MusicController（MediaPlayer + 前台服务 + 通知栏）。
 */
@Composable
fun AudiobookPlayerScreen(
    repo: BookRepository,
    store: SettingsStore,
    bookId: Long,
    onBack: () -> Unit,
    vm: AudiobookViewModel = viewModel { AudiobookViewModel(repo, store, bookId) },
) {
    val context = LocalContext.current
    val controller = remember { MusicController.get(context) }
    val playback by controller.state.collectAsStateWithLifecycle()

    val title by vm.title.collectAsStateWithLifecycle()
    val chapters by vm.chapters.collectAsStateWithLifecycle()
    val loaded by vm.loaded.collectAsStateWithLifecycle()
    val status by vm.status.collectAsStateWithLifecycle()
    val currentChapter by vm.currentChapter.collectAsStateWithLifecycle()
    val currentAudioUrl by vm.currentAudioUrl.collectAsStateWithLifecycle()

    /** 队列的 folderUri 标识，区分「听书队列」和本地音乐歌单（同一 controller 共用一个 state）。 */
    val queueTag = "audiobook:$bookId"
    val isThisBookQueue = playback.queue.firstOrNull()?.folderUri == queueTag

    // 当前章的音频 URL 就绪 → 装进 controller 队列并（首次）开始播放
    LaunchedEffect(currentAudioUrl, chapters) {
        if (currentAudioUrl.isBlank() || chapters.isEmpty()) return@LaunchedEffect
        val tracks = chapters.mapIndexed { i, ch ->
            MusicTrackEntity(
                id = -(i + 1L),                        // 虚拟 id（≠ 本地音乐真实 id）
                folderUri = queueTag,
                trackUri = if (i == currentChapter) currentAudioUrl else ch.url,
                title = ch.title,
                artist = title,
                sortIndex = i,
            )
        }
        if (!isThisBookQueue || playback.current?.trackUri != currentAudioUrl) {
            controller.playQueue(context, tracks, currentChapter)
        }
    }

    // 播放当前章时，把真实播放进度存进 ReadProgress（pageIndex=章号，mediaTimeMs=章内位置）
    LaunchedEffect(playback.index, playback.positionMs / 5000L) {
        if (isThisBookQueue && playback.hasTrack) {
            vm.saveProgress(currentChapter, playback.positionMs)
        }
    }

    Scaffold(containerColor = Color.Transparent) { _ ->
        Column(Modifier.fillMaxSize()) {
            SmallTopAppBar(
                title = title.ifBlank { "听书" },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )

            if (!loaded) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Spacer(Modifier.height(12.dp))
                        Text(
                            status.ifBlank { "加载中…" },
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            fontSize = 13.sp,
                        )
                    }
                }
            } else if (chapters.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Text(
                        status.ifBlank { "这个听书源没有目录" },
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            } else {
                // 「正在播放」卡片
                val cur = chapters.getOrNull(currentChapter)
                val playIndex = if (isThisBookQueue) playback.index else currentChapter
                val playing = isThisBookQueue && playback.playing
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(MiuixTheme.colorScheme.surfaceVariant)
                        .padding(16.dp),
                ) {
                    Text(
                        cur?.title ?: "未选择章节",
                        style = MiuixTheme.textStyles.title4,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "第 ${currentChapter + 1} / ${chapters.size} 章",
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    Spacer(Modifier.height(12.dp))
                    // 进度条
                    val dur = playback.durationMs.coerceAtLeast(0L)
                    val pos = if (isThisBookQueue) playback.positionMs.coerceAtLeast(0L) else 0L
                    AudioProgress(
                        fraction = if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f,
                        onSeek = { f -> if (dur > 0) controller.seekTo((f * dur).toLong()) },
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(fmtAudioMs(pos), fontSize = 11.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        Text(fmtAudioMs(dur), fontSize = 11.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    }
                    Spacer(Modifier.height(8.dp))
                    // 控制按钮：上一章 / 播放暂停 / 下一章
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = {
                            if (playIndex > 0) { vm.goChapter(playIndex - 1); controller.playAt(context, playIndex - 1) }
                        }) {
                            Icon(Icons.Filled.SkipPrevious, contentDescription = "上一章", modifier = Modifier.size(30.dp))
                        }
                        Spacer(Modifier.width(24.dp))
                        Box(
                            Modifier
                                .size(56.dp).clip(CircleShape)
                                .background(MiuixTheme.colorScheme.primary)
                                .clickable {
                                    if (isThisBookQueue) controller.toggle(context)
                                    else if (currentAudioUrl.isNotBlank()) {
                                        controller.playAt(context, currentChapter)
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                contentDescription = if (playing) "暂停" else "播放",
                                tint = Color.White,
                                modifier = Modifier.size(30.dp),
                            )
                        }
                        Spacer(Modifier.width(24.dp))
                        IconButton(onClick = {
                            if (playIndex < chapters.lastIndex) { vm.goChapter(playIndex + 1); controller.playAt(context, playIndex + 1) }
                        }) {
                            Icon(Icons.Filled.SkipNext, contentDescription = "下一章", modifier = Modifier.size(30.dp))
                        }
                    }
                }

                // 目录
                val listState = rememberLazyListState()
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 24.dp),
                ) {
                    itemsIndexed(chapters) { index, ch ->
                        val active = index == currentChapter
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    vm.goChapter(index)
                                    controller.playAt(context, index)
                                }
                                .padding(horizontal = 20.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "${index + 1}",
                                fontSize = 12.sp,
                                color = if (active) MiuixTheme.colorScheme.primary
                                else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.width(32.dp),
                            )
                            Text(
                                ch.title,
                                style = MiuixTheme.textStyles.body1,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (active) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (active && playing) {
                                Icon(
                                    Icons.Filled.GraphicEq, contentDescription = null,
                                    tint = MiuixTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 听书进度条：点按/拖动百分比。 */
@Composable
private fun AudioProgress(fraction: Float, onSeek: (Float) -> Unit) {
    var drag by remember { mutableFloatStateOf(-1f) }
    val f = if (drag >= 0f) drag else fraction.coerceIn(0f, 1f)
    BoxWithConstraints(
        Modifier
            .fillMaxWidth().height(22.dp)
            .pointerInput(Unit) {
                detectTapGestures { off ->
                    onSeek((off.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f))
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { off ->
                        drag = (off.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        drag = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    },
                    onDragEnd = { if (drag >= 0f) onSeek(drag); drag = -1f },
                    onDragCancel = { drag = -1f },
                )
            },
    ) {
        Box(
            Modifier.align(Alignment.CenterStart).fillMaxWidth().height(4.dp)
                .clip(CircleShape).background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.16f)),
        )
        Box(
            Modifier.align(Alignment.CenterStart).fillMaxWidth(f).height(4.dp)
                .clip(CircleShape).background(MiuixTheme.colorScheme.primary),
        )
        Box(
            Modifier.align(Alignment.CenterStart).offset(x = (maxWidth - 12.dp) * f)
                .size(12.dp).clip(CircleShape).background(MiuixTheme.colorScheme.primary),
        )
    }
}

private fun fmtAudioMs(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(total / 60, total % 60)
}
