package com.yg.comic.music.lyrics

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 370 舞台 7~11：文闪（FLASH_SHARDS）/ 纯字（INK_TEXT）/ 几何（GEOMETRIC）/
 * PV 文字短片（PV_SHORT）/ 像素旅途（PIXEL_JOURNEY）。
 *
 * 用户追加要求（满屏飞）：除 FROSTED_SCROLL 保留整齐滚动兜底外，其余 9 个舞台主视觉区里的
 * 文字块分布在整个屏幕的不同 X/Y 坐标，用 lineIndex / wordIndex 的确定性 hash 算坐标，
 * 绝不在每帧 draw 里无 seed 重摇 Random。所有运动都由 posProvider() 的 positionMs 相位驱动。
 */

// ============================================================ 7. 文闪（FLASH_SHARDS）

/**
 * 7. 文闪（FLASH_SHARDS）：把当前句拆成多个词块碎片，从屏幕四个边缘飞入错位砸下；
 * 整屏散布多组几何色块，每次换句（seed = 当前句 index）刷新一轮构图。
 * 换句瞬间 burst 强度最高，随后沉淀为静态拼贴。
 */
@Composable
fun FlashShardsStage(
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
    val line = lines.getOrNull(curIndex) ?: return
    val shards = remember(line) { LyricStageMath.splitLyricShards(line) }
    val accent = cover.palette.accent

    Box(modifier = modifier.fillMaxSize().background(Color(0xFF0C0D16))) {
        // 整屏几何色块 + 碎片底衬：全部 Canvas 一帧画完（无状态）
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val posMs = posProvider()
            val baseSeed = curIndex * 7919 + 17

            // 每次换句的 burst（0..1）：刚切入最亮
            val burst = LyricStageMath.shardBurstEnvelope(
                posMs, line.beginMs, 460L,
            )

            // 1) 满屏 8 组几何色块（四边飞入，seed 由句 index 决定）
            for (i in 0 until 8) {
                val h1 = LyricStageMath.hash01(baseSeed + i * 37)
                val h2 = LyricStageMath.hash01(baseSeed + i * 37 + 11)
                val h3 = LyricStageMath.hash01(baseSeed + i * 37 + 23)
                val dirX: Float = if (i % 2 == 0) -1f else 1f
                val dirY: Float = if (i % 4 < 2) -1f else 1f
                // 静止位置：满屏随机
                val sx = w * (0.08f + 0.84f * h1)
                val sy = h * (0.08f + 0.84f * h2)
                // 飞入：从屏幕外的方向，按 burst 和位移缓动推入
                val push = (1f - burst).coerceIn(0f, 1f)
                val cx = sx + dirX * w * 0.9f * push
                val cy = sy + dirY * h * 0.9f * push
                val bw = w * (0.18f + 0.28f * h3) * (0.72f + 0.5f * burst)
                val bh = h * (0.06f + 0.18f * h2) * (0.72f + 0.5f * burst)
                val col = when (i % 4) {
                    0 -> cover.palette.primary
                    1 -> cover.palette.secondary
                    2 -> accent
                    else -> cover.palette.glow
                }
                val a = 0.22f + 0.42f * burst
                rotate(degrees = (h3 * 2f - 1f) * 18f, pivot = Offset(cx, cy)) {
                    drawRoundRect(
                        color = col.copy(alpha = a),
                        topLeft = Offset(cx - bw / 2f, cy - bh / 2f),
                        size = Size(bw, bh),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(8f, 8f),
                    )
                }
            }

            // 2) 中央爆发白闪：换句瞬间一条横向扫光
            if (burst > 0.01f) {
                drawRect(Color.White.copy(alpha = 0.10f + 0.20f * burst))
            }

            // 3) 碎片位置提示：按 shard.wordStart 的 hash 在屏幕随机落点铺 3 组微方块
            for (i in 0 until 18) {
                val vx = w * LyricStageMath.hash01(baseSeed + 500 + i * 13)
                val vy = h * LyricStageMath.hash01(baseSeed + 500 + i * 13 + 7)
                val s = 3.dp.toPx() * (0.6f + LyricStageMath.hash01(i * 7 + 3))
                drawRect(
                    color = accent.copy(alpha = 0.18f + 0.35f * burst),
                    topLeft = Offset(vx, vy),
                    size = Size(s, s),
                )
            }

            // 4) 四边闪烁的角标短线
            val edgeLen = min(w, h) * 0.12f
            for (edge in 0 until 4) {
                val ex = if (edge % 2 == 0) -w * 0.3f else w * 0.3f
                val ey = if (edge < 2) -h * 0.3f else h * 0.3f
                drawLine(
                    color = Color.White.copy(alpha = 0.10f + 0.20f * burst),
                    start = Offset(w * 0.5f + ex, h * 0.5f + ey - edgeLen),
                    end = Offset(w * 0.5f + ex, h * 0.5f + ey + edgeLen),
                    strokeWidth = 2.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }
        }

        // 4) 词块碎片 + 当前句（屏幕满铺）
        BoxWithConstraints(Modifier.fillMaxSize().padding(
            top = if (isWide) 64.dp else 84.dp,
            bottom = if (isWide) 96.dp else 112.dp,
        )) {
            val cw = constraints.maxWidth.toFloat()
            val ch = constraints.maxHeight.toFloat()
            val posMs = posProvider()
            val burst = LyricStageMath.shardBurstEnvelope(posMs, line.beginMs, 460L)
            val accA = LyricStageMath.shardAccentAlpha(posMs, line.beginMs, 700L)
            val seedBase = curIndex * 131 + 7

            // 碎片铺开：shard 位置全屏确定
            shards.forEachIndexed { i, shard ->
                val h1 = LyricStageMath.hash01(seedBase * 29 + i * 53 + shard.wordStart * 3)
                val h2 = LyricStageMath.hash01(seedBase * 61 + i * 19 + shard.wordStart * 7)
                val h3 = LyricStageMath.hash01(seedBase * 11 + i * 41)
                val dirX = if (i % 2 == 0) -1f else 1f
                val dirY = if (i % 3 == 0) -1f else 1f

                // 满屏落点（用约束宽高做归一化），避开中心一点
                val baseX = cw * (0.06f + 0.80f * h1)
                val baseY = ch * (0.06f + 0.82f * h2)

                val isKey = i == 0
                val enterProgress = LyricStageMath.enterEnvelope(posMs, line.beginMs, 420L)
                val off = (1f - enterProgress).coerceIn(0f, 1f)

                Box(
                    modifier = Modifier
                        .graphicsLayer {
                            val fly = (1f - burst).coerceIn(0f, 1f)
                            translationX = (baseX - cw / 2f) + dirX * cw * 0.55f * fly
                            translationY = (baseY - ch / 2f) + dirY * ch * 0.55f * fly
                            rotationZ = (h3 * 2f - 1f) * 14f
                            val sc = if (isKey) 1.24f else 0.92f + 0.2f * h3
                            scaleX = sc * (0.82f + 0.18f * enterProgress)
                            scaleY = scaleX
                            alpha = (0.55f + 0.45f * enterProgress)
                        }
                        .padding(horizontal = 2.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .background(
                                when (i % 3) {
                                    0 -> accent.copy(alpha = 0.22f + 0.30f * accA)
                                    1 -> cover.palette.primary.copy(alpha = 0.24f + 0.30f * accA)
                                    else -> cover.palette.secondary.copy(alpha = 0.20f + 0.28f * accA)
                                },
                                RoundedCornerShape(6.dp),
                            )
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = shard.text.ifBlank { " " },
                            color = Color.White,
                            fontSize = if (isKey) (if (isWide) 34.sp else 28.sp) else (if (isWide) 22.sp else 18.sp),
                            fontWeight = if (isKey) FontWeight.ExtraBold else FontWeight.Bold,
                            fontStyle = if (i % 4 == 1) FontStyle.Italic else FontStyle.Normal,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Visible,
                        )
                    }
                }
            }
        }
    }
}

