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
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Science
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.yg.comic.data.BookRepository
import com.yg.comic.data.SettingsStore
import com.yg.comic.diagnostics.AppDiagnostics
import com.yg.comic.diagnostics.DiagSession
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

private data class AboutProject(
    val name: String,
    val desc: String,
    val url: String,
)

private const val REPO_URL = "https://github.com/Czz45/ygcomic"

/** 用到的开源项目与参考项目（来源/许可详见仓库 docs/THIRD_PARTY_PORTS.md 与 THIRD_PARTY_NOTICES.md）。 */
private val referencedProjects = listOf(
    AboutProject(
        "Miuix",
        "界面组件与澎湃风格主题（Android / Desktop）",
        "https://github.com/miuix-kotlin-multiplatform/miuix",
    ),
    AboutProject(
        "阅读 Legado",
        "书源规则、替换净化与备份导入兼容参考",
        "https://github.com/gedoor/legado",
    ),
    AboutProject(
        "Folia / Mineradio-paused",
        "歌词舞台视觉、星河粒子与「流光」移植来源",
        "https://github.com/ShaoZhige/Mineradio-paused",
    ),
    AboutProject(
        "folia-major",
        "Folia 浮名 / 心象 / 群唱 / 云阶四主题原版核心",
        "https://github.com/chthollyphile/folia-major",
    ),
    AboutProject(
        "openhongguo",
        "红果短剧剧集详情与官方 CDN 播放地址 SDK（Apache-2.0）",
        "https://github.com/beilunyang/openhongguo",
    ),
    AboutProject(
        "KuGouMusicApi",
        "酷狗概念版协议、签名与接口参考（MIT）",
        "https://github.com/MakcRe/KuGouMusicApi",
    ),
    AboutProject(
        "KGM-AUTO-CHECKIN",
        "酷狗每日听歌领取 VIP 流程参考（MIT）",
        "https://github.com/qfmc7040/KGM-AUTO-CHECKIN",
    ),
    AboutProject(
        "Kazumi",
        "番剧规则解析与播放器思路参考",
        "https://github.com/Predidit/Kazumi",
    ),
    AboutProject(
        "Mihon",
        "漫画扩展与书源管理参考",
        "https://github.com/mihonapp/mihon",
    ),
)

private val dependencyProjects = listOf(
    AboutProject(
        "Jetpack Compose / AndroidX",
        "声明式界面、生命周期、Navigation、WorkManager",
        "https://github.com/androidx/androidx",
    ),
    AboutProject(
        "Android Media3",
        "ExoPlayer / HLS 视频播放与流媒体解密",
        "https://github.com/androidx/media",
    ),
    AboutProject(
        "OkHttp",
        "网络请求、书源抓取与流式下载",
        "https://github.com/square/okhttp",
    ),
    AboutProject(
        "Coil",
        "封面与图片加载",
        "https://github.com/coil-kt/coil",
    ),
    AboutProject(
        "kotlinx.serialization",
        "JSON / Protobuf 编解码",
        "https://github.com/Kotlin/kotlinx.serialization",
    ),
    AboutProject(
        "Three.js",
        "流光歌词星河粒子 WebGL 渲染（MIT）",
        "https://github.com/mrdoob/three.js",
    ),
    AboutProject(
        "jieba",
        "中文按词分词词典（MIT）",
        "https://github.com/fxsjy/jieba",
    ),
    AboutProject(
        "ZXing",
        "酷狗扫码登录二维码兜底生成（Apache-2.0）",
        "https://github.com/zxing/zxing",
    ),
    AboutProject(
        "jsoup / zip4j / junrar",
        "HTML 解析与漫画压缩包导入",
        "https://jsoup.org/",
    ),
)

