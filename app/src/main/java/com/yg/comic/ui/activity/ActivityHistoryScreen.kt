package com.yg.comic.ui.activity

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoStories
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.yg.comic.data.ActivityKind
import com.yg.comic.data.ActivityWork
import com.yg.comic.data.ReadingActivityStore
import com.yg.comic.data.ReadingSnapshot
import com.yg.comic.data.formatActivityDuration
import com.yg.comic.ui.components.LargeTitle
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

private fun kindIcon(kind: ActivityKind): ImageVector = when (kind) {
    ActivityKind.NOVEL -> Icons.Filled.AutoStories
    ActivityKind.COMIC -> Icons.Filled.PhotoLibrary
    ActivityKind.AUDIOBOOK -> Icons.Filled.Headphones
    ActivityKind.ANIME -> Icons.Filled.Movie
    ActivityKind.MUSIC -> Icons.Filled.LibraryMusic
    ActivityKind.SHORT_DRAMA -> Icons.Filled.MenuBook
}

private fun openCountLabel(work: ActivityWork): String =
    if (work.openCount > 0) "打开 ${work.openCount} 次" else ""

private fun relativeTime(ms: Long): String {
    if (ms <= 0L) return ""
    val now = System.currentTimeMillis()
    val diff = (now - ms).coerceAtLeast(0L)
    if (diff < 60_000L) return "刚刚"
    val zone = ZoneId.systemDefault()
    val date = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
    val today = LocalDate.now()
    val hm = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
    return when {
        date == today -> "今天 ${Instant.ofEpochMilli(ms).atZone(zone).format(hm)}"
        date == today.minusDays(1) -> "昨天 ${Instant.ofEpochMilli(ms).atZone(zone).format(hm)}"
        date.year == today.year -> "${date.monthValue}月${date.dayOfMonth}日"
        else -> "${date.year}年${date.monthValue}月${date.dayOfMonth}日"
    }
}

private fun sectionOf(lastAt: Long): String {
    if (lastAt <= 0L) return "更早"
    val date = Instant.ofEpochMilli(lastAt).atZone(ZoneId.systemDefault()).toLocalDate()
    val today = LocalDate.now()
    val days = java.time.temporal.ChronoUnit.DAYS.between(date, today)
    return when {
        days <= 0L -> "今天"
        days == 1L -> "昨天"
        days <= 7L -> "近 7 天"
        else -> "更早"
    }
}

/** 阅读与播放历史：小说、漫画、听书、音乐、番剧、短剧全部汇在这里。 */
@Composable
fun ActivityHistoryScreen(
    store: ReadingActivityStore,
    onBack: () -> Unit,
    onOpenWork: (ActivityWork) -> Unit,
) {
    val snapshot by store.snapshot.collectAsStateWithLifecycle()
    var filter by remember { mutableStateOf<ActivityKind?>(null) }
    val allWorks = snapshot.works
    val availableKinds = remember(allWorks) {
        ActivityKind.entries.filter { kind -> allWorks.any { it.kind == kind } }
    }
    val filtered = remember(allWorks, filter) {
        if (filter == null) allWorks else allWorks.filter { it.kind == filter }
    }
    val sections = remember(filtered) {
        listOf("今天", "昨天", "近 7 天", "更早").map { label ->
            label to filtered.filter { sectionOf(it.lastAt) == label }
        }.filter { it.second.isNotEmpty() }
    }

    Column(Modifier.fillMaxSize()) {
        LargeTitle(title = "阅读与播放历史", onBack = onBack)
        if (allWorks.isEmpty()) {
            EmptyHistory()
            return@Column
        }
        HistorySummary(snapshot, allWorks.size)
        KindFilterRow(availableKinds, filter) { filter = it }
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 28.dp),
        ) {
            sections.forEach { (label, list) ->
                item(key = "header_$label") {
                    Text(
                        text = label,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 6.dp),
                    )
                }
                items(list, key = { it.workKey }) { work ->
                    HistoryRow(work = work, onClick = { onOpenWork(work) })
                }
            }
        }
    }
}

@Composable
private fun HistorySummary(snapshot: ReadingSnapshot, count: Int) {
    val primary = MiuixTheme.colorScheme.primary
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(
                Brush.linearGradient(
                    listOf(
                        primary.copy(alpha = 0.14f),
                        MiuixTheme.colorScheme.surfaceContainerHigh,
                    )
                )
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                "共 $count 部作品",
                fontWeight = FontWeight.SemiBold,
                fontSize = 16.sp,
                color = MiuixTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                "累计 ${formatActivityDuration(snapshot.totalMs)} · 连续 ${snapshot.streakDays} 天",
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        Text(
            "只记录真实阅读 / 播放",
            fontSize = 11.sp,
            color = primary,
        )
    }
}

@Composable
private fun KindFilterRow(
    kinds: List<ActivityKind>,
    selected: ActivityKind?,
    onSelect: (ActivityKind?) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterPill(label = "全部", selected = selected == null) { onSelect(null) }
        kinds.forEach { kind ->
            FilterPill(label = kind.label, selected = selected == kind) { onSelect(kind) }
        }
    }
}

@Composable
private fun FilterPill(label: String, selected: Boolean, onClick: () -> Unit) {
    val primary = MiuixTheme.colorScheme.primary
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) primary else MiuixTheme.colorScheme.surfaceContainerHigh)
            .border(
                1.dp,
                if (selected) primary else MiuixTheme.colorScheme.outline.copy(alpha = 0.25f),
                RoundedCornerShape(50),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) MiuixTheme.colorScheme.onPrimary else MiuixTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun HistoryRow(work: ActivityWork, onClick: () -> Unit) {
    val primary = MiuixTheme.colorScheme.primary
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(width = 48.dp, height = 64.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(
                    Brush.linearGradient(
                        listOf(
                            primary.copy(alpha = 0.28f),
                            MiuixTheme.colorScheme.surfaceContainerHigh,
                        )
                    )
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (!work.cover.isNullOrBlank()) {
                AsyncImage(
                    model = work.cover,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    imageVector = kindIcon(work.kind),
                    contentDescription = null,
                    tint = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.72f),
                    modifier = Modifier.size(24.dp),
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = work.title.ifBlank { "未命名" },
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(6.dp))
                Box(
                    Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .background(primary.copy(alpha = 0.13f))
                        .padding(horizontal = 6.dp, vertical = 1.dp),
                ) {
                    Text(
                        text = work.kind.label,
                        fontSize = 10.sp,
                        color = primary,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
            Spacer(Modifier.height(3.dp))
            val detail = listOf(work.subtitle, work.progressText)
                .filter { it.isNotBlank() }
                .distinct()
                .joinToString(" · ")
            if (detail.isNotBlank()) {
                Text(
                    text = detail,
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(3.dp))
            val meta = buildList {
                relativeTime(work.lastAt).takeIf { it.isNotBlank() }?.let(::add)
                if (work.totalMs > 0L) add("累计 ${formatActivityDuration(work.totalMs)}")
                openCountLabel(work).takeIf { it.isNotBlank() }?.let(::add)
            }.joinToString(" · ")
            Text(
                text = meta,
                fontSize = 11.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.82f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun EmptyHistory() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                imageVector = Icons.Filled.History,
                contentDescription = null,
                tint = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.5f),
                modifier = Modifier.size(48.dp),
            )
            Spacer(Modifier.height(10.dp))
            Text(
                "还没有阅读或播放记录",
                fontSize = 15.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "打开小说、漫画、听书、音乐或番剧后会自动出现在这里",
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.78f),
            )
        }
    }
}