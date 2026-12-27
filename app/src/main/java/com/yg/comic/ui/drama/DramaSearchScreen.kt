package com.yg.comic.ui.drama

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yg.comic.ui.components.LargeTitle
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 短剧搜索结果页：关键词搜索 + 双列封面网格 + 滑到底翻页，缺失封面/热度自动补全。 */
@Composable
fun DramaSearchScreen(
    initialQuery: String,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
) {
    val vm: DramaSearchViewModel = viewModel { DramaSearchViewModel() }
    val state by vm.state.collectAsState()
    var input by rememberSaveable { mutableStateOf(initialQuery) }
    val keyboard = LocalSoftwareKeyboardController.current

    LaunchedEffect(initialQuery) {
        val q = initialQuery.trim()
        if (q.isNotBlank() && state.keyword != q) vm.search(q)
    }

    Column(Modifier.fillMaxSize()) {
        LargeTitle(title = "短剧搜索", onBack = onBack)
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextField(
                value = input,
                onValueChange = { input = it },
                label = "搜索短剧名 / 题材",
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = {
                    val q = input.trim()
                    if (q.isNotBlank()) {
                        keyboard?.hide()
                        vm.search(q)
                    }
                }),
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Button(
                colors = ButtonDefaults.buttonColorsPrimary(),
                onClick = {
                    val q = input.trim()
                    if (q.isNotBlank()) {
                        keyboard?.hide()
                        vm.search(q)
                    }
                },
            ) { Text("搜索") }
        }

        val pendingInitial = initialQuery.isNotBlank() && state.keyword.isBlank() && state.books.isEmpty()
        when {
            state.loading || pendingInitial -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    "正在搜索短剧…",
                    fontSize = MiuixTheme.textStyles.body2.fontSize,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            state.error.isNotBlank() && state.books.isEmpty() -> Column(
                Modifier.fillMaxSize().padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    state.error,
                    fontSize = MiuixTheme.textStyles.body2.fontSize,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Spacer(Modifier.height(12.dp))
                Button(colors = ButtonDefaults.buttonColorsPrimary(), onClick = { vm.retry() }) { Text("重试") }
            }
            state.books.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    if (state.keyword.isBlank()) "输入关键词搜索短剧" else "没有找到相关短剧，换个关键词试试",
                    fontSize = MiuixTheme.textStyles.body2.fontSize,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize().weight(1f),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 32.dp),
            ) {
                item(key = "drama_search_count") {
                    Text(
                        "搜索“${state.keyword}” · 已找到 ${state.books.size} 部",
                        fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                    )
                }
                items(
                    state.books.chunked(2),
                    key = { row -> row.joinToString("|") { it.seriesId } },
                ) { row ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                        row.forEach { card ->
                            Box(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                                DramaCoverCard(card = card) { onOpen(card.seriesId) }
                            }
                        }
                        if (row.size == 1) Spacer(Modifier.weight(1f).padding(horizontal = 4.dp))
                    }
                }
                item(key = "drama_search_footer") {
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
                                modifier = Modifier.clickable { vm.retry() },
                            )
                            state.hasMore -> {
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
}