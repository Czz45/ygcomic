package com.yg.comic.ui.anime

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yg.comic.R
import com.yg.comic.anime.KazumiRepository
import com.yg.comic.anime.KazumiViewModel
import com.yg.comic.ui.components.DialogActions
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog

internal fun LazyListScope.kazumiSourceItems(vm: KazumiViewModel, onOpen: () -> Unit) {
    item(key = "kazumi_manage") { KazumiManagement(vm, onOpen) }
}

@Composable
private fun KazumiManagement(vm: KazumiViewModel, onOpen: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    val importRule = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(vm::importRule)
    }
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        AnimeButton(stringResource(R.string.kazumi_repository_title), Modifier.fillMaxWidth(), primary = true, onClick = onOpen)
        AnimeButton(stringResource(R.string.kazumi_import_json), Modifier.fillMaxWidth(), enabled = !state.busy) {
            importRule.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
        }
        Text(stringResource(R.string.kazumi_sources_title), style = MiuixTheme.textStyles.title4)
        SummaryText(stringResource(R.string.kazumi_installed_count, state.summary.installed.size, state.summary.enabledCount))
        if (state.summary.installed.isEmpty() && !state.busy) SummaryText(stringResource(R.string.kazumi_empty_installed))
        state.problem?.let { SummaryText(stringResource(it), announce = true) }
        if (state.busy) SummaryText(stringResource(R.string.kazumi_working), announce = true)
        state.summary.installed.forEach { rule ->
            val repository = state.summary.repositories.find { it.url == rule.repository }
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(rule.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        SummaryText(rule.version + " · " + (repository?.let { repositoryName(it) } ?: stringResource(R.string.kazumi_local_rule)))
                        val status = if (rule.ruleProblem != null) R.string.kazumi_incompatible_saved_rule
                            else kazumiCapability(rule.playbackProblem)
                        SummaryText(stringResource(status))
                    }
                    val label = stringResource(R.string.kazumi_enable_rule, rule.name)
                    Switch(checked = rule.enabled, enabled = !state.busy && (rule.ruleProblem == null || rule.enabled),
                        modifier = Modifier.semantics { contentDescription = label },
                        onCheckedChange = { vm.setEnabled(rule.id, it) })
                    AnimeButton(stringResource(R.string.kazumi_remove), enabled = !state.busy) { vm.remove(rule.id) }
                }
            }
        }
    }
}

@Composable
internal fun KazumiRepositoryPage(vm: KazumiViewModel, onBack: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    var addDialog by rememberSaveable { mutableStateOf(false) }
    var address by rememberSaveable { mutableStateOf("") }
    val installed = remember(state.summary.installed) {
        state.summary.installed.associateBy { it.repository to it.name.lowercase() }
    }
    BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize().background(MiuixTheme.colorScheme.background)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AnimeButton(stringResource(R.string.kazumi_back), onClick = onBack)
            Text(stringResource(R.string.kazumi_repository_title), Modifier.weight(1f), style = MiuixTheme.textStyles.title4)
            if (state.selected != null) AnimeButton(stringResource(R.string.kazumi_refresh), enabled = !state.busy, onClick = vm::refresh)
        }
        LazyColumn(
            Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(state.summary.repositories, key = { it.url }) { repository ->
                AnimeButton(repositoryName(repository), Modifier.fillMaxWidth(), enabled = !state.busy,
                    primary = state.selected == repository) { vm.openRepository(repository) }
            }
            state.problem?.let { id -> item { SummaryText(stringResource(id), announce = true) } }
            if (state.busy) item { SummaryText(stringResource(R.string.kazumi_working), announce = true) }
            val preview = state.preview
            if (preview != null) {
                if (preview.items.isEmpty()) item { SummaryText(stringResource(R.string.kazumi_empty_index)) }
                items(preview.items, key = { "${preview.repository.url}#${it.name}" }) { rule ->
                    val present = (preview.repository.url to rule.name.lowercase()) in installed
                    val unsupported = Triple(preview.repository.url, rule.name, rule.version) in state.unsupportedItems
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text(rule.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                SummaryText(listOf(rule.version, rule.author).filter { it.isNotBlank() }.joinToString(" · "))
                                if (!present && !unsupported && !rule.antiCrawlerEnabled && !rule.useNativePlayer) {
                                    SummaryText(stringResource(R.string.kazumi_search_only_hint))
                                }
                            }
                            when {
                                present -> Text(stringResource(R.string.kazumi_added), color = MiuixTheme.colorScheme.primary)
                                rule.antiCrawlerEnabled -> SummaryText(stringResource(R.string.kazumi_requires_verification))
                                unsupported -> SummaryText(stringResource(R.string.kazumi_unsupported))
                                else -> AnimeButton(stringResource(R.string.kazumi_install), enabled = !state.busy) { vm.install(rule) }
                            }
                        }
                    }
                }
            } else if (!state.busy && state.problem == null) item { SummaryText(stringResource(R.string.kazumi_select_repository)) }
        }
        AnimeButton(stringResource(R.string.kazumi_add_repository),
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            enabled = !state.busy, primary = true) { addDialog = true }
    }
    if (addDialog) {
        WindowDialog(show = true, title = stringResource(R.string.kazumi_add_repository), onDismissRequest = { addDialog = false }) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                TextField(value = address, onValueChange = { address = it.take(2048) },
                    label = stringResource(R.string.kazumi_index_address), modifier = Modifier.fillMaxWidth(), singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                DialogActions(cancelText = stringResource(android.R.string.cancel), confirmText = stringResource(R.string.kazumi_preview),
                    confirmEnabled = address.isNotBlank() && !state.busy,
                    onCancel = { addDialog = false }, onConfirm = {
                        addDialog = false
                        vm.addRepository(address.trim())
                    })
            }
        }
    }
}

@Composable
private fun repositoryName(repository: KazumiRepository): String =
    if (repository.official) stringResource(R.string.kazumi_default_repository) else repository.url.removePrefix("https://")

@Composable
private fun SummaryText(text: String, announce: Boolean = false) {
    Text(text, modifier = if (announce) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier,
        style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        maxLines = 3, overflow = TextOverflow.Ellipsis)
}

internal fun kazumiCapability(problem: String?): Int = when (problem) {
    "kazumi_unsupported_chapters" -> R.string.kazumi_search_only_chapters
    null -> R.string.kazumi_search_enabled_capability
    else -> R.string.kazumi_search_only_player
}