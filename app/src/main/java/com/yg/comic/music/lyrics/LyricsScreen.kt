package com.yg.comic.music.lyrics

import android.app.Activity
import android.content.pm.ActivityInfo
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yg.comic.data.SettingsStore
import com.yg.comic.music.MusicController
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sin

/**
 * 369 全屏歌词页。
 *
 *  - 顶部：返回 / 歌名-歌手 / 特效选择（18 种，可切换、持久化）/ 横屏切换
 *  - 中部：逐词卡拉OK 歌词 + 特效（LyricEffect）
 *  - 底部：进度条（可拖动 seek）+ 上一首 / 播放暂停 / 下一首
 *  - 背景：封面 64×64 离线模糊 + 流光
 *  - 歌词源：LyricRepository 回退链（local → AMLL → 网易 → 酷狗）
 *
 * 歌词首行前 800ms 不显示（避免空白期闪烁），用 indexAt + leadIn 裁剪。
 *
 * 374：加载结果绑定 trackUri，切歌瞬间旧歌词立即失效，杜绝 CRT 等舞台串歌。
 */
internal data class LoadedLyrics(
    val trackUri: String,
    val doc: LyricDocument?,
    val tried: List<String>,
)

/** 纯函数便于单测：only 当前曲目匹配时才返回该曲目的歌词结果。 */
internal fun trackKeyedLoaded(loaded: LoadedLyrics?, currentUri: String?): LoadedLyrics? =
    loaded?.takeIf { currentUri != null && it.trackUri == currentUri }

