package com.yg.comic.music.lyrics

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.TextButton
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 1. 磨砂滚动（FROSTED_SCROLL）：毛玻璃模糊封面光晕背景 + LazyColumn 滚动歌词流（带 key）+
 * drawWithCache 双遍裁切扫光 + 当前句放大 + 非当前句分档透明度；手动拖动停手 3.5s 回弹。
 */
@Composable
fun FrostedScrollStage(
    lines: List<LyricLine>,
    curIndex: Int,
    posProvider: () -> Long,
    onSeek: (Int) -> Unit,
    cover: StageCoverArt,
    isWide: Boolean,
    modifier: Modifier = Modifier,
    playing: Boolean = true,
    durationMs: Long = 0L,
    trackTitle: String = "",
    trackArtist: String = "",
) {
    Box(modifier = modifier.fillMaxSize()) {
        StageBackdrop(cover = cover, posProvider = posProvider, scrimTopAlpha = 0.40f, scrimBottomAlpha = 0.80f)
        val listState = rememberLazyListState()
        var manualUntilMs by remember { mutableLongStateOf(0L) }
        var userBrowsing by remember { mutableStateOf(false) }
        var firstPositioned by remember(lines) { mutableStateOf(false) }
        val latestCurIndex by rememberUpdatedState(curIndex)

        LaunchedEffect(curIndex, manualUntilMs, lines.size) {
            if (lines.isEmpty()) return@LaunchedEffect
            var waitMs = manualUntilMs - System.currentTimeMillis()
            if (waitMs > 0L) {
                userBrowsing = true
                while (waitMs > 0L) {
                    delay(waitMs)
                    waitMs = manualUntilMs - System.currentTimeMillis()
                }
            }
            userBrowsing = false
            val target = latestCurIndex.coerceIn(0, lines.lastIndex)
            val anchorIndex = (target - if (isWide) 1 else 2).coerceAtLeast(0)
            if (!firstPositioned) {
                listState.scrollToItem(anchorIndex, 0)
                firstPositioned = true
            } else {
                listState.animateScrollToItem(anchorIndex, 0)
            }
        }

        BoxWithConstraints(Modifier.fillMaxSize()) {
            val horizontalPadding = if (maxWidth > 700.dp) 96.dp else 24.dp
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            var ev = awaitPointerEvent(PointerEventPass.Initial)
                            while (ev.changes.any { it.pressed }) {
                                manualUntilMs = System.currentTimeMillis() + MANUAL_SCROLL_RESUME_MS
                                ev = awaitPointerEvent(PointerEventPass.Initial)
                            }
                            manualUntilMs = System.currentTimeMillis() + MANUAL_SCROLL_RESUME_MS
                        }
                    },
                contentPadding = PaddingValues(
                    start = horizontalPadding,
                    end = horizontalPadding,
                    top = if (isWide) 96.dp else 140.dp,
                    bottom = if (isWide) 120.dp else 200.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(if (isWide) 14.dp else 18.dp),
            ) {
                itemsIndexed(
                    items = lines,
                    key = { idx, _ -> "${lines[idx].beginMs}_$idx" },
                ) { index, line ->
                    val isCurrent = index == curIndex
                    val dist = abs(index - curIndex)
                    val lineAlpha = when (dist) {
                        0 -> 1f
                        1 -> 0.64f
                        2 -> 0.40f
                        3 -> 0.26f
                        else -> 0.16f
                    }
                    val effEnd = LyricStageMath.effectiveEndMs(lines, index)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .graphicsLayer {
                                val s = if (index == curIndex) 1.0f else (1f - dist * 0.035f).coerceAtLeast(0.86f)
                                scaleX = s
                                scaleY = s
                                this.alpha = lineAlpha
                            }
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { onSeek(index) }
                            .padding(vertical = 4.dp, horizontal = 6.dp),
                    ) {
                        if (isCurrent) {
                            SweepLyricText(
                                text = line.text,
                                style = stageLyricStyle(if (isWide) 31f else 27f, FontWeight.ExtraBold),
                                sweepProvider = {
                                    LyricStageMath.sweepOverallProgress(line, posProvider(), LyricStageMath.sweepEndMs(lines, index))
                                },
                                pixelFracProvider = { lay ->
                                    sweepPixelFraction(line, posProvider(), LyricStageMath.sweepEndMs(lines, index), lay, 0f)
                                },
                                unsungColor = Color.White.copy(alpha = 0.48f),
                                sungColors = listOf(Color.White, Color.White, cover.palette.accent),
                                textAlign = TextAlign.Start,
                                drawEdgeBar = true,
                            )
                        } else {
                            Text(
                                text = line.text,
                                color = Color.White.copy(alpha = 0.86f),
                                fontSize = if (isWide) 20.sp else 19.sp,
                                fontWeight = FontWeight.Medium,
                                lineHeight = 28.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            if (userBrowsing) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 104.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xCC2B2B38))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    TextButton(
                        text = "回到当前句",
                        onClick = { manualUntilMs = 0L },
                    )
                }
            }
        }
    }
}

