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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoStories
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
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
import com.yg.comic.ui.components.LargeTitle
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

/** 关于二级页：Miuix 彩虹底色头部 + 版本更新 + 开源/参考项目 + 诊断日志。 */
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

    SettingsSubPage(title = "关于", onBack = { nav.popBackStack() }) {
        item { RainbowHeroCard(versionName = vm.versionName, versionCode = vm.versionCode) }
        item { SectionTitle("版本更新") }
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
        item { SectionTitle("参考与移植项目") }
        items(referencedProjects) { project -> ProjectRow(project) }
        item { SectionTitle("主要开源依赖") }
        items(dependencyProjects) { project -> ProjectRow(project) }
        item { SectionTitle("诊断") }
        item {
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                DiagnosticLogPreference(embedded = true)
            }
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

@Composable
private fun ProjectRow(project: AboutProject) {
    val context = LocalContext.current
    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        ArrowPreference(
            title = project.name,
            summary = project.desc,
            onClick = {
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(project.url)))
                }.onFailure {
                    Toast.makeText(context, "没有可打开链接的浏览器", Toast.LENGTH_SHORT).show()
                }
            },
        )
    }
}

/**
 * 关于页头图：参考澎湃「我的设备」的彩虹底色卡片，Miuix 圆角 + 柔和彩虹光斑 + 白色玻璃带。
 */
@Composable
private fun RainbowHeroCard(versionName: String, versionCode: Int) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .height(196.dp)
            .clip(RoundedCornerShape(30.dp)),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawRect(
                Brush.linearGradient(
                    listOf(Color(0xFFFFF1F4), Color(0xFFEEF5FF), Color(0xFFF1FDF6)),
                    start = Offset.Zero,
                    end = Offset(size.width, size.height),
                ),
            )
            fun blob(cx: Float, cy: Float, r: Float, color: Color) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(color.copy(alpha = 0.78f), color.copy(alpha = 0f)),
                        center = Offset(cx, cy),
                        radius = r,
                    ),
                    radius = r,
                    center = Offset(cx, cy),
                )
            }
            val w = size.width
            val h = size.height
            blob(w * 0.10f, h * 0.18f, w * 0.46f, Color(0xFFFF8FB1))
            blob(w * 0.48f, h * 0.02f, w * 0.44f, Color(0xFFFFC56E))
            blob(w * 0.98f, h * 0.28f, w * 0.46f, Color(0xFF74CAFF))
            blob(w * 0.86f, h * 0.96f, w * 0.48f, Color(0xFFA589F8))
            blob(w * 0.28f, h * 0.98f, w * 0.46f, Color(0xFF7BE8B8))
            // 斜向白色玻璃带，增加「我的设备」那种通透反光感
            drawCircle(
                brush = Brush.linearGradient(
                    listOf(Color.White.copy(alpha = 0.60f), Color.White.copy(alpha = 0.04f)),
                    start = Offset(w * 0.2f, 0f),
                    end = Offset(w * 0.9f, h),
                ),
                radius = size.minDimension * 0.62f,
                center = Offset(w * 0.72f, h * 0.86f),
                alpha = 0.72f,
            )
        }
        Column(
            Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(48.dp).clip(RoundedCornerShape(15.dp))
                        .background(Color.White.copy(alpha = 0.86f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Filled.AutoStories,
                        contentDescription = null,
                        tint = Color(0xFF2F66F6),
                        modifier = Modifier.size(27.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(
                        "万象阅读",
                        fontSize = 21.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF17181C),
                    )
                    Text(
                        "YGComic",
                        fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                        color = Color(0xAA17181C),
                    )
                }
                Spacer(Modifier.weight(1f))
                Box(
                    Modifier.clip(RoundedCornerShape(50))
                        .background(Color.White.copy(alpha = 0.62f))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        "Android",
                        fontSize = MiuixTheme.textStyles.footnote2.fontSize,
                        fontWeight = FontWeight.Medium,
                        color = Color(0xCC17181C),
                    )
                }
            }
            Column {
                Text(
                    "v$versionName ($versionCode)",
                    fontSize = 28.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF17181C),
                )
                Text(
                    "小说 · 漫画 · 番剧 · 短剧 · 听书 · 音乐",
                    fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                    color = Color(0xB317181C),
                )
            }
        }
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
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
            entry()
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