// ============================================================ 8. 纯字（INK_TEXT）

/**
 * 8. 纯字（INK_TEXT）：宣纸墨晕底 + 超大墨迹字块错落落在屏幕不同位置（不是一列排开）：
 * 当前句拆 1~3 个关键大字块分落 左/右上 不同坐标，其余小字注脚散在周围，墨点飞溅 Canvas 点缀。
 */
@Composable
fun InkTextStage(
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
    val line = lines.getOrNull(curIndex) ?: return
    val segs = remember(line) { LyricStageMath.wordSegments(line) }
    val ink = Color(0xFF12110E)
    val paper = Color(0xFFF0EAE0)

    Box(modifier = modifier.fillMaxSize().background(paper)) {
        // 宣纸 + 墨晕 + 飞溅墨点
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val posMs = posProvider()
            // 纸纹底色渐变
            drawRect(
                brush = Brush.verticalGradient(
                    listOf(Color(0xFFF3EDE2), Color(0xFFEAE2D4), Color(0xFFE3DACA)),
                ),
            )
            // 墨晕：随进度缓慢扩散
            val t = posMs / 1000f
            for (i in 0 until 3) {
                val cx = w * (0.2f + 0.6f * LyricStageMath.hash01(i * 29 + 3))
                val cy = h * (0.2f + 0.6f * LyricStageMath.hash01(i * 29 + 11))
                val r = max(w, h) * (0.18f + 0.05f * kotlin.math.sin(t * 0.5f + i))
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(ink.copy(alpha = 0.10f), Color.Transparent),
                        center = Offset(cx, cy),
                        radius = r,
                    ),
                    radius = r,
                    center = Offset(cx, cy),
                )
            }
            // 飞溅墨点：确定性位置，随行时间缩放
            val burst = LyricStageMath.shardBurstEnvelope(posMs, line.beginMs, 560L)
            for (i in 0 until 26) {
                val bx = w * LyricStageMath.hash01(curIndex * 97 + i * 13)
                val by = h * LyricStageMath.hash01(curIndex * 61 + i * 19 + 5)
                val r = (2f + 8f * LyricStageMath.hash01(i * 7 + curIndex)) * (0.5f + burst)
                drawCircle(
                    color = ink.copy(alpha = 0.10f + 0.30f * burst),
                    radius = r,
                    center = Offset(bx, by),
                )
            }
        }

        // 关键大字块（当前句）：1~3 块，分落 屏幕不同坐标
        BoxWithConstraints(Modifier.fillMaxSize().padding(
            top = if (isWide) 60.dp else 80.dp,
            bottom = if (isWide) 90.dp else 110.dp,
        )) {
            val cw = constraints.maxWidth.toFloat()
            val ch = constraints.maxHeight.toFloat()
            val posMs = posProvider()
            val effEnd = LyricStageMath.effectiveEndMs(lines, curIndex)

            // 把当前句切成 1~3 个块（按词分段；无词时分 2 块）
            val chunks: List<Pair<Int, Int>> = remember(line) {
                if (segs.isNotEmpty()) {
                    val n = min(3, segs.size)
                    val step = (segs.size + n - 1) / n
                    (0 until segs.size step step).map { s ->
                        val e = min(segs.size, s + step) - 1
                        segs[s].startChar to segs[e].endChar
                    }
                } else {
                    val t = line.text
                    if (t.length <= 4) listOf(0 to t.length)
                    else listOf(0 to t.length / 2, t.length / 2 to t.length)
                }
            }

            // 满屏错落坐标表：左上 / 右上 / 中右 / 左下
            val spots = listOf(
                0.16f to 0.22f,
                0.70f to 0.16f,
                0.30f to 0.62f,
            )

            chunks.forEachIndexed { ci, (s, e) ->
                val chunkText = line.text.substring(s.coerceIn(0, line.text.length), e.coerceIn(0, line.text.length)).trim()
                if (chunkText.isEmpty()) return@forEachIndexed
                val spot = spots[ci % spots.size]
                val h1 = LyricStageMath.hash01(curIndex * 37 + ci * 53)
                val h2 = LyricStageMath.hash01(curIndex * 71 + ci * 29)

                // 每字墨迹落纸进度：取块首字
                val reveal = LyricStageMath.inkRevealProgress(
                    posMs, line.beginMs, s, line.text.length.coerceAtLeast(1), effEnd,
                )
                val big = (if (isWide) 46 else 38) + (if (ci == 0) 14 else 0)
                Box(
                    modifier = Modifier
                        .graphicsLayer {
                            val px = cw * (spot.first + (h1 - 0.5f) * 0.08f) - cw / 2f
                            val py = ch * (spot.second + (h2 - 0.5f) * 0.08f) - ch / 2f
                            translationX = px
                            translationY = py
                            rotationZ = (h1 * 2f - 1f) * 7f
                            val sc = 0.86f + 0.14f * reveal
                            scaleX = sc
                            scaleY = sc
                            alpha = (0.25f + 0.75f * reveal)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = chunkText,
                        color = ink,
                        fontSize = big.sp,
                        fontWeight = FontWeight.Black,
                        fontStyle = if (ci % 2 == 1) FontStyle.Italic else FontStyle.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Visible,
                    )
                }
            }

            // 小字注脚：散在周围
            if (segs.isNotEmpty()) {
                segs.forEachIndexed { i, seg ->
                    val hx = LyricStageMath.hash01(i * 17 + curIndex * 3)
                    val hy = LyricStageMath.hash01(i * 41 + curIndex * 5)
                    Box(
                        modifier = Modifier
                            .graphicsLayer {
                                translationX = cw * (0.85f * hx) - cw / 2f
                                translationY = ch * (0.85f * hy) - ch / 2f
                                alpha = 0.55f
                            },
                    ) {
                        Text(
                            text = seg.text,
                            color = ink.copy(alpha = 0.55f),
                            fontSize = if (isWide) 13.sp else 11.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

// ============================================================ 9. 几何（GEOMETRIC）

/**
 * 9. 几何（GEOMETRIC）：封面四色流动几何块满屏穿插，强对比大字块放在非对称位置
 * （左上巨大关键词 / 右下副句 / 边缘斜排小字 —— 用 lineIndex 的确定性 hash 定位）。
 */
@Composable
fun GeometricStage(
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
    val line = lines.getOrNull(curIndex) ?: return

    Box(modifier = modifier.fillMaxSize().background(cover.palette.deep)) {
        // 满屏流动色块
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val posMs = posProvider()
            val t = posMs / 1000f
            drawRect(
                brush = Brush.linearGradient(
                    listOf(cover.palette.deep, Color(0xFF10101C), cover.palette.primary.copy(alpha = 0.32f)),
                ),
            )
            val colors = listOf(
                cover.palette.primary, cover.palette.secondary,
                cover.palette.accent, cover.palette.glow,
            )
            for (i in 0 until 12) {
                // 缓慢漂移的几何块：位置由 sin 相位 + 句 index 确定
                val hx = LyricStageMath.hash01(i * 23 + curIndex * 5)
                val hy = LyricStageMath.hash01(i * 43 + curIndex * 7)
                val cx = w * (hx + 0.10f * kotlin.math.sin(t * 0.45f + i * 1.3f))
                val cy = h * (hy + 0.10f * kotlin.math.cos(t * 0.38f + i * 0.9f))
                val s = min(w, h) * (0.14f + 0.22f * LyricStageMath.hash01(i * 7 + 3))
                val col = colors[i % colors.size]
                when (i % 3) {
                    0 -> rotate(degrees = t * 12f + i * 23f, pivot = Offset(cx, cy)) {
                        drawRect(col.copy(alpha = 0.24f), Offset(cx - s / 2f, cy - s / 2f), Size(s, s))
                    }
                    1 -> drawCircle(col.copy(alpha = 0.20f), s * 0.55f, Offset(cx, cy))
                    else -> {
                        val path = Path().apply {
                            moveTo(cx, cy - s * 0.5f)
                            lineTo(cx + s * 0.5f, cy + s * 0.4f)
                            lineTo(cx - s * 0.5f, cy + s * 0.4f)
                            close()
                        }
                        drawPath(path, col.copy(alpha = 0.22f))
                    }
                }
            }
        }

        // 非对称大字块
        BoxWithConstraints(Modifier.fillMaxSize().padding(
            top = if (isWide) 64.dp else 80.dp,
            bottom = if (isWide) 92.dp else 112.dp,
        )) {
            val cw = constraints.maxWidth.toFloat()
            val ch = constraints.maxHeight.toFloat()
            val posMs = posProvider()
            val effEnd = LyricStageMath.effectiveEndMs(lines, curIndex)

            // 分裂词：取前 2~4 字作「关键词」放左上巨大位
            val kwLen = min(line.text.length, max(2, line.text.length / 3))
            val keyword = line.text.substring(0, kwLen).trim()
            val rest = line.text.substring(kwLen).trim()

            // 左上巨大关键词（不对称：X 偏左、Y 偏上）
            Box(
                modifier = Modifier
                    .graphicsLayer {
                        translationX = (-cw * 0.30f)
                        translationY = (-ch * 0.26f)
                        rotationZ = -6f
                        scaleX = 1f
                        scaleY = 1f
                    },
            ) {
                SweepLyricText(
                    text = keyword.ifBlank { line.text },
                    style = stageLyricStyle(if (isWide) 52f else 40f, FontWeight.Black),
                    sweepProvider = { LyricStageMath.sweepOverallProgress(line, posProvider(), LyricStageMath.sweepEndMs(lines, curIndex)) },
                    pixelFracProvider = { lay -> sweepPixelFraction(line, posProvider(), LyricStageMath.sweepEndMs(lines, curIndex), lay, 0f) },
                    unsungColor = Color.White.copy(alpha = 0.55f),
                    sungColors = listOf(cover.palette.accent, Color.White),
                    textAlign = TextAlign.Start,
                )
            }

            // 右下副句
            if (rest.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .graphicsLayer {
                            translationX = cw * 0.22f
                            translationY = ch * 0.30f
                            rotationZ = 5f
                        },
                ) {
                    Text(
                        text = rest,
                        color = cover.palette.secondary,
                        fontSize = if (isWide) 26.sp else 21.sp,
                        fontWeight = FontWeight.ExtraBold,
                        textAlign = TextAlign.End,
                        maxLines = 2,
                    )
                }
            }

            // 前/后句词块：边缘斜排小字
            val w2 = LyricStageMath.stageWindowIndices(curIndex, lines.size, 2).filter { it != curIndex }
            w2.forEach { idx ->
                val l2 = lines[idx]
                val h1 = LyricStageMath.hash01(idx * 31 + 9)
                val h2 = LyricStageMath.hash01(idx * 53 + 17)
                Box(
                    modifier = Modifier.graphicsLayer {
                        translationX = cw * (h1 * 0.9f - 0.45f)
                        translationY = ch * (h2 * 0.9f - 0.45f)
                        rotationZ = if (idx % 2 == 0) -18f else 18f
                        alpha = 0.6f
                    }.clickable { onSeek(idx) },
                ) {
                    Text(
                        text = l2.text,
                        color = Color.White.copy(alpha = 0.6f),
                        fontSize = if (isWide) 14.sp else 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

// ============================================================ 10. PV 文字短片（PV_SHORT）

/**
 * 10. PV 文字短片（PV_SHORT）：每句像一个 PV 分镜卡 —— 主词占屏幕一侧 1/3~1/2 超大字，
 * 斜排/竖排/横排按 lineIndex % 4 切 4 种分镜构图，次要碎片词/装饰条散布其它区域，
 * 镜头 scale/translation 推拉扫过整屏。
 */
@Composable
fun PvShortStage(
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
    val line = lines.getOrNull(curIndex) ?: return
    val comp = ((curIndex % 4) + 4) % 4

    Box(modifier = modifier.fillMaxSize().background(Color(0xFF06070C))) {
        // 宽银幕遮幅 + 颗粒
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val posMs = posProvider()
            val t = posMs / 1000f
            drawRect(Color(0xFF06070C))
            // 背景淡色斜切色带（随镜头推拉）
            val lens = 1f + 0.04f * kotlin.math.sin(t * 0.8f)
            rotate(degrees = -14f, pivot = Offset(w / 2f, h / 2f)) {
                drawRect(
                    brush = Brush.horizontalGradient(
                        listOf(Color.Transparent, cover.palette.primary.copy(alpha = 0.20f), Color.Transparent),
                    ),
                    topLeft = Offset(w * (0.1f - 0.06f * kotlin.math.sin(t * 0.6f)), 0f),
                    size = Size(w * 0.45f * lens, h),
                )
            }
            // 颗粒：确定性 hash 点阵（每帧按时间量化，不会乱闪）
            val step = 16f
            val q = (posMs / 120).toInt()
            var i = 0
            var y = 0f
            while (y < h) {
                var x = 0f
                while (x < w) {
                    val hh = LyricStageMath.hash01(i * 13 + q * 7)
                    if (hh > 0.86f) {
                        drawRect(
                            color = Color.White.copy(alpha = 0.08f),
                            topLeft = Offset(x, y),
                            size = Size(2f, 2f),
                        )
                    }
                    i++; x += step
                }
                y += step
            }
            // 宽银幕遮幅条
            drawRect(Color.Black, size = Size(w, h * 0.08f))
            drawRect(Color.Black.copy(alpha = 0.85f), topLeft = Offset(0f, h * 0.92f), size = Size(w, h * 0.08f))
        }

        BoxWithConstraints(
            Modifier.fillMaxSize().graphicsLayer {
                val posMs = posProvider()
                val t = posMs / 1000f
                val zoom = 1f + 0.03f * kotlin.math.sin(t * 1.1f + curIndex)
                scaleX = zoom
                scaleY = zoom
                translationX = 14f * kotlin.math.sin(t * 0.5f) * (if (comp % 2 == 0) 1f else -1f)
                translationY = 8f * kotlin.math.cos(t * 0.4f)
            },
        ) {
            val cw = constraints.maxWidth.toFloat()
            val ch = constraints.maxHeight.toFloat()
            val posMs = posProvider()
            val effEnd = LyricStageMath.effectiveEndMs(lines, curIndex)
            val sweep = { LyricStageMath.sweepOverallProgress(line, posProvider(), LyricStageMath.sweepEndMs(lines, curIndex)) }

            when (comp) {
                0 -> {
                    // 分镜 0：左侧巨大横排主词
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.60f)
                            .graphicsLayer { translationY = -ch * 0.08f },
                    ) {
                        SweepLyricText(
                            text = line.text,
                            style = stageLyricStyle(if (isWide) 46f else 35f, FontWeight.Black),
                            sweepProvider = sweep,
                            pixelFracProvider = { lay -> sweepPixelFraction(line, posProvider(), LyricStageMath.sweepEndMs(lines, curIndex), lay, 0f) },
                            unsungColor = Color.White.copy(alpha = 0.40f),
                            sungColors = listOf(cover.palette.accent, Color.White),
                            textAlign = TextAlign.Start,
                        )
                    }
                }
                1 -> {
                    // 分镜 1：右侧超大字竖排
                    val vertical = line.text.chunked(1).joinToString("\n")
                    Box(
                        modifier = Modifier.graphicsLayer {
                            translationX = cw * 0.26f
                            translationY = -ch * 0.10f
                        },
                    ) {
                        Text(
                            text = vertical,
                            color = Color.White,
                            fontSize = if (isWide) 34.sp else 28.sp,
                            fontWeight = FontWeight.Black,
                            lineHeight = (if (isWide) 38 else 31).sp,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
                2 -> {
                    // 分镜 2：居中压满幅的斜排超大字
                    Box(modifier = Modifier.graphicsLayer { rotationZ = -8f }) {
                        SweepLyricText(
                            text = line.text,
                            style = stageLyricStyle(if (isWide) 52f else 40f, FontWeight.Black),
                            sweepProvider = sweep,
                            pixelFracProvider = { lay -> sweepPixelFraction(line, posProvider(), LyricStageMath.sweepEndMs(lines, curIndex), lay, 0f) },
                            unsungColor = Color.White.copy(alpha = 0.36f),
                            sungColors = listOf(Color.White, cover.palette.secondary),
                        )
                    }
                }
                else -> {
                    // 分镜 3：底部横排字幕条
                    Box(modifier = Modifier.graphicsLayer { translationY = ch * 0.30f }) {
                        SweepLyricText(
                            text = line.text,
                            style = stageLyricStyle(if (isWide) 40f else 32f, FontWeight.Black),
                            sweepProvider = sweep,
                            pixelFracProvider = { lay -> sweepPixelFraction(line, posProvider(), LyricStageMath.sweepEndMs(lines, curIndex), lay, 0f) },
                            unsungColor = Color.White.copy(alpha = 0.45f),
                            sungColors = listOf(cover.palette.glow, Color.White),
                            textAlign = TextAlign.End,
                        )
                    }
                }
            }

            // 次要碎片词：散在其它区域（另一侧）
            val parts = line.text.split(" ", "，", "、").filter { it.isNotBlank() }
            val frag = parts.getOrNull(0)?.take(8) ?: line.text.take(6)
            Box(
                modifier = Modifier.graphicsLayer {
                    val flip = comp % 2 == 0
                    translationX = if (flip) cw * 0.24f else -cw * 0.24f
                    translationY = if (flip) ch * 0.26f else ch * 0.26f
                    alpha = 0.68f
                },
            ) {
                Text(
                    text = frag,
                    color = cover.palette.accent,
                    fontSize = if (isWide) 16.sp else 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
            }

            // 装饰条
            Canvas(Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                drawRect(
                    color = cover.palette.accent.copy(alpha = 0.55f),
                    topLeft = Offset(w * 0.06f, h * 0.14f),
                    size = Size(w * 0.30f, 3f),
                )
                drawRect(
                    color = cover.palette.secondary.copy(alpha = 0.4f),
                    topLeft = Offset(w * 0.62f, h * 0.80f),
                    size = Size(w * 0.30f, 2f),
                )
            }
        }
    }
}

// ============================================================ 11. 像素旅途（PIXEL_JOURNEY）

/**
 * 11. 像素旅途（PIXEL_JOURNEY）：像素小狐狸沿路赶路 + 海港森林星河三段风景（天空色随
 * songProgress 渐变）+ 前景漂浮的像素字牌（词云）也随行飘动。
 */
@Composable
fun PixelJourneyStage(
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
    val line = lines.getOrNull(curIndex) ?: return

    Box(modifier = modifier.fillMaxSize().background(Color(0xFF0B0D21))) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val posMs = posProvider()
            val sky = LyricStageMath.pixelSkyColors(posMs, durationMs)
            val biome = LyricStageMath.pixelBiomeAt(posMs, durationMs)
            val pose = LyricStageMath.pixelFoxPose(posMs)

            // 天空三段渐变
            drawRect(
                brush = Brush.verticalGradient(
                    listOf(Color(sky[0]), Color(sky[1]), Color(sky[2])),
                    startY = 0f,
                    endY = h * 0.62f,
                ),
            )
            // 太阳/月亮
            val sunX = w * 0.78f
            val sunY = h * 0.22f
            drawCircle(Color(biome.sunArgb), min(w, h) * 0.07f, Offset(sunX, sunY))
            // 远山
            val mf = Path().apply {
                moveTo(0f, h * 0.58f)
                lineTo(w * 0.22f, h * 0.42f)
                lineTo(w * 0.38f, h * 0.52f)
                lineTo(w * 0.60f, h * 0.36f)
                lineTo(w * 0.82f, h * 0.50f)
                lineTo(w, h * 0.44f)
                lineTo(w, h * 0.62f)
                lineTo(0f, h * 0.62f)
                close()
            }
            drawPath(mf, Color(biome.mountainFarArgb))
            drawPath(mf, Color(biome.mountainNearArgb).copy(alpha = 0.55f))
            // 地面 + 路
            drawRect(Color(biome.groundArgb), topLeft = Offset(0f, h * 0.62f), size = Size(w, h * 0.38f))
            drawRect(Color(biome.roadArgb), topLeft = Offset(0f, h * 0.76f), size = Size(w, h * 0.10f))
            // 路沿像素点
            val scroll = (posMs / 60f) % 40f
            var x = -scroll
            while (x < w) {
                drawRect(Color(biome.accentArgb).copy(alpha = 0.5f), Offset(x, h * 0.80f), Size(16f, 4f))
                x += 40f
            }
            // 小狐狸（像素方块拼）：在路面居中偏左
            val foxX = w * 0.30f
            val foxY = h * 0.76f - pose.jumpHeightPx + pose.bodyBobPx
            val u = min(w, h) * 0.012f
            drawRect(Color(0xFFF5A24B), Offset(foxX, foxY - 20f * u), Size(28f * u, 22f * u))
            drawRect(Color(0xFFFFD7A0), Offset(foxX + 4f * u, foxY - 14f * u), Size(16f * u, 10f * u))
            // 耳朵
            drawRect(Color(0xFFE07A2A), Offset(foxX + 2f * u, foxY - 28f * u), Size(7f * u, 9f * u))
            drawRect(Color(0xFFE07A2A), Offset(foxX + 18f * u, foxY - 28f * u), Size(7f * u, 9f * u))
            // 眼睛
            drawRect(Color(0xFF23140A), Offset(foxX + 10f * u, foxY - 14f * u), Size(4f * u, 4f * u))
            drawRect(Color(0xFF23140A), Offset(foxX + 20f * u, foxY - 14f * u), Size(4f * u, 4f * u))
            // 腿
            drawRect(Color(0xFFE07A2A), Offset(foxX + 4f * u, foxY + 2f * u), Size(5f * u, 8f * u))
            drawRect(Color(0xFFE07A2A), Offset(foxX + 19f * u, foxY + 2f * u), Size(5f * u, 8f * u))
            // 尾巴
            drawRect(Color(0xFFF5A24B), Offset(foxX - 8f * u, foxY - 10f * u), Size(10f * u, 6f * u))
        }

        // 歌词字牌：当前句 + 漂浮像素字牌（远景小词云）
        BoxWithConstraints(Modifier.fillMaxSize().padding(
            top = if (isWide) 60.dp else 78.dp,
            bottom = if (isWide) 88.dp else 110.dp,
        )) {
            val cw = constraints.maxWidth.toFloat()
            val ch = constraints.maxHeight.toFloat()
            val posMs = posProvider()
            val effEnd = LyricStageMath.effectiveEndMs(lines, curIndex)

            // 当前句：半透明像素字牌
            Box(
                modifier = Modifier
                    .graphicsLayer { translationY = -ch * 0.16f }
                    .background(Color(0xCC0E1220), RoundedCornerShape(6.dp))
                    .border(2.dp, cover.palette.accent.copy(alpha = 0.7f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                SweepLyricText(
                    text = line.text,
                    style = stageLyricStyle(if (isWide) 28f else 22f, FontWeight.ExtraBold),
                    sweepProvider = { LyricStageMath.sweepOverallProgress(line, posProvider(), LyricStageMath.sweepEndMs(lines, curIndex)) },
                    pixelFracProvider = { lay -> sweepPixelFraction(line, posProvider(), LyricStageMath.sweepEndMs(lines, curIndex), lay, 0f) },
                    unsungColor = Color.White.copy(alpha = 0.45f),
                    sungColors = listOf(cover.palette.accent, Color.White),
                )
            }

            // 远景漂浮小词云：前/后句 + 当前句词碎片，散布在屏幕上方的不同坐标
            val pieces: List<String> = remember(line, lines) {
                val out = ArrayList<String>()
                for (idx in LyricStageMath.stageWindowIndices(curIndex, lines.size, 2)) {
                    if (idx == curIndex) continue
                    val t = lines[idx].text.trim()
                    if (t.isNotEmpty()) out.add(t.take(10))
                }
                line.text.chunked(3).filter { it.isNotBlank() }.take(4).let(out::addAll)
                out
            }
            pieces.forEachIndexed { i, txt ->
                val h1 = LyricStageMath.hash01(i * 23 + curIndex * 7)
                val h2 = LyricStageMath.hash01(i * 37 + curIndex * 11)
                val drift = kotlin.math.sin(posMs / 1000f * 0.4f + i) * 8f
                Box(
                    modifier = Modifier.graphicsLayer {
                        translationX = cw * (h1 * 0.86f - 0.43f) + drift
                        translationY = ch * (h2 * 0.5f - 0.34f)
                        alpha = 0.52f
                    }.clickable { if (i < 4) onSeek(curIndex) },
                ) {
                    Text(
                        text = txt,
                        color = cover.palette.accent.copy(alpha = 0.72f),
                        fontSize = if (isWide) 14.sp else 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