/**
 * 2. AM 样式（AM_STYLE）：封面取色大卡分栏（横屏严格左封面右歌词，竖屏上封面大卡下大歌词），
 * 固定槽位歌词排版（槽位权重固定、Crossfade 换词不跳动），当前句大字点亮扫光、非当前句缩小退暗。
 */
@Composable
fun AmStyleStage(
    lines: List<LyricLine>,
    curIndex: Int,
    posProvider: () -> Long,
    onSeek: (Int) -> Unit,
    cover: StageCoverArt,
    isWide: Boolean,
    modifier: Modifier = Modifier,
    playing: Boolean = true,
    durationMs: Long = 0L,
    trackTitle: String = "",
    trackArtist: String = "",
) {
    Box(modifier = modifier.fillMaxSize()) {
        StageBackdrop(cover = cover, posProvider = posProvider, scrimTopAlpha = 0.54f, scrimBottomAlpha = 0.88f)
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .padding(top = if (isWide) 68.dp else 76.dp, bottom = 96.dp, start = 24.dp, end = 24.dp),
        ) {
            if (isWide) {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(32.dp),
                ) {
                    AmCoverPane(
                        cover = cover,
                        posProvider = posProvider,
                        playing = playing,
                        trackTitle = trackTitle,
                        trackArtist = trackArtist,
                        compact = false,
                        modifier = Modifier.weight(0.44f).fillMaxHeight(),
                    )
                    AmLyricSlots(
                        lines = lines,
                        curIndex = curIndex,
                        posProvider = posProvider,
                        onSeek = onSeek,
                        cover = cover,
                        isWide = true,
                        modifier = Modifier.weight(0.56f).fillMaxHeight(),
                    )
                }
            } else {
                val cardSize = min(maxWidth.value * 0.42f, 196f).dp
                Column(modifier = Modifier.fillMaxSize()) {
                    AmCoverHeaderCompact(
                        cover = cover,
                        cardSize = cardSize,
                        posProvider = posProvider,
                        playing = playing,
                        trackTitle = trackTitle,
                        trackArtist = trackArtist,
                    )
                    Spacer(Modifier.height(14.dp))
                    AmLyricSlots(
                        lines = lines,
                        curIndex = curIndex,
                        posProvider = posProvider,
                        onSeek = onSeek,
                        cover = cover,
                        isWide = false,
                        modifier = Modifier.fillMaxWidth().weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun AmCoverPane(
    cover: StageCoverArt,
    posProvider: () -> Long,
    playing: Boolean,
    trackTitle: String,
    trackArtist: String,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        val art = cover.crisp
        Box(
            modifier = Modifier
                .fillMaxWidth(0.82f)
                .aspectRatioSafe(1f)
                .widthIn(max = 340.dp)
                .clip(RoundedCornerShape(26.dp))
                .background(Brush.linearGradient(listOf(cover.palette.primary, cover.palette.secondary)))
                .padding(0.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (art != null) {
                Canvas(Modifier.fillMaxSize()) {
                    drawCoverCropped(art, androidx.compose.ui.geometry.Rect(0f, 0f, size.width, size.height))
                }
            } else {
                Text("♪", color = Color.White.copy(alpha = 0.85f), fontSize = 72.sp, fontWeight = FontWeight.Bold)
            }
        }
        Spacer(Modifier.height(18.dp))
        Text(
            text = trackTitle.ifBlank { "未在播放" },
            color = Color.White,
            fontSize = 21.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        if (trackArtist.isNotBlank()) {
            Text(
                text = trackArtist,
                color = Color.White.copy(alpha = 0.66f),
                fontSize = 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 3.dp),
            )
        }
        Spacer(Modifier.height(12.dp))
        AmEqualizerBars(posProvider = posProvider, playing = playing, accent = cover.palette.accent)
    }
}

@Composable
private fun AmCoverHeaderCompact(
    cover: StageCoverArt,
    cardSize: androidx.compose.ui.unit.Dp,
    posProvider: () -> Long,
    playing: Boolean,
    trackTitle: String,
    trackArtist: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        val art = cover.crisp
        Box(
            modifier = Modifier
                .size(cardSize)
                .clip(RoundedCornerShape(18.dp))
                .background(Brush.linearGradient(listOf(cover.palette.primary, cover.palette.secondary))),
            contentAlignment = Alignment.Center,
        ) {
            if (art != null) {
                Canvas(Modifier.fillMaxSize()) {
                    drawCoverCropped(art, androidx.compose.ui.geometry.Rect(0f, 0f, size.width, size.height))
                }
            } else {
                Text("♪", color = Color.White.copy(alpha = 0.85f), fontSize = 40.sp, fontWeight = FontWeight.Bold)
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = trackTitle.ifBlank { "未在播放" },
                color = Color.White,
                fontSize = 20.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (trackArtist.isNotBlank()) {
                Text(
                    text = trackArtist,
                    color = Color.White.copy(alpha = 0.7f),
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            Spacer(Modifier.height(10.dp))
            AmEqualizerBars(posProvider = posProvider, playing = playing, accent = cover.palette.accent)
        }
    }
}

@Composable
private fun AmEqualizerBars(posProvider: () -> Long, playing: Boolean, accent: Color) {
    Canvas(Modifier.width(120.dp).height(22.dp)) {
        val bars = 14
        val gap = size.width * 0.012f
        val bw = (size.width - gap * (bars - 1)) / bars
        val t = posProvider().toFloat() * 0.004f
        for (i in 0 until bars) {
            val wave = if (playing) {
                0.25f + 0.75f * abs(kotlin.math.sin(t + i * 0.9f) * kotlin.math.cos(t * 0.6f + i * 1.7f))
            } else 0.22f
            val bh = size.height * wave
            drawRoundRect(
                color = accent.copy(alpha = 0.85f),
                topLeft = Offset(i * (bw + gap), size.height - bh),
                size = Size(bw, bh),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(bw * 0.5f, bw * 0.5f),
            )
        }
    }
}

@Composable
private fun AmLyricSlots(
    lines: List<LyricLine>,
    curIndex: Int,
    posProvider: () -> Long,
    onSeek: (Int) -> Unit,
    cover: StageCoverArt,
    isWide: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.Center,
    ) {
        for (offset in -3..3) {
            val slotWeight = if (offset == 0) 2.25f else 1f
            val idx = curIndex + offset
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(slotWeight)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(enabled = idx in lines.indices) { onSeek(idx) }
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (idx in lines.indices) {
                    val line = lines[idx]
                    val effEnd = LyricStageMath.effectiveEndMs(lines, idx)
                    Crossfade(
                        targetState = line.text,
                        animationSpec = tween(durationMillis = 260),
                        label = "am_slot_$offset",
                    ) { shownText ->
                        if (offset == 0) {
                            SweepLyricText(
                                text = shownText,
                                style = stageLyricStyle(if (isWide) 27f else 23f, FontWeight.ExtraBold),
                                sweepProvider = {
                                    LyricStageMath.sweepOverallProgress(line, posProvider(), LyricStageMath.sweepEndMs(lines, idx))
                                },
                                pixelFracProvider = { lay ->
                                    sweepPixelFraction(line, posProvider(), LyricStageMath.sweepEndMs(lines, idx), lay, 0f)
                                },
                                unsungColor = Color.White.copy(alpha = 0.52f),
                                sungColors = listOf(Color.White, cover.palette.accent),
                                textAlign = TextAlign.Start,
                                drawEdgeBar = false,
                            )
                        } else {
                            Text(
                                text = shownText,
                                color = Color.White.copy(
                                    alpha = when (abs(offset)) {
                                        1 -> 0.62f
                                        2 -> 0.36f
                                        else -> 0.20f
                                    },
                                ),
                                fontSize = if (isWide) 17.sp else 15.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun Modifier.aspectRatioSafe(ratio: Float): Modifier =
    this.then(aspectRatio(ratio))
