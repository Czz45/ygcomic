package com.yg.comic.ui.settings

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.yg.comic.diagnostics.AppDiagnostics
import com.yg.comic.diagnostics.DiagSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.yg.comic.data.BookRepository
import com.yg.comic.data.LegadoBackupImporter
import com.yg.comic.data.SettingsStore
import com.yg.comic.model.*
import com.yg.comic.sr.SRModel
import com.yg.comic.sr.SuperResolutionManager
import com.yg.comic.ui.components.ActionProgressRow
import com.yg.comic.ui.components.DialogActions
import com.yg.comic.ui.components.LargeTitle
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.basic.ArrowRight
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun SettingsScreen(
    repo: BookRepository,
    store: SettingsStore,
    nav: NavController,
    vm: SettingsViewModel = viewModel { SettingsViewModel(repo, store) },
) {
    val context = LocalContext.current
    // 进入设置页、以及 App 回到前台/设置页恢复时都重新检测源插件，避免“装插件前已启动、设置页一直显示未接入”。
    LaunchedEffect(Unit) { vm.refreshPlugin() }
    val settingsLifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(settingsLifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) vm.refreshPlugin()
        }
        settingsLifecycleOwner.lifecycle.addObserver(observer)
        onDispose { settingsLifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val theme by vm.theme.collectAsState()
    val direction by vm.direction.collectAsState()
    val dual by vm.dual.collectAsState()
    val scale by vm.scale.collectAsState()
    val sensitivity by vm.sensitivity.collectAsState()
    val cacheLimit by vm.cacheLimit.collectAsState()
    val betaChannel by vm.betaChannel.collectAsState()
    val sources by vm.sources.collectAsState()
    val cacheSize by vm.cacheSize.collectAsState()
    val updateState by vm.updateState.collectAsState()
    val pluginStatus by vm.pluginStatus.collectAsState()
    val autoSortEnabled by vm.autoSortEnabled.collectAsState()
    val readStats by store.readStats.collectAsState(initial = SettingsStore.ReadStats(0L, 0L))
    val srEnabled by store.srEnabled.collectAsState(initial = false)
    val srModelKey by store.srModelKey.collectAsState(initial = "realesrgan_anime_fast")
    val autoCropEnabled by store.autoCropEnabled.collectAsState(initial = false)
    val preloadSrEnabled by store.preloadSrEnabled.collectAsState(initial = false)
    val srWifiOnly by store.srWifiOnly.collectAsState(initial = true)
    val srCacheQuotaMb by store.srCacheQuotaMb.collectAsState(initial = 2048)
    val srModel = remember(srModelKey) { SRModel.fromKey(srModelKey) }
    val srManager = remember(context) { SuperResolutionManager(context, store) }
    val scope = rememberCoroutineScope()
    var srDownloadMsg by remember { mutableStateOf("") }

    var showClearConfirm by remember { mutableStateOf(false) }
    var importResult by remember { mutableStateOf<LegadoBackupImporter.Result?>(null) }
    var importing by remember { mutableStateOf(false) }
    var importProgress by remember { mutableStateOf("") }
    // 进度条用的两个量：定长阶段（读书源/导规则）的比例 + 逐本对齐的比例
    var importPhase by remember { mutableStateOf(0f) }
    var importRatio by remember { mutableStateOf<Float?>(null) }
    // 定长阶段只占前面一小段，剩下 85% 留给逐本对齐，进度条才不会一上来就顶到头
    val importFraction: Float? = when {
        !importing -> null
        importRatio != null -> 0.15f + 0.85f * importRatio!!
        importPhase > 0f -> importPhase
        else -> null
    }

    val pickBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            importing = true
            importProgress = "正在读取备份…"
            importPhase = 0f
            importRatio = null
            importResult = LegadoBackupImporter.import(
                context = context,
                repo = repo,
                uri = uri,
                onProgress = { msg -> if (msg.isNotBlank()) importProgress = msg },
                onCount = { done, total ->
                    if (total > 0) importRatio = done.toFloat() / total
                },
                onPhase = { p -> if (p > importPhase) importPhase = p },
            )
            importing = false
            importProgress = ""
            importPhase = 0f
            importRatio = null
        }
    }

    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(uri, flags)
            vm.addSource(uri.toString(), Uri.decode(uri.toString()).substringAfterLast('/'))
        }
    }

    val themeLabels = ThemeMode.entries.map { it.label }
    val directionLabels = PageDirection.entries.map { it.label }
    val srModels = SRModel.allBySpeed()
    val srModelLabels = srModels.map { "${it.label}（${it.tier}）" }
    val srQuotaOptions = listOf(512, 1024, 2048, 4096)
    val srQuotaLabels = srQuotaOptions.map { "$it MB" }

    Scaffold { _ ->
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            item { LargeTitle(title = "设置") }

            item { SectionTitle("朗读") }
            item {
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                    ArrowPreference(
                        title = "朗读设置",
                        summary = "管理多套朗读配置：系统 / 网络 / 本地大模型，各自独立 API Key、音色、语速",
                        startAction = { PrefIcon(Icons.Filled.RecordVoiceOver) },
                        onClick = { nav.navigate("tts_settings") },
                    )
                }
            }

            item { SectionTitle("书源") }
            item {
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                    ArrowPreference(
                        title = "书源管理",
                        summary = "添加/删除书源，按分组与类型整理在线小说来源",
                        startAction = { PrefIcon(Icons.Filled.Cloud) },
                        onClick = { nav.navigate("book_source") },
                    )
                }
            }

            item { SectionTitle("源插件") }
            item {
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                    val ps = pluginStatus
                    ArrowPreference(
                        title = when (ps) {
                            is SettingsViewModel.PluginStatus.Installed,
                            is SettingsViewModel.PluginStatus.Error -> "已接入插件"
                            else -> "未接入插件"
                        },
                        summary = when (ps) {
                            is SettingsViewModel.PluginStatus.Installed ->
                                "${ps.name} v${ps.version} · 已接入 ${ps.sourceCount} 个源"
                            is SettingsViewModel.PluginStatus.Error -> ps.message
                            else -> "安装「YGComic 源插件」后可用全部内置书源；点此重新检测"
                        },
                        startAction = { PrefIcon(Icons.Filled.Extension) },
                        onClick = { vm.refreshPlugin() },
                    )
                }
            }

            item { SectionTitle("净化") }
            item {
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                    ArrowPreference(
                        title = "替换 / 净化规则",
                        summary = "去广告、去乱码、替换正文与标题；支持导入分享的替换规则",
                        startAction = { PrefIcon(Icons.Filled.FilterAlt) },
                        onClick = { nav.navigate("replace_rules") },
                    )
                }
            }

            item { SectionTitle("备份与迁移") }
            item {
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                    // 导入进行中：这一行本身变成进度条（从左往右变蓝），不再是"点一下没反应、只有一行小字"
                    if (importing) {
                        ActionProgressRow(
                            title = "导入「阅读」备份",
                            label = importProgress.ifBlank { "正在导入书源与书…" },
                            progress = importFraction,
                            modifier = Modifier.padding(6.dp),
                        )
                    } else {
                        ArrowPreference(
                            title = "导入「阅读」备份",
                            summary = "选阅读(Legado)的 backup.zip：先导入全部书源，再按书名/章节对齐导入书籍与进度",
                            startAction = { PrefIcon(Icons.Filled.Restore) },
                            onClick = {
                                pickBackup.launch(
                                    arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")
                                )
                            },
                        )
                    }
                }
            }

            item { SectionTitle("外观") }
            item {
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                    OverlayDropdownPreference(
                        items = themeLabels,
                        selectedIndex = ThemeMode.entries.indexOf(theme).coerceAtLeast(0),
                        title = "主题",
                        summary = "跟随系统 / 浅色 / 深色",
                        startAction = { PrefIcon(Icons.Filled.Palette) },
                        onSelectedIndexChange = { vm.setTheme(ThemeMode.entries[it]) },
                    )
                }
            }

            item { SectionTitle("阅读") }
            item {
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                    OverlayDropdownPreference(
                        items = directionLabels,
                        selectedIndex = PageDirection.entries.indexOf(direction).coerceAtLeast(0),
                        title = "翻页方向",
                        summary = "从左往右 / 从右往左 / 上下滚动",
                        startAction = { PrefIcon(Icons.Filled.Swipe) },
                        onSelectedIndexChange = { vm.setDirection(PageDirection.entries[it]) },
                    )
                    SwitchPreference(
                        checked = dual,
                        onCheckedChange = { vm.setDual(it) },
                        title = "双页模式",
                        summary = "横屏时并排显示两页",
                        startAction = { PrefIcon(Icons.Filled.ImportContacts) },
                    )
                    SwitchPreference(
                        checked = autoSortEnabled,
                        onCheckedChange = { vm.setAutoSortEnabled(it) },
                        title = "智能排序",
                        summary = "根据书源质量自动排序（网络 / 章节 / 正文）",
                        startAction = { PrefIcon(Icons.Filled.FilterAlt) },
                    )
                    SliderPreference(
                        title = "缩放",
                        value = scale,
                        valueRange = 0.5f..2.5f,
                        format = { "${String.format("%.1f", it)}x" },
                        onValueChange = { vm.setScale(it) },
                    )
                    SliderPreference(
                        title = "手势灵敏度",
                        value = sensitivity,
                        valueRange = 0.5f..2.0f,
                        format = { "${String.format("%.1f", it)}x" },
                        onValueChange = { vm.setSensitivity(it) },
                    )
                }
            }

            item { SectionTitle("来源文件夹") }
            items(sources.size) { idx ->
                val s = sources[idx]
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                    ArrowPreference(
                        title = s.displayName,
                        summary = s.uri,
                        startAction = { PrefIcon(Icons.Filled.Folder) },
                        onClick = { vm.removeSource(s.id) },
                    )
                }
            }
            item {
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                    ArrowPreference(
                        title = "添加来源文件夹",
                        summary = "点击选择",
                        startAction = { PrefIcon(Icons.Filled.Add) },
                        onClick = { pickFolder.launch(null) },
                    )
                }
            }

            item { SectionTitle("缓存") }
            item {
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                    SliderPreference(
                        title = "磁盘缓存上限",
                        value = cacheLimit.toFloat(),
                        valueRange = 128f..2048f,
                        steps = 6,
                        format = { "${it.toInt()} MB" },
                        onValueChange = { vm.setCacheLimit(it.toInt()) },
                    )
                    Text(
                        "当前缓存 ${cacheSize / 1024 / 1024} MB（不含原始导入文件）",
                        fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                    ArrowPreference(
                        title = "清空缓存",
                        summary = "仅清理临时/解码缓存，不删除原始文件",
                        startAction = { PrefIcon(Icons.Filled.Delete) },
                        onClick = { showClearConfirm = true },
                    )
                }
            }

            item { SectionTitle("漫画超级分辨率") }
            item {
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                    SwitchPreference(
                        checked = srEnabled,
                        onCheckedChange = { scope.launch { store.setSrEnabled(it) } },
                        title = "超级分辨率",
                        summary = "对所有漫画图生效（网络 / 本地图片 / PDF），可开关对比效果",
                        startAction = { PrefIcon(Icons.Filled.AutoAwesome) },
                    )
                    SwitchPreference(
                        checked = preloadSrEnabled,
                        onCheckedChange = { scope.launch { store.setPreloadSrEnabled(it) } },
                        title = "预超分（后台批量）",
                        summary = "在后台把整章图片超分好存到磁盘，看时直接读取，避免边看边算卡顿。关闭则退回实时超分。",
                        startAction = { PrefIcon(Icons.Filled.AutoAwesome) },
                    )
                    SwitchPreference(
                        checked = srWifiOnly,
                        onCheckedChange = { scope.launch { store.setSrWifiOnly(it) } },
                        title = "仅 WiFi 预超分",
                        summary = "只在 WiFi 下进行后台预超分，避免消耗移动流量",
                        startAction = { PrefIcon(Icons.Filled.Wifi) },
                    )
                    OverlayDropdownPreference(
                        items = srQuotaLabels,
                        selectedIndex = srQuotaOptions.indexOf(srCacheQuotaMb).coerceAtLeast(0),
                        title = "预超分缓存上限",
                        summary = "当前：$srCacheQuotaMb MB（磁盘缓存超过后自动清理最久未用的）",
                        startAction = { PrefIcon(Icons.Filled.Storage) },
                        onSelectedIndexChange = { index ->
                            scope.launch { store.setSrCacheQuotaMb(srQuotaOptions[index]) }
                        },
                    )
                    SwitchPreference(
                        checked = autoCropEnabled,
                        onCheckedChange = { scope.launch { store.setAutoCropEnabled(it) } },
                        title = "自动裁剪白边",
                        summary = "裁掉漫画页四周的纯白或纯黑边，默认关闭避免误裁",
                        startAction = { PrefIcon(Icons.Filled.CropFree) },
                    )
                    OverlayDropdownPreference(
                        items = srModelLabels,
                        selectedIndex = srModels.indexOf(srModel).coerceAtLeast(0),
                        title = "模型挡位",
                        summary = "当前：${srModel.label}（${srModel.tier}）",
                        startAction = { PrefIcon(Icons.Filled.Tune) },
                        onSelectedIndexChange = { index ->
                            val m = srModels[index]
                            scope.launch {
                                store.setSrModelKey(m.key)
                                srManager.switchModel(m)
                            }
                        },
                    )
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Button(
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColorsPrimary(),
                            onClick = {
                                scope.launch {
                                    srDownloadMsg = "下载中…"
                                    val ok = srManager.downloadModel(srModel) { p, msg -> srDownloadMsg = "$p% $msg" }
                                    srDownloadMsg = if (ok) "已就绪" else "下载失败，请检查网络"
                                }
                            },
                        ) {
                            Text(if (srManager.isModelReady(srModel)) "重新下载模型" else "下载模型")
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            srDownloadMsg,
                            fontSize = MiuixTheme.textStyles.body2.fontSize,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
            }

            item { SectionTitle("阅读统计") }
            item {
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                    ArrowPreference(
                        title = "阅读时长",
                        summary = "今日 ${formatDuration(readStats.todayMs)} · 累计 ${formatDuration(readStats.totalMs)}",
                        startAction = { PrefIcon(Icons.Filled.Schedule) },
                        onClick = {},
                    )
                }
            }

            item { SectionTitle("关于与更新") }
            item {
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                    SwitchPreference(
                        checked = betaChannel,
                        onCheckedChange = { vm.setBetaChannel(it) },
                        title = "测试版更新通道",
                        summary = if (betaChannel) "已开启：检测最新测试版（含 prerelease）"
                        else "已关闭：只检测正式版本",
                        startAction = { PrefIcon(Icons.Filled.Science) },
                    )
                }
            }
            item {
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                    // 检测/下载进行中：同一行变成进度条（下载有百分比，检测用扫动）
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
                        else -> ArrowPreference(
                            title = "检查更新",
                            summary = "当前 v${vm.versionName} (${vm.versionCode}) · 检测${if (betaChannel) "测试版" else "正式版"} · 点击检测",
                            startAction = { PrefIcon(Icons.Filled.SystemUpdate) },
                            onClick = { vm.checkUpdate() },
                        )
                    }
                }
            }
            item { DiagnosticLogPreference() }
        }
    }

    // 更新流程：检测中/下载中改由上面那行自身画进度条，这里只处理"有结果"的弹窗
    when (val st = updateState) {
        is SettingsViewModel.UpdateState.Checking -> {}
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
            summary = "当前 v${vm.versionName} → ${st.release.version} · ${String.format("%.1f", st.release.sizeMb)} MB\n\n${st.release.notes.take(300)}",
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
        is SettingsViewModel.UpdateState.Downloading -> {}
        is SettingsViewModel.UpdateState.NoneAvailable -> OverlayDialog(
            show = true,
            title = if (st.beta) "暂无可用测试版" else "暂无正式版",
            summary = if (st.beta) "这个通道里目前没有任何版本。"
            else "目前还没有发布正式版。想第一时间拿到新版本，可以把上面的「测试版更新通道」打开。",
            onDismissRequest = { vm.resetUpdate() },
        ) {}
        is SettingsViewModel.UpdateState.ReadyToInstall,
        is SettingsViewModel.UpdateState.Idle -> {}
    }

    importResult?.let { r ->
        val summaryText = if (r.error != null) r.error else buildString {
            append("备份 ${r.total} 本：已有 ${r.matched.size} 本更新了进度，新加 ${r.added.size} 本，失败 ${r.failed.size} 本")
            if (r.added.any { it.noToc }) append("\n其中 ${r.added.count { it.noToc }} 本源站没目录，可进书自己换源")
            if (r.sourcesAdded > 0) append("\n导入书源 ${r.sourcesAdded} 个")
            if (r.rulesAdded > 0) append("；导入净化规则 ${r.rulesAdded} 条")
            if (r.matched.isNotEmpty()) {
                append("\n\n进度已更新：")
                r.matched.take(8).forEach {
                    val flag = if (it.byTitle) "" else "（按章号，可能有偏差）"
                    append("\n· ${it.name} 第 ${it.chapter + 1} 章$flag${if (it.viaSearch) "（用搜索找到的源）" else ""}")
                }
                if (r.matched.size > 8) append("\n…等 ${r.matched.size} 本")
            }
            if (r.added.isNotEmpty()) {
                append("\n\n已加入书架：")
                r.added.take(8).forEach {
                    val warn = if (it.noToc) "（源站没目录，需手动换源）" else ""
                    append("\n· ${it.name} 第 ${it.chapter + 1} 章${if (it.viaSearch) "（搜索换源）" else ""}$warn")
                }
                if (r.added.size > 8) append("\n…等 ${r.added.size} 本")
            }
            if (r.failed.isNotEmpty()) {
                append("\n\n没成功的：")
                r.failed.take(8).forEach { append("\n· $it") }
                if (r.failed.size > 8) append("\n…等 ${r.failed.size} 本")
            }
        }
        OverlayDialog(
            show = true,
            title = if (r.ok) "导入完成" else "导入失败",
            summary = summaryText,
            onDismissRequest = { importResult = null },
        ) {
            DialogActions(cancelText = "关闭", onCancel = { importResult = null }, onConfirm = { importResult = null }, confirmText = "知道了")
        }
    }

    OverlayDialog(
        show = showClearConfirm,
        title = "清空缓存",
        summary = "仅删除本地库内的临时/解码缓存，不会删除你原始导入的文件。",
        onDismissRequest = { showClearConfirm = false },
    ) {
        TextButton(text = "确认清空", onClick = { vm.clearCache(); showClearConfirm = false })
    }
}

