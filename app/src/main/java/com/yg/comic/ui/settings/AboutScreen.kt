package com.yg.comic.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PersistableBundle
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Science
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.yg.comic.data.BookRepository
import com.yg.comic.data.SettingsStore
import com.yg.comic.diagnostics.AppDiagnostics
import com.yg.comic.diagnostics.DiagSession
import com.yg.comic.shared.ui.about.AboutInfoRow
import com.yg.comic.shared.ui.about.AboutPageState
import com.yg.comic.shared.ui.about.SharedAboutScreen
import com.yg.comic.shared.ui.about.YGCOMIC_REPO_URL
import com.yg.comic.ui.components.ActionProgressRow
import com.yg.comic.ui.components.DialogActions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 关于二级页：视觉与项目列表来自共享模块 :shared，Android 只提供系统边距、
 * 更新通道开关、更新弹窗与诊断日志导出。
 */
@Composable
internal fun AboutScreen(
    repo: BookRepository,
    store: SettingsStore,
    nav: NavController,
    vm: SettingsViewModel = viewModel { SettingsViewModel(repo, store) },
) {
    val context = LocalContext.current
    val betaChannel by vm.betaChannel.collectAsState()
    val updateState by vm.updateState.collectAsState()
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    val pillLabel = when (val st = updateState) {
        is SettingsViewModel.UpdateState.Checking -> "正在检测最新版本…"
        is SettingsViewModel.UpdateState.Downloading -> "正在下载更新 ${st.progress}%"
        is SettingsViewModel.UpdateState.Found -> "发现新版本 v${st.release.version}"
        else -> "检查更新"
    }
    val pillEnabled = updateState !is SettingsViewModel.UpdateState.Checking &&
        updateState !is SettingsViewModel.UpdateState.Downloading

    SharedAboutScreen(
        state = AboutPageState(
            versionName = vm.versionName,
            versionCode = vm.versionCode,
            betaChannel = betaChannel,
            pillLabel = pillLabel,
            pillEnabled = pillEnabled,
            infoRows = listOf(
                AboutInfoRow("应用名称", "万象阅读 YGComic"),
                AboutInfoRow("当前版本", "v${vm.versionName} (${vm.versionCode})"),
                AboutInfoRow("更新通道", if (betaChannel) "测试版" else "正式版"),
                AboutInfoRow("项目仓库", "Czz45/ygcomic", onClick = { openUrl(context, YGCOMIC_REPO_URL) }),
            ),
            onBack = { nav.popBackStack() },
            onCheckUpdate = { vm.checkUpdate() },
            onOpenUrl = { openUrl(context, it) },
        ),
        topInset = statusTop,
        bottomInset = navBottom,
        updateSection = {
            SwitchPreference(
                checked = betaChannel,
                onCheckedChange = { vm.setBetaChannel(it) },
                title = "测试版更新通道",
                summary = if (betaChannel) "已开启：检查更新时检测最新测试版（含 prerelease）"
                else "已关闭：只检测正式版本",
                startAction = { PrefIcon(Icons.Filled.Science) },
            )
            when (val st = updateState) {
                is SettingsViewModel.UpdateState.Checking -> ActionProgressRow(
                    title = "检查更新",
                    label = "正在检测最新版本…",
                    progress = null,
                    modifier = Modifier.padding(6.dp),
                )
                is SettingsViewModel.UpdateState.Downloading -> ActionProgressRow(
                    title = "下载更新",
                    label = "已下载 ${st.progress}%…",
                    progress = st.progress / 100f,
                    modifier = Modifier.padding(6.dp),
                )
                else -> Unit
            }
        },
        diagnosticsSection = {
            DiagnosticLogPreference(embedded = true)
        },
    )

    // 更新结果弹窗
    when (val st = updateState) {
        is SettingsViewModel.UpdateState.UpToDate -> OverlayDialog(
            show = true, title = "已是最新版本", summary = "当前 v${vm.versionName} 已是最新。",
            onDismissRequest = { vm.resetUpdate() },
        ) {}
        is SettingsViewModel.UpdateState.Failed -> OverlayDialog(
            show = true, title = "检查更新", summary = st.message,
            onDismissRequest = { vm.resetUpdate() },
        ) {}
        is SettingsViewModel.UpdateState.Found -> OverlayDialog(
            show = true,
            title = "发现新版本 v${st.release.version}",
            summary = "当前 v${vm.versionName} → v${st.release.version} · ${String.format("%.1f", st.release.sizeMb)} MB\n\n${st.release.notes.take(300)}",
            onDismissRequest = { vm.resetUpdate() },
        ) {
            DialogActions(
                cancelText = "稍后",
                confirmText = "下载并安装",
                primaryOnLeft = true,
                onCancel = { vm.resetUpdate() },
                onConfirm = { vm.downloadUpdate(st.release, context) },
            )
        }
        is SettingsViewModel.UpdateState.NoneAvailable -> OverlayDialog(
            show = true,
            title = if (st.beta) "暂无可用测试版" else "暂无正式版",
            summary = if (st.beta) "这个通道里目前没有任何版本。"
            else "目前还没有发布正式版。想第一时间拿到新版本，可以把上面的「测试版更新通道」打开。",
            onDismissRequest = { vm.resetUpdate() },
        ) {}
        is SettingsViewModel.UpdateState.Checking,
        is SettingsViewModel.UpdateState.Downloading,
        is SettingsViewModel.UpdateState.ReadyToInstall,
        is SettingsViewModel.UpdateState.Idle -> {}
    }
}

