package com.yg.comic.music.lyrics

import android.app.Activity
import android.content.pm.ActivityInfo
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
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
 *  - 顶部：返回 / 歌名-歌手 / 特效选择（11 种，可切换、持久化）/ 横屏切换
 *  - 中部：逐词卡拉OK 歌词 + 特效（LyricEffect）
 *  - 底部：进度条（可拖动 seek）+ 上一首 / 播放暂停 / 下一首
 *  - 背景：封面 64×64 离线模糊 + 流光
 *  - 歌词源：LyricRepository 回退链（local → AMLL → 网易 → 酷狗）
 *
 * 歌词首行前 800ms 不显示（避免空白期闪烁），用 indexAt + leadIn 裁剪。
 */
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
    var doc by remember { mutableStateOf<LyricDocument?>(null) }
    var loading by remember { mutableStateOf(false) }
    var tried by remember { mutableStateOf<List<String>>(emptyList()) }
    var attempt by remember { mutableIntStateOf(0) }
    var cover by remember { mutableStateOf<ImageBitmap?>(null) }

    val effectKey by store.lyricEffect.collectAsStateWithLifecycle(initialValue = "classic")
    val effect = LyricEffect.byKey(effectKey)
    var showEffectPanel by remember { mutableStateOf(false) }

    val clock = rememberLyricClock(controller)
    val posMs = clock.positionMs

    LaunchedEffect(track?.trackUri, attempt) {
        val t = track ?: return@LaunchedEffect
        loading = true
        doc = null
        tried = emptyList()
        val r = repo.load(t.title, t.artist, t.durationMs, t.trackUri, t.folderUri)
        doc = r.doc
        tried = r.tried
        loading = false
        cover = repo.loadCoverThumb(t.trackUri)?.asImageBitmap()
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

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        LyricsBackdrop(cover = cover, effect = effect, posMs = posMs)

        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            LyricsTopBar(
                title = track?.title ?: "未在播放",
                artist = track?.artist.orEmpty(),
                effect = effect,
                onBack = onBack,
                onOpenEffects = { showEffectPanel = true },
                onToggleRotate = { landscape = !landscape },
            )

            when {
                state.hasTrack && doc != null -> {
                    LyricBody(
                        doc = doc!!,
                        posMs = posMs,
                        effect = effect,
                        modifier = Modifier.weight(1f),
                    )
                }
                loading -> Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { CenterMessage("载入歌词…") }
                !state.hasTrack -> Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { CenterMessage("还没有在播放的歌曲") }
                else -> Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { NoLyricPane(tried, onRetry = { attempt++ }) }
            }

            LyricsBottomBar(
                state = state,
                posMs = posMs,
                onPrev = { controller.prev(context) },
                onToggle = { controller.toggle(context) },
                onNext = { controller.next(context) },
                onSeek = { controller.seekTo(it) },
            )
        }

        if (showEffectPanel) {
            LyricEffectPanel(
                current = effect,
                onPick = { e ->
                    scope.launch { store.setLyricEffect(e.key) }
                    showEffectPanel = false
                },
                onDismiss = { showEffectPanel = false },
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
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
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
    }
}

private fun fmtLyricTime(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(s / 60, s % 60)
}

// ============================ 背景 ============================

@Composable
private fun LyricsBackdrop(cover: ImageBitmap?, effect: LyricEffect, posMs: Long) {
    Canvas(Modifier.fillMaxSize()) {
        drawRect(Color(0xFF0B0B0F))
        if (cover != null) {
            val img = cover
            val scale = maxOf(size.width / img.width, size.height / img.height)
            val w = img.width * scale
            val h = img.height * scale
            drawImage(
                img,
                dstOffset = IntOffset(((size.width - w) / 2).toInt(), ((size.height - h) / 2).toInt()),
                dstSize = IntSize(w.toInt(), h.toInt()),
            )
        }
        drawRect(
            brush = Brush.verticalGradient(
                listOf(Color.Black.copy(alpha = 0.55f), Color.Black.copy(alpha = 0.35f), Color.Black.copy(alpha = 0.78f)),
            ),
        )
        // 流光：8 秒扫过一条斜向高光；BREATH 特效时按节拍相位整体呼吸
        if (effect == LyricEffect.BREATH) {
            val b = 0.5f + 0.5f * sin(LyricEffectMath.beatPhase(posMs, 1200L) * Math.PI.toFloat())
            drawRect(Color.White.copy(alpha = 0.04f + 0.05f * b))
        } else {
            val phase = LyricEffectMath.beatPhase(posMs, 8000L)
            val bandX = size.width * (phase * 1.6f - 0.3f)
            drawRect(
                brush = Brush.linearGradient(
                    listOf(Color.Transparent, Color.White.copy(alpha = 0.06f), Color.Transparent),
                    start = Offset(bandX - size.width * 0.3f, 0f),
                    end = Offset(bandX + size.width * 0.3f, size.height),
                ),
            )
        }
    }
}