@Composable
fun LyricsScreen(
    store: SettingsStore,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val controller = remember { MusicController.get(context) }
    val state by controller.state.collectAsStateWithLifecycle()
    val track = state.current
    val scope = rememberCoroutineScope()

    val repo = remember { LyricRepository(context.applicationContext) }
    // 374：歌词结果按 trackUri 绑定，切歌后旧 doc 绝不在新歌的舞台里残留一帧（CRT 串歌根因）。
    var loadedLyrics by remember { mutableStateOf<LoadedLyrics?>(null) }
    var loading by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    val currentLoaded = remember(loadedLyrics, track?.trackUri) {
        trackKeyedLoaded(loadedLyrics, track?.trackUri)
    }
    val doc = currentLoaded?.doc
    val tried = currentLoaded?.tried ?: emptyList()

    val effectKey by store.lyricEffect.collectAsStateWithLifecycle(initialValue = "classic")
    val effect = LyricEffect.byKey(effectKey)
    var showEffectPanel by remember { mutableStateOf(false) }
    // 374：糖果飞行专属设置，与舞台共享同一 Store，改动实时生效并持久化。
    val candyPrefsStore = remember(context.applicationContext) { CandyPrefsStore(context.applicationContext) }
    var showCandySettings by remember { mutableStateOf(false) }

    // 373：歌词整体校时偏移（正数=歌词晚点出，负数=提前），持久化。
    val lyricOffset by store.lyricOffsetMs.collectAsStateWithLifecycle(initialValue = 0L)
    var showOffsetPanel by remember { mutableStateOf(false) }
    val offsetState = rememberUpdatedState(lyricOffset)

    val clock = rememberLyricClock(controller)
    // 373：带校时偏移的歌词位置（posMs = clock.positionMs + lyricOffset）
    val posMs = clock.positionMs + lyricOffset
    // 稳定 lambda：读最新偏移，偏移变化立即生效（Stage 与 rememberCurrentLineIndex 都用它）
    val posProvider = remember { { clock.positionMs + offsetState.value } }
    val stageCoverArt = rememberStageCoverArt(context, track?.trackUri, track?.coverArt)

    LaunchedEffect(track?.trackUri, attempt) {
        val t = track ?: return@LaunchedEffect
        loading = true
        loadedLyrics = null
        val r = repo.load(t.title, t.artist, t.durationMs, t.trackUri, t.folderUri)
        loadedLyrics = LoadedLyrics(t.trackUri, r.doc, r.tried)
        loading = false
    }

    val activity = context as? Activity
    var landscape by remember { mutableStateOf(false) }
    DisposableEffect(landscape) {
        val prev = activity?.requestedOrientation
        if (landscape) activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        onDispose {
            // 离开歌词页/旋转开关关闭时恢复竖屏（仅在页面被销毁时别乱改，由下面 reset 处理）
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            if (activity != null) activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
    LaunchedEffect(landscape) {
        activity?.requestedOrientation =
            if (landscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }

    // 悬浮 HUD（顶栏 + 底部条）的显隐：进入先显示，4 秒无触摸自动隐藏；点屏幕空白处切换。
    var hudVisible by remember { mutableStateOf(true) }
    var hudTick by remember { mutableLongStateOf(0L) } // 每次触摸 +1，重置自动隐藏计时

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        val lines = doc?.lines ?: emptyList()
        val curLineIndex = rememberCurrentLineIndex(lines, posProvider)

        // 舞台铺满整屏（含状态栏 / 底部导航栏区域）
        when {
            state.hasTrack && doc != null -> {
                LyricsStageHost(
                    effect = effect,
                    lines = lines,
                    curIndex = curLineIndex,
                    posProvider = posProvider,
                    onSeek = { idx ->
                        val l = lines.getOrNull(idx) ?: return@LyricsStageHost
                        // 373：抵消校时偏移，保证点哪句跳哪句
                        controller.seekTo((l.beginMs - offsetState.value).coerceAtLeast(0L))
                    },
                    cover = stageCoverArt,
                    isWide = landscape,
                    playing = state.playing,
                    durationMs = state.durationMs,
                    trackTitle = track?.title.orEmpty(),
                    trackArtist = track?.artist.orEmpty(),
                    modifier = Modifier.fillMaxSize(),
                    candyPrefsStore = candyPrefsStore,
                )
            }
            loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CenterMessage("载入歌词…") }
            !state.hasTrack -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CenterMessage("还没有在播放的歌曲") }
            else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { NoLyricPane(tried, onRetry = { attempt++ }) }
        }

        // 点屏幕空白处：HUD 可见 → 立即隐藏；HUD 隐藏 → 呼出。
        // 用 Initial pass 只「观察」不消费 → 不抢舞台的歌词 seek、也不抢 HUD 按钮的 clickable。
        if (!showEffectPanel && !showOffsetPanel && !showCandySettings) {
            Box(
                Modifier.fillMaxSize().pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        val up = waitForUpOrCancellation(pass = PointerEventPass.Initial)
                        if (up != null && abs(up.position.x - down.position.x) < 24f && abs(up.position.y - down.position.y) < 24f) {
                            if (hudVisible) hudVisible = false else {
                                hudVisible = true
                                hudTick += 1
                            }
                        }
                    }
                },
            )
        }

        // 4 秒无触摸自动隐藏
        LaunchedEffect(hudVisible, hudTick) {
            if (hudVisible && !showEffectPanel && !showOffsetPanel) {
                kotlinx.coroutines.delay(4000)
                hudVisible = false
            }
        }

        AnimatedVisibility(
            visible = hudVisible,
            enter = fadeIn() + slideInVertically { -it / 6 },
            exit = fadeOut() + slideOutVertically { -it / 6 },
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Column(Modifier.fillMaxWidth().statusBarsPadding()) {
                LyricsTopBar(
                    title = track?.title ?: "未在播放",
                    artist = track?.artist.orEmpty(),
                    effect = effect,
                    onBack = onBack,
                    onOpenEffects = { showEffectPanel = true },
                    onToggleRotate = { landscape = !landscape },
                    onOpenOffset = { showOffsetPanel = true },
                )
            }
        }

        AnimatedVisibility(
            visible = hudVisible,
            enter = fadeIn() + slideInVertically { it / 6 },
            exit = fadeOut() + slideOutVertically { it / 6 },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
                LyricsBottomBar(
                    state = state,
                    posMs = posMs,
                    onPrev = { hudTick += 1; controller.prev(context) },
                    onToggle = { hudTick += 1; controller.toggle(context) },
                    onNext = { hudTick += 1; controller.next(context) },
                    onSeek = { hudTick += 1; controller.seekTo(it) },
                    onOpenQuickSettings = {
                        hudTick += 1
                        if (effect == LyricEffect.CANDY) showCandySettings = true
                        else showEffectPanel = true
                    },
                )
            }
        }

        if (showEffectPanel) {
            LyricEffectPanel(
                current = effect,
                onPick = { e ->
                    scope.launch { store.setLyricEffect(e.key) }
                    showEffectPanel = false
                    hudTick += 1
                },
                onOpenCandySettings = if (effect == LyricEffect.CANDY) {
                    { showEffectPanel = false; showCandySettings = true; hudTick += 1 }
                } else null,
                onDismiss = { showEffectPanel = false; hudTick += 1 },
            )
        }

        // 374：糖果飞行便捷设置（所有特效下均可从底部“便捷设置”打开）
        if (showCandySettings) {
            CandySettingsPanel(
                store = candyPrefsStore,
                onDismiss = { showCandySettings = false; hudTick += 1 },
            )
        }

        // 373：歌词时间校准面板
        if (showOffsetPanel) {
            LyricOffsetPanel(
                offsetMs = lyricOffset,
                onSet = { v ->
                    scope.launch { store.setLyricOffsetMs(v) }
                    hudTick += 1
                },
                onDismiss = { showOffsetPanel = false; hudTick += 1 },
            )
        }
    }
}

