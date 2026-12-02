package com.yg.comic.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.yg.comic.BuildConfig
import com.yg.comic.data.SettingsStore
import com.yg.comic.update.UpdateManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog

/**
 * 332/334：启动自动检查更新（Miuix 风格弹窗）。
 * 启动后并发检查（含镜像兜底）最新版本；若比当前 BuildConfig.VERSION_NAME 新、且不是用户上次点“稍后”的版本，
 * 弹出全局更新窗口（下载更新 / 稍后）。是否包含测试版（prerelease）由设置里的 betaChannel 决定。
 * 334：弹窗从 Material3 AlertDialog 换成 Miuix WindowDialog；下载中显示 Miuix 风格进度与“切换线路/失败”提示，
 * 失败时恢复按钮并给出明确错误文案。
 */
@Composable
internal fun StartupUpdateGate(store: SettingsStore) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var release by remember { mutableStateOf<UpdateManager.Release?>(null) }
    var downloading by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(0) }
    var statusText by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        val beta = runCatching { store.betaChannel.first() }.getOrDefault(false)
        val skipped = runCatching { store.skippedUpdateVersion.first() }.getOrDefault("")
        val rel = runCatching { UpdateManager.checkLatest(beta = beta) }.getOrNull() ?: return@LaunchedEffect
        if (UpdateManager.isNewer(rel.version, BuildConfig.VERSION_NAME) && rel.version != skipped) {
            release = rel
        }
    }

    val rel = release ?: return
    val dismissAsLater = {
        scope.launch { runCatching { store.setSkippedUpdateVersion(rel.version) } }
        release = null
    }

    WindowDialog(
        show = true,
        title = "发现新版本 ${rel.version}",
        onDismissRequest = { if (!downloading) dismissAsLater() },
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
            Text(
                "当前版本 ${BuildConfig.VERSION_NAME}",
                fontSize = MiuixTheme.textStyles.body2.fontSize,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            if (rel.notes.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(rel.notes, fontSize = MiuixTheme.textStyles.body2.fontSize)
            }
            if (downloading) {
                Spacer(Modifier.height(12.dp))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.2f)),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(progress.coerceIn(0, 100) / 100f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(4.dp))
                            .background(MiuixTheme.colorScheme.primary),
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "下载中… $progress%",
                    fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            if (statusText.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    statusText,
                    fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            if (errorText.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    errorText,
                    fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                    color = MiuixTheme.colorScheme.error,
                )
            }
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = { if (!downloading) dismissAsLater() },
                    enabled = !downloading,
                    modifier = Modifier.weight(1f),
                ) { Text("稍后") }
                Button(
                    onClick = {
                        errorText = ""
                        statusText = ""
                        progress = 0
                        downloading = true
                        scope.launch {
                            val apk = UpdateManager.download(
                                context = context,
                                url = rel.apkUrl,
                                onStage = { s -> statusText = s },
                                onProgress = { p -> progress = p },
                            )
                            if (apk != null) {
                                statusText = ""
                                UpdateManager.install(context, apk)
                                release = null
                            } else {
                                errorText = statusText.ifBlank { "下载失败，请检查网络后重试" }
                                downloading = false
                                progress = 0
                                statusText = ""
                            }
                        }
                    },
                    enabled = !downloading,
                    colors = ButtonDefaults.buttonColorsPrimary(),
                    modifier = Modifier.weight(1f),
                ) { Text(if (downloading) "下载中…" else "下载更新") }
            }
        }
    }
}
