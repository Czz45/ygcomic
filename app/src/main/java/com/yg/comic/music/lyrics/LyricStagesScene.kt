package com.yg.comic.music.lyrics

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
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
 * 3. 黑胶唱片（VINYL）：拟真黑胶沟槽 + 封面标签随转速旋转 + 唱臂缓落缓抬 + 固定前/当/后三槽字幕。
 * 唱臂与黑胶全部在同一个 Canvas 绘制；motion 只在 Canvas draw 块里读取，不触发组合期重组。
 */
@Composable
fun VinylStage(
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
    Box(modifier = modifier.fillMaxSize().background(cover.palette.deep)) {
        StageBackdrop(cover = cover, posProvider = posProvider, scrimTopAlpha = 0.66f, scrimBottomAlpha = 0.92f)
        val motion = rememberVinylMotion(playing)
        val padTop = if (isWide) 70.dp else 76.dp
        val padBottom = if (isWide) 100.dp else 108.dp
        if (isWide) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = padTop, bottom = padBottom, start = 36.dp, end = 36.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                    VinylDiscCanvas(cover = cover, motionProvider = { motion.value }, modifier = Modifier.fillMaxSize())
                }
                Spacer(Modifier.width(28.dp))
                VinylLyricSlots(
                    lines = lines,
                    curIndex = curIndex,
                    posProvider = posProvider,
                    onSeek = onSeek,
                    accent = cover.palette.accent,
                    isWide = true,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = padTop, bottom = padBottom, start = 22.dp, end = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier.fillMaxWidth().weight(1.12f),
                    contentAlignment = Alignment.Center,
                ) {
                    VinylDiscCanvas(cover = cover, motionProvider = { motion.value }, modifier = Modifier.fillMaxSize())
                }
                VinylLyricSlots(
                    lines = lines,
                    curIndex = curIndex,
                    posProvider = posProvider,
                    onSeek = onSeek,
                    accent = cover.palette.accent,
                    isWide = false,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                )
            }
        }
    }
}

@Composable
private fun VinylDiscCanvas(
    cover: StageCoverArt,
    motionProvider: () -> VinylMotion,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val m = motionProvider()
        val w = size.width
        val h = size.height
        val discR = min(w, h) * 0.41f
        val cx = w * 0.5f
        val cy = h * 0.52f
        val center = Offset(cx, cy)

        // 唱片投影与机身底座光晕
        drawCircle(
            brush = Brush.radialGradient(
                listOf(cover.palette.glow.copy(alpha = 0.32f), Color.Transparent),
                center = center,
                radius = discR * 1.45f,
            ),
            radius = discR * 1.45f,
            center = center,
        )
        drawCircle(color = Color(0xAA050507), radius = discR * 1.03f, center = Offset(cx + discR * 0.03f, cy + discR * 0.05f))
        drawCircle(color = Color(0xFF111116), radius = discR, center = center)
        drawCircle(color = Color(0xFF1B1B22), radius = discR * 0.985f, center = center, style = Stroke(width = discR * 0.012f))

        // 黑胶密纹沟槽：用细圆环模拟，只在标签外圈绘制
        val labelR = discR * 0.34f
        val grooveCount = 22
        for (i in 0 until grooveCount) {
            val r = labelR + (discR * 0.94f - labelR) * (i / grooveCount.toFloat())
            val alpha = if (i % 4 == 0) 0.26f else 0.13f
            drawCircle(
                color = Color.White.copy(alpha = alpha),
                radius = r,
                center = center,
                style = Stroke(width = max(1f, discR * 0.0028f)),
            )
        }

        // 随角度旋转的盘面高光扇形
        rotate(degrees = m.angleDeg, pivot = center) {
            val sheenPath = Path().apply {
                moveTo(cx, cy)
                arcTo(
                    rect = Rect(cx - discR, cy - discR, cx + discR, cy + discR),
                    startAngleDegrees = -32f,
                    sweepAngleDegrees = 44f,
                    forceMoveTo = false,
                )
                close()
            }
            drawPath(
                path = sheenPath,
                brush = Brush.radialGradient(
                    listOf(Color.White.copy(alpha = 0.10f), Color.Transparent),
                    center = center,
                    radius = discR,
                ),
            )
        }

        // 中央封面标签（旋转）
        val labelPath = Path().apply {
            addOval(Rect(cx - labelR, cy - labelR, cx + labelR, cy + labelR))
        }
        val crisp = cover.crisp
        if (crisp != null) {
            clipPath(labelPath) {
                rotate(degrees = m.angleDeg, pivot = center) {
                    drawCoverCropped(crisp, Rect(cx - labelR, cy - labelR, cx + labelR, cy + labelR))
                }
            }
        } else {
            drawCircle(color = cover.palette.primary, radius = labelR, center = center)
        }
        drawCircle(color = Color(0xFF141418), radius = labelR * 0.14f, center = center)
        drawCircle(color = Color(0xFFE8E4D8), radius = labelR * 0.06f, center = center)
        drawCircle(color = Color(0x33000000), radius = labelR, center = center, style = Stroke(width = 2f))

        // 唱臂：右上角支点，播放时落下，暂停时抬起
        val armPivot = Offset(w * 0.88f, h * 0.14f)
        drawCircle(color = Color(0xFF2A2A34), radius = discR * 0.11f, center = armPivot)
        drawCircle(color = Color(0xFFBFC4D4), radius = discR * 0.055f, center = armPivot)
        rotate(degrees = m.armDeg, pivot = armPivot) {
            val armLen = discR * 1.22f
            drawLine(
                color = Color(0x33000000),
                start = armPivot + Offset(3f, 6f),
                end = armPivot + Offset(3f, armLen + 6f),
                strokeWidth = discR * 0.032f,
                cap = StrokeCap.Round,
            )
            drawLine(
                color = Color(0xFFD8DCE8),
                start = armPivot,
                end = armPivot + Offset(0f, armLen),
                strokeWidth = discR * 0.026f,
                cap = StrokeCap.Round,
            )
            // 唱头壳
            drawRoundRect(
                color = Color(0xFF30303C),
                topLeft = Offset(armPivot.x - discR * 0.05f, armPivot.y + armLen - discR * 0.04f),
                size = Size(discR * 0.10f, discR * 0.18f),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(discR * 0.025f, discR * 0.025f),
            )
            drawRect(
                color = cover.palette.accent,
                topLeft = Offset(armPivot.x - discR * 0.028f, armPivot.y + armLen + discR * 0.11f),
                size = Size(discR * 0.056f, discR * 0.03f),
            )
        }
    }
}

