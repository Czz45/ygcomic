package com.yg.comic.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.yg.comic.data.SettingsStore
import com.yg.comic.tts.NetworkTtsRegistry
import com.yg.comic.tts.TtsPreviewPlayer
import com.yg.comic.tts.TtsProfile
import com.yg.comic.tts.TtsVoiceOption
import com.yg.comic.ui.components.DialogActions
import com.yg.comic.ui.components.LargeTitle
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 朗读设置独立页：多套配置各自带 API Key / 音色 / 风格 / 语速；点一行切换当前生效的一套，
 * 下面改的参数只作用于当前配置。
 *
 * 版面全部走 Miuix 原生组件（Card / BasicComponent / TabRow / RadioButton / Slider / TextField / Button），
 * 与 App 其它设置页保持同一套观感，不再自绘圆角块和选中态。
 */
@Composable
fun TtsSettingsScreen(store: SettingsStore, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val profiles by store.ttsProfiles.collectAsState(emptyList())
    val active by store.activeTtsProfile.collectAsState(TtsProfile())

    val engine by store.ttsEngine.collectAsState("system")
    val providerId by store.ttsProvider.collectAsState(NetworkTtsRegistry.defaultId)
    val apiKey by store.ttsApiKey.collectAsState("")
    val baseUrl by store.ttsBaseUrl.collectAsState("")
    val model by store.ttsModel.collectAsState("")
    val protocolOverride by store.ttsProtocol.collectAsState("")
    val authMode by store.ttsAuthMode.collectAsState("bearer")
    val voice by store.ttsVoice.collectAsState("mimo_default")
    val style by store.ttsStyle.collectAsState("")
    val format by store.ttsFormat.collectAsState("wav")
    val volume by store.ttsVolume.collectAsState(1f)
    val cacheSegments by store.ttsCacheSegments.collectAsState(-1)
    val rate by store.ttsRate.collectAsState(1f)
    val preset = NetworkTtsRegistry.preset(providerId)
    val isCustom = providerId == "custom"
    val provider = NetworkTtsRegistry.providerFor(active)

    // 音色：内置预设 + 远端拉取到的（切换服务商后清空远端缓存，免串台）
    var extraVoices by remember(providerId) { mutableStateOf<List<TtsVoiceOption>>(emptyList()) }
    val presetVoices = provider.capabilities.voices
    val allVoices = presetVoices + extraVoices.filter { e -> presetVoices.none { it.id == e.id } }
    var voiceSheet by remember { mutableStateOf(false) }
    var voiceInput by remember { mutableStateOf("") }
    var showVoiceInput by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var refreshMsg by remember { mutableStateOf<String?>(null) }

    var showNameEditor by remember { mutableStateOf(false) }
    var editingId by remember { mutableStateOf<String?>(null) }
    var nameInput by remember { mutableStateOf("") }

    val context = LocalContext.current
    var previewState by remember { mutableIntStateOf(TtsPreviewPlayer.STATE_IDLE) }
    var previewMessage by remember { mutableStateOf<String?>(null) }
    var previewInput by remember { mutableStateOf("") }
    val previewPlayer = remember {
        TtsPreviewPlayer(context, scope, onState = { state, msg ->
            previewState = state
            previewMessage = msg
        })
    }
    DisposableEffect(Unit) { onDispose { previewPlayer.release() } }
    val busy = previewState != TtsPreviewPlayer.STATE_IDLE

    Scaffold { _ ->
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 28.dp)) {
            LargeTitle(title = "朗读设置", onBack = onBack)

            // ---------- 配置 ----------
            SmallTitle("朗读配置", modifier = Modifier.padding(horizontal = 4.dp))
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                profiles.forEachIndexed { index, p ->
                    if (index > 0) HorizontalDivider(Modifier.padding(start = 16.dp))
                    val current = p.id == active.id
                    BasicComponent(
                        title = p.name,
                        summary = profileSummary(p, current),
                        onClick = { if (!current) scope.launch { store.setActiveTtsProfile(p.id) } },
                        endActions = {
                            if (current) {
                                Text(
                                    "使用中",
                                    style = MiuixTheme.textStyles.body2,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    modifier = Modifier.padding(end = 4.dp),
                                )
                            }
                            IconButton(onClick = { editingId = p.id; nameInput = p.name; showNameEditor = true }) {
                                Icon(
                                    Icons.Filled.Edit, contentDescription = "重命名",
                                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            IconButton(onClick = { scope.launch { store.duplicateTtsProfile(p.id) } }) {
                                Icon(
                                    Icons.Filled.ContentCopy, contentDescription = "复制",
                                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            IconButton(onClick = { scope.launch { store.deleteTtsProfile(p.id) } }) {
                                Icon(
                                    Icons.Filled.Delete, contentDescription = "删除",
                                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        },
                    )
                }
                if (profiles.isNotEmpty()) HorizontalDivider(Modifier.padding(start = 16.dp))
                BasicComponent(
                    title = "新增配置",
                    onClick = {
                        editingId = null
                        nameInput = "配置 ${profiles.size + 1}"
                        showNameEditor = true
                    },
                    endActions = {
                        Icon(
                            Icons.Filled.Add, contentDescription = null,
                            tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.size(20.dp),
                        )
                    },
                )
            }

            // ---------- 引擎 ----------
            SmallTitle("朗读引擎", modifier = Modifier.padding(horizontal = 4.dp))
            TabRow(
                tabs = listOf("系统 TTS", "网络 TTS", "本地模型"),
                selectedTabIndex = listOf("system", "network", "local").indexOf(engine).coerceAtLeast(0),
                onTabSelected = { i -> scope.launch { store.setTtsEngine(listOf("system", "network", "local")[i]) } },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            )

            SmallTitle("朗读语速", modifier = Modifier.padding(horizontal = 4.dp))
            run {
                val rates = listOf(0.8f, 1.0f, 1.2f, 1.5f, 1.8f)
                val idx = rates.indexOfFirst { kotlin.math.abs(it - rate) < 0.01f }.coerceAtLeast(0)
                TabRow(
                    tabs = rates.map { String.format("%.1f×", it) },
                    selectedTabIndex = idx,
                    onTabSelected = { i -> scope.launch { store.setTtsRate(rates[i]) } },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                )
            }

            if (engine == "network") {
                // ---------- 服务 ----------
                SmallTitle("服务", modifier = Modifier.padding(horizontal = 4.dp))
                TabRow(
                    tabs = NetworkTtsRegistry.presets.map { it.displayName },
                    selectedTabIndex = NetworkTtsRegistry.presets.indexOfFirst { it.id == providerId }.coerceAtLeast(0),
                    onTabSelected = { i -> scope.launch { store.applyTtsPreset(NetworkTtsRegistry.presets[i].id) } },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                )
                Spacer(Modifier.height(8.dp))
                TextField(
                    value = baseUrl,
                    onValueChange = { scope.launch { store.setTtsBaseUrl(it) } },
                    label = if (isCustom) "服务地址 Base URL（必填）" else "服务地址（留空用默认）",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                )
                TextField(
                    value = model,
                    onValueChange = { scope.launch { store.setTtsModel(it) } },
                    label = if (isCustom) "模型名（必填）" else "模型名（留空用默认）",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                )
                TextField(
                    value = apiKey,
                    onValueChange = { scope.launch { store.setTtsApiKey(it) } },
                    label = if (provider.capabilities.requiresApiKey) "Token / API Key（必填）" else "Token / API Key（可选）",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                )
                if (isCustom) {
                    LabeledTabRow(
                        label = "接口协议",
                        tabs = listOf("speech（二进制音频）", "chat（base64）"),
                        selected = listOf("speech", "chat")
                            .indexOf(protocolOverride.ifBlank { preset.protocol }).coerceAtLeast(0),
                        onSelect = { i ->
                            scope.launch { store.setTtsProtocol(listOf("speech", "chat")[i]) }
                        },
                    )
                    LabeledTabRow(
                        label = "认证方式",
                        tabs = listOf("Bearer", "api-key", "x-api-key", "不加头"),
                        selected = listOf("bearer", "api-key", "x-api-key", "none")
                            .indexOf(authMode.ifBlank { "bearer" }).coerceAtLeast(0),
                        onSelect = { i ->
                            scope.launch { store.setTtsAuthMode(listOf("bearer", "api-key", "x-api-key", "none")[i]) }
                        },
                    )
                }
                if (preset.hint.isNotBlank()) {
                    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
                        BasicComponent(summary = preset.hint)
                    }
                }

                // ---------- 音色 ----------
                SmallTitle("音色", modifier = Modifier.padding(horizontal = 4.dp))
                val caps = provider.capabilities
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    BasicComponent(
                        title = "音色",
                        summary = allVoices.firstOrNull { it.id == voice }?.label
                            ?: if (voice.isBlank()) "未选择" else voice,
                        onClick = { voiceSheet = true },
                        endActions = {
                            Icon(Icons.Filled.ChevronRight, contentDescription = null,
                                tint = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        },
                    )
                    HorizontalDivider(Modifier.padding(start = 16.dp))
                    BasicComponent(
                        title = if (refreshing) "正在获取音色…" else "刷新音色列表",
                        summary = refreshMsg ?: "向服务端要音色；官方接口没有列表，自建/中转站常支持",
                        enabled = !refreshing,
                        onClick = {
                            if (!refreshing) {
                                scope.launch {
                                    refreshing = true
                                    refreshMsg = null
                                    val got = runCatching {
                                        com.yg.comic.tts.fetchRemoteVoices(active)
                                    }.getOrNull().orEmpty()
                                    extraVoices = got
                                    refreshing = false
                                    refreshMsg = if (got.isEmpty()) {
                                        "这个服务没有音色列表接口，继续用内置音色"
                                    } else {
                                        "已拉取 ${got.size} 个音色"
                                    }
                                }
                            }
                        },
                        endActions = {
                            Icon(Icons.Filled.Refresh, contentDescription = null,
                                tint = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        },
                    )
                }

                // ---------- 风格 ----------
                if (caps.styles.isNotEmpty()) {
                    SmallTitle("朗读风格", modifier = Modifier.padding(horizontal = 4.dp))
                    TabRow(
                        tabs = caps.styles.map { it.label },
                        selectedTabIndex = caps.styles.indexOfFirst { it.id == style }.coerceAtLeast(0),
                        onTabSelected = { i -> scope.launch { store.setTtsStyle(caps.styles[i].id) } },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    )
                }

                // ---------- 输出 ----------
                SmallTitle("输出", modifier = Modifier.padding(horizontal = 4.dp))
                if (caps.formats.isNotEmpty()) {
                    LabeledTabRow(
                        label = "音频格式",
                        tabs = caps.formats.map { it.uppercase() },
                        selected = caps.formats.indexOf(format).coerceAtLeast(0),
                        onSelect = { i -> scope.launch { store.setTtsFormat(caps.formats[i]) } },
                    )
                }
                run {
                    val values = listOf(-1, 0, 20, 100)
                    LabeledTabRow(
                        label = "缓存段落数",
                        tabs = listOf("不缓存", "全部", "前 20 段", "前 100 段"),
                        selected = values.indexOf(cacheSegments).coerceAtLeast(0),
                        onSelect = { i -> scope.launch { store.setTtsCacheSegments(values[i]) } },
                    )
                }
                VolumeCard(volume) { scope.launch { store.setTtsVolume(it) } }
            } else if (engine == "local") {
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
                    BasicComponent(
                        title = "本地大模型朗读",
                        summary = "尚未开放，当前将使用系统朗读；架构已预留同级入口，接入后无需改界面。",
                    )
                }
            }

            // ---------- 试听 ----------
            SmallTitle("试听", modifier = Modifier.padding(horizontal = 4.dp))
            TextField(
                value = previewInput,
                onValueChange = { previewInput = it },
                label = "试听文本（留空用示例）",
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            )
            Button(
                onClick = { if (busy) previewPlayer.stop() else previewPlayer.preview(active, previewInput) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
                    .height(48.dp),
                colors = if (busy) ButtonDefaults.buttonColors() else ButtonDefaults.buttonColorsPrimary(),
                cornerRadius = 24.dp,
            ) {
                Icon(
                    if (busy) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    when (previewState) {
                        TtsPreviewPlayer.STATE_SYNTHESIZING -> "停止（合成中…）"
                        TtsPreviewPlayer.STATE_PLAYING -> "停止试听"
                        else -> "试听当前配置"
                    },
                )
            }
            previewMessage?.let { msg ->
                Text(
                    msg,
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 2.dp),
                )
            }
            Text(
                "点一下直接出声；MiMo 走流式，首包几百毫秒。",
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
            )
        }
    }

    if (voiceSheet) {
        OverlayBottomSheet(show = true, title = "选择音色", onDismissRequest = { voiceSheet = false }) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(max = 560.dp)) {
                allVoices.forEach { v ->
                    BasicComponent(
                        title = v.label.substringBefore(" · "),
                        summary = v.label.substringAfter(" · ", "").ifBlank { null },
                        onClick = {
                            scope.launch { store.setTtsVoice(v.id) }
                            voiceSheet = false
                        },
                        endActions = { RadioButton(selected = v.id == voice, onClick = null) },
                    )
                    HorizontalDivider(Modifier.padding(start = 16.dp))
                }
                BasicComponent(
                    title = "自定义音色 id",
                    summary = "服务商文档里没列出的音色，直接填 id",
                    onClick = {
                        voiceInput = voice
                        voiceSheet = false
                        showVoiceInput = true
                    },
                    endActions = {
                        Icon(Icons.Filled.Edit, contentDescription = null,
                            tint = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    },
                )
            }
        }
    }

    if (showVoiceInput) {
        OverlayDialog(show = true, title = "自定义音色 id", onDismissRequest = { showVoiceInput = false }) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                TextField(
                    value = voiceInput,
                    onValueChange = { voiceInput = it },
                    label = "音色 id",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                DialogActions(
                    cancelText = "取消",
                    confirmText = "保存",
                    confirmEnabled = voiceInput.isNotBlank(),
                    onCancel = { showVoiceInput = false },
                    onConfirm = {
                        val v = voiceInput.trim()
                        scope.launch { store.setTtsVoice(v) }
                        showVoiceInput = false
                    },
                )
            }
        }
    }

    if (showNameEditor) {
        OverlayDialog(
            show = true,
            title = if (editingId == null) "新增朗读配置" else "重命名配置",
            onDismissRequest = { showNameEditor = false },
        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                TextField(value = nameInput, onValueChange = { nameInput = it }, label = "配置名称",
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(12.dp))
                DialogActions(
                    cancelText = "取消",
                    confirmText = "保存",
                    confirmEnabled = nameInput.isNotBlank(),
                    onCancel = { showNameEditor = false },
                    onConfirm = {
                        val nm = nameInput
                        val eid = editingId
                        scope.launch {
                            if (eid == null) store.addTtsProfile(nm) else store.renameTtsProfile(eid, nm)
                            showNameEditor = false
                        }
                    },
                )
            }
        }
    }
}

