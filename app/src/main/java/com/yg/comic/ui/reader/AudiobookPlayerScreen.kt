package com.yg.comic.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import com.yg.comic.data.BookRepository
import com.yg.comic.data.MusicTrackEntity
import com.yg.comic.data.SettingsStore
import com.yg.comic.music.MusicController
import com.yg.comic.ui.components.LargeTitle
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 听书播放器：听书源（bookSourceType=1）书籍的 AUDIOBOOK 阅读页。
 *
 * 正经的「专辑播放页」布局（照音乐播放器的路子）：
 *   顶部大标题 + 返回 → 大封面（书封，圆角 + 阴影感）→ 书名 + 作者/书源
 *   → 章节名 → 进度条（可点拖）+ 时间 → 上一章 / 播放暂停（大圆钮） / 下一章
 *   → 下方目录列表（当前章高亮 + 波形）。
 *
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
    val author by vm.author.collectAsStateWithLifecycle()
    val coverUrl by vm.coverUrl.collectAsStateWithLifecycle()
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
            // 顶部：返回 + 大标题
            LargeTitle(title = title.ifBlank { "听书" }, onBack = onBack)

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
                val cur = chapters.getOrNull(currentChapter)
                val playIndex = if (isThisBookQueue) playback.index else currentChapter
                val playing = isThisBookQueue && playback.playing
                val dur = playback.durationMs.coerceAtLeast(0L)
                val pos = if (isThisBookQueue) playback.positionMs.coerceAtLeast(0L) else 0L

                LazyColumn(
                    state = rememberLazyListState(),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 32.dp),
                ) {
                    // ① 大封面区
                    item {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 40.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(1f)
                                    .clip(RoundedCornerShape(28.dp))
                                    .background(
                                        Brush.verticalGradient(
                                            listOf(
                                                MiuixTheme.colorScheme.primary.copy(alpha = 0.20f),
                                                MiuixTheme.colorScheme.surfaceVariant,
                                            )
                                        )
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (coverUrl.isNotBlank()) {
                                    AsyncImage(
                                        model = coverUrl,
                                        contentDescription = title,
                                        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(28.dp)),
                                    )
                                } else {
                                    Icon(
                                        Icons.Filled.Headphones,
                                        contentDescription = null,
                                        tint = MiuixTheme.colorScheme.primary.copy(alpha = 0.55f),
                                        modifier = Modifier.size(96.dp),
                                    )
                                }
                            }
                        }
                    }

                    // ② 书名 / 作者
                    item {
                        Column(
                            Modifier.fillMaxWidth().padding(horizontal = 32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                title.ifBlank { "听书" },
                                style = MiuixTheme.textStyles.title2,
                                fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.Center,
                                maxLines = 2, overflow = TextOverflow.Ellipsis,
                            )
                            if (author.isNotBlank()) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    author,
                                    style = MiuixTheme.textStyles.body2,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    textAlign = TextAlign.Center,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Spacer(Modifier.height(10.dp))
                            Text(
                                cur?.title ?: "未选择章节",
                                style = MiuixTheme.textStyles.body1,
                                color = MiuixTheme.colorScheme.primary,
                                textAlign = TextAlign.Center,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "第 ${currentChapter + 1} / ${chapters.size} 章",
                                fontSize = 12.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }

                    // ③ 进度条 + 时间
                    item {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 28.dp)) {
                            Spacer(Modifier.height(18.dp))
                            AudioProgress(
                                fraction = if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f,
                                onSeek = { f -> if (dur > 0) controller.seekTo((f * dur).toLong()) },
                            )
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(fmtAudioMs(pos), fontSize = 11.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                Text(fmtAudioMs(dur), fontSize = 11.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                            }
                        }
                    }

                    // ④ 播放控制：上一章 / 播放暂停（大圆钮） / 下一章
                    item {
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 10.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(onClick = {
                                if (playIndex > 0) { vm.goChapter(playIndex - 1); controller.playAt(context, playIndex - 1) }
                            }) {
                                Icon(Icons.Filled.SkipPrevious, contentDescription = "上一章", modifier = Modifier.size(36.dp))
                            }
                            Spacer(Modifier.width(28.dp))
                            Box(
                                Modifier
                                    .size(68.dp).clip(CircleShape)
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
                                    modifier = Modifier.size(38.dp),
                                )
                            }
                            Spacer(Modifier.width(28.dp))
                            IconButton(onClick = {
                                if (playIndex < chapters.lastIndex) { vm.goChapter(playIndex + 1); controller.playAt(context, playIndex + 1) }
                            }) {
                                Icon(Icons.Filled.SkipNext, contentDescription = "下一章", modifier = Modifier.size(36.dp))
                            }
                        }
                    }

                    // ⑤ 目录标题
                    item {
                        Row(
                            Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "目录 · ${chapters.size} 章",
                                style = MiuixTheme.textStyles.title4,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }

                    // ⑥ 目录列表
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