/**
 * 370/372/375 舞台调度：按 effect 把当前 doc 交给 18 个独立舞台之一。
 * 18 个舞台签名统一（lines/curIndex/posProvider/onSeek/cover/isWide/...）。
 */
@Composable
private fun LyricsStageHost(
    effect: LyricEffect,
    lines: List<LyricLine>,
    curIndex: Int,
    posProvider: () -> Long,
    onSeek: (Int) -> Unit,
    cover: StageCoverArt,
    isWide: Boolean,
    playing: Boolean,
    durationMs: Long,
    trackTitle: String,
    trackArtist: String,
    modifier: Modifier = Modifier,
    candyPrefsStore: CandyPrefsStore,
) {
    Box(modifier.fillMaxSize()) {
        when (effect) {
            LyricEffect.STAR_DUST_GALAXY -> StarDustGalaxyStage(
                lines, curIndex, posProvider, onSeek, cover, isWide, Modifier.fillMaxSize(),
                playing, durationMs, trackTitle, trackArtist,
            )
            LyricEffect.VOLUMETRIC_HALO -> VolumetricHaloStage(
                lines, curIndex, posProvider, onSeek, cover, isWide, Modifier.fillMaxSize(),
                playing, durationMs, trackTitle, trackArtist,
            )
            LyricEffect.SAND_GLITTER -> SandGlitterStage(
                lines, curIndex, posProvider, onSeek, cover, isWide, Modifier.fillMaxSize(),
                playing, durationMs, trackTitle, trackArtist,
            )
            LyricEffect.MOON_STAIRWAY -> MoonStairwayStage(
                lines, curIndex, posProvider, onSeek, cover, isWide, Modifier.fillMaxSize(),
                playing, durationMs, trackTitle, trackArtist,
            )
            LyricEffect.CRT_SIGNAL -> CrtSignalStage(
                lines, curIndex, posProvider, onSeek, cover, isWide, Modifier.fillMaxSize(),
                playing, durationMs, trackTitle, trackArtist,
            )
            LyricEffect.NEON_FRACTAL -> CyberFractalStage(
                lines, curIndex, posProvider, onSeek, cover, isWide, Modifier.fillMaxSize(),
                playing, durationMs, trackTitle, trackArtist,
            )
            LyricEffect.FROSTED_SCROLL -> DefaultFrostedStage(
                lines, curIndex, posProvider, onSeek, cover, isWide, Modifier.fillMaxSize(),
                playing, durationMs, trackTitle, trackArtist,
            )
            LyricEffect.AM_STYLE -> AmPortStage(
                lines, curIndex, posProvider, onSeek, cover, isWide, Modifier.fillMaxSize(),
                playing, durationMs, trackTitle, trackArtist,
            )
            LyricEffect.VINYL -> VinylPortStage(
                lines, curIndex, posProvider, onSeek, cover, isWide, Modifier.fillMaxSize(),
                playing, durationMs, trackTitle, trackArtist,
            )
            LyricEffect.SCATTERED -> ZhiyeStage(
                lines, curIndex, posProvider, onSeek, cover, isWide, Modifier.fillMaxSize(),
                playing, durationMs, trackTitle, trackArtist,
            )
            LyricEffect.DEPTH_OVERLAY -> OverlapPortStage(
                lines, curIndex, posProvider, onSeek, cover, isWide, Modifier.fillMaxSize(),
                playing, durationMs, trackTitle, trackArtist,
            )
            LyricEffect.ROOM_3D -> RoomPortStage(
                lines, curIndex, posProvider, onSeek, cover, isWide, Modifier.fillMaxSize(),
                playing, durationMs, trackTitle, trackArtist,
            )
            LyricEffect.FLASH_SHARDS -> WenflashPortStage(
                lines, curIndex, posProvider, onSeek, cover, isWide, Modifier.fillMaxSize(),
                playing, durationMs, trackTitle, trackArtist,
            )
            LyricEffect.INK_TEXT -> TextPortStage(
                lines, curIndex, posProvider, onSeek, cover, isWide, Modifier.fillMaxSize(),
                playing, durationMs, trackTitle, trackArtist,
            )
            LyricEffect.FLOW -> FlowPortStage(
                lines, curIndex, posProvider, onSeek, cover, isWide, Modifier.fillMaxSize(),
                playing, durationMs, trackTitle, trackArtist,
            )
            LyricEffect.CANDY -> CandyStage(
                lines, curIndex, posProvider, onSeek, cover, isWide, Modifier.fillMaxSize(),
                playing, durationMs, trackTitle, trackArtist,
                prefsStore = candyPrefsStore,
            )
            LyricEffect.PIXEL_JOURNEY -> PixelPortStage(
                lines, curIndex, posProvider, onSeek, cover, isWide, Modifier.fillMaxSize(),
                playing, durationMs, trackTitle, trackArtist,
            )
            LyricEffect.LIUGUANG -> LiuguangPortStage(
                lines, curIndex, posProvider, onSeek, cover, isWide, Modifier.fillMaxSize(),
                playing, durationMs, trackTitle, trackArtist,
                style = "classic", styleLabel = "流光",
            )
            LyricEffect.FOLIA_FUME -> LiuguangPortStage(
                lines, curIndex, posProvider, onSeek, cover, isWide, Modifier.fillMaxSize(),
                playing, durationMs, trackTitle, trackArtist,
                style = "fume", styleLabel = "浮名",
            )
            LyricEffect.FOLIA_CADENZA -> LiuguangPortStage(
                lines, curIndex, posProvider, onSeek, cover, isWide, Modifier.fillMaxSize(),
                playing, durationMs, trackTitle, trackArtist,
                style = "cadenza", styleLabel = "心象",
            )
            LyricEffect.FOLIA_CAPPELLA -> LiuguangPortStage(
                lines, curIndex, posProvider, onSeek, cover, isWide, Modifier.fillMaxSize(),
                playing, durationMs, trackTitle, trackArtist,
                style = "cappella", styleLabel = "群唱",
            )
            LyricEffect.FOLIA_PARTITA -> LiuguangPortStage(
                lines, curIndex, posProvider, onSeek, cover, isWide, Modifier.fillMaxSize(),
                playing, durationMs, trackTitle, trackArtist,
                style = "partita", styleLabel = "云阶",
            )
        }
    }
}

