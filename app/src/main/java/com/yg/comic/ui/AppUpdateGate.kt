package com.yg.comic.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.yg.comic.BuildConfig
import com.yg.comic.data.SettingsStore
import com.yg.comic.update.UpdateManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 332：启动自动检查更新。
 * 启动后并发检查（含镜像兜底）最新版本；若比当前 BuildConfig.VERSION_NAME 新、且不是用户上次点"稍后"的版本，
 * 弹出全局更新窗口（下载更新 / 稍后）。是否包含测试版（prerelease）由设置里的 betaChannel 决定。
 */
@Composable
internal fun StartupUpdateGate(store: SettingsStore) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var release by remember { mutableStateOf<UpdateManager.Release?>(null) }
    var downloading by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        val beta = runCatching { store.betaChannel.first() }.getOrDefault(false)
        val skipped = runCatching { store.skippedUpdateVersion.first() }.getOrDefault("")
        val rel = runCatching { UpdateManager.checkLatest(beta = beta) }.getOrNull() ?: return@LaunchedEffect
        if (UpdateManager.isNewer(rel.version, BuildConfig.VERSION_NAME) && rel.version != skipped) {
            release = rel
        }
    }

    val rel = release ?: return

    AlertDialog(
        onDismissRequest = {
            // 点外部/返回：等同"稍后"，记下版本号，避免同版本反复弹。
            scope.launch { runCatching { store.setSkippedUpdateVersion(rel.version) } }
            release = null
        },
        title = { Text("发现新版本 ${rel.version}") },
        text = {
            Column {
                Text("当前版本 ${BuildConfig.VERSION_NAME}")
                Spacer(Modifier.height(8.dp))
                if (rel.notes.isNotBlank()) {
                    Text(rel.notes)
                    Spacer(Modifier.height(8.dp))
                }
                if (downloading) {
                    LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
                    Text("下载中… $progress%", modifier = Modifier.padding(top = 6.dp))
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !downloading,
                onClick = {
                    downloading = true
                    scope.launch {
                        val apk = UpdateManager.download(context, rel.apkUrl) { p -> progress = p }
                        if (apk != null) {
                            UpdateManager.install(context, apk)
                            release = null
                        } else {
                            downloading = false
                        }
                    }
                },
            ) { Text(if (downloading) "下载中…" else "下载更新") }
        },
        dismissButton = {
            TextButton(
                enabled = !downloading,
                onClick = {
                    scope.launch { runCatching { store.setSkippedUpdateVersion(rel.version) } }
                    release = null
                },
            ) { Text("稍后") }
        },
    )
}
