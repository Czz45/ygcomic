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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.CircularProgressIndicator as Material3CircularProgressIndicator
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import com.yg.comic.data.BookRepository
import com.yg.comic.data.MusicTrackEntity
import com.yg.comic.data.SettingsStore
import com.yg.comic.music.MusicController
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * 听书播放器：听书源（bookSourceType=1）书籍的 AUDIOBOOK 阅读页。
 *
 * 播放内核复用 App 级单例 MusicController（MediaPlayer + 前台服务 + 通知栏）。
 * 队列里直接放整本目录（trackUri=章节地址），由 AudiobookPlayback 在切章/预取时
 * 解析成本地音频，页面只负责展示和控制，不再出现“先 play 后解析”的竞态。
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
    val startPositionMs by vm.startPositionMs.collectAsStateWithLifecycle()

    /** 队列的 folderUri 标识，区分「听书队列」和本地音乐歌单（同一 controller 共用一个 state）。 */
    val queueTag = vm.queueTag
    val isThisBookQueue = playback.queue.firstOrNull()?.folderUri == queueTag

    val tracks = remember(chapters, title, coverUrl, queueTag) {
        chapters.mapIndexed { i, ch ->
            MusicTrackEntity(
                id = -(i + 1L),                        // 虚拟 id（≠ 本地音乐真实 id）
                folderUri = queueTag,
                trackUri = ch.url,
                title = ch.title,
                artist = title,
                sortIndex = i,
                coverArt = coverUrl.takeIf { it.isNotBlank() },
            )
        }
    }

    var startedOnce by remember(queueTag) { mutableStateOf(false) }

    // 目录就绪：若本队列已在播放则只同步下标，否则用新队列从上次进度开始播
    LaunchedEffect(loaded, chapters, queueTag) {
        if (!loaded || chapters.isEmpty()) return@LaunchedEffect
        if (controller.state.value.queue.firstOrNull()?.folderUri == queueTag) {
            val idx = controller.state.value.index
            if (idx in chapters.indices) vm.syncFromPlayback(idx)
            startedOnce = true
        } else if (!startedOnce) {
            startedOnce = true
            val idx = currentChapter.coerceIn(0, chapters.lastIndex)
            controller.playQueue(context, tracks, idx, startPositionMs)
        }
    }

    // 自动连播/通知栏切章后同步当前章并预取下一章
    LaunchedEffect(isThisBookQueue, playback.index, chapters.size) {
        if (isThisBookQueue && playback.index in chapters.indices) {
            vm.syncFromPlayback(playback.index)
            vm.prefetchAround(playback.index)
        }
    }

    // 把真实播放进度存进 ReadProgress（pageIndex=章号，mediaTimeMs=章内位置）
    LaunchedEffect(isThisBookQueue, playback.index, playback.positionMs / 2000L) {
        if (isThisBookQueue && playback.hasTrack && playback.index in chapters.indices) {
            vm.saveProgress(playback.index, playback.positionMs)
        }
    }

    val startBookAt: (Int) -> Unit = { rawIndex ->
        if (chapters.isNotEmpty()) {
            val idx = rawIndex.coerceIn(0, chapters.lastIndex)
            vm.selectChapter(idx)
            if (controller.state.value.queue.firstOrNull()?.folderUri == queueTag) {
                controller.playAt(context, idx)
            } else {
                controller.playQueue(context, tracks, idx)
            }
        }
    }

    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val background = MiuixTheme.colorScheme.background
    val topTint = lerp(background, MiuixTheme.colorScheme.primary, 0.09f)

    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(0f to topTint, 0.36f to background, 1f to background))
    ) {
        Scaffold(containerColor = Color.Transparent) { innerPadding ->
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                // 顶部：紧凑单行标题（不再用 34sp 大标题，避免压状态栏和挤爆换行）
                AudiobookTopBar(title = title.ifBlank { "听书" }, onBack = onBack)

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
                    Box(
                        Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            status.ifBlank { "这个听书源没有目录" },
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                } else {
                    val playIndex = (if (isThisBookQueue) playback.index else currentChapter)
                        .coerceIn(0, chapters.lastIndex)
                    val cur = chapters.getOrNull(playIndex)
                    val playing = isThisBookQueue && playback.playing
                    val loading = isThisBookQueue && playback.loading
                    val error = if (isThisBookQueue) playback.error else null
                    val dur = if (isThisBookQueue) playback.durationMs.coerceAtLeast(0L) else 0L
                    val pos = if (isThisBookQueue) playback.positionMs.coerceAtLeast(0L) else 0L
                    val speed = if (isThisBookQueue) playback.playbackSpeed else 1f

                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 24.dp),
                    ) {
                        // ① 播放器主体：封面 / 书名 / 当前章节 / 进度 / 控制 / 倍速
                        item(key = "audiobook_hero") {
                            AudiobookHero(
                                title = title.ifBlank { "听书" },
                                author = author,
                                coverUrl = coverUrl,
                                chapterTitle = cur?.title ?: "未选择章节",
                                chapterIndex = playIndex,
                                chapterCount = chapters.size,
                                playing = playing,
                                loading = loading,
                                error = error,
                                positionMs = pos,
                                durationMs = dur,
                                playbackSpeed = speed,
                                canPrev = playIndex > 0,
                                canNext = playIndex < chapters.lastIndex,
                                onToggle = {
                                    if (isThisBookQueue) controller.toggle(context)
                                    else startBookAt(currentChapter)
                                },
                                onPrev = { if (playIndex > 0) startBookAt(playIndex - 1) },
                                onNext = { if (playIndex < chapters.lastIndex) startBookAt(playIndex + 1) },
                                onSeek = { f ->
                                    if (isThisBookQueue && dur > 0) controller.seekTo((f * dur).toLong())
                                },
                                onSpeed = { value ->
                                    if (!isThisBookQueue) startBookAt(currentChapter)
                                    controller.setPlaybackSpeed(value)
                                },
                                onRetry = {
                                    if (isThisBookQueue) controller.toggle(context)
                                    else startBookAt(currentChapter)
                                },
                            )
                        }

                        // ② 目录标题（右上角「定位当前」直接滚到正在播的章节）
                        item(key = "audiobook_directory_header") {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(start = 20.dp, end = 14.dp, top = 18.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "目录",
                                    style = MiuixTheme.textStyles.title4,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    "共 ${chapters.size} 章",
                                    fontSize = 12.sp,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                                Spacer(Modifier.weight(1f))
                                Text(
                                    "定位当前",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = MiuixTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        .clickable {
                                            scope.launch {
                                                // 0 = hero，1 = 目录标题，2 + i = 第 i 章
                                                listState.animateScrollToItem(2 + playIndex)
                                            }
                                        }
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                )
                            }
                        }

                        // ③ 目录列表
                        itemsIndexed(chapters, key = { i, ch -> "$i:${ch.url}" }) { index, ch ->
                            val active = index == playIndex
                            AudiobookChapterRow(
                                index = index,
                                title = ch.title,
                                active = active,
                                playing = active && playing,
                                loading = active && loading,
                                onClick = { startBookAt(index) },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 紧凑单行顶栏：返回箭头 + 居中书名（单行省略），高度固定，不压状态栏。 */
@Composable
private fun AudiobookTopBar(title: String, onBack: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(48.dp)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(
                Icons.Filled.ArrowBack,
                contentDescription = "返回",
                modifier = Modifier.size(24.dp),
            )
        }
        Text(
            title,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = MiuixTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.weight(1f),
        )
        // 与左侧返回按钮等宽，保证标题视觉居中
        Spacer(Modifier.size(48.dp))
    }
}

/** 播放器主体：封面卡、书名、当前章节胶囊、进度条、三大控制、倍速分段选择。 */
@Composable
private fun AudiobookHero(
    title: String,
    author: String,
    coverUrl: String,
    chapterTitle: String,
    chapterIndex: Int,
    chapterCount: Int,
    playing: Boolean,
    loading: Boolean,
    error: String?,
    positionMs: Long,
    durationMs: Long,
    playbackSpeed: Float,
    canPrev: Boolean,
    canNext: Boolean,
    onToggle: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Float) -> Unit,
    onSpeed: (Float) -> Unit,
    onRetry: () -> Unit,
) {
    val primary = MiuixTheme.colorScheme.primary
    val secondary = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val surfaceVariant = MiuixTheme.colorScheme.surfaceVariant
    // surfaceVariant 在浅色 Miuix 主题里和背景几乎同色，用 onSurface 低透明度做胶囊/分段/圆钮底色更稳
    val subtleFill = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.06f)

    Column(Modifier.fillMaxWidth()) {
        Spacer(Modifier.height(4.dp))

        // 封面：固定 224dp，居中，柔和投影；不再撑满整屏
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Box(
                Modifier
                    .size(224.dp)
                    .shadow(18.dp, RoundedCornerShape(24.dp), clip = false)
                    .clip(RoundedCornerShape(24.dp))
                    .background(
                        Brush.verticalGradient(
                            listOf(primary.copy(alpha = 0.22f), surfaceVariant)
                        )
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (coverUrl.isNotBlank()) {
                    AsyncImage(
                        model = coverUrl,
                        contentDescription = title,
                        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        Icons.Filled.Headphones,
                        contentDescription = null,
                        tint = primary.copy(alpha = 0.55f),
                        modifier = Modifier.size(88.dp),
                    )
                }
            }
        }

        Spacer(Modifier.height(18.dp))

        // 书名 / 配音或作者
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                title,
                style = MiuixTheme.textStyles.title3,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (author.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    author,
                    style = MiuixTheme.textStyles.body2,
                    color = secondary,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        // 当前章节胶囊
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(if (error != null) MiuixTheme.colorScheme.error.copy(alpha = 0.07f) else subtleFill)
                .padding(horizontal = 16.dp, vertical = 11.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                chapterTitle,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = primary,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (loading) {
                    Material3CircularProgressIndicator(
                        color = primary,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(12.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "正在加载音频… · 第 ${chapterIndex + 1} / $chapterCount 章",
                        fontSize = 12.sp,
                        color = secondary,
                    )
                } else {
                    Text(
                        "第 ${chapterIndex + 1} / $chapterCount 章",
                        fontSize = 12.sp,
                        color = secondary,
                    )
                }
            }
            if (error != null) {
                Spacer(Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        Icons.Filled.ErrorOutline,
                        contentDescription = null,
                        tint = MiuixTheme.colorScheme.error,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        error,
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.error,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "重试",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(primary.copy(alpha = 0.12f))
                            .clickable(onClick = onRetry)
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
        }

        // 进度条 + 时间
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
        ) {
            Spacer(Modifier.height(14.dp))
            AudioProgress(
                fraction = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f,
                onSeek = onSeek,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(fmtAudioMs(positionMs), fontSize = 11.sp, color = secondary)
                Text(fmtAudioMs(durationMs), fontSize = 11.sp, color = secondary)
            }
        }

        // 控制区：上一章 / 播放暂停 / 下一章
        Row(
            Modifier
                .fillMaxWidth()
                .padding(top = 10.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AudiobookSideControl(
                icon = Icons.Filled.SkipPrevious,
                description = "上一章",
                enabled = canPrev,
                onClick = onPrev,
            )
            Spacer(Modifier.width(26.dp))
            Box(
                Modifier
                    .size(74.dp)
                    .shadow(10.dp, CircleShape, clip = false)
                    .clip(CircleShape)
                    .background(primary)
                    .clickable(onClick = onToggle),
                contentAlignment = Alignment.Center,
            ) {
                if (loading) {
                    Material3CircularProgressIndicator(
                        color = Color.White,
                        strokeWidth = 3.dp,
                        modifier = Modifier.size(30.dp),
                    )
                } else {
                    Icon(
                        if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = if (playing) "暂停" else "播放",
                        tint = Color.White,
                        modifier = Modifier.size(40.dp),
                    )
                }
            }
            Spacer(Modifier.width(26.dp))
            AudiobookSideControl(
                icon = Icons.Filled.SkipNext,
                description = "下一章",
                enabled = canNext,
                onClick = onNext,
            )
        }

        Spacer(Modifier.height(10.dp))

        // 倍速：分段式圆角选择条
        val speeds = listOf(0.75f to "0.75x", 1.0f to "1.0x", 1.25f to "1.25x", 1.5f to "1.5x", 2.0f to "2.0x")
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(subtleFill)
                .padding(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            speeds.forEach { (value, label) ->
                val selected = abs(playbackSpeed - value) < 0.01f
                Box(
                    Modifier
                        .weight(1f)
                        .height(36.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (selected) primary else Color.Transparent)
                        .clickable { onSpeed(value) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label,
                        fontSize = 12.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (selected) Color.White else secondary,
                    )
                }
            }
        }
    }
}

/** 上一章 / 下一章：带浅色圆底的 52dp 圆形按钮。 */
@Composable
private fun AudiobookSideControl(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val tint = MiuixTheme.colorScheme.onSurface.copy(alpha = if (enabled) 0.9f else 0.28f)
    val fill = MiuixTheme.colorScheme.onSurface.copy(alpha = if (enabled) 0.06f else 0.03f)
    Box(
        Modifier
            .size(52.dp)
            .clip(CircleShape)
            .background(fill)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = description,
            tint = tint,
            modifier = Modifier.size(28.dp),
        )
    }
}

/** 目录中的一行：选中章节有浅主色底和节拍图标。 */
@Composable
private fun AudiobookChapterRow(
    index: Int,
    title: String,
    active: Boolean,
    playing: Boolean,
    loading: Boolean,
    onClick: () -> Unit,
) {
    val primary = MiuixTheme.colorScheme.primary
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (active) primary.copy(alpha = 0.10f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "${index + 1}",
            fontSize = 12.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            color = if (active) primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.width(36.dp),
        )
        Text(
            title,
            fontSize = 15.sp,
            lineHeight = 20.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            color = if (active) primary else MiuixTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (active && loading) {
            Spacer(Modifier.width(8.dp))
            Material3CircularProgressIndicator(
                color = primary,
                strokeWidth = 2.dp,
                modifier = Modifier.size(16.dp),
            )
        } else if (active && playing) {
            Spacer(Modifier.width(8.dp))
            Icon(
                Icons.Filled.GraphicEq,
                contentDescription = null,
                tint = primary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/** 听书进度条：点按/拖动百分比；拖动中的数值优先于外部进度。 */
@Composable
private fun AudioProgress(fraction: Float, onSeek: (Float) -> Unit) {
    val currentOnSeek by rememberUpdatedState(onSeek)
    var drag by remember { mutableFloatStateOf(-1f) }
    val f = if (drag >= 0f) drag else fraction.coerceIn(0f, 1f)
    val primary = MiuixTheme.colorScheme.primary
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .height(26.dp)
            .pointerInput(Unit) {
                detectTapGestures { off ->
                    currentOnSeek((off.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f))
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
                    onDragEnd = {
                        if (drag >= 0f) currentOnSeek(drag)
                        drag = -1f
                    },
                    onDragCancel = { drag = -1f },
                )
            },
    ) {
        val thumb = if (drag >= 0f) 16.dp else 14.dp
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .fillMaxWidth()
                .height(5.dp)
                .clip(CircleShape)
                .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.14f)),
        )
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .fillMaxWidth(f)
                .height(5.dp)
                .clip(CircleShape)
                .background(primary),
        )
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .offset(x = (maxWidth - thumb) * f)
                .size(thumb)
                .clip(CircleShape)
                .background(primary),
        )
    }
}

private fun fmtAudioMs(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(total / 60, total % 60)
}