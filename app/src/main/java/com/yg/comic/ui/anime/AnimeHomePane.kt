package com.yg.comic.ui.anime

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter
import com.yg.comic.R
import com.yg.comic.anime.AniChTag
import com.yg.comic.anime.AnimeBrowseState
import com.yg.comic.anime.AnimeUiState
import com.yg.comic.anime.AnimeViewModel
import com.yg.comic.anime.BangumiMode
import com.yg.comic.anime.BangumiTitle
import com.yg.comic.shared.ui.AppWidthClass
import com.yg.comic.shared.ui.appWidthClassFor
import com.yg.comic.ui.NAV_MS
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.nav.transition.navTransitionSource
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 337 番剧首页（按 AniCh 结构重做）：顶部「搜索番剧 + 放送日历」、横向 tabs
 * （最近更新 / 推荐 / 索引 / 分类 / 标签）、大图轮播、热门番剧三列海报网格。
 * 339：五档全部接 AniCh 真实接口——最近更新=latest、推荐=list?type=tv、
 * 索引=list?type/lang/year、分类=tag?type=genre、标签=tag?type=mark，点分类/标签进对应 list。
 * 缺数据的筛选显示空态，绝不硬编假数据。
 */
@Composable
internal fun AnimeHomePane(
    state: AnimeUiState,
    vm: AnimeViewModel,
    onImport: () -> Unit,
    modifier: Modifier,
    shared: SharedTransitionScope,
    visibility: AnimatedVisibilityScope,
    bottomClearance: Dp = 0.dp,
    // 345：平板宽分支没有 Miuix NavDisplay 上下文，navTransitionSource 会抛
    // "Route-bound navigation sources require a NavDisplay"；宽分支传 false 关闭。
    enableNavTransition: Boolean = true,
) {
    val catalog = state.catalog
    val browse by vm.browse.collectAsState()
    // 338：手机布局下顶部有 HomeScreen 的「小说/听书/漫画/短剧/番剧」横条（≈48dp）盖在本页之上，
    // 本页父级已做过状态栏 inset，这里再让出一条 tab 高度，避免搜索框被压住、文字重影。
    val topTabInset = if (appWidthClassFor(LocalConfiguration.current.screenWidthDp.dp) == AppWidthClass.Compact) 48.dp else 0.dp
    var query by rememberSaveable { mutableStateOf("") }
    var tab by rememberSaveable { mutableStateOf(0) }
    var calendarOpen by rememberSaveable { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val searchMode = catalog.mode == BangumiMode.Search
    val doSearch = {
        if (query.isNotBlank()) {
            keyboard?.hide()
            calendarOpen = false
            vm.browse(BangumiMode.Search, query)
        }
    }
    LaunchedEffect(Unit) {
        if (!searchMode && state.homeRecent.isEmpty() && state.homePopular.isEmpty() && !state.homeLoading) {
            vm.loadHome()
        }
    }
    // 339：切到某档时按需拉该档真实数据（推荐/索引/分类标签）。
    LaunchedEffect(tab, calendarOpen, searchMode) {
        if (searchMode || calendarOpen) return@LaunchedEffect
        when (tab) {
            1 -> vm.loadRecommend()
            2 -> vm.loadIndex()
            3, 4 -> vm.loadTags()
        }
    }

    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        modifier = modifier,
        state = rememberLazyGridState(),
        // 338：top 让出顶部横条（见 topTabInset），bottom 用 AppRoot 实测的底栏清空高度，最后一排海报不被底栏压住。
        contentPadding = PaddingValues(start = 16.dp, top = topTabInset + 8.dp, end = 16.dp, bottom = bottomClearance + 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextField(
                    value = query,
                    onValueChange = { query = it.take(160) },
                    modifier = Modifier.weight(1f),
                    label = stringResource(R.string.anime_home_search_hint),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { doSearch() }),
                )
                IconButton(onClick = {
                    calendarOpen = !calendarOpen
                    if (calendarOpen) vm.browse(BangumiMode.Schedule, weekday = catalog.weekday)
                }) {
                    Icon(
                        Icons.Filled.DateRange,
                        contentDescription = stringResource(R.string.anime_home_calendar),
                        tint = MiuixTheme.colorScheme.primary,
                    )
                }
            }
        }

        if (!searchMode) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                AnimeHomeTabStrip(selected = tab, onSelect = { tab = it; calendarOpen = false })
            }
        }

        if (!searchMode && !calendarOpen) {
            state.history.entries.firstOrNull()?.let { recent ->
                item(span = { GridItemSpan(maxLineSpan) }) {
                    AnimeRow(stringResource(R.string.anime_continue), animeResumeDetail(recent), enabled = !state.busy) {
                        vm.resume(recent)
                    }
                }
            }
        }

        when {
            searchMode -> {
                items(catalog.items, key = { it.id }) { title ->
                    HomePosterCard(title, shared, visibility, enableNavTransition) { vm.openSubject(title) }
                }
                item(span = { GridItemSpan(maxLineSpan) }) { HomeStatus(state, catalog.items.isEmpty(), catalog.loading, catalog.failed, vm) { vm.browse(BangumiMode.Search, query) } }
            }
            calendarOpen -> {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.anime_home_schedule), style = MiuixTheme.textStyles.title3)
                        val days = listOf(R.string.anime_mon, R.string.anime_tue, R.string.anime_wed, R.string.anime_thu,
                            R.string.anime_fri, R.string.anime_sat, R.string.anime_sun)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            days.forEachIndexed { i, label ->
                                AnimeButton(stringResource(label), primary = catalog.weekday == i + 1, enabled = catalog.weekday != i + 1) {
                                    vm.browse(BangumiMode.Schedule, weekday = i + 1)
                                }
                            }
                        }
                    }
                }
                items(catalog.items, key = { it.id }) { title ->
                    HomePosterCard(title, shared, visibility, enableNavTransition) { vm.openSubject(title) }
                }
                item(span = { GridItemSpan(maxLineSpan) }) { HomeStatus(state, catalog.items.isEmpty(), catalog.loading, catalog.failed, vm) { vm.browse(BangumiMode.Schedule, weekday = catalog.weekday) } }
            }
            tab == 0 -> {
                val banner = state.homeRecent.ifEmpty { state.homePopular }
                if (banner.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        HomeBanner(banner.take(6), vm)
                    }
                }
                if (state.homePopular.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text(stringResource(R.string.anime_home_hot), style = MiuixTheme.textStyles.title3,
                            modifier = Modifier.padding(top = 4.dp))
                    }
                    items(state.homePopular, key = { it.id }) { title ->
                        HomePosterCard(title, shared, visibility, enableNavTransition) { vm.openSubject(title) }
                    }
                }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    HomeStatus(state, banner.isEmpty(), state.homeLoading, state.homeFailed, vm) { vm.loadHome() }
                }
            }
            tab == 1 -> {
                if (browse.recommend.isNotEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) { SectionLabel(stringResource(R.string.anime_home_tab_recommend)) }
                }
                items(browse.recommend, key = { "rec-${it.id}" }) { title ->
                    HomePosterCard(title, shared, visibility, enableNavTransition) { vm.openRankedSubject(title) }
                }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    HomeTabStatus(browse.recommend.isEmpty(), browse.recommendLoading, browse.recommendFailed) { vm.loadRecommend(force = true) }
                }
            }
            tab == 2 -> {
                item(span = { GridItemSpan(maxLineSpan) }) { IndexFilterBar(browse, vm) }
                items(browse.indexItems, key = { "idx-${it.id}" }) { title ->
                    HomePosterCard(title, shared, visibility, enableNavTransition) { vm.openRankedSubject(title) }
                }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    HomeTabStatus(browse.indexItems.isEmpty(), browse.indexLoading, browse.indexFailed) { vm.loadIndex(force = true) }
                }
            }
            (tab == 3 || tab == 4) && browse.tagListOpen -> {
                item(span = { GridItemSpan(maxLineSpan) }) { TagListHeader(browse.tagListTitle) { vm.closeTagList() } }
                items(browse.tagListItems, key = { "tl-${it.id}" }) { title ->
                    HomePosterCard(title, shared, visibility, enableNavTransition) { vm.openSubject(title) }
                }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    HomeTabStatus(browse.tagListItems.isEmpty(), browse.tagListLoading, browse.tagListFailed) { vm.retryTagList() }
                }
            }
            tab == 3 -> {
                item(span = { GridItemSpan(maxLineSpan) }) { SectionLabel(stringResource(R.string.anime_home_tab_category)) }
                items(browse.genreTags, key = { "gt-${it.name}" }) { tag ->
                    TagCard(tag) { vm.openTagList("genre", tag.name) }
                }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    HomeTabStatus(browse.genreTags.isEmpty(), browse.tagsLoading, browse.tagsFailed) { vm.loadTags(force = true) }
                }
            }
            else -> {
                item(span = { GridItemSpan(maxLineSpan) }) { SectionLabel(stringResource(R.string.anime_home_tab_tag)) }
                items(browse.markTags, key = { "mt-${it.name}" }) { tag ->
                    TagCard(tag) { vm.openTagList("mark", tag.name) }
                }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    HomeTabStatus(browse.markTags.isEmpty(), browse.tagsLoading, browse.tagsFailed) { vm.loadTags(force = true) }
                }
            }
        }

        item(span = { GridItemSpan(maxLineSpan) }) {
            AnimeButton(stringResource(R.string.anime_import_sources), enabled = !state.busy, onClick = onImport)
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(text, style = MiuixTheme.textStyles.title3, modifier = Modifier.padding(top = 4.dp))
}

