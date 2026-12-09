package com.yg.comic.ui.anime

import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yg.comic.R
import com.yg.comic.anime.AnimeEpisode
import com.yg.comic.anime.AnimeShelfStore
import com.yg.comic.anime.AnimeUiState
import com.yg.comic.anime.AnimeViewModel
import java.util.Locale
import kotlinx.coroutines.flow.first
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun AnimePane(
    shelf: AnimeShelfStore,
    modifier: Modifier = Modifier,
    shelfKey: String? = null,
    onReturnFromShelf: () -> Unit = {},
) {
    val app = LocalContext.current.applicationContext as Application
    val vm: AnimeViewModel = viewModel { AnimeViewModel(app) }
    val state by vm.state.collectAsStateWithLifecycle()
    val entries by shelf.entries.collectAsStateWithLifecycle()
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importSources(uri)
    }
    DisposableEffect(vm) { onDispose { vm.leavePane() } }
    LaunchedEffect(shelfKey) {
        vm.refreshHistory()
        vm.refreshRules()
        if (shelfKey != null && vm.state.first { !it.busy }.show?.key != shelfKey) {
            vm.openSavedShow(shelfKey)
        }
    }
    BackHandler(enabled = state.episode != null || (shelfKey == null && state.show != null)) {
        if (state.episode != null) vm.closePlayer() else vm.selectShow(null)
    }
    val episode = state.episode
    val show = state.show
    when {
        episode != null -> AnimeWatchPane(episode, state, vm, modifier)
        show != null -> LazyColumn(
            modifier = modifier,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AnimeButton(
                        stringResource(if (shelfKey == null) R.string.anime_return_results else R.string.anime_return_shelf),
                        onClick = if (shelfKey == null) ({ vm.selectShow(null) }) else onReturnFromShelf,
                    )
                    Text(stringResource(R.string.anime_title_season, show.title, show.season),
                        style = MiuixTheme.textStyles.title3)
                    val saved = entries.any { it.key == show.key }
                    AnimeButton(stringResource(if (saved) R.string.anime_remove_from_shelf else R.string.anime_add_to_shelf)) {
                        shelf.setSaved(show, !saved)
                    }
                }
            }
            state.history.entries.firstOrNull { it.showKey == show.key }?.let { recent ->
                show.episodes.firstOrNull { it.key == recent.episodeKey }?.let { resumable ->
                    item {
                        AnimeRow(stringResource(R.string.anime_continue), stringResource(R.string.anime_continue_detail,
                            recent.showTitle, recent.episodeNumber, animeTime(recent.positionMs))) { vm.play(resumable) }
                    }
                }
            }
            items(show.episodes, key = { it.key }) { item ->
                AnimeRow(episodeTitle(item), item.variants.joinToString(" · ") { it.sourceName }) { vm.play(item) }
            }
        }
        shelfKey != null -> Column(modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            AnimeButton(stringResource(R.string.anime_return_shelf), onClick = onReturnFromShelf)
            val problem = state.problem
            if (state.busy || problem == null) {
                CircularProgressIndicator()
                AnimeSummary(stringResource(R.string.anime_loading), announce = true)
            } else {
                AnimeSummary(stringResource(problem), announce = true)
                AnimeButton(stringResource(R.string.anime_retry), onClick = { vm.openSavedShow(shelfKey) })
                if (entries.any { it.key == shelfKey }) {
                    AnimeButton(stringResource(R.string.anime_remove_from_shelf)) {
                        shelf.remove(shelfKey)
                        onReturnFromShelf()
                    }
                }
            }
        }
        else -> AnimeSearchPane(state, vm, { importer.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }, modifier)
    }
}