@Composable
private fun DiagnosticLogPreference() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var sessions by remember { mutableStateOf<List<DiagSession>>(emptyList()) }
    var selected by remember { mutableStateOf<DiagSession?>(null) }
    var body by remember { mutableStateOf("") }
    // 导出到 SAF 前先把"当前选中会话"的 id 暂存；真正写文件时实时重读该会话，绝不缓存旧内容。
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
    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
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
                Text(body.ifBlank { "这次启动还没有诊断记录" }, modifier = Modifier.fillMaxWidth()
                    .heightIn(max = 240.dp).verticalScroll(rememberScrollState()), style = MiuixTheme.textStyles.body2)
                Row {
                    TextButton(text = "复制", enabled = body.isNotBlank(), onClick = {
                        val clip = android.content.ClipData.newPlainText("YGComic 诊断日志", body)
                        clip.description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                        context.getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(clip)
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

/** 毫秒 → "X小时Y分" / "X分" / "不足1分" */
private fun formatDuration(ms: Long): String {
    if (ms <= 0) return "0 分"
    val minutes = ms / 60_000L
    val hours = minutes / 60L
    return if (hours > 0) "$hours 小时 ${minutes % 60} 分" else "$minutes 分"
}

@Composable
private fun PrefIcon(icon: ImageVector) {
    Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp),
        tint = MiuixTheme.colorScheme.onBackground)
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        fontSize = MiuixTheme.textStyles.subtitle.fontSize,
        fontWeight = FontWeight.Medium,
        color = MiuixTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
    )
}

@Composable
private fun SliderPreference(
    title: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int = 0,
    format: (Float) -> String,
    onValueChange: (Float) -> Unit,
) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, fontSize = MiuixTheme.textStyles.body2.fontSize,
                color = MiuixTheme.colorScheme.onSurface)
            Spacer(Modifier.weight(1f))
            Text(format(value), fontSize = MiuixTheme.textStyles.body2.fontSize,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
        Spacer(Modifier.height(6.dp))
        Slider(value = value, onValueChange = onValueChange, valueRange = valueRange, steps = steps)
    }
}