/** 索引筛选：平台 / 年份（bgm 公开库真实支持的维度；bgm 没有语言筛选，故不提供）。 */
@Composable
private fun IndexFilterBar(browse: AnimeBrowseState, vm: AnimeViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterRow(
            "平台",
            listOf("" to "全部", "TV" to "TV", "WEB" to "WEB", "OVA" to "OVA", "剧场版" to "剧场版"),
            browse.indexType,
        ) { vm.setIndexType(it) }
        FilterRow(
            "年份",
            listOf(0 to "全部", 2026 to "2026", 2025 to "2025", 2024 to "2024", 2023 to "2023",
                2022 to "2022", 2021 to "2021", 2020 to "2020", 2018 to "2018", 2015 to "2015")
                .map { it.first.toString() to it.second },
            browse.indexYear.toString(),
        ) { vm.setIndexYear(it.toIntOrNull() ?: 0) }
    }
}

@Composable
private fun FilterRow(
    label: String,
    options: List<Pair<String, String>>,
    selected: String,
    onPick: (String) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(label, style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        options.forEach { (value, text) ->
            AnimeButton(text, primary = selected == value, enabled = selected != value) { onPick(value) }
        }
    }
}

@Composable
private fun TagListHeader(title: String, onBack: () -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        IconButton(onClick = onBack) {
            Icon(Icons.Filled.ArrowBack, contentDescription = "返回", tint = MiuixTheme.colorScheme.primary)
        }
        Text(title, style = MiuixTheme.textStyles.title3, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun TagCard(tag: AniChTag, onClick: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth(), onClick = onClick) {
        Column {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
                HomeCover(tag.image, tag.name, Modifier.fillMaxSize())
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000))),
                    ),
                )
                Text(
                    tag.name, color = Color.White, style = MiuixTheme.textStyles.body2,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.BottomStart).padding(8.dp),
                )
            }
            Text(
                "${tag.count} 部",
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun HomeTabStatus(empty: Boolean, loading: Boolean, failed: Boolean, retry: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when {
            loading -> CircularProgressIndicator()
            failed -> {
                AnimeSummary(stringResource(R.string.anime_catalog_failed), announce = true)
                AnimeButton(stringResource(R.string.anime_retry)) { retry() }
            }
            empty -> AnimeSummary(stringResource(R.string.anime_home_empty_section), announce = true)
        }
    }
}