@Composable
private fun CenterMessage(text: String) {
    Box(Modifier.fillMaxWidth().padding(vertical = 120.dp), contentAlignment = Alignment.Center) {
        Text(text, color = Color.White.copy(alpha = 0.7f), fontSize = 15.sp)
    }
}

@Composable
private fun NoLyricPane(tried: List<String>, onRetry: () -> Unit) {
    Box(Modifier.fillMaxWidth().padding(vertical = 120.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("这首歌没有歌词", color = Color.White.copy(alpha = 0.75f), fontSize = 15.sp)
            if (tried.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "已尝试：${tried.joinToString(" → ")}",
                    color = Color.White.copy(alpha = 0.45f), fontSize = 11.sp,
                )
            }
            Spacer(Modifier.height(12.dp))
            Text(
                "重试", color = Color.White, fontSize = 14.sp,
                modifier = Modifier.clickable(onClick = onRetry).padding(8.dp),
            )
        }
    }
}

@Composable
private fun LyricsTopBar(
    title: String,
    artist: String,
    effect: LyricEffect,
    onBack: () -> Unit,
    onOpenEffects: () -> Unit,
    onToggleRotate: () -> Unit,
    onOpenOffset: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(44.dp).clickable(onClick = onBack),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回", tint = Color.White, modifier = Modifier.size(22.dp))
        }
        Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
            Text(title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (artist.isNotBlank()) {
                Text(artist, color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Box(
            Modifier.size(44.dp).clickable(onClick = onOpenEffects),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.Palette, "特效 ${effect.label}", tint = Color.White, modifier = Modifier.size(20.dp))
        }
        // 373：歌词校时入口
        Box(
            Modifier.size(44.dp).clickable(onClick = onOpenOffset)
                .semantics { contentDescription = "歌词校时" },
            contentAlignment = Alignment.Center,
        ) {
            Text("校时", color = Color.White, fontSize = 12.sp)
        }
        Box(
            Modifier.size(44.dp).clickable(onClick = onToggleRotate),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.ScreenRotation, "横屏", tint = Color.White, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun LyricsBottomBar(
    state: MusicController.PlaybackState,
    posMs: Long,
    onPrev: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Long) -> Unit,
    onOpenQuickSettings: () -> Unit,
) {
    val dur = state.durationMs.coerceAtLeast(1L)
    val frac = (posMs.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
    val density = LocalDensity.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
        // 进度条：按住拖动 seek
        BoxWithConstraints(Modifier.fillMaxWidth().height(22.dp)) {
            val wPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
            Box(
                Modifier.fillMaxSize().pointerInput(dur) {
                    detectTapGestures(
                        onTap = { off -> onSeek((off.x / wPx * dur).toLong().coerceIn(0L, dur)) },
                        onPress = { start ->
                            onSeek((start.x / wPx * dur).toLong().coerceIn(0L, dur))
                        },
                    )
                },
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.fillMaxWidth().height(4.dp)) {
                    drawRoundRect(color = Color.White.copy(alpha = 0.2f), cornerRadius = CornerRadius(2f, 2f))
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.85f),
                        size = Size(size.width * frac, size.height),
                        cornerRadius = CornerRadius(2f, 2f),
                    )
                    drawCircle(
                        color = Color.White,
                        radius = 6.dp.toPx(),
                        center = Offset(size.width * frac, size.height / 2f),
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(fmtLyricTime(posMs), color = Color.White.copy(alpha = 0.55f), fontSize = 10.sp)
            Text(fmtLyricTime(state.durationMs), color = Color.White.copy(alpha = 0.55f), fontSize = 10.sp)
        }
        Spacer(Modifier.height(6.dp))
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Row(horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(48.dp).clickable(onClick = onPrev), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.SkipPrevious, "上一首", tint = Color.White, modifier = Modifier.size(28.dp))
                }
                Spacer(Modifier.width(24.dp))
                Box(Modifier.size(56.dp).clickable(onClick = onToggle), contentAlignment = Alignment.Center) {
                    Icon(
                        if (state.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        if (state.playing) "暂停" else "播放",
                        tint = Color.White, modifier = Modifier.size(40.dp),
                    )
                }
                Spacer(Modifier.width(24.dp))
                Box(Modifier.size(48.dp).clickable(onClick = onNext), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.SkipNext, "下一首", tint = Color.White, modifier = Modifier.size(28.dp))
                }
            }
            // 374：便捷设置按钮（对齐 B站「播放条下方最右侧便捷设置」）
            Box(
                Modifier.align(Alignment.CenterEnd).size(44.dp).clickable(onClick = onOpenQuickSettings),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.Tune, "便捷设置", tint = Color.White.copy(alpha = 0.85f), modifier = Modifier.size(22.dp))
            }
        }
    }
}

