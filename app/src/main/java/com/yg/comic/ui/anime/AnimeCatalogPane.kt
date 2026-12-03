package com.yg.comic.ui.anime

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import com.yg.comic.anime.AnimeShelfStore
import com.yg.comic.ui.NAV_MS
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter
import com.yg.comic.R
import com.yg.comic.anime.AnimeUiState
import com.yg.comic.anime.AnimeViewModel
import com.yg.comic.anime.BangumiMode
import com.yg.comic.anime.BangumiTitle
import com.yg.comic.anime.CoverRect
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.nav.transition.navTransitionSource

@Composable
internal fun AnimeCatalogPane(state: AnimeUiState, vm: AnimeViewModel, onImport: () -> Unit, modifier: Modifier,
    shared: SharedTransitionScope, visibility: AnimatedVisibilityScope) {
    val catalog = state.catalog
    var query by rememberSaveable { mutableStateOf(catalog.query) }
    val keyboard = LocalSoftwareKeyboardController.current
    val search = {
        if (query.isNotBlank()) {
            keyboard?.hide()
            vm.browse(BangumiMode.Search, query)
        }
    }
    LazyVerticalGrid(columns = GridCells.Adaptive(104.dp), modifier = modifier, state = rememberLazyGridState(),
        contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 120.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        state.history.entries.firstOrNull()?.let { recent ->
            item(span = { GridItemSpan(maxLineSpan) }) {
                AnimeRow(stringResource(R.string.anime_continue), animeResumeDetail(recent), enabled = !state.busy) { vm.resume(recent) }
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextField(value = query, onValueChange = { query = it.take(160) }, modifier = Modifier.weight(1f),
                    label = stringResource(R.string.anime_search_label), singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { search() }))
                AnimeButton(stringResource(R.string.anime_search), enabled = query.isNotBlank(), onClick = search)
            }
        }
        // 309：AniCh 线路整体不可用、已自动切备用源时给一条轻提示，点重试可以再试 AniCh。
        if (state.catalogFallback) item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AnimeSummary(
                    stringResource(
                        if (catalog.mode == BangumiMode.Search) R.string.anime_search_fallback
                        else R.string.anime_catalog_fallback,
                    ),
                    announce = true,
                )
                AnimeButton(stringResource(R.string.anime_retry)) { vm.retryAniChSource() }
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(BangumiMode.Season to R.string.anime_catalog_season, BangumiMode.Popular to R.string.anime_catalog_popular,
                    BangumiMode.Schedule to R.string.anime_catalog_schedule).forEach { (mode, label) ->
                    AnimeButton(stringResource(label), Modifier.weight(1f), primary = catalog.mode == mode) { vm.browse(mode) }
                }
            }
        }
        // 295 自动检测播放可用开关：并发检测各源，自动挑能播的播放；关掉退回直接试源。
        item(span = { GridItemSpan(maxLineSpan) }) {
            val probeLabel = stringResource(R.string.anime_auto_probe)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(probeLabel, style = MiuixTheme.textStyles.body2)
                    Text(stringResource(R.string.anime_auto_probe_hint), style = MiuixTheme.textStyles.footnote1)
                }
                Switch(checked = state.autoProbe,
                    modifier = Modifier.semantics { contentDescription = probeLabel },
                    onCheckedChange = { vm.setAutoProbe(it) })
            }
        }
        if (catalog.mode == BangumiMode.Schedule) item(span = { GridItemSpan(maxLineSpan) }) {
            val days = listOf(R.string.anime_mon, R.string.anime_tue, R.string.anime_wed, R.string.anime_thu,
                R.string.anime_fri, R.string.anime_sat, R.string.anime_sun)
            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                days.forEachIndexed { i, label ->
                    top.yukonga.miuix.kmp.basic.TextButton(text = stringResource(label), enabled = catalog.weekday != i + 1,
                        onClick = { vm.browse(BangumiMode.Schedule, weekday = i + 1) })
                }
            }
        }
        items(catalog.items, key = { it.id }) { title ->
            // 321：卡片作为容器展开的源，绑定到播放路由；进/出播放页的整页容器展开交给 Miuix Expansion。
            Card(
                modifier = Modifier.fillMaxWidth().navTransitionSource(
                    route = AnimeWatchRoute.Play(title.id.toString()),
                    cornerRadius = 12.dp,
                    containerColor = MiuixTheme.colorScheme.surfaceVariant,
                    sourceKey = "anime-cover-${title.id}",
                ),
                onClick = { vm.openSubject(title) },
            ) {
                Column {
                    SharedAnimePoster(title.id, title.cover, title.title, Modifier.fillMaxWidth().aspectRatio(2f / 3f), shared, visibility)
                    Text(title.title, modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                        style = MiuixTheme.textStyles.body2, maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    catalog.loading -> CircularProgressIndicator()
                    catalog.failed -> {
                        AnimeSummary(stringResource(R.string.anime_catalog_failed), announce = true)
                        AnimeButton(stringResource(R.string.anime_retry), onClick = vm::nextCatalogPage)
                    }
                    catalog.items.isEmpty() -> AnimeSummary(stringResource(R.string.anime_catalog_empty))
                    catalog.offset != null -> AnimeButton(stringResource(R.string.anime_catalog_more), onClick = vm::nextCatalogPage)
                }
                state.problem?.let { AnimeSummary(stringResource(it), announce = true) }
                AnimeButton(stringResource(R.string.anime_import_sources), enabled = !state.busy, onClick = onImport)
            }
        }
    }
}