private fun openUrl(context: Context, url: String) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }.onFailure {
        Toast.makeText(context, "没有可打开链接的浏览器", Toast.LENGTH_SHORT).show()
    }
}

@Composable
private fun DiagnosticLogPreference(embedded: Boolean = false) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var sessions by remember { mutableStateOf<List<DiagSession>>(emptyList()) }
    var selected by remember { mutableStateOf<DiagSession?>(null) }
    var body by remember { mutableStateOf("") }
    var exportTarget by remember { mutableStateOf<String?>(null) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val target = exportTarget
        exportTarget = null
        if (uri != null && target != null) scope.launch {
            val live = AppDiagnostics.readSession(target)
            val saved = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri)?.use { it.write(live.encodeToByteArray()) } != null }
                    .getOrDefault(false)
            }
            Toast.makeText(context, if (saved) "诊断日志已导出" else "导出诊断日志失败", Toast.LENGTH_SHORT).show()
        }
    }
    suspend fun pick(session: DiagSession) {
        selected = session
        body = AppDiagnostics.readSession(session.fileName)
    }
    val entry: @Composable () -> Unit = {
        ArrowPreference(
            title = "诊断日志",
            summary = "按每次启动分开保存，可选会话导出",
            startAction = { PrefIcon(Icons.Filled.BugReport) },
            onClick = {
                scope.launch {
                    val all = AppDiagnostics.sessions()
                    sessions = all
                    all.firstOrNull()?.let { pick(it) }
                }
            },
        )
    }
    if (embedded) {
        entry()
    } else {
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Column(Modifier.fillMaxWidth()) { entry() }
        }
    }
    if (sessions.isNotEmpty()) {
        OverlayDialog(show = true, title = "诊断日志", onDismissRequest = { sessions = emptyList() }) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("选择一次启动（最新的在上）", style = MiuixTheme.textStyles.body2)
                Column(modifier = Modifier.fillMaxWidth().heightIn(max = 132.dp).verticalScroll(rememberScrollState())) {
                    sessions.forEach { session ->
                        val chosen = session.fileName == selected?.fileName
                        val tags = buildString {
                            if (session.hasAnime) append(" 番剧")
                            if (session.hasSniff) append(" 嗅探")
                        }
                        Text(
                            text = "${if (chosen) "● " else "○ "}${session.label}  v${session.version}$tags",
                            style = MiuixTheme.textStyles.body2,
                            color = if (chosen) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onBackground,
                            modifier = Modifier.fillMaxWidth().clickable { scope.launch { pick(session) } }
                                .padding(vertical = 6.dp, horizontal = 2.dp),
                        )
                    }
                }
                Text(
                    body.ifBlank { "这次启动还没有诊断记录" },
                    modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp).verticalScroll(rememberScrollState()),
                    style = MiuixTheme.textStyles.body2,
                )
                Row {
                    TextButton(text = "复制", enabled = body.isNotBlank(), onClick = {
                        val clip = ClipData.newPlainText("YGComic 诊断日志", body)
                        clip.description.extras = PersistableBundle().apply {
                            putBoolean("android.content.extra.IS_SENSITIVE", true)
                        }
                        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
                    })
                    TextButton(text = "导出本次", enabled = selected != null, onClick = {
                        val target = selected?.fileName ?: return@TextButton
                        exportTarget = target
                        export.launch("ygcomic-diag-${target.removeSuffix(".txt")}.txt")
                    })
                    TextButton(text = "关闭", onClick = { sessions = emptyList() })
                }
            }
        }
    }
}