package com.yg.comic.music

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 在线歌曲行尾的下载按钮：未下载 / 下载百分比 / 已下载 / 失败重试。 */
@Composable
internal fun MusicDownloadButton(
    hash: String,
    downloaded: Boolean,
    state: MusicDownloadState?,
    onDownload: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val primary = MiuixTheme.colorScheme.primary
    val variant = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val done = downloaded || state is MusicDownloadState.Done
    val downloading = state is MusicDownloadState.Downloading
    val failed = state is MusicDownloadState.Failed
    Box(
        modifier = modifier
            .size(40.dp)
            .clip(CircleShape)
            .clickable(enabled = !done && !downloading, onClick = onDownload),
        contentAlignment = Alignment.Center,
    ) {
        when {
            done -> Icon(
                Icons.Filled.CheckCircle,
                contentDescription = "已下载到本地音乐",
                tint = primary,
                modifier = Modifier.size(20.dp),
            )
            downloading -> Text(
                "${(state as MusicDownloadState.Downloading).progress}%",
                style = MiuixTheme.textStyles.footnote1,
                color = primary,
            )
            failed -> Icon(
                Icons.Filled.Refresh,
                contentDescription = "下载失败，点此重试：${(state as MusicDownloadState.Failed).message}",
                tint = Color(0xFFD94B4B),
                modifier = Modifier.size(20.dp),
            )
            else -> Icon(
                Icons.Filled.Download,
                contentDescription = "下载到本地音乐",
                tint = variant,
                modifier = Modifier.size(21.dp),
            )
        }
    }
}