/**
 * 关于二级页：参考澎湃「我的设备」的整页柔光彩虹渐变头部。
 * 顶部粉→紫→蓝渐变铺满屏幕，居中大标题配版本号，下面白色胶囊更新按钮与圆角信息卡。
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
    val pageBg = MiuixTheme.colorScheme.background
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    Box(Modifier.fillMaxSize().background(pageBg)) {
        AboutGradientBackdrop(pageBg)
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = statusTop + 52.dp,
                bottom = navBottom + 32.dp,
            ),
        ) {
            item {
                AboutHero(
                    versionName = vm.versionName,
                    versionCode = vm.versionCode,
                    betaChannel = betaChannel,
                    updateState = updateState,
                    onCheckUpdate = { vm.checkUpdate() },
                )
            }
            item {
                Spacer(Modifier.height(18.dp))
                AboutInfoCard(
                    rows = listOf(
                        AboutInfoRow("应用名称", "万象阅读 YGComic"),
                        AboutInfoRow("当前版本", "v${vm.versionName} (${vm.versionCode})"),
                        AboutInfoRow("更新通道", if (betaChannel) "测试版" else "正式版"),
                        AboutInfoRow("项目仓库", "Czz45/ygcomic", onClick = { openUrl(context, REPO_URL) }),
                    ),
                )
            }
            item {
                Spacer(Modifier.height(12.dp))
                AboutBrandCard()
            }
            item { AboutSectionLabel("版本更新") }
            item {
                AboutCard {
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
                }
            }
            item { AboutSectionLabel("参考与移植项目") }
            item { AboutProjectList(referencedProjects) }
            item { AboutSectionLabel("主要开源依赖") }
            item { AboutProjectList(dependencyProjects) }
            item { AboutSectionLabel("诊断") }
            item {
                AboutCard {
                    DiagnosticLogPreference(embedded = true)
                }
            }
        }

        // 固定返回箭头，与澎湃「我的设备」左上角保持同一位置
        Box(
            Modifier
                .align(Alignment.TopStart)
                .statusBarsPadding()
                .padding(start = 4.dp, top = 4.dp)
                .size(48.dp)
                .clip(CircleShape)
                .clickable { nav.popBackStack() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Filled.ArrowBack,
                contentDescription = "返回",
                tint = Color(0xFF17181C),
                modifier = Modifier.size(26.dp),
            )
        }
    }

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

/** 整页头部柔光彩虹背景：左上粉、左中紫、左下蓝，向右下淡出到页面底色。 */
@Composable
private fun AboutGradientBackdrop(pageBg: Color) {
    Canvas(Modifier.fillMaxSize()) {
        drawRect(pageBg)
        val w = size.width
        val heroH = 740.dp.toPx()

        // 柔和底色
        drawRect(
            brush = Brush.verticalGradient(
                listOf(Color(0xFFFFF6FA), Color(0xFFF6F0FF), pageBg),
                startY = 0f,
                endY = heroH,
            ),
            topLeft = Offset.Zero,
            size = Size(w, heroH),
        )

        fun blob(cx: Float, cy: Float, radius: Float, color: Color, alpha: Float) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(color.copy(alpha = alpha), color.copy(alpha = 0f)),
                    center = Offset(cx, cy),
                    radius = radius,
                ),
                radius = radius,
                center = Offset(cx, cy),
            )
        }

        blob(w * 0.02f, heroH * 0.04f, w * 0.70f, Color(0xFFFF9CBF), 0.62f)
        blob(w * 0.98f, heroH * 0.05f, w * 0.62f, Color(0xFFFFC7D4), 0.55f)
        blob(w * 0.18f, heroH * 0.27f, w * 0.68f, Color(0xFFB9A4FF), 0.78f)
        blob(w * 0.00f, heroH * 0.54f, w * 0.64f, Color(0xFF92B5FF), 0.72f)
        blob(w * 0.90f, heroH * 0.40f, w * 0.58f, Color(0xFFFFE1EB), 0.72f)
        blob(w * 0.45f, heroH * 0.10f, w * 0.46f, Color(0xFFFFD4E1), 0.50f)

        // 底部渐隐到页面底色
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color.Transparent, pageBg),
                startY = heroH * 0.68f,
                endY = heroH,
            ),
            topLeft = Offset(0f, heroH * 0.60f),
            size = Size(w, heroH * 0.40f),
        )
    }
}

