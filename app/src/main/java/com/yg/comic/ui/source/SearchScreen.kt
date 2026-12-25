package com.yg.comic.ui.source

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import com.yg.comic.data.BookRepository
import com.yg.comic.data.ORIGIN_FANQIE
import com.yg.comic.ui.components.LargeTitle
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 单独搜索页：顶部搜索框，输入书名列关键词，在全部启用书源里「流式」搜索——
 * 每个源一返回就立刻出现在列表（边搜边出），底部显示 已搜 N/总 M 进度。
 * 番茄小说源始终最先搜、结果优先展示，滚到底可继续加载番茄更多分页。
 */
@Composable
fun SearchScreen(
    repo: BookRepository,
    onBack: () -> Unit,
    onOpenBook: (Long) -> Unit,
    onOpenDetail: (SourcedBook) -> Unit = {},
    initialKey: String? = null,
    sourceTypeFilter: Int = -1,
    vm: SearchViewModel = viewModel { SearchViewModel(repo, sourceTypeFilter) },
) {
    val results by vm.results.collectAsState()
    val searching by vm.searching.collectAsState()
    val message by vm.message.collectAsState()
    val progress by vm.progress.collectAsState()
    val sources by vm.sources.collectAsState()
    val addedKeys by vm.addedKeys.collectAsState()
    val history by vm.history.collectAsState()
    val savedKeyword by vm.savedKeyword.collectAsState()
    val fanqieHasMore by vm.fanqieHasMore.collectAsState()
    val fanqieLoadingMore by vm.fanqieLoadingMore.collectAsState()

    var keyword by remember { mutableStateOf("") }
    val keyboard = LocalSoftwareKeyboardController.current
    val submitSearch: () -> Unit = {
        if (keyword.isNotBlank()) {
            keyboard?.hide()
            vm.search(keyword)
        }
    }

    // 点击结果进详情：给该源记一次"点击"偏好信号，再交由外部打开详情。
    val openDetail: (SourcedBook) -> Unit = { sb ->
        vm.recordClick(sb.source.id)
        onOpenDetail(sb)
    }

    // 首页搜索框带 key 跳转过来：预填关键词并自动搜索一次（幂等，点进详情返回不重搜）。
    LaunchedEffect(initialKey, vm) {
        if (vm.autoSearchFromKey(initialKey)) {
            keyword = initialKey.orEmpty()
        }
    }

    // 回填上次搜索词：结果已由 VM 从 SP 恢复，进详情返回后 keyword 状态丢失也要回填，不重复发网络请求。
    LaunchedEffect(savedKeyword) {
        if (savedKeyword.isNotBlank() && keyword.isBlank()) {
            keyword = savedKeyword
        }
    }

    // 列表只渲染可视项，本地分页逐步放开条数；番茄结果到达底部时继续向 VM 要下一页。
    val listState = rememberLazyListState()
    var visibleCount by remember { mutableIntStateOf(20) }
    LaunchedEffect(searching) { if (searching) visibleCount = 20 }
    val shown = results.take(visibleCount)
    val atListEnd by remember {
        derivedStateOf {
            val total = listState.layoutInfo.totalItemsCount
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            total > 0 && lastVisible >= total - 3
        }
    }
    LaunchedEffect(atListEnd, visibleCount, results.size, searching, fanqieLoadingMore) {
        if (!atListEnd) return@LaunchedEffect
        if (visibleCount < results.size) {
            visibleCount = (visibleCount + 20).coerceAtMost(results.size)
        } else if (!searching && fanqieHasMore && !fanqieLoadingMore) {
            vm.loadMoreFanqie()
        }
    }

    LaunchedEffect(message) {
        if (message.isNotBlank()) { kotlinx.coroutines.delay(2500); vm.clearMessage() }
    }

    val enabledCount = sources.count { it.enabled }
    val hasFanqieResult = results.any { it.isFanqieOrigin() }

    Scaffold { _ ->
        LazyColumn(
            Modifier.fillMaxSize().imePadding(),
            state = listState,
            contentPadding = PaddingValues(bottom = 32.dp),
        ) {
            item {
                LargeTitle(
                    title = "搜索",
                    onBack = onBack,
                    actions = {
                        if (enabledCount > 0) {
                            Text(
                                "$enabledCount 源",
                                fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    },
                )
            }

            item {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextField(
                        value = keyword,
                        onValueChange = { keyword = it },
                        label = "搜索书名 / 作者 / 关键词",
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { submitSearch() }),
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    if (searching) {
                        Button(onClick = { vm.cancel() }) { Text("停止") }
                    } else {
                        Button(
                            onClick = submitSearch,
                            enabled = keyword.isNotBlank(),
                            colors = ButtonDefaults.buttonColorsPrimary(),
                        ) { Text("搜索") }
                    }
                }
            }

            // 搜索历史：不占固定高度，横向滑动点选即可再搜。
            if (history.isNotEmpty() && !searching) {
                item {
                    Row(
                        Modifier.fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "最近",
                            fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        Spacer(Modifier.width(8.dp))
                        history.forEach { term ->
                            Box(
                                Modifier.padding(end = 8.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(MiuixTheme.colorScheme.surfaceVariant)
                                    .clickable {
                                        keyword = term
                                        keyboard?.hide()
                                        vm.search(term)
                                    }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Text(
                                    term,
                                    fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                                    color = MiuixTheme.colorScheme.onBackground,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }

            // 进度条：边搜边出时实时显示
            if (searching && progress.second > 0) {
                item {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp)) {
                        Text(
                            "正在搜索 ${progress.first}/${progress.second} 个源 · 已找到 ${results.size} 本",
                            fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                            color = MiuixTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.height(5.dp))
                        LinearProgressIndicator(
                            progress = if (progress.second == 0) 0f else progress.first.toFloat() / progress.second,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            if (message.isNotBlank()) {
                item {
                    Text(
                        message,
                        fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                        color = MiuixTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                    )
                }
            }

            if (sources.none { it.enabled }) {
                item {
                    Text(
                        "还没有启用的书源。请先到「书源」页添加并启用书源。",
                        fontSize = MiuixTheme.textStyles.body2.fontSize,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    )
                }
            }

            if (!searching && results.isEmpty() && message.isBlank() && sources.any { it.enabled }) {
                item {
                    val hasQuery = keyword.isNotBlank() || savedKeyword.isNotBlank()
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 44.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            if (hasQuery) "没有搜到相关书籍" else "输入书名或作者开始搜索",
                            fontSize = MiuixTheme.textStyles.title4.fontSize,
                            color = MiuixTheme.colorScheme.onBackground,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            if (hasQuery) "换个关键词试试，番茄小说会优先展示" else "番茄小说会优先展示，滚动到底可继续加载更多",
                            fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
            }

            if (results.isNotEmpty()) {
                item {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "搜索结果",
                            fontSize = MiuixTheme.textStyles.subtitle.fontSize,
                            fontWeight = FontWeight.Medium,
                            color = MiuixTheme.colorScheme.onBackground,
                            modifier = Modifier.weight(1f),
                        )
                        if (hasFanqieResult) {
                            Box(
                                Modifier.clip(RoundedCornerShape(6.dp))
                                    .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.12f))
                                    .padding(horizontal = 8.dp, vertical = 3.dp),
                            ) {
                                Text(
                                    "番茄优先",
                                    fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                                    color = MiuixTheme.colorScheme.primary,
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(
                            "共 ${results.size} 本",
                            fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }

                items(
                    shown,
                    key = { "${it.book.name}|${it.book.author}" },
                ) { sb ->
                    SearchResultCard(
                        sb = sb,
                        added = addedKeys.contains(vm.shelfKey(sb.book.name)),
                        onOpen = { openDetail(sb) },
                        onAdd = { vm.addToShelf(sb) },
                    )
                }

                item {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        if (fanqieLoadingMore) {
                            Text(
                                "正在加载更多番茄结果…",
                                fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                                color = MiuixTheme.colorScheme.primary,
                            )
                        } else if (visibleCount < results.size) {
                            Text(
                                "已显示 ${shown.size} / ${results.size} 本，继续下滑加载更多",
                                fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        } else if (!searching && fanqieHasMore) {
                            Box(
                                Modifier.clip(RoundedCornerShape(16.dp))
                                    .background(MiuixTheme.colorScheme.surfaceVariant)
                                    .clickable { vm.loadMoreFanqie() }
                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                            ) {
                                Text(
                                    "加载更多番茄结果",
                                    fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                                    color = MiuixTheme.colorScheme.primary,
                                )
                            }
                        } else if (!searching) {
                            Text(
                                "已显示全部 ${results.size} 本",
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

private fun SourcedBook.isFanqieOrigin(): Boolean =
    book.bookUrl.startsWith("fy:") || source.originType == ORIGIN_FANQIE ||
        source.json.contains("\"provider\":\"fanqie\"")

@Composable
private fun SearchResultCard(
    sb: SourcedBook,
    added: Boolean,
    onOpen: () -> Unit,
    onAdd: () -> Unit,
) {
    val fanqie = sb.isFanqieOrigin()
    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Row(
                Modifier.fillMaxWidth().clickable(onClick = onOpen),
                verticalAlignment = Alignment.Top,
            ) {
                // 封面：没有封面时显示书名首字占位，不再留一块空白灰块。
                Box(
                    Modifier.width(64.dp).height(88.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MiuixTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    if (sb.book.coverUrl.isNotBlank()) {
                        AsyncImage(
                            model = sb.book.coverUrl,
                            contentDescription = sb.book.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Text(
                            sb.book.name.trim().take(1).ifBlank { "书" },
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Bold,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        sb.book.name,
                        fontSize = MiuixTheme.textStyles.title4.fontSize,
                        fontWeight = FontWeight.Bold,
                        color = MiuixTheme.colorScheme.onBackground,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    // 作者 / 分类 / 字数合并成一行，信息密度更高，减少卡片高度。
                    val metaLine = buildString {
                        if (sb.book.author.isNotBlank()) append(sb.book.author)
                        if (sb.book.kind.isNotBlank()) {
                            if (isNotEmpty()) append(" · ")
                            append(sb.book.kind)
                        }
                        if (sb.book.wordCount.isNotBlank()) {
                            if (isNotEmpty()) append(" · ")
                            append(sb.book.wordCount)
                        }
                    }
                    if (metaLine.isNotBlank()) {
                        Spacer(Modifier.height(3.dp))
                        Text(
                            metaLine,
                            fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (sb.book.lastChapter.isNotBlank()) {
                        Spacer(Modifier.height(3.dp))
                        Text(
                            "最新：${sb.book.lastChapter}",
                            fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            if (sb.book.intro.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    sb.book.intro,
                    fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clickable(onClick = onOpen),
                )
            }

            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    val sourceLabel = buildString {
                        append(sb.source.name)
                        if (sb.origins.size > 1) append(" · ${sb.origins.size} 源")
                    }
                    if (fanqie) {
                        Box(
                            Modifier.clip(RoundedCornerShape(6.dp))
                                .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.12f))
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                        ) {
                            Text(
                                sourceLabel,
                                fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                                color = MiuixTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    } else {
                        Text(
                            sourceLabel,
                            fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                if (added) {
                    Box(
                        Modifier.clip(RoundedCornerShape(8.dp))
                            .background(MiuixTheme.colorScheme.primary)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "✓ 已加入",
                            fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                            color = MiuixTheme.colorScheme.onPrimary,
                        )
                    }
                } else {
                    Button(
                        onClick = onAdd,
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) { Text("加入书架", fontSize = MiuixTheme.textStyles.footnote1.fontSize) }
                }
            }
        }
    }
}