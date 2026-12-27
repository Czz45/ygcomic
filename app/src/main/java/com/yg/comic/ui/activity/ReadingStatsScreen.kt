package com.yg.comic.ui.activity

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.yg.comic.data.ActivityKind
import com.yg.comic.data.ActivityWork
import com.yg.comic.data.ReadingActivityStore
import com.yg.comic.data.ReadingSnapshot
import com.yg.comic.data.formatActivityDuration
import com.yg.comic.data.formatActivityDurationShort
import com.yg.comic.data.heatmapLevel
import com.yg.comic.ui.components.LargeTitle
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

private const val HEATMAP_WEEKS = 53

private fun kindColor(kind: ActivityKind, primary: Color): Color = when (kind) {
    ActivityKind.NOVEL -> primary
    ActivityKind.COMIC -> Color(0xFFF59E0B)
    ActivityKind.AUDIOBOOK -> Color(0xFF10B981)
    ActivityKind.ANIME -> Color(0xFF8B5CF6)
    ActivityKind.MUSIC -> Color(0xFFEC4899)
    ActivityKind.SHORT_DRAMA -> Color(0xFF3B82F6)
}

/** 阅读时长与热点统计：只看真实阅读 / 收听 / 播放时长，按作品与日期展开。 */
@Composable
fun ReadingStatsScreen(
    store: ReadingActivityStore,
    onBack: () -> Unit,
    onOpenWork: (ActivityWork) -> Unit = {},
) {
    val snapshot by store.snapshot.collectAsStateWithLifecycle()
    val today = LocalDate.now()
    val todayMs = snapshot.msOn(today)
    val todayWorks = snapshot.daily.count { it.day == today.toString() && it.ms > 0L }
    var selectedDay by remember { mutableStateOf(today) }
    val ranked = remember(snapshot.works) { snapshot.works.filter { it.totalMs > 0L }.sortedByDescending { it.totalMs } }

    Column(Modifier.fillMaxSize()) {
        LargeTitle(title = "观看时长", onBack = onBack)
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 30.dp),
        ) {
            item(key = "summary") {
                StatsSummaryCard(
                    todayMs = todayMs,
                    todayWorks = todayWorks,
                    totalMs = snapshot.totalMs,
                    streakDays = snapshot.streakDays,
                    workCount = snapshot.works.size,
                )
            }
            item(key = "heatmap") {
                HeatmapCard(
                    snapshot = snapshot,
                    selectedDay = selectedDay,
                    onSelectDay = { selectedDay = it },
                )
            }
            item(key = "week") {
                LastSevenDaysCard(snapshot)
            }
            item(key = "kinds") {
                KindBreakdownCard(snapshot)
            }
            item(key = "ranking_header") {
                Text(
                    text = "作品时长排行",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 6.dp),
                )
            }
            if (ranked.isEmpty()) {
                item(key = "ranking_empty") {
                    Text(
                        text = "开始阅读小说 / 漫画，或播放听书、音乐、番剧后，这里会按作品统计真实时长。",
                        fontSize = 13.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    )
                }
            } else {
                itemsIndexed(ranked.take(30), key = { _, w -> "rank_${w.workKey}" }) { index, work ->
                    RankRow(rank = index + 1, work = work, totalMs = snapshot.totalMs) { onOpenWork(work) }
                }
                if (ranked.size > 30) {
                    item(key = "ranking_more") {
                        Text(
                            text = "仅展示前 30 部，其余可在阅读与播放历史中查看",
                            fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatsSummaryCard(todayMs: Long, todayWorks: Int, totalMs: Long, streakDays: Int, workCount: Int) {
    val primary = MiuixTheme.colorScheme.primary
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(
                Brush.linearGradient(
                    listOf(
                        primary.copy(alpha = 0.20f),
                        MiuixTheme.colorScheme.surfaceContainerHigh,
                    )
                )
            )
            .border(1.dp, primary.copy(alpha = 0.18f), RoundedCornerShape(20.dp))
            .padding(18.dp),
    ) {
        Text(
            "今日观看 / 收听",
            fontSize = 12.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = formatActivityDuration(todayMs),
                fontSize = 30.sp,
                fontWeight = FontWeight.Bold,
                color = MiuixTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = if (todayWorks > 0) "涉及 $todayWorks 部作品" else "暂停或离开页面时不计时",
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(bottom = 5.dp),
            )
        }
        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SummaryTile("累计时长", formatActivityDuration(totalMs), Modifier.weight(1f))
            SummaryTile("连续记录", if (streakDays > 0) "$streakDays 天" else "0 天", Modifier.weight(1f))
            SummaryTile("作品数", "$workCount 部", Modifier.weight(1f))
        }
    }
}

@Composable
private fun SummaryTile(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(MiuixTheme.colorScheme.surface.copy(alpha = 0.55f))
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 1,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = value,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = MiuixTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun HeatmapCard(
    snapshot: ReadingSnapshot,
    selectedDay: LocalDate,
    onSelectDay: (LocalDate) -> Unit,
) {
    val primary = MiuixTheme.colorScheme.primary
    val onSurface = MiuixTheme.colorScheme.onSurface
    val cell = 10.dp
    val gap = 3.dp
    val density = LocalDensity.current
    val cellPx = with(density) { cell.toPx() }
    val gapPx = with(density) { gap.toPx() }
    val today = LocalDate.now()
    val weekStart = today.minusDays((today.dayOfWeek.value - 1).toLong())
    val gridStart = weekStart.minusWeeks((HEATMAP_WEEKS - 1).toLong())
    val dailyTotals = remember(snapshot.daily) {
        snapshot.daily.groupBy { it.day }.mapValues { entry -> entry.value.sumOf { it.ms } }
    }
    val maxDayMs = remember(dailyTotals, gridStart) {
        dailyTotals.entries.sumOf { (day, ms) ->
            val date = runCatching { LocalDate.parse(day) }.getOrNull()
            if (date != null && !date.isBefore(gridStart) && !date.isAfter(today)) ms else 0L
        }.coerceAtLeast(1L)
    }
    val emptyColor = onSurface.copy(alpha = 0.08f)
    val levelColors = remember(primary) {
        listOf(
            primary.copy(alpha = 0.26f),
            primary.copy(alpha = 0.48f),
            primary.copy(alpha = 0.72f),
            primary,
        )
    }
    val scroll = rememberScrollState()

    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(MiuixTheme.colorScheme.surfaceContainerHigh)
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("年度热点图", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = onSurface)
                Text(
                    "近一年 · 点击任意格子查看当天明细",
                    fontSize = 11.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            Text(
                "${gridStart.monthValue}月${gridStart.dayOfMonth}日 起",
                fontSize = 11.sp,
                color = primary,
            )
        }
        Spacer(Modifier.height(12.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(scroll),
        ) {
            val gridWidth = (cell + gap) * HEATMAP_WEEKS - gap
            val gridHeight = (cell + gap) * 7 - gap
            Canvas(
                modifier = Modifier
                    .width(gridWidth)
                    .height(gridHeight)
                    .pointerInput(gridStart, today, cellPx, gapPx) {
                        detectTapGestures { pos ->
                            val col = (pos.x / (cellPx + gapPx)).toInt()
                            val row = (pos.y / (cellPx + gapPx)).toInt()
                            if (col in 0 until HEATMAP_WEEKS && row in 0..6) {
                                val date = gridStart.plusDays(col * 7L + row)
                                if (!date.isAfter(today)) onSelectDay(date)
                            }
                        }
                    },
            ) {
                val radius = CornerRadius(2.5.dp.toPx(), 2.5.dp.toPx())
                for (col in 0 until HEATMAP_WEEKS) {
                    for (row in 0..6) {
                        val date = gridStart.plusDays(col * 7L + row)
                        if (date.isAfter(today)) continue
                        val ms = dailyTotals[date.toString()] ?: 0L
                        val level = heatmapLevel(ms, maxDayMs)
                        val color = if (level == 0) emptyColor else levelColors[level - 1]
                        val topLeft = Offset(col * (cellPx + gapPx), row * (cellPx + gapPx))
                        drawRoundRect(
                            color = color,
                            topLeft = topLeft,
                            size = Size(cellPx, cellPx),
                            cornerRadius = radius,
                        )
                        if (date == selectedDay) {
                            drawRoundRect(
                                color = onSurface.copy(alpha = 0.9f),
                                topLeft = topLeft,
                                size = Size(cellPx, cellPx),
                                cornerRadius = radius,
                                style = Stroke(width = 1.5.dp.toPx()),
                            )
                        }
                    }
                }
            }
        }
        LaunchedEffect(Unit) {
            delay(80)
            scroll.scrollTo(scroll.maxValue.coerceAtLeast(0))
        }
        Spacer(Modifier.height(10.dp))
        // 选中日期明细
        val dayMs = snapshot.msOn(selectedDay)
        val byKind = snapshot.dailyByKind(selectedDay.toString())
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(MiuixTheme.colorScheme.surface.copy(alpha = 0.6f))
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = selectedDay.format(DateTimeFormatter.ofPattern("M月d日")),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = onSurface,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (dayMs > 0L) "共 ${formatActivityDuration(dayMs)}" else "没有记录",
                    fontSize = 12.sp,
                    color = if (dayMs > 0L) primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            if (byKind.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    byKind.entries.sortedByDescending { it.value }.forEach { (kind, ms) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier
                                    .size(8.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(kindColor(kind, primary)),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "${kind.label} ${formatActivityDurationShort(ms)}",
                                fontSize = 11.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "少",
                fontSize = 11.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Spacer(Modifier.width(5.dp))
            Box(
                Modifier
                    .size(10.dp)
                    .clip(RoundedCornerShape(2.5.dp))
                    .background(emptyColor),
            )
            levelColors.forEach { color ->
                Spacer(Modifier.width(3.dp))
                Box(
                    Modifier
                        .size(10.dp)
                        .clip(RoundedCornerShape(2.5.dp))
                        .background(color),
                )
            }
            Spacer(Modifier.width(5.dp))
            Text(
                "多",
                fontSize = 11.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Spacer(Modifier.weight(1f))
            Text(
                "单位：观看 / 收听时长（含听歌）",
                fontSize = 11.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.8f),
            )
        }
    }
}

@Composable
private fun LastSevenDaysCard(snapshot: ReadingSnapshot) {
    val days = snapshot.last7Days
    val maxMs = days.maxOfOrNull { it.second }?.coerceAtLeast(1L) ?: 1L
    val primary = MiuixTheme.colorScheme.primary
    val dayLabels = listOf("一", "二", "三", "四", "五", "六", "日")
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(MiuixTheme.colorScheme.surfaceContainerHigh)
            .padding(16.dp),
    ) {
        Text(
            "最近 7 天",
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = MiuixTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(12.dp))
        Row(
            Modifier.fillMaxWidth().height(112.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            days.forEach { (date, ms) ->
                val fraction = (ms.toFloat() / maxMs.toFloat()).coerceIn(0f, 1f)
                Column(
                    Modifier.weight(1f).fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Bottom,
                ) {
                    Text(
                        text = if (ms > 0L) formatActivityDurationShort(ms) else "",
                        fontSize = 10.sp,
                        color = primary,
                        maxLines = 1,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(2.dp))
                    val barHeight = (4f + 62f * fraction).coerceAtMost(68f).dp
                    val isToday = date == LocalDate.now()
                    Box(
                        Modifier
                            .width(16.dp)
                            .height(barHeight)
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (ms > 0L) primary.copy(alpha = if (isToday) 0.95f else 0.6f) else primary.copy(alpha = 0.12f)),
                    )
                    Spacer(Modifier.height(5.dp))
                    Text(
                        text = dayLabels[date.dayOfWeek.value - 1],
                        fontSize = 11.sp,
                        fontWeight = if (isToday) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (isToday) primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    Text(
                        text = "${date.monthValue}/${date.dayOfMonth}",
                        fontSize = 9.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.75f),
                    )
                }
            }
        }
    }
}

@Composable
private fun KindBreakdownCard(snapshot: ReadingSnapshot) {
    val primary = MiuixTheme.colorScheme.primary
    val total = snapshot.totalMs
    val kinds = ActivityKind.entries.map { kind ->
        Triple(kind, snapshot.kindMs(kind), snapshot.kindWorks(kind))
    }.sortedByDescending { it.second }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(MiuixTheme.colorScheme.surfaceContainerHigh)
            .padding(16.dp),
    ) {
        Text(
            "内容类型分布",
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = MiuixTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(10.dp))
        if (total <= 0L) {
            Text(
                "还没有时长数据",
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        } else {
            kinds.filter { it.second > 0L }.forEach { (kind, ms, count) ->
                val fraction = (ms.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                val color = kindColor(kind, primary)
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .size(8.dp)
                            .clip(RoundedCornerShape(50))
                            .background(color),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = kind.label,
                        fontSize = 13.sp,
                        color = MiuixTheme.colorScheme.onSurface,
                        modifier = Modifier.width(38.dp),
                    )
                    Text(
                        text = "$count 部",
                        fontSize = 11.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.width(38.dp),
                    )
                    Box(
                        Modifier
                            .weight(1f)
                            .height(8.dp)
                            .clip(RoundedCornerShape(50))
                            .background(color.copy(alpha = 0.14f)),
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth(fraction)
                                .height(8.dp)
                                .clip(RoundedCornerShape(50))
                                .background(color),
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = "${(fraction * 100f).roundToInt()}% · ${formatActivityDuration(ms)}",
                        fontSize = 11.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun RankRow(rank: Int, work: ActivityWork, totalMs: Long, onClick: () -> Unit) {
    val primary = MiuixTheme.colorScheme.primary
    val percent = if (totalMs > 0L) (work.totalMs.toFloat() / totalMs.toFloat() * 100f).roundToInt() else 0
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "$rank",
            fontSize = 14.sp,
            fontWeight = if (rank <= 3) FontWeight.Bold else FontWeight.Normal,
            color = if (rank <= 3) primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.width(24.dp),
        )
        Box(
            Modifier
                .size(width = 36.dp, height = 48.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(primary.copy(alpha = 0.18f)),
            contentAlignment = Alignment.Center,
        ) {
            if (!work.cover.isNullOrBlank()) {
                AsyncImage(
                    model = work.cover,
                    contentDescription = null,
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Text(
                    text = work.kind.label.take(1),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = primary,
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = work.title.ifBlank { "未命名" },
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = MiuixTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = buildString {
                    append(work.kind.label)
                    if (percent > 0) append(" · 占 $percent%")
                    if (work.progressText.isNotBlank()) append(" · ${work.progressText}")
                },
                fontSize = 11.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = formatActivityDuration(work.totalMs),
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = primary,
            maxLines = 1,
        )
    }
}