// ============================ 歌词主体 ============================

@Composable
private fun LyricBody(
    doc: LyricDocument,
    posMs: Long,
    effect: LyricEffect,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val rawIndex = doc.indexAt(posMs)
    val curIndex = rawIndex.coerceIn(0, (doc.lines.size - 1).coerceAtLeast(0))
    LaunchedEffect(curIndex) {
        if (doc.lines.isNotEmpty()) {
            val target = (curIndex - 2).coerceAtLeast(0)
            listState.animateScrollToItem(target)
        }
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        items(doc.lines.size) { i ->
            LyricLineItem(
                line = doc.lines[i],
                isCurrent = i == curIndex && rawIndex >= 0,
                posMs = posMs,
                effect = effect,
                weight = LyricEffectMath.distanceWeight(i, curIndex),
            )
        }
    }
}

@Composable
private fun LyricLineItem(
    line: LyricLine,
    isCurrent: Boolean,
    posMs: Long,
    effect: LyricEffect,
    weight: Float,
) {
    val progress = if (isCurrent) LyricEffectMath.lineProgress(line, posMs) else 0f
    val enter = if (isCurrent) LyricEffectMath.enterProgress(line, posMs) else 1f
    val beatPhase = LyricEffectMath.beatPhase(posMs)

    val sung = Color.White
    val unsung = Color.White.copy(alpha = 0.35f)

    // ---- 行级几何 ----
    val scale = when (effect) {
        LyricEffect.SCALE -> if (isCurrent) 1.0f else 0.74f
        LyricEffect.POP -> if (isCurrent) 1f + 0.05f * sin(beatPhase * Math.PI.toFloat()) else 0.95f
        else -> 1f
    }
    val alpha = when (effect) {
        LyricEffect.BLUR_FADE -> if (isCurrent) 1f else (weight * 0.45f).coerceAtMost(0.45f)
        else -> if (isCurrent) 1f else 0.38f
    }
    val translateY = when (effect) {
        LyricEffect.SLIDE_UP -> if (isCurrent) (1f - enter) * 28f else 0f
        LyricEffect.WAVE -> if (isCurrent) sin(beatPhase * 2f * Math.PI.toFloat()) * 3f else 0f
        else -> 0f
    }

    // ---- 文字样式 ----
    val baseStyle = TextStyle(
        fontSize = if (isCurrent) 22.sp else 17.sp,
        lineHeight = if (isCurrent) 30.sp else 24.sp,
        fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
        textAlign = TextAlign.Center,
    )

    val annotated = remember(line, posMs, isCurrent, effect) {
        buildLyricAnnotated(line, progress, isCurrent, sung, unsung, effect, posMs)
    }

    val modifier = Modifier
        .fillMaxWidth()
        .padding(vertical = if (isCurrent) 10.dp else 6.dp)
        .graphicsLayer {
            this.alpha = alpha
            this.scaleX = scale
            this.scaleY = scale
            this.translationY = translateY
        }

    Box(modifier, contentAlignment = Alignment.Center) {
        // 霓虹 / 发光特效：在文字层之下画一层辉光描边
        if (isCurrent && (effect == LyricEffect.NEON || effect == LyricEffect.KARAOKE_GLOW)) {
            Box(Modifier.padding(horizontal = 24.dp).widthIn(max = 560.dp)) {
                GlowText(
                    text = annotated,
                    style = baseStyle,
                    color = if (effect == LyricEffect.NEON) Color(0xFF7CE7FF) else Color(0xFFFFD166),
                    modifier = Modifier.align(Alignment.Center),
                )
            }
        }
        Text(
            text = annotated,
            style = baseStyle,
            color = Color.White,
            modifier = Modifier.padding(horizontal = 24.dp).widthIn(max = 560.dp),
        )
    }
}

