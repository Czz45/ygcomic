@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.yg.comic.ui.drama

import android.os.Handler
import android.os.Looper
import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.yg.comic.data.ActivityKind
import com.yg.comic.data.ActivityWork
import com.yg.comic.data.ReadingActivityStore
import com.yg.comic.source.hongguo.DramaDetail
import com.yg.comic.source.hongguo.DramaEpisode
import com.yg.comic.source.hongguo.DramaStreamProxy
import com.yg.comic.source.hongguo.HongguoDramaProvider
import com.yg.comic.ui.activity.TrackActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale

private fun formatMs(ms: Long): String {
    val total = (ms.coerceAtLeast(0L) / 1000L)
    val m = total / 60
    val s = total % 60
    return String.format(Locale.US, "%02d:%02d", m, s)
}

/** 短剧竖屏播放页：红果官网直链 + ExoPlayer；接入播放历史和按作品计时。 */
@Composable
fun DramaPlayerScreen(
    seriesId: String,
    initialEpisode: Int,
    store: ReadingActivityStore,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    var detail by remember(seriesId) { mutableStateOf(HongguoDramaProvider.cachedDetail(seriesId)) }
    var currentIndex by remember(seriesId) { mutableStateOf(initialEpisode.coerceAtLeast(1)) }
    var playUrl by remember(seriesId) { mutableStateOf("") }
    var loadingUrl by remember(seriesId) { mutableStateOf(false) }
    var preparingText by remember(seriesId) { mutableStateOf("正在获取播放地址…") }
    var error by remember(seriesId) { mutableStateOf("") }
    var retryKey by remember { mutableStateOf(0) }
    var playing by remember { mutableStateOf(false) }
    var buffering by remember { mutableStateOf(false) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var videoRatio by remember { mutableStateOf(9f / 16f) }
    var swipeAccum by remember { mutableFloatStateOf(0f) }
    var swipeTip by remember { mutableStateOf("") }
    val activeSession = remember(seriesId) { mutableStateOf<String?>(null) }

    val player = remember {
        ExoPlayer.Builder(context).build().also { p ->
            p.setAudioAttributes(
                androidx.media3.common.AudioAttributes.Builder()
                    .setUsage(androidx.media3.common.C.USAGE_MEDIA)
                    .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                true,
            )
        }
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
            }

            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                if (state == Player.STATE_ENDED) playing = false
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    videoRatio = videoSize.width.toFloat() / videoSize.height.toFloat()
                }
            }

            override fun onPlayerError(e: PlaybackException) {
                error = "播放失败：${e.errorCodeName}"
                playing = false
                buffering = false
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
            DramaStreamProxy.closeSession(activeSession.value)
            activeSession.value = null
        }
    }

    // 详情优先用内存缓存（从详情页进入时立即可用）；播放器直接用当前集，不再等详情加载完才起播
    LaunchedEffect(seriesId, retryKey) {
        if (detail == null) {
            error = ""
            val r = runCatching { withContext(Dispatchers.IO) { HongguoDramaProvider.loadDetail(seriesId) } }
            r.onSuccess { d ->
                detail = d
                if (currentIndex > (d.episodes.maxOfOrNull { it.index } ?: 0)) currentIndex = 1
            }
            r.onFailure { error = it.message ?: "短剧加载失败" }
        }
    }

    val episodes = detail?.episodes.orEmpty()
    val currentPos = episodes.indexOfFirst { it.index == currentIndex }
    val currentEpisode: DramaEpisode? = episodes.getOrNull(currentPos)
        ?: episodes.firstOrNull { it.index == currentIndex }
        ?: episodes.getOrNull(currentIndex - 1)
    val canPrev = currentPos > 0
    val canNext = currentPos in 0 until episodes.lastIndex
    val switchBy: (Int) -> Unit = { delta ->
        val target = currentPos + delta
        if (target in episodes.indices) currentIndex = episodes[target].index
    }
    val swipeThreshold = with(LocalDensity.current) { 72.dp.toPx() }

    LaunchedEffect(swipeTip) {
        if (swipeTip.isNotBlank()) {
            delay(1400)
            swipeTip = ""
        }
    }

    // 当前集变化：取官方加密流 → 本地流媒体代理（只拉元数据，播放时按块边下边解密）→ ExoPlayer
    LaunchedEffect(currentEpisode?.vid, retryKey) {
        val ep = currentEpisode ?: return@LaunchedEffect
        player.stop()
        player.clearMediaItems()
        DramaStreamProxy.closeSession(activeSession.value)
        activeSession.value = null
        playUrl = ""
        error = ""
        loadingUrl = true
        preparingText = "正在获取播放地址…"
        position = 0L
        duration = 0L
        playing = false
        buffering = false
        val mainHandler = Handler(Looper.getMainLooper())
        var opened: DramaStreamProxy.Handle? = null
        try {
            val pair = withContext(Dispatchers.IO) {
                val source = HongguoDramaProvider.loadPlaySource(seriesId, ep.vid)
                if (source.direct) {
                    source to null
                } else {
                    mainHandler.post {
                        preparingText = if (source.keyHex.isBlank()) "正在连接播放线路…" else "正在初始化高速流…"
                    }
                    val h = DramaStreamProxy.open(source.url, source.backupUrl, source.keyHex).also { opened = it }
                    source to h
                }
            }
            val source = pair.first
            val handle = pair.second
            loadingUrl = false
            if (handle != null) {
                activeSession.value = handle.sessionId
                playUrl = handle.url
                val dataSource = DefaultHttpDataSource.Factory()
                    .setConnectTimeoutMs(8_000)
                    .setReadTimeoutMs(15_000)
                    .setAllowCrossProtocolRedirects(false)
                val mediaSource = ProgressiveMediaSource.Factory(dataSource)
                    .createMediaSource(MediaItem.fromUri(handle.url))
                player.setMediaSource(mediaSource)
            } else {
                // 官网兜底直链（仅前 3 集）：不经代理，直接流式播放
                playUrl = source.url
                val dataSource = DefaultHttpDataSource.Factory()
                    .setConnectTimeoutMs(8_000)
                    .setReadTimeoutMs(15_000)
                    .setAllowCrossProtocolRedirects(true)
                val mediaSource = if (source.url.contains(".m3u8", ignoreCase = true)) {
                    HlsMediaSource.Factory(dataSource).createMediaSource(MediaItem.fromUri(source.url))
                } else {
                    ProgressiveMediaSource.Factory(dataSource).createMediaSource(MediaItem.fromUri(source.url))
                }
                player.setMediaSource(mediaSource)
            }
            player.prepare()
            player.playWhenReady = true
        } catch (ce: CancellationException) {
            opened?.let { DramaStreamProxy.closeSession(it.sessionId) }
            throw ce
        } catch (e: Exception) {
            loadingUrl = false
            error = e.message ?: "该集暂未开放播放"
        }
    }

    // 进度刷新
    LaunchedEffect(player) {
        while (true) {
            position = player.currentPosition.coerceAtLeast(0L)
            duration = if (player.duration > 0) player.duration else duration
            delay(500)
        }
    }

    val work = remember(detail, currentEpisode, currentIndex) {
        val d = detail
        if (d == null || currentEpisode == null) null else ActivityWork(
            workKey = "drama:$seriesId",
            kind = ActivityKind.SHORT_DRAMA,
            title = d.card.title,
            subtitle = "红果短剧",
            cover = d.card.cover.ifBlank { null },
            progressText = "第${currentEpisode.index}集",
            route = "drama:$seriesId",
        )
    }
    TrackActivity(store = store, work = work, active = playing && error.isBlank())

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Column(Modifier.fillMaxSize()) {
            // 顶部返回栏
            Row(
                Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.Filled.ArrowBack, contentDescription = "返回", tint = Color.White)
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        detail?.card?.title ?: "短剧播放",
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val ep = currentEpisode
                    val d = detail
                    Text(
                        if (ep != null && d != null) "第${ep.index}集 / 共${d.totalEpisodes}集" else "",
                        color = Color.White.copy(alpha = 0.65f),
                        fontSize = 12.sp,
                    )
                }
            }
            // 视频画面区（上滑下一集 / 下滑上一集）
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(Color.Black)
                    .pointerInput(currentIndex, episodes.size, detail != null) {
                        detectVerticalDragGestures(
                            onDragStart = { swipeAccum = 0f },
                            onDragCancel = { swipeAccum = 0f },
                            onDragEnd = {
                                val delta = swipeAccum
                                swipeAccum = 0f
                                if (delta <= -swipeThreshold) {
                                    if (canNext) switchBy(1) else swipeTip = "已经是最后一集了"
                                } else if (delta >= swipeThreshold) {
                                    if (canPrev) switchBy(-1) else swipeTip = "已经是第一集了"
                                }
                            },
                        ) { change, dragAmount ->
                            swipeAccum += dragAmount
                            change.consume()
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (error.isNotBlank() && playUrl.isBlank()) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(error, color = Color.White.copy(alpha = 0.85f), fontSize = 14.sp)
                        Spacer(Modifier.height(12.dp))
                        IconButton(onClick = { retryKey++ }) {
                            Icon(Icons.Filled.Refresh, contentDescription = "重试", tint = Color.White)
                        }
                    }
                } else if (loadingUrl) {
                    Text(preparingText, color = Color.White.copy(alpha = 0.8f), fontSize = 14.sp)
                } else {
                    AndroidView(
                        factory = { ctx ->
                            TextureView(ctx).also { player.setVideoTextureView(it) }
                        },
                        modifier = Modifier.aspectRatio(videoRatio.coerceIn(0.45f, 2.2f)),
                    )
                    if (buffering && playUrl.isNotBlank()) {
                        Text("缓冲中…", color = Color.White.copy(alpha = 0.8f), fontSize = 13.sp)
                    }
                    if (error.isNotBlank() && playUrl.isNotBlank()) {
                        Column(
                            Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(error, color = Color(0xFFFF8A80), fontSize = 13.sp)
                            IconButton(onClick = { retryKey++ }) {
                                Icon(Icons.Filled.Refresh, contentDescription = "重试", tint = Color.White)
                            }
                        }
                    }
                }
                if (playUrl.isNotBlank() && error.isBlank()) {
                    Text(
                        "上滑下一集 · 下滑上一集",
                        color = Color.White.copy(alpha = 0.38f),
                        fontSize = 11.sp,
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 6.dp),
                    )
                }
                if (swipeTip.isNotBlank()) {
                    Text(
                        swipeTip,
                        color = Color.White,
                        fontSize = 13.sp,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 18.dp)
                            .clip(RoundedCornerShape(50))
                            .background(Color.Black.copy(alpha = 0.62f))
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }
            // 底部控制区
            Column(
                Modifier.fillMaxWidth().background(Color(0xFF151515))
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        formatMs(position),
                        color = Color.White.copy(alpha = 0.8f),
                        fontSize = 12.sp,
                    )
                    Slider(
                        value = if (duration > 0) (position.toFloat() / duration.toFloat()).coerceIn(0f, 1f) else 0f,
                        onValueChange = { frac ->
                            if (duration > 0) {
                                val target = (duration * frac).toLong()
                                position = target
                                player.seekTo(target)
                            }
                        },
                        modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
                    )
                    Text(
                        formatMs(duration),
                        color = Color.White.copy(alpha = 0.8f),
                        fontSize = 12.sp,
                    )
                }
                Spacer(Modifier.height(4.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "上一集",
                        color = if (canPrev) Color.White else Color.White.copy(alpha = 0.3f),
                        fontSize = 14.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (canPrev) Color.White.copy(alpha = 0.1f) else Color.Transparent)
                            .clickable(enabled = canPrev) { switchBy(-1) }
                            .padding(horizontal = 18.dp, vertical = 10.dp),
                    )
                    Spacer(Modifier.size(18.dp))
                    Box(
                        Modifier
                            .size(58.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF4C8DFF)),
                        contentAlignment = Alignment.Center,
                    ) {
                        IconButton(
                            onClick = {
                                if (error.isNotBlank()) retryKey++ else {
                                    val p = player
                                    if (p.playbackState == Player.STATE_ENDED) {
                                        p.seekTo(0L)
                                        p.playWhenReady = true
                                    } else {
                                        p.playWhenReady = !p.playWhenReady
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            Icon(
                                if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                contentDescription = if (playing) "暂停" else "播放",
                                tint = Color.White,
                                modifier = Modifier.size(32.dp),
                            )
                        }
                    }
                    Spacer(Modifier.size(18.dp))
                    Text(
                        "下一集",
                        color = if (canNext) Color.White else Color.White.copy(alpha = 0.3f),
                        fontSize = 14.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (canNext) Color.White.copy(alpha = 0.1f) else Color.Transparent)
                            .clickable(enabled = canNext) { switchBy(1) }
                            .padding(horizontal = 18.dp, vertical = 10.dp),
                    )
                }
            }
        }
    }
}