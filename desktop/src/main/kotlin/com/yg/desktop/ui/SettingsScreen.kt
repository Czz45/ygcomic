package com.yg.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Info
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yg.comic.source.SourceEngine
import com.yg.desktop.AppState
import com.yg.desktop.Screen
import com.yg.desktop.data.AppPaths
import java.awt.Desktop
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun SettingsScreen(state: AppState) {
    val engineInfo = remember {
        runCatching { SourceEngine.version to SourceEngine.loadedFrom }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 32.dp, vertical = 28.dp),
    ) {
        val colors = MiuixTheme.colorScheme
        Text("设置", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = colors.onBackground)
        Spacer(Modifier.height(5.dp))
        Text("PC 预览版 · 最小可用闭环", fontSize = 13.sp, color = colors.onBackgroundVariant)
        Spacer(Modifier.height(22.dp))

        Column(
            modifier = Modifier.widthIn(max = 920.dp).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            SettingsCard("Rust 书源引擎") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    val version = engineInfo.getOrNull()?.first
                    val path = engineInfo.getOrNull()?.second.orEmpty()
                    InfoRow(
                        label = "运行状态",
                        value = if (version != null) "已连接 · $version" else "加载失败：${engineInfo.exceptionOrNull()?.message ?: "未知错误"}",
                        valueColor = if (version != null) Color(0xFF15803D) else YgColors.Error,
                    )
                    InfoRow(label = "书源数量", value = "${state.sources.size} 个内置书源（与 Android 端共用 JSON）")
                    if (path.isNotBlank()) {
                        InfoRow(label = "Native DLL", value = path, monospace = true)
                    }
                    Text(
                        "桌面端直接加载仓库 rust/source-engine 编译出的 Windows DLL，沿用原有 JNI 导出函数；搜索、详情、目录、正文都在 Rust 里完成。",
                        fontSize = 12.sp,
                        color = YgColors.InkMuted,
                        lineHeight = 19.sp,
                    )
                }
            }

            SettingsCard("本地数据") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    InfoRow(label = "数据目录", value = AppPaths.dataDir.absolutePath, monospace = true)
                    InfoRow(label = "藏书与曲库", value = "${state.books.size} 本小说 · ${state.tracks.size} 首音乐")
                    SoftButton(
                        text = "打开数据目录",
                        onClick = {
                            runCatching { Desktop.getDesktop().open(AppPaths.dataDir) }
                                .onFailure { state.showToast("无法打开目录：${it.message}") }
                        },
                        icon = Icons.Filled.FolderOpen,
                    )
                }
            }

            SettingsCard("关于") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    InfoRow(label = "当前版本", value = "0.2.0-preview · 与 Android 共用 :shared")
                    SoftButton(
                        text = "关于万象阅读",
                        onClick = { state.navigate(Screen.About) },
                        icon = Icons.Filled.Info,
                    )
                }
            }

            SettingsCard("已接入书源") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    state.sources.forEach { source ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(Color(0xFF22C55E)),
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(source.name, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = YgColors.Ink)
                                Text(
                                    text = listOf(source.group, source.url).filter { it.isNotBlank() }.joinToString(" · "),
                                    fontSize = 11.sp,
                                    color = YgColors.InkMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Tag(text = "Legado")
                        }
                    }
                }
            }

            SettingsCard("当前范围") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ScopeRow(done = true, text = "资源库：书架网格、阅读进度、全部/小说/音乐分类")
                    ScopeRow(done = true, text = "找书：聚合搜索、详情、目录、正文阅读（Rust 引擎）")
                    ScopeRow(done = true, text = "音乐：导入本地音乐文件夹、播放/暂停/切歌/进度、列表循环")
                    ScopeRow(done = false, text = "待接入：酷狗在线曲库与登录、下载、歌词")
                    ScopeRow(done = false, text = "待接入：漫画、番剧、短剧、听书")
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable () -> Unit) {
    val colors = MiuixTheme.colorScheme
    SurfaceCard(modifier = Modifier.fillMaxWidth(), padding = 20) {
        Column {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
            Spacer(Modifier.height(14.dp))
            content()
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String, valueColor: Color = YgColors.InkSecondary, monospace: Boolean = false) {
    Row(verticalAlignment = Alignment.Top) {
        Text(
            text = label,
            fontSize = 12.sp,
            color = YgColors.InkMuted,
            modifier = Modifier.width(96.dp),
        )
        Text(
            text = value,
            fontSize = if (monospace) 12.sp else 13.sp,
            color = valueColor,
            lineHeight = 19.sp,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun ScopeRow(done: Boolean, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(20.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(if (done) Color(0xFFDCFCE7) else YgColors.SurfaceMuted),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (done) "✓" else "○",
                fontSize = 11.sp,
                color = if (done) Color(0xFF15803D) else YgColors.InkMuted,
                fontWeight = FontWeight.Bold,
            )
        }
        Spacer(Modifier.width(10.dp))
        Text(text, fontSize = 13.sp, color = if (done) YgColors.Ink else YgColors.InkMuted)
    }
}