@Composable
private fun VinylLyricSlots(
    lines: List<LyricLine>,
    curIndex: Int,
    posProvider: () -> Long,
    onSeek: (Int) -> Unit,
    accent: Color,
    isWide: Boolean,
    modifier: Modifier = Modifier,
) {
    val slots = listOf(curIndex - 1, curIndex, curIndex + 1)
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        slots.forEachIndexed { slotIdx, idx ->
            val line = lines.getOrNull(idx)
            val isCurrent = slotIdx == 1
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(if (isCurrent) 1.5f else 1f),
                contentAlignment = Alignment.Center,
            ) {
                if (line != null) {
                    if (isCurrent) {
                        val effEnd = LyricStageMath.effectiveEndMs(lines, idx)
                        SweepLyricText(
                            text = line.text,
                            style = stageLyricStyle(if (isWide) 30f else 23f, FontWeight.ExtraBold),
                            sweepProvider = { LyricStageMath.sweepOverallProgress(line, posProvider(), LyricStageMath.sweepEndMs(lines, idx)) },
                                pixelFracProvider = { lay -> sweepPixelFraction(line, posProvider(), LyricStageMath.sweepEndMs(lines, idx), lay, 0f) },
                            unsungColor = Color.White.copy(alpha = 0.46f),
                            sungColors = listOf(Color.White, accent, Color.White),
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onSeek(idx) }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    } else {
                        Text(
                            text = line.text,
                            color = Color.White.copy(alpha = if (slotIdx == 0) 0.56f else 0.68f),
                            fontSize = if (isWide) 18.sp else 15.sp,
                            fontWeight = FontWeight.Medium,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onSeek(idx) }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * 4. 零散（SCATTERED）：手写感散落纸签，各自带随机倾角与缓慢浮沉；当前句回正放大聚拢居中。
 */
@Composable
fun ScatteredStage(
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
    Box(modifier = modifier.fillMaxSize().background(cover.palette.deep)) {
        StageBackdrop(cover = cover, posProvider = posProvider, scrimTopAlpha = 0.58f, scrimBottomAlpha = 0.86f)
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = if (isWide) 74.dp else 86.dp, bottom = if (isWide) 100.dp else 112.dp),
        ) {
            val indices = LyricStageMath.stageWindowIndices(curIndex, lines.size, 4)
            indices.forEach { idx ->
                val line = lines[idx]
                val isCurrent = idx == curIndex
                Box(
                    modifier = Modifier.fillMaxSize().zIndex(if (isCurrent) 10f else 1f),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(if (isCurrent) 0.84f else if (isWide) 0.56f else 0.74f)
                            .graphicsLayer {
                                val p = LyricStageMath.scatterPose(idx, curIndex, posProvider())
                                translationX = p.dxFrac * size.width * (if (isWide) 2.6f else 1.8f)
                                translationY = p.dyFrac * size.height * 1.9f
                                rotationZ = p.tiltDeg
                                scaleX = p.scale
                                scaleY = p.scale
                                alpha = if (isCurrent) 1f else 0.86f
                            }
                            .clip(RoundedCornerShape(if (isCurrent) 20.dp else 14.dp))
                            .background(
                                if (isCurrent) Color(0xE62A243C) else Color(0xB81E1B2A),
                            )
                            .border(
                                width = if (isCurrent) 1.5.dp else 1.dp,
                                color = if (isCurrent) cover.palette.accent.copy(alpha = 0.8f) else Color.White.copy(alpha = 0.14f),
                                shape = RoundedCornerShape(if (isCurrent) 20.dp else 14.dp),
                            )
                            .clickable { onSeek(idx) }
                            .padding(horizontal = 16.dp, vertical = if (isCurrent) 16.dp else 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (isCurrent) {
                            val effEnd = LyricStageMath.effectiveEndMs(lines, idx)
                            SweepLyricText(
                                text = line.text,
                                style = stageLyricStyle(if (isWide) 28f else 23f, FontWeight.ExtraBold),
                                sweepProvider = { LyricStageMath.sweepOverallProgress(line, posProvider(), LyricStageMath.sweepEndMs(lines, idx)) },
                                pixelFracProvider = { lay -> sweepPixelFraction(line, posProvider(), LyricStageMath.sweepEndMs(lines, idx), lay, 0f) },
                                unsungColor = Color.White.copy(alpha = 0.45f),
                                sungColors = listOf(cover.palette.accent, Color.White),
                            )
                        } else {
                            Text(
                                text = line.text,
                                color = Color.White.copy(alpha = 0.82f),
                                fontSize = if (isWide) 17.sp else 15.sp,
                                fontStyle = if (LyricStageMath.scatterPose(idx, curIndex, 0L).italic) FontStyle.Italic else FontStyle.Normal,
                                fontWeight = FontWeight.Medium,
                                textAlign = TextAlign.Center,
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

/**
 * 5. 重合（DEPTH_OVERLAY）：多层歌词卡在同一平面叠合，按景深缩放退远 + 透明度衰减 + 前后交错偏移。
 */
@Composable
fun DepthOverlayStage(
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
    Box(modifier = modifier.fillMaxSize().background(cover.palette.deep)) {
        StageBackdrop(cover = cover, posProvider = posProvider, scrimTopAlpha = 0.50f, scrimBottomAlpha = 0.84f)
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = if (isWide) 74.dp else 84.dp, bottom = if (isWide) 100.dp else 110.dp, start = 20.dp, end = 20.dp),
        ) {
            val indices = LyricStageMath.stageWindowIndices(curIndex, lines.size, 3)
            // 先画远的，后画当前句（同时用 zIndex 双保险）
            indices.sortedByDescending { abs(it - curIndex) }.forEach { idx ->
                val line = lines[idx]
                val offset = idx - curIndex
                val isCurrent = offset == 0
                val spec = LyricStageMath.depthLayerSpec(offset)
                Box(
                    modifier = Modifier.fillMaxSize().zIndex(spec.zIndex),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(if (isCurrent) 0.92f else if (isWide) 0.74f else 0.84f)
                            .graphicsLayer {
                                val enter = if (isCurrent) {
                                    LyricStageMath.enterEnvelope(posProvider(), line.beginMs, 380L)
                                } else 1f
                                val sc = spec.scale * (0.84f + 0.16f * enter)
                                scaleX = sc
                                scaleY = sc
                                alpha = spec.alpha * enter
                                translationX = spec.offsetXFrac * size.width * 1.6f
                                translationY = spec.offsetYFrac * size.height * 1.15f + (1f - enter) * 28.dp.toPx()
                            }
                            .clip(RoundedCornerShape(22.dp))
                            .background(if (isCurrent) Color(0xF2242036) else Color(0xD61B1828))
                            .border(
                                width = if (isCurrent) 2.dp else 1.dp,
                                color = if (isCurrent) cover.palette.primary.copy(alpha = 0.85f) else cover.palette.primary.copy(alpha = 0.22f),
                                shape = RoundedCornerShape(22.dp),
                            )
                            .clickable { onSeek(idx) }
                            .padding(horizontal = 22.dp, vertical = if (isCurrent) 24.dp else 16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (isCurrent) {
                            val effEnd = LyricStageMath.effectiveEndMs(lines, idx)
                            SweepLyricText(
                                text = line.text,
                                style = stageLyricStyle(if (isWide) 31f else 25f, FontWeight.ExtraBold),
                                sweepProvider = { LyricStageMath.sweepOverallProgress(line, posProvider(), LyricStageMath.sweepEndMs(lines, idx)) },
                                pixelFracProvider = { lay -> sweepPixelFraction(line, posProvider(), LyricStageMath.sweepEndMs(lines, idx), lay, 0f) },
                                unsungColor = Color.White.copy(alpha = 0.42f),
                                sungColors = listOf(Color.White, cover.palette.accent),
                            )
                        } else {
                            Text(
                                text = line.text,
                                color = Color.White.copy(alpha = 0.88f),
                                fontSize = if (isWide) 19.sp else 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.Center,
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

/**
 * 6. 3D 房间（ROOM_3D）：纯 Canvas 透视网格房间 + 纵深滚动光柱 + 歌词在隧道中前后悬浮推进。
 */
@Composable
fun Room3DStage(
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
    Box(modifier = modifier.fillMaxSize().background(Color(0xFF070912))) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val posMs = posProvider()
            val cx = w * 0.5f
            val cy = h * 0.47f
            val focal = w * 0.92f
            val halfW = 920f
            val halfH = 600f

            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(cover.palette.primary.copy(alpha = 0.34f), Color(0xFF080A16)),
                    center = Offset(cx, cy),
                    radius = max(w, h) * 0.75f,
                ),
            )

            val lineColor = cover.palette.secondary.copy(alpha = 0.24f)
            val strongLine = cover.palette.glow.copy(alpha = 0.42f)

            // 地面与天花纵向透视线
            val xs = listOf(-halfW, -halfW * 0.6f, -halfW * 0.3f, 0f, halfW * 0.3f, halfW * 0.6f, halfW)
            for (x in xs) {
                val pNearFloor = LyricStageMath.projectPerspective(x, halfH, 170f, focal, cx, cy)
                val pFarFloor = LyricStageMath.projectPerspective(x, halfH, 1550f, focal, cx, cy)
                drawLine(lineColor, Offset(pNearFloor[0], pNearFloor[1]), Offset(pFarFloor[0], pFarFloor[1]), strokeWidth = 2f)
                val pNearCeil = LyricStageMath.projectPerspective(x, -halfH, 170f, focal, cx, cy)
                val pFarCeil = LyricStageMath.projectPerspective(x, -halfH, 1550f, focal, cx, cy)
                drawLine(lineColor, Offset(pNearCeil[0], pNearCeil[1]), Offset(pFarCeil[0], pFarCeil[1]), strokeWidth = 2f)
            }
            // 左右墙横向透视线
            val ys = listOf(-halfH, -halfH * 0.5f, 0f, halfH * 0.5f, halfH)
            for (y in ys) {
                for (sideX in listOf(-halfW, halfW)) {
                    val pN = LyricStageMath.projectPerspective(sideX, y, 170f, focal, cx, cy)
                    val pF = LyricStageMath.projectPerspective(sideX, y, 1550f, focal, cx, cy)
                    drawLine(lineColor, Offset(pN[0], pN[1]), Offset(pF[0], pF[1]), strokeWidth = 1.6f)
                }
            }

            // 随进度向镜头滚动的截面框
            val zSpan = 1340f
            val phaseShift = (posMs % 5200L).toFloat() / 5200f * 167.5f
            for (k in 0 until 8) {
                val z = 1550f - ((k * 167.5f + phaseShift) % zSpan)
                val depthT = ((z - 210f) / zSpan).coerceIn(0f, 1f)
                val a = (1f - depthT) * 0.46f + 0.06f
                val tl = LyricStageMath.projectPerspective(-halfW, -halfH, z, focal, cx, cy)
                val tr = LyricStageMath.projectPerspective(halfW, -halfH, z, focal, cx, cy)
                val br = LyricStageMath.projectPerspective(halfW, halfH, z, focal, cx, cy)
                val bl = LyricStageMath.projectPerspective(-halfW, halfH, z, focal, cx, cy)
                val path = Path().apply {
                    moveTo(tl[0], tl[1])
                    lineTo(tr[0], tr[1])
                    lineTo(br[0], br[1])
                    lineTo(bl[0], bl[1])
                    close()
                }
                drawPath(path, color = strongLine.copy(alpha = a), style = Stroke(width = (1f + (1f - depthT) * 2.5f)))
            }

            // 两侧纵深光柱
            for (i in 0 until 14) {
                val z = LyricStageMath.tunnelPillarZ(posMs, i)
                val side = if (i % 2 == 0) -1f else 1f
                val x = side * halfW * 0.86f
                val pTop = LyricStageMath.projectPerspective(x, -halfH * 0.78f, z, focal, cx, cy)
                val pBot = LyricStageMath.projectPerspective(x, halfH * 0.78f, z, focal, cx, cy)
                val depthT = ((z - 160f) / 1340f).coerceIn(0f, 1f)
                val alpha = (1f - depthT) * 0.85f + 0.08f
                val col = if (i % 3 == 0) cover.palette.accent else cover.palette.glow
                drawLine(
                    color = col.copy(alpha = alpha * 0.28f),
                    start = Offset(pTop[0], pTop[1]),
                    end = Offset(pBot[0], pBot[1]),
                    strokeWidth = max(4f, 58f * pTop[2]),
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = col.copy(alpha = alpha),
                    start = Offset(pTop[0], pTop[1]),
                    end = Offset(pBot[0], pBot[1]),
                    strokeWidth = max(2f, 10f * pTop[2]),
                    cap = StrokeCap.Round,
                )
            }

            // 中央消失点光核
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(Color.White.copy(alpha = 0.55f), cover.palette.glow.copy(alpha = 0.2f), Color.Transparent),
                    center = Offset(cx, cy),
                    radius = min(w, h) * 0.16f,
                ),
                radius = min(w, h) * 0.16f,
                center = Offset(cx, cy),
            )
        }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = if (isWide) 76.dp else 90.dp, bottom = if (isWide) 102.dp else 118.dp, start = 20.dp, end = 20.dp),
        ) {
            val indices = LyricStageMath.stageWindowIndices(curIndex, lines.size, 3)
            indices.forEach { idx ->
                val line = lines[idx]
                val offset = idx - curIndex
                val isCurrent = offset == 0
                val dist = abs(offset)
                Box(
                    modifier = Modifier.fillMaxSize().zIndex(50f - dist),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(if (isCurrent) 0.94f else if (isWide) 0.66f else 0.84f)
                            .graphicsLayer {
                                val baseY = if (isWide) 70.dp.toPx() else 82.dp.toPx()
                                if (isCurrent) {
                                    val enter = LyricStageMath.enterEnvelope(posProvider(), line.beginMs, 360L)
                                    scaleX = 0.80f + 0.20f * enter
                                    scaleY = scaleX
                                    alpha = enter
                                    rotationX = (1f - enter) * -12f
                                    translationY = (1f - enter) * 26.dp.toPx()
                                } else {
                                    scaleX = (1f - dist * 0.13f).coerceAtLeast(0.62f)
                                    scaleY = scaleX
                                    alpha = (1f - dist * 0.26f).coerceAtLeast(0.22f)
                                    rotationX = -offset * 11f
                                    rotationY = offset * 3f
                                    translationY = offset * baseY
                                }
                            }
                            .clip(RoundedCornerShape(18.dp))
                            .background(if (isCurrent) Color(0xD912162B) else Color(0x8812162B))
                            .border(
                                width = 1.dp,
                                color = if (isCurrent) cover.palette.secondary.copy(alpha = 0.7f) else Color.White.copy(alpha = 0.12f),
                                shape = RoundedCornerShape(18.dp),
                            )
                            .clickable { onSeek(idx) }
                            .padding(horizontal = 18.dp, vertical = if (isCurrent) 18.dp else 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (isCurrent) {
                            val effEnd = LyricStageMath.effectiveEndMs(lines, idx)
                            SweepLyricText(
                                text = line.text,
                                style = stageLyricStyle(if (isWide) 30f else 24f, FontWeight.ExtraBold),
                                sweepProvider = { LyricStageMath.sweepOverallProgress(line, posProvider(), LyricStageMath.sweepEndMs(lines, idx)) },
                                pixelFracProvider = { lay -> sweepPixelFraction(line, posProvider(), LyricStageMath.sweepEndMs(lines, idx), lay, 0f) },
                                unsungColor = Color(0xFF8EA2D6).copy(alpha = 0.55f),
                                sungColors = listOf(Color.White, cover.palette.secondary, cover.palette.accent),
                            )
                        } else {
                            Text(
                                text = line.text,
                                color = Color(0xFFC8D6FF),
                                fontSize = if (isWide) 17.sp else 15.sp,
                                fontWeight = FontWeight.Medium,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}
