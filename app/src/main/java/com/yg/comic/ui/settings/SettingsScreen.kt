package com.yg.comic.ui.settings

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.ImportContacts
import androidx.compose.material.icons.filled.Palette
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.yg.comic.data.BookRepository
import com.yg.comic.data.SettingsStore
import com.yg.comic.ui.components.LargeTitle
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.preference.ArrowPreference

/**
 * 设置首页只做导航入口：能独立成页的设置全部收进二级页面，首页不再堆满开关和滑杆。
 */
@Composable
fun SettingsScreen(
    repo: BookRepository,
    store: SettingsStore,
    nav: NavController,
    bottomClearance: Dp = 0.dp,
) {
    Scaffold { _ ->
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = bottomClearance + 24.dp),
        ) {
            item { LargeTitle(title = "设置") }
            item {
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                    ArrowPreference(
                        title = "内容与书源",
                        summary = "书源管理、替换规则、插件状态、本地来源文件夹",
                        startAction = { PrefIcon(Icons.Filled.Cloud) },
                        onClick = { nav.navigate("settings_content") { launchSingleTop = true } },
                    )
                    ArrowPreference(
                        title = "阅读与朗读",
                        summary = "朗读设置、翻页方向、双页、缩放、手势、自动裁剪",
                        startAction = { PrefIcon(Icons.Filled.ImportContacts) },
                        onClick = { nav.navigate("settings_reading") { launchSingleTop = true } },
                    )
                    ArrowPreference(
                        title = "漫画超分",
                        summary = "超级分辨率、后台预超分、缓存上限与模型挡位",
                        startAction = { PrefIcon(Icons.Filled.AutoAwesome) },
                        onClick = { nav.navigate("settings_sr") { launchSingleTop = true } },
                    )
                    ArrowPreference(
                        title = "外观与数据",
                        summary = "主题、磁盘缓存、阅读备份导入、观看时长与统计",
                        startAction = { PrefIcon(Icons.Filled.Palette) },
                        onClick = { nav.navigate("settings_appearance") { launchSingleTop = true } },
                    )
                    ArrowPreference(
                        title = "关于",
                        summary = "版本更新、开源项目与参考项目、诊断日志",
                        startAction = { PrefIcon(Icons.Filled.Info) },
                        onClick = { nav.navigate("settings_about") { launchSingleTop = true } },
                    )
                }
            }
        }
    }
}