/** 配置行副标题：引擎 · 服务 · 音色。 */
private fun profileSummary(p: TtsProfile, current: Boolean): String {
    val parts = buildString {
        append(
            when (p.engine) {
                "system" -> "系统 TTS"
                "network" -> "网络 TTS"
                "local" -> "本地大模型"
                else -> p.engine
            }
        )
        if (p.engine == "network") {
            append(" · ").append(NetworkTtsRegistry.preset(p.providerId).displayName)
            val v = NetworkTtsRegistry.preset(p.providerId).voices.firstOrNull { it.id == p.voice }
            if (v != null) append(" · ").append(v.label.substringBefore(" · "))
        }
    }
    return parts
}

/** 带小标题的分段选择：标题走 Miuix 文本样式，控件走原生 TabRow。 */
@Composable
private fun LabeledTabRow(label: String, tabs: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text(
            label,
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.padding(start = 20.dp, bottom = 6.dp),
        )
        TabRow(
            tabs = tabs,
            selectedTabIndex = selected,
            onTabSelected = onSelect,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        )
    }
}

/** 音量：一行「朗读音量 + 百分比」+ 原生 Slider。 */
@Composable
private fun VolumeCard(value: Float, onChange: (Float) -> Unit) {
    var local by remember(value) { mutableStateOf(value) }
    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
        Column {
            BasicComponent(
                title = "朗读音量",
                summary = "${(local * 100).toInt()}%",
                endActions = null,
            )
            Slider(
                value = local,
                onValueChange = { local = it },
                onValueChangeFinished = { onChange(local) },
                valueRange = 0f..1f,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
    }
}
