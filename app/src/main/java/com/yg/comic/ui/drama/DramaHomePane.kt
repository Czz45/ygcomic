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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import coil3.compose.AsyncImage
import com.yg.comic.source.hongguo.DramaCard
import com.yg.comic.source.hongguo.HongguoDramaProvider
import com.yg.comic.ui.components.LargeTitle
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType

/** 首页「短剧」Tab：红果/番茄短剧真实片源推荐流，支持分类 + 滑到底自动加载。 */
@Composable
internal fun DramaHomePane(
    nav: NavController,
    bottomClearance: Dp,
    modifier: Modifier = Modifier,
    vm: DramaFeedViewModel = viewModel { DramaFeedViewModel() },
) {
    val state by vm.state.collectAsState()
    var keyword by rememberSaveable { mutableStateOf("") }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { vm.loadIfEmpty() }

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(bottom = bottomClearance + 24.dp),
    ) {
        item { LargeTitle(title = "短剧") }
        item {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextField(
                    value = keyword,
                    onValueChange = { keyword = it },
                    label = "搜索短剧名 / 题材",
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        val q = keyword.trim()
                        if (q.isNotBlank()) {
                            nav.navigate("drama_search?key=${android.net.Uri.encode(q)}")
                            keyboard?.hide()
                        }
                    }),
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Button(
                    colors = ButtonDefaults.buttonColorsPrimary(),
                    onClick = {
                        val q = keyword.trim()
                        if (q.isNotBlank()) {
                            nav.navigate("drama_search?key=${android.net.Uri.encode(q)}")
                            keyboard?.hide()
                        }
                    },
                ) { Text("搜索") }
            }
        }
        item {
            LazyRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items(HongguoDramaProvider.CATEGORIES, key = { it.key }) { cat ->
                    DramaChip(label = cat.label, selected = state.categoryKey == cat.key) {
                        vm.load(cat.key)
                    }
                }
            }
        }
        item {
            Text(
                "红果短剧 · 全量分集在线播放",
                fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
            )
        }

        if (state.loading && state.books.isEmpty()) {
            item {
                Text(
                    "正在加载短剧…",
                    fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 18.dp),
                )
            }
        }
        if (state.books.isEmpty() && !state.loading) {
            item {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        state.error.ifBlank { "暂无短剧" },
                        fontSize = MiuixTheme.textStyles.body2.fontSize,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(colors = ButtonDefaults.buttonColorsPrimary(), onClick = { vm.refresh() }) { Text("重试") }
                }
            }
        } else {
            items(state.books.chunked(2), key = { row -> row.joinToString("|") { it.seriesId } }) { row ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
                    row.forEach { card ->
                        Box(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                            DramaCoverCard(card = card) {
                                nav.navigate("drama_detail/${card.seriesId}")
                            }
                        }
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f).padding(horizontal = 4.dp))
                }
            }
        }

        if (state.books.isNotEmpty() && !state.loading) {
            item(key = "drama_footer") {
                Box(
                    Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    when {
                        state.loadingMore -> Text(
                            "正在加载更多…",
                            fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        state.appendError.isNotBlank() -> Text(
                            state.appendError,
                            fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                            color = MiuixTheme.colorScheme.primary,
                            modifier = Modifier.clickable { vm.loadMore() },
                        )
                        state.hasMore && state.categoryKey != "home" -> {
                            Text(
                                "继续上滑加载更多",
                                fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                                color = MiuixTheme.colorScheme.primary,
                            )
                            LaunchedEffect(state.books.size, state.hasMore) { vm.loadMore() }
                        }
                        else -> Text(
                            "已经到底了",
                            fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DramaChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .padding(end = 8.dp)
            .clip(RoundedCornerShape(50))
            .background(
                if (selected) MiuixTheme.colorScheme.primary.copy(alpha = 0.16f)
                else MiuixTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
            )
            .clickable { onClick() },
    ) {
        Text(
            text = label,
            fontSize = MiuixTheme.textStyles.footnote1.fontSize,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            color = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

@Composable
internal fun DramaCoverCard(card: DramaCard, onClick: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        pressFeedbackType = PressFeedbackType.Sink,
        onClick = onClick,
    ) {
        Column(Modifier.fillMaxWidth().padding(8.dp)) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(3f / 4f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MiuixTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                if (card.cover.isBlank()) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.10f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            card.title.take(1).ifBlank { "剧" },
                            fontSize = 34.sp,
                            fontWeight = FontWeight.Bold,
                            color = MiuixTheme.colorScheme.primary.copy(alpha = 0.55f),
                        )
                    }
                } else {
                    AsyncImage(
                        model = card.cover,
                        contentDescription = card.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                if (card.episodeText.isNotBlank()) {
                    Box(
                        Modifier
                            .align(Alignment.BottomEnd)
                            .padding(6.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.62f))
                            .padding(horizontal = 6.dp, vertical = 3.dp),
                    ) {
                        Text(card.episodeText, fontSize = 10.sp, color = androidx.compose.ui.graphics.Color.White, maxLines = 1)
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                card.title,
                fontSize = MiuixTheme.textStyles.body1.fontSize,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                color = MiuixTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                listOf(card.section, card.heatText, card.tags.firstOrNull().orEmpty())
                    .filter { it.isNotBlank() }.distinct().joinToString(" · "),
                fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            if (card.tags.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    card.tags.take(2).forEach { tag ->
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.10f))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Text(
                                tag,
                                fontSize = 10.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = MiuixTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        }
    }
}