@Composable
private fun AboutHero(
    versionName: String,
    versionCode: Int,
    betaChannel: Boolean,
    updateState: SettingsViewModel.UpdateState,
    onCheckUpdate: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().padding(top = 70.dp, bottom = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "YGComic",
            style = TextStyle(
                fontSize = 46.sp,
                fontWeight = FontWeight.Black,
                fontFamily = FontFamily.Serif,
                letterSpacing = 1.sp,
                brush = Brush.linearGradient(
                    listOf(Color(0xFF33226F), Color(0xFF6A2C7C), Color(0xFFA83D72)),
                ),
            ),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "版本 ${versionName} (${versionCode})",
            fontSize = 15.sp,
            letterSpacing = 2.sp,
            color = Color(0xFF6F627A),
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(80.dp))

        val pillLabel = when (updateState) {
            is SettingsViewModel.UpdateState.Checking -> "正在检测最新版本…"
            is SettingsViewModel.UpdateState.Downloading -> "正在下载更新 ${updateState.progress}%"
            is SettingsViewModel.UpdateState.Found -> "发现新版本 v${updateState.release.version}"
            else -> "检查更新"
        }
        val pillEnabled = updateState !is SettingsViewModel.UpdateState.Checking &&
            updateState !is SettingsViewModel.UpdateState.Downloading
        val pillShape = RoundedCornerShape(24.dp)
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 56.dp)
                .height(58.dp)
                .clip(pillShape)
                .background(Color.White.copy(alpha = 0.72f))
                .border(1.dp, Color.White.copy(alpha = 0.55f), pillShape)
                .then(if (pillEnabled) Modifier.clickable { onCheckUpdate() } else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = pillLabel,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFF17181C),
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = if (betaChannel) "测试版通道已开启" else "正式版通道",
            fontSize = 12.sp,
            color = Color(0x996F627A),
        )
    }
}

private data class AboutInfoRow(
    val label: String,
    val value: String,
    val onClick: (() -> Unit)? = null,
)

@Composable
private fun AboutCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
    ) {
        Column(Modifier.fillMaxWidth()) {
            content()
        }
    }
}

@Composable
private fun AboutInfoCard(rows: List<AboutInfoRow>) {
    AboutCard {
        rows.forEachIndexed { index, row ->
            val click = row.onClick
            Row(
                Modifier
                    .fillMaxWidth()
                    .then(if (click != null) Modifier.clickable { click() } else Modifier)
                    .padding(horizontal = 18.dp, vertical = 17.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = row.label,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    color = MiuixTheme.colorScheme.onBackground,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = row.value,
                    fontSize = 15.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                )
                if (click != null) {
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        Icons.Filled.ChevronRight,
                        contentDescription = null,
                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.6f),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            if (index < rows.lastIndex) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp)
                        .height(0.5.dp)
                        .background(MiuixTheme.colorScheme.onBackground.copy(alpha = 0.06f)),
                )
            }
        }
    }
}

@Composable
private fun AboutBrandCard() {
    AboutCard {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 20.dp)) {
            Text(
                text = "万象阅读",
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Serif,
                color = MiuixTheme.colorScheme.onBackground,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "小说 · 漫画 · 番剧 · 短剧 · 听书 · 音乐",
                fontSize = 14.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = "一个整合多源内容的个人阅读器，把阅读、听书、追番、短剧与音乐收在同一个地方。",
                fontSize = 14.sp,
                lineHeight = 22.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}

@Composable
private fun AboutSectionLabel(text: String) {
    Text(
        text = text,
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        color = MiuixTheme.colorScheme.onBackground.copy(alpha = 0.55f),
        modifier = Modifier.padding(start = 26.dp, end = 16.dp, top = 20.dp, bottom = 8.dp),
    )
}

@Composable
private fun AboutProjectList(projects: List<AboutProject>) {
    val context = LocalContext.current
    AboutCard {
        projects.forEachIndexed { index, project ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { openUrl(context, project.url) }
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = project.name,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.onBackground,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = project.desc,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Icon(
                    Icons.Filled.ChevronRight,
                    contentDescription = null,
                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.6f),
                    modifier = Modifier.size(20.dp),
                )
            }
            if (index < projects.lastIndex) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp)
                        .height(0.5.dp)
                        .background(MiuixTheme.colorScheme.onBackground.copy(alpha = 0.06f)),
                )
            }
        }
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
        AboutCard { entry() }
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