/** 用 drawBehind nativeCanvas 画发光描边文字（叠在真 Text 之下）。 */
@Composable
private fun GlowText(text: AnnotatedString, style: TextStyle, color: Color, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val layout = remember(text, style) { measurer.measure(text, style) }
    val layer = remember { android.graphics.Paint() }
    val wPx = with(density) { layout.size.width.toFloat() }
    val hPx = with(density) { layout.size.height.toFloat() }
    Box(
        modifier = modifier
            .width(with(density) { layout.size.width.toDp() })
            .height(with(density) { layout.size.height.toDp() }),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            layer.color = android.graphics.Color.TRANSPARENT
            layer.style = android.graphics.Paint.Style.STROKE
            layer.strokeWidth = with(density) { 1.5.dp.toPx() }
            layer.setShadowLayer(with(density) { 8.dp.toPx() }, 0f, 0f, color.toArgbCompat())
            layer.textSize = with(density) { style.fontSize.toPx() }
            drawContext.canvas.nativeCanvas.drawText(text.text, 0f, hPx * 0.8f, layer)
        }
    }
}

private fun Color.toArgbCompat(): Int = android.graphics.Color.argb(
    (alpha * 255).toInt().coerceIn(0, 255),
    (red * 255).toInt().coerceIn(0, 255),
    (green * 255).toInt().coerceIn(0, 255),
    (blue * 255).toInt().coerceIn(0, 255),
)

/** 生成逐词/逐字着色的 AnnotatedString。 */
private fun buildLyricAnnotated(
    line: LyricLine,
    progress: Float,
    isCurrent: Boolean,
    sung: Color,
    unsung: Color,
    effect: LyricEffect,
    posMs: Long,
): AnnotatedString {
    val sb = AnnotatedString.Builder()
    if (line.words.isNotEmpty() && isCurrent) {
        if (effect == LyricEffect.TYPEWRITER) {
            // 打字机：未唱字符透明，唱过的直接全白（不渐变）
            for (w in line.words) {
                val wp = LyricEffectMath.wordProgress(w, posMs)
                val c = if (wp > 0f) sung else Color.Transparent
                sb.append(w.text)
                sb.addStyle(SpanStyle(color = c), sb.length - w.text.length, sb.length)
            }
        } else {
            for (w in line.words) {
                val wp = LyricEffectMath.wordProgress(w, posMs)
                val c = lerpColor(unsung, sung, wp)
                sb.append(w.text)
                sb.addStyle(SpanStyle(color = c), sb.length - w.text.length, sb.length)
            }
        }
    } else if (line.words.isNotEmpty()) {
        // 非当前行：拼回整行文本。BLUR_FADE 用较淡的灰；其余按普通灰
        for (w in line.words) sb.append(w.text)
        val c = if (effect == LyricEffect.BLUR_FADE) Color.White.copy(alpha = 0.22f) else unsung
        sb.addStyle(SpanStyle(color = c), 0, sb.length)
    } else {
        sb.append(line.text)
        if (isCurrent) {
            if (effect == LyricEffect.TYPEWRITER) {
                // 行级打字机：按 lineProgress 切出前缀可见
                val n = (line.text.length * progress).toInt().coerceIn(0, line.text.length)
                sb.addStyle(SpanStyle(color = Color.Transparent), 0, sb.length)
                sb.addStyle(SpanStyle(color = sung), 0, n)
            } else {
                sb.addStyle(SpanStyle(color = sung), 0, sb.length)
            }
        } else {
            sb.addStyle(SpanStyle(color = unsung), 0, sb.length)
        }
    }
    return sb.toAnnotatedString()
}

private fun lerpColor(a: Color, b: Color, t: Float): Color {
    val tt = t.coerceIn(0f, 1f)
    return Color(
        red = a.red + (b.red - a.red) * tt,
        green = a.green + (b.green - a.green) * tt,
        blue = a.blue + (b.blue - a.blue) * tt,
        alpha = a.alpha + (b.alpha - a.alpha) * tt,
    )
}

// ============================ 特效面板 ============================

@Composable
private fun LyricEffectPanel(
    current: LyricEffect,
    onPick: (LyricEffect) -> Unit,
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
            Text("歌词特效（11 种）", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(10.dp))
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
