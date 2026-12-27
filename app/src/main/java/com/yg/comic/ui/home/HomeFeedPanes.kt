package com.yg.comic.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import coil3.compose.AsyncImage
import com.yg.comic.data.BookSourceEntity
import com.yg.comic.data.ORIGIN_MIHON
import com.yg.comic.source.SearchBook
import com.yg.comic.ui.components.LargeTitle
import com.yg.comic.ui.detail.SharedBookDetail
import com.yg.comic.ui.source.SourcedBook
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType

/**
 * 368 首页「听书」推荐流面板：顶部源切换胶囊（首项固定「番茄听书」）+ 分类胶囊 + 双列有声书封面网格。
 * 全部颜色取 MiuixTheme.colorScheme token；真实接口数据，失败/空态给重试。
 */
@Composable
internal fun AudioFeedPane(
    nav: NavController,
    vm: HomeViewModel,
    sortedAudioSources: List<BookSourceEntity>,
    bottomClearance: Dp,
    modifier: Modifier = Modifier,
) {
    val sources by vm.enabledSources.collectAsState()
    val audioFeedKey by vm.audioFeedKey.collectAsState()
    val audioFeedCat by vm.audioFeedCat.collectAsState()
    val audioFeedBooks by vm.audioFeedBooks.collectAsState()
    val audioFeedLoading by vm.audioFeedLoading.collectAsState()
    val audioFeedError by vm.audioFeedError.collectAsState()
    val audioFeedLoadingMore by vm.audioFeedLoadingMore.collectAsState()
    val audioFeedHasMore by vm.audioFeedHasMore.collectAsState()
    val audioFeedAppendError by vm.audioFeedAppendError.collectAsState()

    var audioKeyword by rememberSaveable { mutableStateOf("") }
    val keyboard = LocalSoftwareKeyboardController.current

    // 顶部源胶囊：首项固定「番茄听书」（entity=null 表示走内置番茄听书推荐），后面跟其它已启用听书源
    val sourceCapsules = remember(sortedAudioSources) {
        buildList {
            add("番茄听书" to null as BookSourceEntity?)
            sortedAudioSources.filterNot { HomeFeedHelper.isFanqieAudioSource(it) }.take(50)
                .forEach { add(it.name to it) }
        }
    }
    val selectedSource: BookSourceEntity? = remember(audioFeedKey, sourceCapsules) {
        if (audioFeedKey == "fanqie") null
        else sourceCapsules.firstOrNull { p -> p.second?.let { s -> "src:${s.id}" == audioFeedKey } == true }?.second
            ?: sources.firstOrNull { "src:${it.id}" == audioFeedKey }
    }

    // 首次进入自动拉一次（默认番茄听书「玄幻」）；之后切源/切分类都在 onClick 里触发，避免详情返回重置状态
    LaunchedEffect(Unit) {
        if (vm.audioFeedBooks.value.isEmpty()) {
            vm.loadAudioFeed(selectedSource, vm.audioFeedCat.value, allSources = sources)
        }
    }

    val sourceCategories = remember(selectedSource) {
        selectedSource?.let { vm.audioSourceCategories(it) } ?: emptyList()
    }
    val isFanqieSelected = selectedSource == null || HomeFeedHelper.isFanqieAudioSource(selectedSource)
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(bottom = bottomClearance + 24.dp),
    ) {
        item { LargeTitle(title = "听书") }
        item {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextField(
                    value = audioKeyword,
                    onValueChange = { audioKeyword = it },
                    label = "搜索听书名 / 作者",
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        if (audioKeyword.isNotBlank()) {
                            nav.navigate("search?key=${android.net.Uri.encode(audioKeyword)}&sourceType=1")
                            keyboard?.hide()
                        }
                    }),
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Button(
                    colors = ButtonDefaults.buttonColorsPrimary(),
                    onClick = {
                        if (audioKeyword.isNotBlank()) {
                            nav.navigate("search?key=${android.net.Uri.encode(audioKeyword)}&sourceType=1")
                            keyboard?.hide()
                        }
                    },
                ) { Text("搜索") }
            }
        }
        // 源切换胶囊行（懒加载，源多也不卡）
        item {
            LazyRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items(sourceCapsules, key = { (label, src) -> if (src == null) "fanqie" else "src_${src.id}" }) { (label, src) ->
                    val sel = if (src == null) audioFeedKey == "fanqie" else audioFeedKey == "src:${src.id}"
                    CapsuleChip(label = label, selected = sel) {
                        vm.loadAudioFeed(src, categoryKey = null, force = false, allSources = sources)
                    }
                }
            }
        }
        // 分类胶囊行 + 固定右侧「换一批」
        item {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LazyRow(
                    modifier = Modifier.weight(1f).padding(start = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (isFanqieSelected || sourceCategories.isEmpty()) {
                        val cats = if (isFanqieSelected) HomeFeedHelper.AUDIO_CATEGORIES else HomeFeedHelper.AUDIO_KEYWORD_CATEGORIES
                        items(cats) { kw ->
                            val sel = audioFeedCat.removePrefix("kw:") == kw
                            CapsuleChip(label = kw, selected = sel) {
                                val key = if (isFanqieSelected) kw else "kw:$kw"
                                vm.loadAudioFeed(selectedSource, categoryKey = key, allSources = sources)
                            }
                        }
                    } else {
                        items(sourceCategories) { cat ->
                            val sel = audioFeedCat == cat.url
                            CapsuleChip(label = cat.title, selected = sel) {
                                vm.loadAudioFeed(selectedSource, categoryKey = cat.url, allSources = sources)
                            }
                        }
                    }
                }
                if (isFanqieSelected) {
                    Box(
                        Modifier
                            .padding(start = 4.dp, end = 12.dp)
                            .clip(RoundedCornerShape(50))
                            .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.12f))
                            .clickable {
                                if (!audioFeedLoading) vm.refreshAudioFeed(selectedSource, sources)
                            }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                    ) {
                        Text(
                            "换一批",
                            fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                            color = MiuixTheme.colorScheme.primary,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        FeedGridBody(
            books = audioFeedBooks,
            loading = audioFeedLoading,
            error = audioFeedError,
            subtitleOf = { b -> b.author.ifBlank { b.lastChapter.ifBlank { "有声书" } } },
            tagOf = { b -> b.kind.split(Regex("[,，/、\\s]+")).firstOrNull().orEmpty() },
            onRetry = { vm.loadAudioFeed(selectedSource, categoryKey = audioFeedCat, force = true, allSources = sources) },
            onOpen = { sb ->
                SharedBookDetail.post(sb)
                nav.navigate("book_detail")
            },
        )
        if (audioFeedBooks.isNotEmpty() && !audioFeedLoading) {
            item(key = "audio_feed_footer") {
                Box(
                    Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    when {
                        audioFeedLoadingMore -> Text(
                            "正在加载更多…",
                            fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        audioFeedAppendError.isNotBlank() -> Text(
                            audioFeedAppendError,
                            fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                            color = MiuixTheme.colorScheme.primary,
                            modifier = Modifier.clickable { vm.loadMoreAudioFeed(selectedSource, sources) },
                        )
                        audioFeedHasMore && isFanqieSelected -> {
                            Text(
                                "继续上滑加载更多",
                                fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                                color = MiuixTheme.colorScheme.primary,
                            )
                            LaunchedEffect(audioFeedBooks.size, audioFeedHasMore) {
                                vm.loadMoreAudioFeed(selectedSource, sources)
                            }
                        }
                        else -> Text(
                            if (isFanqieSelected) "已经到底了" else "已显示全部",
                            fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 368 首页「漫画」推荐流面板：顶部源切换胶囊（首项默认「精选漫画源」）+ 分类胶囊 + 双列漫画封面网格。
 * 支持开源阅读/异次元/Mihon 体系切换；Mihon 源走现有 popular/latest 浏览与 book_detail 链路。
 */
@Composable
internal fun ComicFeedPane(
    nav: NavController,
    vm: HomeViewModel,
    comicOrigin: String,
    originTabs: List<Pair<String, String>>,
    onOriginChange: (String) -> Unit,
    sortedComicSources: List<BookSourceEntity>,
    bottomClearance: Dp,
    modifier: Modifier = Modifier,
) {
    val comicFeedSourceKey by vm.comicFeedSourceKey.collectAsState()
    val comicFeedCat by vm.comicFeedCat.collectAsState()
    val comicFeedBooks by vm.comicFeedBooks.collectAsState()
    val comicFeedLoading by vm.comicFeedLoading.collectAsState()
    val comicFeedError by vm.comicFeedError.collectAsState()

    var comicKeyword by rememberSaveable { mutableStateOf("") }
    val keyboard = LocalSoftwareKeyboardController.current

    // Mihon 18+ 开关沿用首页已有 SharedPreferences("mihon_extensions")["show_nsfw"] 设置
    val ctx = LocalContext.current
    val prefs = remember(ctx) { ctx.getSharedPreferences("mihon_extensions", android.content.Context.MODE_PRIVATE) }
    var showNsfw by remember { mutableStateOf(prefs.getBoolean("show_nsfw", false)) }
    val mihonPluginGroups = remember(comicFeedSourceKey, sortedComicSources) { vm.mihonPluginGroups(sortedComicSources) }
    val visibleMihonGroups = remember(mihonPluginGroups, showNsfw) {
        if (showNsfw) mihonPluginGroups else mihonPluginGroups.filter { g -> g.sources.none { srcIsNsfw(it) } }
    }

    // 胶囊候选源：首项固定「精选漫画源」（entity=null，key=auto）；其余按当前体系列出已启用源/ Mihon 插件
    val sourceCapsules = remember(comicOrigin, sortedComicSources, visibleMihonGroups) {
        buildList {
            add("精选漫画源" to null as BookSourceEntity?)
            if (comicOrigin == ORIGIN_MIHON) {
                visibleMihonGroups.take(50).forEach { p -> add(p.displayName to p.sources.first()) }
            } else {
                sortedComicSources.take(50).forEach { src -> add(src.name to src) }
            }
        }
    }
    val defaultSource: BookSourceEntity? = remember(comicOrigin, sourceCapsules) {
        sourceCapsules.firstOrNull { it.second != null }?.second
    }
    val effectiveSource: BookSourceEntity? = remember(comicFeedSourceKey, sourceCapsules, defaultSource) {
        if (comicFeedSourceKey == "auto") defaultSource
        else sourceCapsules.firstOrNull { p -> p.second?.let { s -> "src:${s.id}" == comicFeedSourceKey } == true }?.second
            ?: defaultSource
    }

    // 首次进入或切换体系（开源阅读/异次元/Mihon）时刷新默认推荐；详情返回时 comicOrigin 不变，不会重拉
    LaunchedEffect(comicOrigin, defaultSource?.id) {
        vm.loadComicFeed(defaultSource, categoryUrl = null, force = false)
    }

    val categories = remember(effectiveSource) {
        effectiveSource?.let { vm.comicSourceCategories(it) } ?: emptyList()
    }
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(bottom = bottomClearance + 24.dp),
    ) {
        item { LargeTitle(title = "漫画") }
        item {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextField(
                    value = comicKeyword,
                    onValueChange = { comicKeyword = it },
                    label = "搜索漫画名 / 作者",
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        if (comicKeyword.isNotBlank()) {
                            nav.navigate("search?key=${android.net.Uri.encode(comicKeyword)}&sourceType=2")
                            keyboard?.hide()
                        }
                    }),
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Button(
                    colors = ButtonDefaults.buttonColorsPrimary(),
                    onClick = {
                        if (comicKeyword.isNotBlank()) {
                            nav.navigate("search?key=${android.net.Uri.encode(comicKeyword)}&sourceType=2")
                            keyboard?.hide()
                        }
                    },
                ) { Text("搜索") }
            }
        }
        item {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("书源体系", modifier = Modifier.padding(end = 6.dp), color = MiuixTheme.colorScheme.onSurfaceVariantSummary, fontSize = MiuixTheme.textStyles.footnote1.fontSize)
                originTabs.forEach { (origin, label) ->
                    val isSelected = origin == comicOrigin
                    Button(
                        onClick = { onOriginChange(origin) },
                        modifier = Modifier.padding(horizontal = 3.dp),
                        colors = if (isSelected) ButtonDefaults.buttonColorsPrimary() else ButtonDefaults.buttonColors(),
                    ) { Text(label, maxLines = 1, softWrap = false) }
                }
            }
        }
        item {
            LazyRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items(sourceCapsules, key = { (_, src) -> if (src == null) "auto" else "src_${src.id}" }) { (label, src) ->
                    val sel = if (src == null) comicFeedSourceKey == "auto" else comicFeedSourceKey == "src:${src.id}"
                    CapsuleChip(label = label, selected = sel) {
                        if (src == null) vm.loadComicFeed(defaultSource, categoryUrl = null, sourceKeyOverride = "auto")
                        else vm.loadComicFeed(src, categoryUrl = null)
                    }
                }
            }
        }

        if (comicOrigin == ORIGIN_MIHON) {
            item {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Mihon 显示 18+", fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    Spacer(Modifier.width(8.dp))
                    Switch(checked = showNsfw, onCheckedChange = { checked ->
                        showNsfw = checked
                        prefs.edit().putBoolean("show_nsfw", checked).apply()
                    })
                }
            }
        }

        item {
            LazyRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (categories.isNotEmpty()) {
                    items(categories) { cat ->
                        CapsuleChip(label = cat.title, selected = comicFeedCat == cat.url) {
                            vm.loadComicFeed(effectiveSource, categoryUrl = cat.url)
                        }
                    }
                } else if (effectiveSource != null) {
                    items(HomeFeedHelper.COMIC_FALLBACK_KEYWORDS) { kw ->
                        val key = "kw:$kw"
                        CapsuleChip(label = kw, selected = comicFeedCat == key) {
                            vm.loadComicFeed(effectiveSource, categoryUrl = key)
                        }
                    }
                }
            }
        }
        if (categories.isEmpty() && effectiveSource != null) {
            item {
                Text(
                    "该源没有浏览分类，上方胶囊走真实关键词搜索",
                    fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                )
            }
        }

        FeedGridBody(
            books = comicFeedBooks,
            loading = comicFeedLoading,
            error = comicFeedError,
            subtitleOf = { b -> b.lastChapter.ifBlank { b.author.ifBlank { "漫画" } } },
            tagOf = { b -> b.kind.split(Regex("[,，/、\\s]+")).firstOrNull().orEmpty() },
            onRetry = { vm.loadComicFeed(effectiveSource, categoryUrl = comicFeedCat, force = true) },
            onOpen = { sb ->
                SharedBookDetail.post(sb)
                nav.navigate("book_detail")
            },
        )
    }
}

private fun srcIsNsfw(src: BookSourceEntity): Boolean =
    runCatching { org.json.JSONObject(src.json).optBoolean("nsfw", false) }.getOrDefault(false)

/** LazyListScope 扩展：双列封面网格 + 加载/空态/失败重试，不放假数据 */
private fun androidx.compose.foundation.lazy.LazyListScope.FeedGridBody(
    books: List<SourcedBook>,
    loading: Boolean,
    error: String,
    subtitleOf: (SearchBook) -> String,
    tagOf: (SearchBook) -> String,
    onRetry: () -> Unit,
    onOpen: (SourcedBook) -> Unit,
) {
    if (loading && books.isEmpty()) {
        item {
            Text(
                "正在加载推荐…",
                fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
    }
    if (books.isEmpty() && !loading) {
        item {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    error.ifBlank { "暂无内容，可换源或点重试" },
                    fontSize = MiuixTheme.textStyles.body2.fontSize,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(12.dp))
                Button(colors = ButtonDefaults.buttonColorsPrimary(), onClick = onRetry) { Text("重试") }
            }
        }
    } else {
        items(books.chunked(2), key = { row -> row.joinToString("|") { it.book.bookUrl } }) { row ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
                row.forEach { sb ->
                    Box(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                        FeedCoverCard(
                            sb = sb,
                            subtitle = subtitleOf(sb.book),
                            tag = tagOf(sb.book),
                            onClick = { onOpen(sb) },
                        )
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f).padding(horizontal = 4.dp))
            }
        }
    }
}

@Composable
private fun CapsuleChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .padding(end = 8.dp)
            .clip(RoundedCornerShape(50))
            .background(
                if (selected) MiuixTheme.colorScheme.primary.copy(alpha = 0.16f)
                else MiuixTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
            )
            .clickable { onClick() },
    ) {
        Text(
            text = label,
            fontSize = MiuixTheme.textStyles.footnote1.fontSize,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            color = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

/** 双列封面卡片：Coil 封面 + 占位、书名、作者/主播或最新话、分类小标签（全部走 MiuixTheme token） */
@Composable
private fun FeedCoverCard(sb: SourcedBook, subtitle: String, tag: String, onClick: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        pressFeedbackType = PressFeedbackType.Sink,
        onClick = onClick,
    ) {
        Column(Modifier.fillMaxWidth().padding(8.dp)) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(3f / 4f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MiuixTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                if (sb.book.coverUrl.isBlank()) {
                    Text("暂无封面", fontSize = 11.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                } else {
                    AsyncImage(
                        model = sb.book.coverUrl,
                        contentDescription = sb.book.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                sb.book.name,
                fontSize = MiuixTheme.textStyles.body1.fontSize,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                color = MiuixTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                subtitle,
                fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            if (tag.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Box(
                    Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.10f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(
                        tag,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MiuixTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}