private fun fmtLyricTime(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(s / 60, s % 60)
}

// ============================ 特效面板 ============================

@Composable
private fun LyricEffectPanel(
    current: LyricEffect,
    onPick: (LyricEffect) -> Unit,
    onOpenCandySettings: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f))
            .clickable(onClick = onDismiss),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(12.dp)
                .background(Color(0xFF1C1C21), RoundedCornerShape(20.dp))
                .clickable(enabled = false) {}
                .padding(14.dp),
        ) {
            Text("歌词特效（${LyricEffect.entries.size} 种）", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            if (onOpenCandySettings != null) {
                Spacer(Modifier.height(8.dp))
                Box(
                    Modifier.fillMaxWidth().background(Color(0xFF62D6A8).copy(alpha = 0.2f), RoundedCornerShape(10.dp))
                        .clickable(onClick = onOpenCandySettings).padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    Text("糖果飞行 · 专属设置 ›", color = Color(0xFF9BF2CC), fontSize = 13.sp)
                }
            }
            Spacer(Modifier.height(10.dp))
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = LocalConfiguration.current.screenHeightDp.dp * 0.78f)
                    .verticalScroll(rememberScrollState()),
            ) {
                for (row in LyricEffect.entries.chunked(2)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (e in row) {
                            val selected = e == current
                            Box(
                                Modifier.weight(1f)
                                    .background(
                                        if (selected) Color(0xFF3482FF) else Color.White.copy(alpha = 0.08f),
                                        RoundedCornerShape(12.dp),
                                    )
                                    .clickable { onPick(e) }
                                    .padding(horizontal = 10.dp, vertical = 10.dp),
                            ) {
                                Column {
                                    Text(
                                        e.label,
                                        color = Color.White,
                                        fontSize = 13.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                    )
                                    Text(e.desc, color = Color.White.copy(alpha = 0.55f), fontSize = 10.sp)
                                }
                            }
                        }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
    }
}