@Composable
private fun AnimeSearchPane(state: AnimeUiState, vm: AnimeViewModel, onImport: () -> Unit, modifier: Modifier) {
    var query by rememberSaveable { mutableStateOf("") }
    val keyboard = LocalSoftwareKeyboardController.current
    val canSearch = state.hasSources && !state.busy && query.isNotBlank()
    val search = {
        if (canSearch) {
            keyboard?.hide()
            vm.search(query)
        }
    }
    val report = state.report
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                AnimeButton(stringResource(R.string.anime_import_sources), enabled = !state.busy, onClick = onImport)
                Column(Modifier.weight(1f)) {
                    if (state.sourceCount > 0) AnimeSummary(stringResource(R.string.anime_source_count, state.sourceCount))
                    if (state.enabledRuleCount > 0) AnimeSummary(stringResource(R.string.kazumi_enabled_count, state.enabledRuleCount))
                }
            }
        }
        if (state.hasSources) {
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    TextField(
                        value = query,
                        onValueChange = { query = it.take(160) },
                        modifier = Modifier.weight(1f),
                        label = stringResource(R.string.anime_search_label),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { search() }),
                    )
                    AnimeButton(stringResource(R.string.anime_search), enabled = canSearch, primary = true, onClick = search)
                }
            }
        }
        state.history.entries.firstOrNull()?.takeIf { state.hasSources }?.let { recent ->
            item {
                AnimeRow(stringResource(R.string.anime_continue), stringResource(R.string.anime_continue_detail,
                    recent.showTitle, recent.episodeNumber, animeTime(recent.positionMs)), enabled = !state.busy) {
                    vm.resume(recent)
                }
            }
        }
        state.problem?.let { id -> item { AnimeSummary(stringResource(id), announce = true) } }
        if (state.busy) item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator()
                AnimeSummary(stringResource(R.string.anime_loading), announce = true)
            }
        } else if (!state.hasSources && state.problem == null) {
            item { AnimeSummary(stringResource(R.string.anime_no_active_rule)) }
        } else if (report != null && state.problem == null) {
            report.problems.forEach { problem ->
                item { AnimeSummary(stringResource(R.string.anime_source_failed, problem.name), announce = true) }
            }
            if (report.shows.isEmpty()) item {
                AnimeSummary(stringResource(if (report.availableSources.isEmpty()) R.string.anime_sources_failed
                    else R.string.anime_search_empty), announce = true)
            }
            items(report.shows, key = { it.key }) { show ->
                AnimeRow(stringResource(R.string.anime_title_season, show.title, show.season),
                    show.sourceNames.joinToString(" · "), enabled = !state.busy) { vm.chooseShow(show) }
            }
        }
    }
}

@Composable
private fun AnimeWatchPane(episode: AnimeEpisode, state: AnimeUiState, vm: AnimeViewModel, modifier: Modifier) {
    Column(modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        AnimeButton(stringResource(R.string.anime_return_episodes), onClick = vm::closePlayer)
        Text(episode.showTitle, style = MiuixTheme.textStyles.title3)
        AnimeSummary(episodeTitle(episode))
        val attempt = state.attempt
        if (attempt == null) {
            Box(Modifier.fillMaxWidth()) {
                if (state.resolvingEpisode) CircularProgressIndicator()
                else AnimeButton(stringResource(R.string.anime_retry), primary = true, onClick = vm::retry)
            }
        } else {
            AnimeVideo(attempt, vm)
            AnimeSummary(stringResource(R.string.anime_current_source, attempt.target.sourceName))
        }
        state.playMessage?.let { AnimeSummary(stringResource(it), announce = true) }
        if (episode.variants.size > 1) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                episode.variants.forEach { variant ->
                    val current = variant.sourceId == attempt?.target?.sourceId
                    AnimeButton(variant.sourceName, modifier = Modifier.weight(1f), enabled = !current,
                        primary = current, onClick = { vm.switchSource(variant.sourceId) })
                }
            }
        }
    }
}

@Composable
internal fun AnimeButton(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = false,
    onClick: () -> Unit,
) {
    Button(
        enabled = enabled,
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp),
        colors = if (primary) ButtonDefaults.buttonColorsPrimary() else ButtonDefaults.buttonColors(),
    ) { Text(text, maxLines = 2, overflow = TextOverflow.Ellipsis) }
}

@Composable
private fun AnimeRow(title: String, detail: String, enabled: Boolean = true, onClick: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth(), onClick = if (enabled) onClick else null) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MiuixTheme.textStyles.headline1, maxLines = 2, overflow = TextOverflow.Ellipsis)
            AnimeSummary(detail)
        }
    }
}

@Composable
private fun AnimeSummary(text: String, announce: Boolean = false) {
    Text(text, modifier = if (announce) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary, style = MiuixTheme.textStyles.footnote1)
}

@Composable
private fun episodeTitle(episode: AnimeEpisode): String = episode.title?.let {
    stringResource(R.string.anime_episode_title, episode.number, it)
} ?: stringResource(R.string.anime_episode, episode.number)

internal fun animeTime(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1_000
    return if (seconds >= 3_600) String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3_600, seconds / 60 % 60, seconds % 60)
    else String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}
