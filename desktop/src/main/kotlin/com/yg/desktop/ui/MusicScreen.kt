package com.yg.desktop.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yg.desktop.AppState
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun MusicScreen(state: AppState) {
    val colors = MiuixTheme.colorScheme
    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 32.dp, end = 32.dp, top = 28.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("音乐", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = colors.onBackground)
                Spacer(Modifier.height(5.dp))
                Text(
                    "本地曲库 · 共 ${state.tracks.size} 首 · 播放列表循环，播完最后一首回到第一首",
                    fontSize = 13.sp,
                    color = colors.onBackgroundVariant,
                )
            }
            SoftButton("导入文件夹", onClick = { chooseMusicFolder(state) }, icon = Icons.Filled.FolderOpen)
        }
        MusicTrackList(state, Modifier.weight(1f))
    }
}