@Composable
internal fun AnimeSubjectPane(title: BangumiTitle, state: AnimeUiState, vm: AnimeViewModel,
    shelf: AnimeShelfStore, saved: Boolean, onOpenSources: () -> Unit, modifier: Modifier,
    shared: SharedTransitionScope, visibility: AnimatedVisibilityScope) {
    val detail = state.detailChapters.takeIf { it.request?.subjectId == title.id }
    val show = detail?.show
    val catalogTitle = state.catalog.items.firstOrNull { it.id == title.id }
    val scrollState = rememberLazyListState()
    val episodeGroups = rememberSaveableStateHolder()
    LazyColumn(state = scrollState, modifier = modifier, contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 120.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            AnimeButton(stringResource(R.string.anime_return_catalog), onClick = vm::dismissSubject)
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                SharedAnimePoster(title.id, if (catalogTitle != null) catalogTitle.cover else title.cover, title.title,
                    Modifier.width(124.dp).aspectRatio(2f / 3f), shared, visibility)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(title.title, style = MiuixTheme.textStyles.title3)
                    if (title.original.isNotBlank() && title.original != title.title) AnimeSummary(title.original)
                    if (title.airDate.isNotBlank()) AnimeSummary(title.airDate)
                    if (title.summary.isNotBlank()) Text(title.summary, maxLines = 6, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        item(key = "episodes") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.anime_detail_episodes), style = MiuixTheme.textStyles.title3)
                when {
                    detail?.loading == true -> AnimeSummary(stringResource(R.string.anime_switching_site), announce = true)
                    detail?.failed == true -> {
                        AnimeSummary(stringResource(R.string.anime_detail_chapters_failed), announce = true)
                        AnimeButton(stringResource(R.string.anime_retry), onClick = vm::retryDetailSource)
                        AnimeDiagnosticButton(state.diagnosticReport)
                    }
                    show != null && show.episodes.isNotEmpty() -> episodeGroups.SaveableStateProvider(show.key) {
                        AnimeDetailEpisodeGroup(show, state, vm, shelf, saved)
                    }
                    else -> AnimeSummary(stringResource(R.string.anime_detail_no_chapters))
                }
            }
        }
        item {
            Text(stringResource(R.string.anime_catalog_sources), style = MiuixTheme.textStyles.title3)
            if (state.searchingSites || state.busy) {
                AnimeSummary(stringResource(if (state.searchingSites) R.string.anime_finding_sites else R.string.anime_loading), announce = true)
            }
            state.problem?.let {
                AnimeSummary(stringResource(it), announce = true)
                AnimeDiagnosticButton(state.diagnosticReport)
            }
            if (!state.busy && !state.hasSources) {
                AnimeSummary(stringResource(R.string.anime_no_active_rule))
                AnimeButton(stringResource(R.string.anime_open_kazumi), onClick = onOpenSources)
            } else if (!state.searchingSites && state.sites.values.none { it.shows.isNotEmpty() }) {
                AnimeSummary(stringResource(R.string.anime_no_matching_sites))
            }
            if (state.findingSiteFailed) {
                AnimeSummary(stringResource(R.string.anime_search_failed), announce = true)
                AnimeButton(stringResource(R.string.anime_retry), onClick = vm::refreshSubjectSources)
            }
        }
        val matches = state.sites.values.flatMap { it.shows }.distinctBy { it.key }
        items(matches, key = { "source:${it.key}" }) { show ->
            val problem = show.playbackProblem
            val selected = detail?.selectedKey == show.key
            Card(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { this.selected = selected },
                onClick = if (problem == null && (!selected || detail.automatic && detail.loading))
                    ({ vm.chooseDetailSource(show.key) }) else null) {
                Row(Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    AnimePoster(title.cover, title.title, Modifier.width(54.dp).aspectRatio(2f / 3f))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(show.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        AnimeSummary(show.sourceNames.joinToString(" · "))
                        if (selected) Text(stringResource(R.string.anime_detail_selected_source), color = MiuixTheme.colorScheme.primary)
                        if (problem != null) AnimeSummary(stringResource(kazumiCapability(problem)))
                    }
                }
            }
        }
        val failures = state.sites.entries.filter { it.value.problems.isNotEmpty() }
        items(failures, key = { "failure:${it.key}" }) { (id, report) ->
            val problem = report.problems.first()
            val reason = kazumiSearchProblem(problem.code)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    AnimeSummary(if (reason == null) stringResource(R.string.anime_source_failed, problem.name)
                        else stringResource(R.string.kazumi_search_source_error, problem.name, stringResource(reason)))
                }
                AnimeButton(stringResource(R.string.anime_retry), enabled = id !in state.retryingSites) { vm.retrySite(id) }
            }
        }
    }
}

