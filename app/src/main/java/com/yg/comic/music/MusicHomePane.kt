package com.yg.comic.music

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.yg.comic.data.BookRepository
import com.yg.comic.data.MusicTrackEntity
import com.yg.comic.music.kugou.KugouConceptClient
import com.yg.comic.music.kugou.KugouMusicScreen
import com.yg.comic.music.kugou.KugouSong
import com.yg.comic.music.kugou.KugouTrackCodec
import com.yg.comic.music.kugou.toMusicTrackEntity
import com.yg.comic.ui.components.LargeTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

private enum class MusicSourceKind { PLAYLIST, RADIO }

private data class MusicTheme(
    val title: String,
    val subtitle: String,
    val keyword: String,
    val emoji: String,
    val colors: List<Color>,
)

private val RADIO_THEMES = listOf(
    MusicTheme("心动电台", "热门单曲无限放送", "热门", "📻", listOf(Color(0xFFFF7A59), Color(0xFFFFB36B))),
    MusicTheme("华语流行", "熟悉旋律一直在", "华语流行", "🎤", listOf(Color(0xFF5B7CFA), Color(0xFF8FB4FF))),
    MusicTheme("轻音乐", "放松与专注时刻", "轻音乐", "🎹", listOf(Color(0xFF2FA8A0), Color(0xFF7BD6C8))),
    MusicTheme("深夜治愈", "陪你安静到入睡", "治愈", "🌙", listOf(Color(0xFF5A4B9C), Color(0xFF9A86D9))),
    MusicTheme("民谣现场", "吉他里的故事", "民谣", "🎸", listOf(Color(0xFFC97B3D), Color(0xFFE9B779))),
    MusicTheme("粤语经典", "港风黄金年代", "粤语经典", "🎧", listOf(Color(0xFFB04A6A), Color(0xFFE08AA4))),
    MusicTheme("电子律动", "跑步与通勤节拍", "电子音乐", "⚡", listOf(Color(0xFF3D6BDE), Color(0xFF6ED6F2))),
    MusicTheme("经典老歌", "记忆里的旋律", "经典老歌", "💿", listOf(Color(0xFF6A7B62), Color(0xFFA8B89B))),
)

private val PLAYLIST_THEMES = listOf(
    MusicTheme("华语热歌", "大家都在听", "华语热歌", "🔥", listOf(Color(0xFFFF6B6B), Color(0xFFFFA36C))),
    MusicTheme("流行精选", "热门流行单曲", "流行", "✨", listOf(Color(0xFF6A5AE0), Color(0xFFA899F5))),
    MusicTheme("抖音热歌", "短视频爆款旋律", "抖音热歌", "🎵", listOf(Color(0xFFE0528A), Color(0xFFFF9ABD))),
    MusicTheme("深夜 emo", "适合一个人的夜", "伤感", "🌌", listOf(Color(0xFF3E4B7A), Color(0xFF7C8CC4))),
    MusicTheme("学习专注", "安静不打扰", "钢琴", "📖", listOf(Color(0xFF3E8E7E), Color(0xFF86C9B8))),
    MusicTheme("运动燃脂", "跑起来就现在", "动感", "🏃", listOf(Color(0xFFFF7B32), Color(0xFFFFC16B))),
    MusicTheme("动漫音乐", "燃曲与治愈都有", "动漫", "🌸", listOf(Color(0xFFD9579B), Color(0xFFF3A6CF))),
    MusicTheme("古风国风", "戏腔与江湖", "古风", "🏮", listOf(Color(0xFF9B4D3C), Color(0xFFD99B7A))),
)

/**
 * 首页「音乐」分类：主题电台 + 推荐歌单 + 当前歌曲列表。
 * 电台走酷狗搜索分页无限流，由 MusicController 自动续下一批；推荐歌单播完自动回到第一首。
 */
