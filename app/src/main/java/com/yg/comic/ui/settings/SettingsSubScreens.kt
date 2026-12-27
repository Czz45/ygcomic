package com.yg.comic.ui.settings

import android.net.Uri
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.yg.comic.data.BookRepository
import com.yg.comic.data.LegadoBackupImporter
import com.yg.comic.data.ReadingActivityStore
import com.yg.comic.data.ReadingSnapshot
import com.yg.comic.data.SettingsStore
import com.yg.comic.model.PageDirection
import com.yg.comic.model.ThemeMode
import com.yg.comic.sr.SRModel
import com.yg.comic.sr.SuperResolutionManager
import com.yg.comic.ui.components.ActionProgressRow
import com.yg.comic.ui.components.DialogActions
import com.yg.comic.ui.components.LargeTitle
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 内容与书源二级页：书源管理、替换规则、插件状态、本地来源文件夹。 */
@Composable
internal fun ContentSourceSettingsScreen(
    repo: BookRepository,
    store: SettingsStore,
    nav: NavController,
    vm: SettingsViewModel = viewModel { SettingsViewModel(repo, store) },
) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { vm.refreshPlugin() }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) vm.refreshPlugin()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val sources by vm.sources.collectAsState()
    val pluginStatus by vm.pluginStatus.collectAsState()

    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            val flags = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                android.content.Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(uri, flags)
            vm.addSource(uri.toString(), Uri.decode(uri.toString()).substringAfterLast('/'))
        }
    }

    SettingsSubPage(title = "内容与书源", onBack = { nav.popBackStack() }) {
        item { SectionTitle("在线书源") }
        item {
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                ArrowPreference(
                    title = "书源管理",
                    summary = "添加/删除书源，按分组与类型整理在线小说来源",
                    startAction = { PrefIcon(Icons.Filled.Cloud) },
                    onClick = { nav.navigate("book_source") },
                )
                ArrowPreference(
                    title = "替换 / 净化规则",
                    summary = "去广告、去乱码、替换正文与标题；支持导入分享的替换规则",
                    startAction = { PrefIcon(Icons.Filled.FilterAlt) },
                    onClick = { nav.navigate("replace_rules") },
                )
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
        item { SectionTitle("本地来源文件夹") }
        item {
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                ArrowPreference(
                    title = "添加来源文件夹",
                    summary = "点击选择本地文件夹作为漫画 / 本地书来源",
                    startAction = { PrefIcon(Icons.Filled.Add) },
                    onClick = { pickFolder.launch(null) },
                )
                sources.forEach { s ->
                    ArrowPreference(
                        title = s.displayName,
                        summary = "${s.uri}（点击移除）",
                        startAction = { PrefIcon(Icons.Filled.Folder) },
                        onClick = { vm.removeSource(s.id) },
                    )
                }
            }
        }
    }
}

/** 阅读与朗读二级页：朗读设置、翻页、双页、缩放、手势与自动裁剪。 */
@Composable
internal fun ReadingSettingsScreen(
    repo: BookRepository,
    store: SettingsStore,
    nav: NavController,
    vm: SettingsViewModel = viewModel { SettingsViewModel(repo, store) },
) {
    val direction by vm.direction.collectAsState()
    val dual by vm.dual.collectAsState()
    val scale by vm.scale.collectAsState()
    val sensitivity by vm.sensitivity.collectAsState()
    val autoSortEnabled by vm.autoSortEnabled.collectAsState()
    val autoCropEnabled by store.autoCropEnabled.collectAsState(initial = false)
    val scope = rememberCoroutineScope()
    val directionLabels = PageDirection.entries.map { it.label }

    SettingsSubPage(title = "阅读与朗读", onBack = { nav.popBackStack() }) {
        item {
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                ArrowPreference(
                    title = "朗读设置",
                    summary = "管理多套朗读配置：系统 / 网络 / 本地大模型，各自独立 API Key、音色、语速",
                    startAction = { PrefIcon(Icons.Filled.RecordVoiceOver) },
                    onClick = { nav.navigate("tts_settings") },
                )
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
                SwitchPreference(
                    checked = autoCropEnabled,
                    onCheckedChange = { scope.launch { store.setAutoCropEnabled(it) } },
                    title = "自动裁剪白边",
                    summary = "裁掉漫画页四周的纯白或纯黑边，默认关闭避免误裁",
                    startAction = { PrefIcon(Icons.Filled.CropFree) },
                )
            }
        }
    }
}