// ============================ 373 歌词时间校准面板 ============================

/** 373：展示当前校时偏移（正=歌词晚点出，负=提前），±0.1s / ±0.5s 步进 + 归零。 */
@Composable
private fun LyricOffsetPanel(
    offsetMs: Long,
    onSet: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val secs = offsetMs / 1000f
    val sign = when {
        offsetMs > 0 -> "+"
        offsetMs < 0 -> "-"
        else -> ""
    }
    val absSecs = kotlin.math.abs(secs)
    val stateText = when {
        offsetMs == 0L -> "当前：0.0 秒（未偏移）"
        offsetMs > 0 -> "当前：${sign}${"%.1f".format(absSecs)} 秒（歌词整体延后）"
        else -> "当前：${sign}${"%.1f".format(absSecs)} 秒（歌词整体提前）"
    }
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f))
            .clickable(onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .fillMaxWidth(0.86f)
                .background(Color(0xFF1C1C21), RoundedCornerShape(20.dp))
                .clickable(enabled = false) {}
                .padding(18.dp),
        ) {
            Text("歌词时间校准", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(10.dp))
            Text(stateText, color = Color.White, fontSize = 14.sp)
            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OffsetStepButton("-0.5秒") { onSet((offsetMs - 500L).coerceIn(-10000L, 10000L)) }
                OffsetStepButton("-0.1秒") { onSet((offsetMs - 100L).coerceIn(-10000L, 10000L)) }
                OffsetStepButton("归零") { onSet(0L) }
                OffsetStepButton("+0.1秒") { onSet((offsetMs + 100L).coerceIn(-10000L, 10000L)) }
                OffsetStepButton("+0.5秒") { onSet((offsetMs + 500L).coerceIn(-10000L, 10000L)) }
            }
            Spacer(Modifier.height(12.dp))
            Text(
                "正数=歌词晚点出/晚点亮；负数=歌词早点亮；换歌后依然保留，归零恢复",
                color = Color.White.copy(alpha = 0.55f), fontSize = 10.sp,
            )
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.OffsetStepButton(label: String, onClick: () -> Unit) {
    Box(
        Modifier.weight(1f)
            .background(Color.White.copy(alpha = 0.08f), RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Color.White, fontSize = 11.sp)
    }
}