@Composable
fun MusicHomePane(
    repo: BookRepository,
    bottomClearance: Dp,
    onOpenLyrics: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val controller = remember { MusicController.get(context) }
    val state by controller.state.collectAsStateWithLifecycle()
    val localTracks by repo.musicTracks.collectAsStateWithLifecycle(initialValue = emptyList())
    val downloadStates by MusicDownloadManager.states.collectAsStateWithLifecycle()
    val client = remember { KugouConceptClient.get(context) }
    val scope = rememberCoroutineScope()

    var showKugou by remember { mutableStateOf(false) }
    var selectedKind by remember { mutableStateOf(MusicSourceKind.PLAYLIST) }
    var selectedTheme by remember { mutableStateOf(PLAYLIST_THEMES.first()) }
    var songs by remember { mutableStateOf<List<KugouSong>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var loadingMore by remember { mutableStateOf(false) }
    var loadMoreFailed by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var page by remember { mutableIntStateOf(1) }
    var total by remember { mutableIntStateOf(0) }
    var requestSeq by remember { mutableIntStateOf(0) }

    fun loadTheme(kind: MusicSourceKind, theme: MusicTheme, autoPlayRadio: Boolean = false) {
        selectedKind = kind
        selectedTheme = theme
        val seq = ++requestSeq
        loading = true
        loadingMore = false
        loadMoreFailed = false
        error = null
        songs = emptyList()
        page = 1
        total = 0
        scope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) { client.search(theme.keyword, 1, 30) }
            }
            if (seq != requestSeq) return@launch
            loading = false
            result.onSuccess { res ->
                songs = res.songs
                total = res.total
                page = 1
                if (res.songs.isEmpty()) {
                    error = "这个主题暂时没有搜到歌曲，换一个试试"
                } else if (autoPlayRadio) {
                    val tracks = res.songs.mapIndexed { i, song -> song.toMusicTrackEntity(sortIndex = i) }
                    controller.playRadio(context, theme.keyword, tracks, 0)
                }
            }.onFailure { e ->
                error = "加载失败：${e.message ?: "网络异常"}"
            }
        }
    }

    fun loadMore() {
        if (loading || loadingMore || loadMoreFailed || selectedKind != MusicSourceKind.PLAYLIST) return
        if (songs.isEmpty() || songs.size >= total) return
        val kw = selectedTheme.keyword
        val nextPage = page + 1
        val seq = requestSeq
        loadingMore = true
        scope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) { client.search(kw, nextPage, 30) }
            }
            if (seq != requestSeq) return@launch
            loadingMore = false
            result.onSuccess { res ->
                if (res.songs.isEmpty()) {
                    loadMoreFailed = true
                } else {
                    val existing = songs.mapTo(mutableSetOf()) { it.hash }
                    songs = songs + res.songs.filter { it.hash !in existing }
                    page = nextPage
                    total = res.total
                    if (songs.size >= total) loadMoreFailed = true
                }
            }.onFailure {
                loadMoreFailed = true
            }
        }
    }

    // 首次进音乐页：如果后台电台还在播，直接恢复显示该电台队列；否则加载默认推荐歌单。
    LaunchedEffect(Unit) {
        val activeKw = controller.state.value.radioKeyword
        val activeRadio = RADIO_THEMES.firstOrNull { it.keyword == activeKw }
        if (activeRadio != null) {
            selectedKind = MusicSourceKind.RADIO
            selectedTheme = activeRadio
        } else {
            loadTheme(MusicSourceKind.PLAYLIST, PLAYLIST_THEMES.first())
        }
    }

    if (showKugou) {
        KugouMusicScreen(
            bottomClearance = bottomClearance,
            onBack = { showKugou = false },
            onOpenLyrics = onOpenLyrics,
        )
        return
    }

    val activeRadio = selectedKind == MusicSourceKind.RADIO && state.radioKeyword == selectedTheme.keyword
    val displayTracks: List<MusicTrackEntity> = if (activeRadio) {
        state.queue
    } else {
        remember(songs) {
            songs.mapIndexed { i, song -> song.toMusicTrackEntity(sortIndex = i) }
        }
    }
    val currentTrack = state.current
    val listState = rememberLazyListState()
    val nearBottom by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            info.totalItemsCount > 0 && lastVisible >= info.totalItemsCount - 4
        }
    }
    LaunchedEffect(nearBottom, activeRadio, songs.size, total, selectedKind) {
        if (nearBottom && selectedKind == MusicSourceKind.PLAYLIST && !loading) loadMore()
    }

    fun playFromList(index: Int) {
        val list = displayTracks
        if (index !in list.indices) return
        if (selectedKind == MusicSourceKind.RADIO) {
            if (activeRadio) {
                controller.playAt(context, index)
            } else {
                controller.playRadio(context, selectedTheme.keyword, list, index)
            }
        } else {
            controller.playQueue(context, list, index)
        }
    }

    fun playAll() {
        val list = displayTracks
        if (list.isEmpty()) return
        if (selectedKind == MusicSourceKind.RADIO) {
            if (activeRadio) {
                controller.playAt(context, 0)
            } else {
                controller.playRadio(context, selectedTheme.keyword, list, 0)
            }
        } else {
            controller.playQueue(context, list, 0)
        }
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            bottom = bottomClearance + if (state.hasTrack && !state.isAudiobook) 78.dp else 20.dp,
        ),
    ) {
        item(key = "title") {
            LargeTitle(
                title = "音乐",
                actions = {
                    if (state.hasTrack && !state.isAudiobook) {
                        IconButton(onClick = onOpenLyrics) {
                            Icon(Icons.Filled.Lyrics, contentDescription = "歌词页")
                        }
                    }
                    IconButton(onClick = { showKugou = true }) {
                        Icon(Icons.Filled.Search, contentDescription = "搜索在线歌曲")
                    }
                },
            )
        }

        item(key = "radio_header") {
            SectionHeader("电台", "无限播放 · 播完自动续下一批")
        }
        item(key = "radio_row") {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(RADIO_THEMES, key = { it.title }) { theme ->
                    val selected = selectedKind == MusicSourceKind.RADIO && selectedTheme.keyword == theme.keyword
                    ThemeCard(
                        theme = theme,
                        selected = selected,
                        badge = if (activeRadio && selected) "播放中" else "无限电台",
                        onClick = { loadTheme(MusicSourceKind.RADIO, theme, autoPlayRadio = true) },
                    )
                }
            }
        }

        item(key = "playlist_header") {
            SectionHeader("推荐歌单", "按主题精选 · 播完回到第一首")
        }
        item(key = "playlist_row") {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(PLAYLIST_THEMES, key = { it.title }) { theme ->
                    val selected = selectedKind == MusicSourceKind.PLAYLIST && selectedTheme.keyword == theme.keyword
                    ThemeCard(
                        theme = theme,
                        selected = selected,
                        badge = if (selected) "当前歌单" else "主题歌单",
                        onClick = { loadTheme(MusicSourceKind.PLAYLIST, theme) },
                    )
                }
            }
        }

        item(key = "list_header") {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 22.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = (if (selectedKind == MusicSourceKind.RADIO) "无限电台 · " else "推荐歌单 · ") + selectedTheme.title,
                        style = MiuixTheme.textStyles.title4,
                        fontWeight = FontWeight.SemiBold,
                    )
                    val sub = when {
                        loading -> "正在加载歌曲…"
                        activeRadio -> "已加载 ${displayTracks.size} 首 · 播完自动加载下一批"
                        selectedKind == MusicSourceKind.RADIO -> "${selectedTheme.subtitle} · 点击电台卡片开播"
                        total > 0 -> "已加载 ${displayTracks.size} / $total 首 · ${selectedTheme.subtitle}"
                        else -> selectedTheme.subtitle
                    }
                    Text(
                        sub,
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                if (displayTracks.isNotEmpty() && !loading) {
                    TextButton(text = "播放全部", onClick = ::playAll)
                }
            }
        }

        if (loading && displayTracks.isEmpty()) {
            item(key = "loading") {
                Box(Modifier.fillMaxWidth().height(110.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "正在加载 ${selectedTheme.title}…",
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
            }
        }

        val err = error
        if (err != null && displayTracks.isEmpty() && !loading) {
            item(key = "error") {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        err,
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    Spacer(Modifier.height(6.dp))
                    TextButton(
                        text = "重试",
                        onClick = { loadTheme(selectedKind, selectedTheme, autoPlayRadio = selectedKind == MusicSourceKind.RADIO) },
                    )
                }
            }
        }

        if (displayTracks.isEmpty() && !loading && err == null) {
            item(key = "empty") {
                Box(Modifier.fillMaxWidth().height(100.dp), contentAlignment = Alignment.Center) {
                    Text(
                        "还没有歌曲，点上面的电台或推荐歌单试试",
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        }

        itemsIndexed(
            displayTracks,
            key = { index, track -> "${track.trackUri}:$index" },
        ) { index, track ->
            val isCurrent = state.hasTrack && currentTrack?.trackUri == track.trackUri
            val hash = remember(track.trackUri) {
                KugouTrackCodec.decode(track.trackUri)?.hash?.let(MusicDownloadManager::normalizeHash).orEmpty()
            }
            OnlineTrackRow(
                track = track,
                index = index,
                isCurrent = isCurrent,
                playing = isCurrent && state.playing,
                downloadHash = hash,
                downloaded = MusicDownloadManager.isDownloaded(localTracks, hash),
                downloadState = downloadStates[hash],
                onDownload = { MusicDownloadManager.downloadTrack(context, repo, track) },
                onClick = {
                    if (isCurrent) controller.toggle(context) else playFromList(index)
                },
            )
        }

        if (activeRadio && state.loading && displayTracks.isNotEmpty()) {
            item(key = "radio_loading_more") {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 14.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "正在自动加载下一批歌曲…",
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        } else if (!activeRadio && !loading && displayTracks.isNotEmpty() && displayTracks.size < total) {
            item(key = "load_more") {
                Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                    if (loadingMore) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp))
                    } else {
                        TextButton(text = "加载更多", onClick = { loadMore() })
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String, subtitle: String) {
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 10.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Text(title, style = MiuixTheme.textStyles.title4, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.width(8.dp))
        Text(
            subtitle,
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ThemeCard(
    theme: MusicTheme,
    selected: Boolean,
    badge: String,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(18.dp)
    val primary = MiuixTheme.colorScheme.primary
    Box(
        Modifier
            .width(168.dp)
            .height(96.dp)
            .clip(shape)
            .background(Brush.linearGradient(theme.colors))
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) primary else Color.White.copy(alpha = 0.22f),
                shape = shape,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(theme.emoji, style = MiuixTheme.textStyles.title4)
                Spacer(Modifier.weight(1f))
                Text(
                    badge,
                    style = MiuixTheme.textStyles.footnote1,
                    color = Color.White.copy(alpha = 0.92f),
                )
            }
            Column {
                Text(
                    theme.title,
                    style = MiuixTheme.textStyles.body1,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    theme.subtitle,
                    style = MiuixTheme.textStyles.footnote1,
                    color = Color.White.copy(alpha = 0.86f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun OnlineTrackRow(
    track: MusicTrackEntity,
    index: Int,
    isCurrent: Boolean,
    playing: Boolean,
    downloadHash: String,
    downloaded: Boolean,
    downloadState: MusicDownloadState?,
    onDownload: () -> Unit,
    onClick: () -> Unit,
) {
    val primary = MiuixTheme.colorScheme.primary
    val variant = MiuixTheme.colorScheme.onSurfaceVariantSummary
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(26.dp), contentAlignment = Alignment.Center) {
            if (isCurrent) {
                Icon(
                    if (playing) Icons.Filled.GraphicEq else Icons.Filled.Pause,
                    contentDescription = null,
                    tint = primary,
                    modifier = Modifier.size(18.dp),
                )
            } else {
                Text("${index + 1}", style = MiuixTheme.textStyles.footnote1, color = variant)
            }
        }
        Spacer(Modifier.width(8.dp))
        Box(
            Modifier.size(44.dp).clip(RoundedCornerShape(8.dp))
                .background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.07f)),
            contentAlignment = Alignment.Center,
        ) {
            val cover = MusicDownloadManager.coverModel(track)
            if (!cover.isNullOrBlank()) {
                AsyncImage(
                    model = cover,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    Icons.Filled.MusicNote,
                    contentDescription = null,
                    tint = variant,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                track.title,
                style = MiuixTheme.textStyles.body1,
                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                color = if (isCurrent) primary else MiuixTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val sub = buildList {
                if (track.artist.isNotBlank()) add(track.artist)
                if (track.durationMs > 0L) add(fmtDuration(track.durationMs))
            }.joinToString(" · ")
            if (sub.isNotBlank()) {
                Text(
                    sub,
                    style = MiuixTheme.textStyles.footnote1,
                    color = variant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (downloadHash.isNotBlank()) {
            MusicDownloadButton(
                hash = downloadHash,
                downloaded = downloaded,
                state = downloadState,
                onDownload = onDownload,
            )
            Spacer(Modifier.width(2.dp))
        } else {
            Spacer(Modifier.width(8.dp))
        }
        if (isCurrent) {
            Icon(
                Icons.Filled.GraphicEq,
                contentDescription = null,
                tint = primary,
                modifier = Modifier.size(20.dp),
            )
        } else {
            Icon(
                Icons.Filled.PlayArrow,
                contentDescription = "播放",
                tint = variant,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}