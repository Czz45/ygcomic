package com.yg.comic.ui.anime

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Movie
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.yg.comic.R
import com.yg.comic.anime.AnimeShelfEntry
import com.yg.comic.ui.ShelfReaderRoute
import kotlinx.serialization.Serializable
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.nav.transition.navTransitionSource
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Serializable
internal data class AnimeShelfRoute(val showKey: String)

@Composable
internal fun AnimeShelfCard(
    entry: AnimeShelfEntry,
    onOpen: () -> Unit,
    onLongPress: () -> Unit = {},
    expansionRoute: ShelfReaderRoute.Anime? = null,
) {
    // 325：书架番剧卡片也作为容器展开的源——与首页番剧/书架漫画共用同一套 Miuix Expansion，不另写动画。
    val expansionModifier = if (expansionRoute != null) {
        Modifier.navTransitionSource(
            route = expansionRoute,
            cornerRadius = 12.dp,
            containerColor = MiuixTheme.colorScheme.surfaceVariant,
            sourceKey = "shelf-anime-${entry.key}",
        )
    } else Modifier
    // 318：接上 Miuix Card 的长按重载（与漫画/文件夹一致），长按弹书架操作，不抢单击打开、不影响滚动。
    Card(modifier = Modifier.fillMaxWidth().then(expansionModifier), onClick = onOpen, onLongPress = onLongPress) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Box(
                Modifier.fillMaxWidth().aspectRatio(0.72f).background(MiuixTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                // 315：先铺一层首字占位（加载中/加载失败/老数据没封面时都看得到），封面加载成功再盖上去。
                Text(
                    entry.title.trim().take(1).ifBlank { "番" },
                    style = MiuixTheme.textStyles.title2,
                    color = MiuixTheme.colorScheme.primary,
                )
                if (!entry.cover.isNullOrBlank()) {
                    AsyncImage(
                        model = entry.cover,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            Text(
                stringResource(R.string.anime_title_season, entry.title, entry.season),
                modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp),
                maxLines = 2, overflow = TextOverflow.Ellipsis, style = MiuixTheme.textStyles.footnote1,
            )
        }
    }
}
