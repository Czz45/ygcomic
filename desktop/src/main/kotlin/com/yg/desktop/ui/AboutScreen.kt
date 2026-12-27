package com.yg.desktop.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yg.comic.shared.ui.about.AboutInfoRow
import com.yg.comic.shared.ui.about.AboutPageState
import com.yg.comic.shared.ui.about.SharedAboutScreen
import com.yg.comic.shared.ui.about.YGCOMIC_REPO_URL
import com.yg.desktop.AppState
import com.yg.desktop.Screen
import java.awt.Desktop
import java.net.URI
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

private const val DESKTOP_VERSION = "0.2.0-preview"

/** PC 关于页直接复用 :shared 的澎湃风格彩虹渐变页面。 */
@Composable
fun AboutScreen(state: AppState) {
    val colors = MiuixTheme.colorScheme
    SharedAboutScreen(
        state = AboutPageState(
            versionName = "$DESKTOP_VERSION · PC Preview",
            versionCode = null,
            betaChannel = false,
            pillLabel = "PC 预览版",
            pillEnabled = false,
            infoRows = listOf(
                AboutInfoRow("应用名称", "万象阅读 YGComic"),
                AboutInfoRow("当前版本", DESKTOP_VERSION),
                AboutInfoRow("运行平台", "Windows · JVM 21 · Miuix Compose"),
                AboutInfoRow("项目仓库", "Czz45/ygcomic", onClick = { openUrl(state, YGCOMIC_REPO_URL) }),
            ),
            onBack = { state.navigate(Screen.Settings) },
            onCheckUpdate = {},
            onOpenUrl = { openUrl(state, it) },
        ),
        topInset = 8.dp,
        bottomInset = 8.dp,
        updateSection = {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp)) {
                Text(
                    text = "PC 预览版",
                    fontSize = 15.sp,
                    color = colors.onBackground,
                )
                Text(
                    text = "与 Android 端共用同一份仓库源码和 :shared 界面模块，桌面端暂不提供应用内自动更新，更新请拉取仓库最新代码。",
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    color = colors.onSurfaceVariantSummary,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        },
    )
}

private fun openUrl(state: AppState, url: String) {
    runCatching { Desktop.getDesktop().browse(URI(url)) }
        .onFailure { state.showToast("没有可打开链接的浏览器") }
}