@Composable
private fun AnimeDetailEpisodeGroup(show: com.yg.comic.anime.AnimeShow, state: AnimeUiState, vm: AnimeViewModel,
    shelf: AnimeShelfStore, saved: Boolean) {
    val roadGroups = show.episodes.groupBy { it.roadIndex }
    val roads = roadGroups.keys.sortedWith(compareBy { it ?: 0 })
    var selectedRoad by rememberSaveable(show.key) {
        mutableStateOf(vm.preferredDetailRoad(show.key) ?: roads.firstOrNull())
    }
    val episodes = roadGroups[selectedRoad] ?: roadGroups.getValue(roads.first())
    if (roads.size > 1) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(roads) { road ->
                if (road != null) AnimeButton(stringResource(R.string.anime_episode_road, road), primary = road == selectedRoad) {
                    selectedRoad = road
                    vm.rememberDetailRoad(show.key, road)
                }
            }
        }
    }
    val activeRoad = selectedRoad.takeIf { it in roadGroups } ?: roads.first()
    val roadStates = rememberSaveableStateHolder()
    roadStates.SaveableStateProvider("road:$activeRoad") {
        LazyRow(state = rememberLazyListState(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(episodes, key = { it.key }) { episode ->
                AnimeButton(episodeTitle(episode), modifier = Modifier.widthIn(max = 190.dp)) { vm.playDetailEpisode(episode.key) }
            }
        }
    }
    val first = state.detailChapters.firstEpisodeForPlayback(activeRoad)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AnimeButton(stringResource(R.string.anime_play), modifier = Modifier.weight(1f), enabled = first != null, primary = true) {
            first?.let { vm.playDetailEpisode(it.key) }
        }
        AnimeButton(stringResource(if (saved) R.string.anime_remove_from_shelf else R.string.anime_add_to_shelf),
            modifier = Modifier.weight(1f)) { shelf.setSaved(show, state.subject?.cover, value = !saved) }
    }
    val recent = state.history.entries.firstOrNull { entry -> entry.showKey == show.key }
    val resumable = recent?.let { entry -> show.episodes.firstOrNull { it.key == entry.episodeKey } }
    if (recent != null && resumable != null) {
        AnimeRow(stringResource(R.string.anime_continue), animeResumeDetail(recent, episodeTitle(resumable))) {
            vm.playDetailEpisode(resumable.key)
        }
    }
}

private val AnimePosterBounds = BoundsTransform { _, _ -> tween(NAV_MS) }

@Composable
private fun SharedAnimePoster(id: Int, url: String?, title: String, modifier: Modifier, shared: SharedTransitionScope,
    visibility: AnimatedVisibilityScope) {
    with(shared) {
        AnimePoster(url, title, modifier.sharedElement(rememberSharedContentState("anime-poster:$id"), visibility,
            boundsTransform = AnimePosterBounds).clip(RoundedCornerShape(8.dp)))
    }
}

/** 封面占位首字：标题去空格取首字符；空标题回退「番」。 */
internal fun animePosterInitial(title: String?): String =
    title?.trim()?.firstOrNull()?.toString() ?: "番"

@Composable
private fun AnimePoster(url: String?, title: String, modifier: Modifier) {
    Box(
        modifier.background(Brush.verticalGradient(
            listOf(
                MiuixTheme.colorScheme.surfaceContainerHigh,
                MiuixTheme.colorScheme.surfaceVariant,
            ),
        )),
        contentAlignment = Alignment.Center,
    ) {
        Text(animePosterInitial(title), style = MiuixTheme.textStyles.title3,
            color = MiuixTheme.colorScheme.primary)
        if (url != null) {
            val painter = rememberAsyncImagePainter(model = url)
            val state by painter.state.collectAsState()
            val revealed = remember(url) { mutableStateOf(false) }
            if (state is AsyncImagePainter.State.Success) revealed.value = true
            val alpha by animateFloatAsState(
                targetValue = animePosterTargetAlpha(
                    success = state is AsyncImagePainter.State.Success,
                    previouslyRevealed = revealed.value,
                ),
                animationSpec = tween(120),
                label = "anime_poster_fade",
            )
            Image(
                painter = painter,
                contentDescription = null,
                modifier = Modifier.fillMaxSize().alpha(alpha),
                contentScale = ContentScale.Crop,
            )
        }
    }
}

internal fun animePosterTargetAlpha(success: Boolean, previouslyRevealed: Boolean): Float =
    if (success || previouslyRevealed) 1f else 0f
