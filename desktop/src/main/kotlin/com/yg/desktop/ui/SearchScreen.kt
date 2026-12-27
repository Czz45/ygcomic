package com.yg.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yg.desktop.AppState
import com.yg.desktop.model.SearchResult
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Surface
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.preference.WindowDropdownPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Suppress("DEPRECATION")
@Composable
fun SearchScreen(state: AppState) {
    val colors = MiuixTheme.colorScheme
    val selectedLabel = when {
        state.searchSourceUrl == "all" -> "全部书源 · ${state.sources.size}"
        else -> state.sources.firstOrNull { it.url == state.searchSourceUrl }?.name ?: "全部书源"
    }
    val sourceOptions = remember(state.sources) {
        listOf("全部书源 · ${state.sources.size}") + state.sources.map { it.name }
    }
    val sourceIndex = remember(state.searchSourceUrl, state.sources) {
        if (state.searchSourceUrl == "all") 0
        else state.sources.indexOfFirst { it.url == state.searchSourceUrl }.let { if (it >= 0) it + 1 else 0 }
    }

    Column(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(start = 32.dp, end = 32.dp, top = 28.dp, bottom = 10.dp),
        ) {
            Text("找书", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = colors.onBackground)
            Spacer(Modifier.height(5.dp))
            Text(
                "Rust 书源引擎 · 复用 Android 端内置 Legado 书源，支持聚合搜索",
                fontSize = 13.sp,
                color = colors.onBackgroundVariant,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TextField(
                value = state.searchQuery,
                onValueChange = { state.searchQuery = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                cornerRadius = 18.dp,
                label = "输入书名或作者，例如：斗罗大陆",
                useLabelAsPlaceholder = true,
                leadingIcon = {
                    Icon(
                        Icons.Filled.Search,
                        contentDescription = null,
                        tint = colors.onSurfaceVariantSummary,
                        modifier = Modifier.size(20.dp),
                    )
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { state.runSearch() }),
            )

            Surface(
                modifier = Modifier.width(210.dp),
                shape = RoundedCornerShape(18.dp),
                color = colors.surfaceContainer,
            ) {
                WindowDropdownPreference(
                    items = sourceOptions,
                    selectedIndex = sourceIndex,
                    title = selectedLabel,
                    modifier = Modifier.fillMaxWidth(),
                    insideMargin = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    maxHeight = 420.dp,
                    showValue = false,
                    onSelectedIndexChange = { index ->
                        state.searchSourceUrl = if (index == 0) "all" else state.sources.getOrNull(index - 1)?.url ?: "all"
                    },
                )
            }

            PrimaryButton(
                text = if (state.searching) "搜索中…" else "搜索",
                onClick = { state.runSearch() },
                enabled = !state.searching,
                icon = Icons.Filled.Search,
            )
        }

        val showLanding = !state.searching && state.searchResults.isEmpty() && state.searchError == null && state.searchSummary.isBlank()
        when {
            state.searching -> LoadingPane("正在搜索书源，多个源会并行请求，稍等一下…")
            showLanding -> SearchLanding(state)
            state.searchResults.isNotEmpty() -> {
                Column(Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 34.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = state.searchSummary,
                            fontSize = 12.sp,
                            color = colors.onBackgroundVariant,
                        )
                    }
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 32.dp, end = 32.dp, top = 8.dp, bottom = 28.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(state.searchResults, key = { "${it.sourceUrl}|${it.bookUrl}" }) { result ->
                            SearchResultCard(state, result)
                        }
                    }
                }
            }
            state.searchError != null -> {
                Column(
                    modifier = Modifier.fillMaxSize().padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text("没有搜到结果", fontSize = 19.sp, fontWeight = FontWeight.SemiBold, color = colors.onBackground)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = state.searchError ?: "",
                        fontSize = 13.sp,
                        color = colors.onSurfaceSecondary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.widthIn(max = 640.dp),
                        lineHeight = 20.sp,
                    )
                    Spacer(Modifier.height(18.dp))
                    SoftButton("换一本试试", onClick = { state.searchQuery = "仙逆"; state.runSearch("仙逆") })
                }
            }
        }
    }
}

@Composable
private fun SearchLanding(state: AppState) {
    val colors = MiuixTheme.colorScheme
    val suggestions = listOf("斗罗大陆", "仙逆", "诡秘之主", "凡人修仙传")
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        SurfaceCard(modifier = Modifier.width(700.dp), padding = 28) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier.size(64.dp).clip(RoundedCornerShape(20.dp)).background(colors.tertiaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.Search, contentDescription = null, tint = colors.primary, modifier = Modifier.size(30.dp))
                }
                Spacer(Modifier.height(16.dp))
                Text("搜一本书，直接开始阅读", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                Spacer(Modifier.height(8.dp))
                Text(
                    "搜索、详情、目录、正文都由仓库里的 Rust source-engine 在 Windows 上直接解析。\n点开搜索结果后自动加入资源库，并保存阅读进度。",
                    fontSize = 13.sp,
                    color = colors.onSurfaceVariantSummary,
                    textAlign = TextAlign.Center,
                    lineHeight = 20.sp,
                )
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    suggestions.forEach { keyword ->
                        SoftButton(
                            text = keyword,
                            onClick = {
                                state.searchQuery = keyword
                                state.runSearch(keyword)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchResultCard(state: AppState, result: SearchResult) {
    val colors = MiuixTheme.colorScheme
    Card(
        onClick = { state.openSearchResult(result) },
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, colors.dividerLine, RoundedCornerShape(18.dp)),
        cornerRadius = 18.dp,
        insideMargin = PaddingValues(14.dp),
        colors = CardDefaults.defaultColors(
            color = colors.surfaceContainer,
            contentColor = colors.onSurfaceContainer,
        ),
        pressFeedbackType = top.yukonga.miuix.kmp.utils.PressFeedbackType.Sink,
        showIndication = true,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CoverImage(
                url = result.coverUrl,
                title = result.name,
                modifier = Modifier.width(68.dp).height(92.dp),
                cornerRadius = 10,
            )
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = result.name,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                val meta = listOf(result.author.ifBlank { "未知作者" }, result.kind, result.wordCount)
                    .filter { it.isNotBlank() }
                    .joinToString(" · ")
                Text(
                    text = meta,
                    fontSize = 12.sp,
                    color = colors.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (result.intro.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = result.intro,
                        fontSize = 13.sp,
                        color = colors.onSurfaceSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        lineHeight = 19.sp,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Tag(text = result.sourceName.ifBlank { "未知书源" }, background = colors.tertiaryContainer, foreground = colors.primary)
                    if (result.lastChapter.isNotBlank()) {
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = "最新：${result.lastChapter}",
                            fontSize = 11.sp,
                            color = colors.onSurfaceVariantSummary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Spacer(Modifier.width(12.dp))
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.primary)
                    .padding(horizontal = 14.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("阅读", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
            }
        }
    }
}