/** 漫画超分二级页：开关、预超分、缓存上限、模型挡位与模型下载。 */
@Composable
internal fun ComicSrSettingsScreen(
    store: SettingsStore,
    nav: NavController,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val srEnabled by store.srEnabled.collectAsState(initial = false)
    val srModelKey by store.srModelKey.collectAsState(initial = "realesrgan_anime_fast")
    val preloadSrEnabled by store.preloadSrEnabled.collectAsState(initial = false)
    val srWifiOnly by store.srWifiOnly.collectAsState(initial = true)
    val srCacheQuotaMb by store.srCacheQuotaMb.collectAsState(initial = 2048)
    val srModel = remember(srModelKey) { SRModel.fromKey(srModelKey) }
    val srManager = remember(context) { SuperResolutionManager(context, store) }
    var srDownloadMsg by remember { mutableStateOf("") }

    val srModels = SRModel.allBySpeed()
    val srModelLabels = srModels.map { "${it.label}（${it.tier}）" }
    val srQuotaOptions = listOf(512, 1024, 2048, 4096)
    val srQuotaLabels = srQuotaOptions.map { "$it MB" }

    SettingsSubPage(title = "漫画超分", onBack = { nav.popBackStack() }) {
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
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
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
    }
}

/** 外观与数据二级页：主题、缓存、备份导入、观看时长与统计入口。 */
@Composable
internal fun AppearanceDataSettingsScreen(
    repo: BookRepository,
    store: SettingsStore,
    nav: NavController,
    vm: SettingsViewModel = viewModel { SettingsViewModel(repo, store) },
) {
    val context = LocalContext.current
    val theme by vm.theme.collectAsState()
    val cacheLimit by vm.cacheLimit.collectAsState()
    val cacheSize by vm.cacheSize.collectAsState()
    val activityStore = remember { ReadingActivityStore.get(context) }
    val activitySnapshot by activityStore.snapshot.collectAsState(initial = ReadingSnapshot())
    val scope = rememberCoroutineScope()

    var showClearConfirm by remember { mutableStateOf(false) }
    var importResult by remember { mutableStateOf<LegadoBackupImporter.Result?>(null) }
    var importing by remember { mutableStateOf(false) }
    var importProgress by remember { mutableStateOf("") }
    var importPhase by remember { mutableStateOf(0f) }
    var importRatio by remember { mutableStateOf<Float?>(null) }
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

    val themeLabels = ThemeMode.entries.map { it.label }

    SettingsSubPage(title = "外观与数据", onBack = { nav.popBackStack() }) {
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
        item { SectionTitle("缓存与数据") }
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
        item { SectionTitle("记录与统计") }
        item {
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                ArrowPreference(
                    title = "观看时长与统计",
                    summary = "今日 ${formatDuration(activitySnapshot.msOn(java.time.LocalDate.now()))} · 累计 ${formatDuration(activitySnapshot.totalMs)} · 连续 ${activitySnapshot.streakDays} 天",
                    startAction = { PrefIcon(Icons.Filled.Schedule) },
                    onClick = { nav.navigate("reading_stats") { launchSingleTop = true } },
                )
            }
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
}

/** 设置二级页统一壳：大标题带返回 + 懒加载内容。 */
@Composable
internal fun SettingsSubPage(
    title: String,
    onBack: () -> Unit,
    content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit,
) {
    Scaffold { _ ->
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 28.dp),
        ) {
            item { LargeTitle(title = title, onBack = onBack) }
            content()
        }
    }
}

@Composable
internal fun PrefIcon(icon: ImageVector) {
    Icon(
        icon,
        contentDescription = null,
        modifier = Modifier.size(22.dp),
        tint = MiuixTheme.colorScheme.onBackground,
    )
}

@Composable
internal fun SectionTitle(text: String) {
    Text(
        text,
        fontSize = MiuixTheme.textStyles.subtitle.fontSize,
        fontWeight = FontWeight.Medium,
        color = MiuixTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
    )
}

@Composable
internal fun SliderPreference(
    title: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int = 0,
    format: (Float) -> String,
    onValueChange: (Float) -> Unit,
) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                title,
                fontSize = MiuixTheme.textStyles.body2.fontSize,
                color = MiuixTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.weight(1f))
            Text(
                format(value),
                fontSize = MiuixTheme.textStyles.body2.fontSize,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        Spacer(Modifier.height(6.dp))
        Slider(value = value, onValueChange = onValueChange, valueRange = valueRange, steps = steps)
    }
}

/** 毫秒 → "X小时Y分" / "X分" / "不足1分" */
internal fun formatDuration(ms: Long): String {
    if (ms <= 0) return "0 分"
    val minutes = ms / 60_000L
    val hours = minutes / 60L
    return if (hours > 0) "$hours 小时 ${minutes % 60} 分" else "$minutes 分"
}