@Composable
private fun HomeStatus(
    state: AnimeUiState,
    empty: Boolean,
    loading: Boolean,
    failed: Boolean,
    vm: AnimeViewModel,
    retry: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when {
            loading -> CircularProgressIndicator()
            failed -> {
                AnimeSummary(stringResource(R.string.anime_catalog_failed), announce = true)
                AnimeButton(stringResource(R.string.anime_retry), onClick = retry)
            }
            empty -> AnimeSummary(stringResource(R.string.anime_catalog_empty), announce = true)
        }
        state.problem?.let { AnimeSummary(stringResource(it), announce = true) }
    }
}

@Composable
private fun AnimeHomeTabStrip(selected: Int, onSelect: (Int) -> Unit) {
    val tabs = listOf(
        R.string.anime_home_tab_recent, R.string.anime_home_tab_recommend, R.string.anime_home_tab_index,
        R.string.anime_home_tab_category, R.string.anime_home_tab_tag,
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        tabs.forEachIndexed { i, res ->
            Column(
                modifier = Modifier.clickable { onSelect(i) },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val active = i == selected
                Text(
                    stringResource(res),
                    style = MiuixTheme.textStyles.body1,
                    color = if (active) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Box(
                    Modifier.padding(top = 4.dp).width(18.dp).height(2.dp).clip(CircleShape)
                        .background(if (active) MiuixTheme.colorScheme.primary else Color.Transparent),
                )
            }
        }
    }
}

@Composable
private fun HomeBanner(items: List<BangumiTitle>, vm: AnimeViewModel) {
    val pagerState = rememberPagerState(pageCount = { items.size })
    Box(
        Modifier.fillMaxWidth().height(190.dp).clip(RoundedCornerShape(16.dp)),
    ) {
        HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page ->
            val item = items[page]
            Box(Modifier.fillMaxSize().clickable { vm.openSubject(item) }) {
                HomeCover(item.cover, item.title, Modifier.fillMaxSize())
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000))),
                    ),
                )
                Column(
                    Modifier.align(Alignment.BottomStart).padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(item.title, color = Color.White, style = MiuixTheme.textStyles.title3,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (item.airDate.isNotBlank()) {
                        Text(item.airDate, color = Color.White.copy(alpha = 0.8f), style = MiuixTheme.textStyles.footnote1)
                    }
                }
            }
        }
        Row(
            Modifier.align(Alignment.BottomEnd).padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            repeat(items.size) { i ->
                val on = i == pagerState.currentPage
                Box(
                    Modifier.size(if (on) 8.dp else 6.dp).clip(CircleShape)
                        .background(if (on) Color.White else Color.White.copy(alpha = 0.45f)),
                )
            }
        }
    }
}

