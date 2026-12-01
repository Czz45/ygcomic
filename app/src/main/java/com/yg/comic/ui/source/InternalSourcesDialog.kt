package com.yg.comic.ui.source

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yg.comic.data.BookRepository
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun InternalSourcesDialog(repo: BookRepository, packs: Set<InternalSourcePack>, onDismiss: () -> Unit) {
    val vm: BookSourceViewModel = viewModel(key = "home_internal_sources") { BookSourceViewModel(repo) }
    val busy by vm.internalImportBusy.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    OverlayDialog(show = true, title = "内置书源", onDismissRequest = onDismiss) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (pack in packs) {
                Button(onClick = { vm.importInternalSources(pack) }, enabled = !busy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(pack.label) }
            }
            if (message.isNotBlank()) Text(message, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            Button(onClick = onDismiss, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("关闭") }
        }
    }
}
