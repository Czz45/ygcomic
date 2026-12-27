package com.yg.comic.ui.drama

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.yg.comic.source.hongguo.DramaDetail
import com.yg.comic.source.hongguo.DramaEpisode
import com.yg.comic.source.hongguo.HongguoDramaProvider
import com.yg.comic.ui.components.LargeTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 短剧详情：openhongguo 全量分集 + 内存缓存秒开，失败时回退红果官网前 3 集。 */
@Composable
fun DramaDetailScreen(
    seriesId: String,
    onBack: () -> Unit,
    onPlay: (DramaEpisode) -> Unit,
) {
    var detail by remember(seriesId) { mutableStateOf(HongguoDramaProvider.cachedDetail(seriesId)) }
    var loading by remember(seriesId) { mutableStateOf(detail == null) }
    var error by remember(seriesId) { mutableStateOf("") }
    var reloadKey by remember(seriesId) { mutableStateOf(0) }

    LaunchedEffect(seriesId, reloadKey) {
        loading = detail == null
        error = ""
        val result = runCatching { withContext(Dispatchers.IO) { HongguoDramaProvider.loadDetail(seriesId) } }
        result.onSuccess { detail = it; loading = false }
            .onFailure { if (detail == null) error = it.message ?: "加载失败"; loading = false }
    }

    Column(Modifier.fillMaxSize()) {
        LargeTitle(title = "短剧详情", onBack = onBack)
        val d = detail
        when {
            loading && d == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("正在加载短剧详情…", color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
            d == null -> Column(
                Modifier.fillMaxSize().padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(error.ifBlank { "短剧加载失败" }, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                Spacer(Modifier.height(12.dp))
                Button(colors = ButtonDefaults.buttonColorsPrimary(), onClick = { reloadKey++ }) { Text("重试") }
            }
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
            ) {
                item {
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 14.dp)) {
                        Box(
                            Modifier
                                .width(126.dp)
                                .aspectRatio(3f / 4f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MiuixTheme.colorScheme.surfaceVariant),
                        ) {
                            if (d.card.cover.isNotBlank()) {
                                AsyncImage(
                                    model = d.card.cover,
                                    contentDescription = d.card.title,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                d.card.title,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold,
                                color = MiuixTheme.colorScheme.onSurface,
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                listOf(
                                    d.card.episodeText.ifBlank { "全${d.totalEpisodes}集" },
                                    if (d.score.isNotBlank()) "评分 ${d.score}" else "",
                                    d.card.heatText,
                                ).filter { it.isNotBlank() }.joinToString(" · "),
                                fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                            if (d.card.tags.isNotEmpty()) {
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    d.card.tags.take(6).joinToString(" / "),
                                    fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                                    color = MiuixTheme.colorScheme.primary,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (d.actors.isNotEmpty()) {
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    "演员：" + d.actors.take(6).joinToString("、"),
                                    fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
                if (d.card.intro.isNotBlank()) {
                    item {
                        Text(
                            "简介",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MiuixTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(bottom = 6.dp),
                        )
                        Text(
                            d.card.intro,
                            fontSize = MiuixTheme.textStyles.body2.fontSize,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            lineHeight = 22.sp,
                            modifier = Modifier.padding(bottom = 16.dp),
                        )
                    }
                }
                item {
                    Row(
                        Modifier.fillMaxWidth().padding(bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "选集",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MiuixTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            "可播 ${d.playableEpisodes} / 共 ${d.totalEpisodes} 集",
                            fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
                if (d.episodes.isEmpty()) {
                    item {
                        Text(
                            "当前片源暂无可播分集，稍后再试",
                            fontSize = MiuixTheme.textStyles.body2.fontSize,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                } else {
                    items(d.episodes.chunked(3), key = { row -> row.joinToString("_") { it.vid } }) { row ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 5.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            row.forEach { ep ->
                                Box(
                                    Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.12f))
                                        .clickable { onPlay(ep) }
                                        .padding(vertical = 12.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            Icons.Filled.PlayArrow,
                                            contentDescription = null,
                                            tint = MiuixTheme.colorScheme.primary,
                                        )
                                        Text(
                                            "第${ep.index}集",
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = MiuixTheme.colorScheme.primary,
                                        )
                                    }
                                }
                            }
                            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                    if (d.totalEpisodes > d.playableEpisodes) {
                        item {
                            Text(
                                "共 ${d.playableEpisodes} 集可在线播放，其余分集当前片源暂不可播。",
                                fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                lineHeight = 19.sp,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}