private val HomePosterBounds = BoundsTransform { _, _ -> tween(NAV_MS) }

@Composable
private fun HomePosterCard(
    title: BangumiTitle,
    shared: SharedTransitionScope,
    visibility: AnimatedVisibilityScope,
    enableNavTransition: Boolean,
    onClick: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth().then(
            if (enableNavTransition) {
                Modifier.navTransitionSource(
                    route = AnimeWatchRoute.Play(title.id.toString()),
                    cornerRadius = 12.dp,
                    containerColor = MiuixTheme.colorScheme.surfaceVariant,
                    sourceKey = "anime-cover-${title.id}",
                )
            } else {
                Modifier
            },
        ),
        onClick = onClick,
    ) {
        Column {
            with(shared) {
                HomeCover(
                    title.cover, title.title,
                    Modifier.fillMaxWidth().aspectRatio(2f / 3f)
                        .sharedElement(
                            rememberSharedContentState("anime-poster:${title.id}"),
                            visibility,
                            boundsTransform = HomePosterBounds,
                        )
                        .clip(RoundedCornerShape(8.dp)),
                )
            }
            Text(
                title.title,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                style = MiuixTheme.textStyles.body2,
                maxLines = 2,
                minLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun HomeCover(url: String?, title: String, modifier: Modifier) {
    Box(
        modifier.background(
            Brush.verticalGradient(
                listOf(
                    MiuixTheme.colorScheme.surfaceContainerHigh,
                    MiuixTheme.colorScheme.surfaceVariant,
                ),
            ),
        ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            title.trim().firstOrNull()?.toString() ?: "番",
            style = MiuixTheme.textStyles.title3,
            color = MiuixTheme.colorScheme.primary,
        )
        if (url != null) {
            val painter = rememberAsyncImagePainter(model = url)
            val st by painter.state.collectAsState()
            if (st is AsyncImagePainter.State.Success) {
                Image(
                    painter = painter,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            }
        }
    }
}
