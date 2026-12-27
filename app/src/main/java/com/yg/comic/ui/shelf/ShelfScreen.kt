package com.yg.comic.ui.shelf

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.core.spring
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yg.comic.R
import com.yg.comic.anime.AnimeShelfEntry
import com.yg.comic.anime.AnimeShelfStore
import com.yg.comic.ui.ShelfReaderRoute
import com.yg.comic.ui.anime.AnimeShelfCard
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import com.yg.comic.music.LocalMusicPane
import com.yg.comic.music.MusicScanner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import coil3.compose.AsyncImage
import com.yg.comic.data.BookRepository
import com.yg.comic.data.SettingsStore
import com.yg.comic.engine.NaturalOrder
import com.yg.comic.model.*
import com.yg.comic.sr.preload.SrBookProgress
import com.yg.comic.sr.preload.SrDiskCache
import com.yg.comic.sr.preload.PreloadSrQueue
import com.yg.comic.sr.preload.SrProgressStore
import com.yg.comic.sr.preload.SrState
import com.yg.comic.ui.components.ContentTypeTabs
import com.yg.comic.ui.components.DialogActions
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.glass.GlassPopupAnchor
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.glass.GlassPopupItem
import top.yukonga.miuix.kmp.glass.GlassTopAppBar
import top.yukonga.miuix.kmp.glass.GlassTransformPopup
import top.yukonga.miuix.kmp.glass.glassPopupAnchor
import top.yukonga.miuix.kmp.glass.glassPopupAnchorContent
import top.yukonga.miuix.kmp.glass.rememberGlassPopupAnchor
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.nav.transition.navTransitionSource
import top.yukonga.miuix.kmp.window.WindowDialog

internal class ShelfFilterMenu(val anchor: GlassPopupAnchor) {
    var show by mutableStateOf(false)
        private set
    fun open() { show = true }

    fun dismiss() { show = false }
}

@Composable
internal fun rememberShelfFilterMenu(): ShelfFilterMenu {
    val anchor = rememberGlassPopupAnchor()
    return remember(anchor) { ShelfFilterMenu(anchor) }
}

@Composable
internal fun BoxScope.ShelfFilterOverlay(menu: ShelfFilterMenu, vm: ShelfViewModel, backdrop: Backdrop?) {
    val sort by vm.sort.collectAsState()
    val path by vm.path.collectAsState()
    val folderSorts by vm.folderSorts.collectAsState()
    val currentFolder = path.lastOrNull()?.first
    GlassTransformPopup(
        show = menu.show,
        onDismissRequest = menu::dismiss,
        anchor = menu.anchor,
        backdrop = backdrop,
        anchorContent = { Icon(Icons.Filled.FilterList, contentDescription = null) },
    ) {
        if (currentFolder != null) {
            // 316：在文件夹内，排序菜单作用于该文件夹自己的设置（默认自然排序）。
            val cur = folderSorts[currentFolder] ?: FolderSortMode.NATURAL
            FolderSortMode.entries.forEach { m ->
                GlassPopupItem(text = m.label, selected = m == cur, onClick = { vm.setFolderSort(currentFolder, m); menu.dismiss() })
            }
        } else {
            // 顶层：全局排序（最近 / 自然 / 文件名）。
            SortMode.entries.forEach { m ->
                GlassPopupItem(text = m.label, selected = m == sort, onClick = { vm.setSort(m); menu.dismiss() })
            }
        }
    }
}

/**
 * 书架网格的一层快照。作为文件夹飞出 AnimatedContent 的 targetState：
 * 切换文件夹时退出端拿到旧快照（旧合集卡片还在）、进入端拿到新快照（新书列表），
 * 两端同 key 的封面才能配对飞行。data class 的 equals 保证进度等高频更新不触发整页转场。
 */
private data class ShelfLayer(
    val folderId: Long?,
    val collections: List<ComicCollection>,
    val books: List<Book>,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ShelfScreen(
    repo: BookRepository,
    store: SettingsStore,
    nav: NavController,
    vm: ShelfViewModel = viewModel { ShelfViewModel(repo, store) },
    animeShelf: AnimeShelfStore,
    onOpenAnime: (String) -> Unit,
    bottomClearance: Dp,
    filterMenu: ShelfFilterMenu,
    sharedTransitionScope: SharedTransitionScope? = null,
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
    shelfBackEnabled: Boolean = true,
    openReaderFromShelf: ((ShelfReaderRoute.Book) -> Unit)? = null,
) {
    val collections by vm.collections.collectAsState()
    val books by vm.books.collectAsState()
    val path by vm.path.collectAsState()
    val filter by vm.filter.collectAsState()
    val sort by vm.sort.collectAsState()
    val folderSorts by vm.folderSorts.collectAsState()
    val animeEntries by animeShelf.entries.collectAsStateWithLifecycle()
    val musicTracks by repo.musicTracks.collectAsStateWithLifecycle(initialValue = emptyList())
    val musicOnly = filter == SHELF_MUSIC_CONTENT
    val animeOnly = filter == SHELF_ANIME_CONTENT
    val sortedAnime = remember(animeEntries, sort) {
        when (sort) {
            SortMode.RECENT, SortMode.NATURAL -> animeEntries.sortedWith(compareBy(NaturalOrder) { it.title.lowercase() })
            SortMode.FILE_NAME -> animeEntries.sortedBy { it.title }
        }
    }
    val globalBooks by vm.globalBooks.collectAsState()
    val progressMap by vm.progressMap.collectAsState()
    val networkBookIds by vm.networkBookIds.collectAsState()
    // 超分进度：章节队列写入后触发重组，封面进度块/完成角标随之刷新
    val srProgressMap by SrProgressStore.progress.collectAsState()

    // 文件夹飞出的层级快照：把当前层的数据打包成 targetState。
    // AnimatedContent 退出端持有旧快照、进入端持有新快照，同 key 封面才能配对飞到新位置；
    // 用 derivedStateOf（而非每次重组新建）保证 progress 等高频刷新（list 引用不变）不触发整页转场。
    val layer by remember {
        derivedStateOf { ShelfLayer(path.lastOrNull()?.first, collections, books) }
    }

    var longPressBook by remember { mutableStateOf<Book?>(null) }
    var longPressCollection by remember { mutableStateOf<ComicCollection?>(null) }
    var longPressAnime by remember { mutableStateOf<AnimeShelfEntry?>(null) }
    var renameCollection by remember { mutableStateOf<ComicCollection?>(null) }
    var renameText by remember { mutableStateOf("") }
    var mergeMode by remember { mutableStateOf(false) }
    val selected = remember { mutableStateListOf<Long>() }
    // 「＋」添加菜单：导入书籍 / 添加歌曲文件夹
    var showAddMenu by remember { mutableStateOf(false) }
    val addScope = rememberCoroutineScope()
    val musicCtx = LocalContext.current
    var musicScanMsg by remember { mutableStateOf<String?>(null) }
    val musicFolderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            addScope.launch {
                musicScanMsg = "扫描中…"
                runCatching {
                    musicCtx.contentResolver.takePersistableUriPermission(
                        uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                }
                val existing = repo.musicTracksSnapshot()
                val start = (existing.maxOfOrNull { it.sortIndex } ?: -1) + 1
                val found = runCatching { MusicScanner.scan(musicCtx, uri, start) }.getOrDefault(emptyList())
                if (found.isNotEmpty()) {
                    repo.deleteMusicFolders(listOf(uri.toString()))
                    repo.addMusicTracks(found)
                    musicScanMsg = "已添加 ${found.size} 首到资源库音乐"
                } else {
                    musicScanMsg = "该文件夹未找到音频文件"
                }
            }
        }
    }
    val showAnime = !mergeMode && (animeOnly || filter == SHELF_ALL_CONTENT)
    val contentTypes = remember(globalBooks, path.isEmpty()) { shelfContentTypes(globalBooks, path.isEmpty()) }
    LaunchedEffect(contentTypes, filter) {
        if (filter !in contentTypes) vm.setFilter(SHELF_ALL_CONTENT)
    }

    val anyDialog = longPressBook != null || longPressCollection != null || longPressAnime != null || renameCollection != null
    // 系统返回键：优先逐级退出合集树；到顶层时才交还给 NavController（不拦截）。
    androidx.activity.compose.BackHandler(enabled = shelfBackEnabled && path.isNotEmpty() && !anyDialog && !mergeMode && !filterMenu.show) {
        vm.navigateTo(path.size - 2)
    }

    val supportsGlass = isRuntimeShaderSupported()
    val shelfBackdrop = rememberLayerBackdrop()
    val scrollBehavior = MiuixScrollBehavior()
    var gridScrolled by remember(layer.folderId) { mutableStateOf(false) }
    val hasAnimeCards = showAnime && path.isEmpty() && sortedAnime.isNotEmpty()
    val hasGrid = when {
        musicOnly -> musicTracks.isNotEmpty()
        animeOnly -> hasAnimeCards
        else -> collections.isNotEmpty() || books.isNotEmpty() || hasAnimeCards
    }
    val title = path.lastOrNull()?.second ?: "资源库"

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            GlassTopAppBar(
                title = title,
                isContentScrolled = hasGrid && gridScrolled,
                progressiveBlur = true,
                backdrop = shelfBackdrop.takeIf { supportsGlass },
                scrollBehavior = scrollBehavior,
                defaultWindowInsetsPadding = false, // The route consumes horizontal safe insets.
                // Consume a stable top inset inside the glass host so its blur still covers the status area.
                contentModifier = Modifier.windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility.only(WindowInsetsSides.Top)),
                buttonSize = 48.dp,
                navigationIcon = {
                    if (path.isNotEmpty()) {
                        GlassIconButton(onClick = { vm.navigateTo(path.size - 2) }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                        }
                    }
                },
                actions = {
                    GlassIconButton(onClick = { nav.navigate("activity_history") { launchSingleTop = true } }) {
                        Icon(Icons.Filled.History, contentDescription = "观看历史")
                    }
                    Spacer(Modifier.width(6.dp))
                    if (!musicOnly) {
                        GlassIconButton(
                            onClick = filterMenu::open,
                            modifier = Modifier.glassPopupAnchor(filterMenu.anchor, cornerRadius = 24.dp, floating = true),
                        ) {
                            Icon(
                                Icons.Filled.FilterList,
                                contentDescription = "排序",
                                modifier = Modifier.glassPopupAnchorContent(filterMenu.anchor),
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                    }
                    GlassIconButton(onClick = { showAddMenu = true }) {
                        Icon(Icons.Filled.Add, contentDescription = "添加")
                    }
                },
                bottomContent = {
                    if (!mergeMode) {
                        ContentTypeTabs(
                            contentTypes,
                            filter,
                            onSelect = { vm.setFilter(it) },
                            separatorAfter = SHELF_MUSIC_CONTENT,
                        )
                    } else {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("已选 ${selected.size} 本", modifier = Modifier.weight(1f))
                            TextButton(text = "取消", onClick = { mergeMode = false; selected.clear() })
                            Button(onClick = {
                                if (selected.size >= 2) vm.merge(selected.toList(), "合并漫画") { id ->
                                    mergeMode = false; selected.clear()
                                }
                            }) { Text("合并") }
                        }
                    }
                },
            )
        },
    ) { padding ->
        Box(
            Modifier.fillMaxSize()
                .then(if (supportsGlass) Modifier.layerBackdrop(shelfBackdrop) else Modifier)
                .background(MiuixTheme.colorScheme.surface),
        ) {
            if (musicOnly) {
                LocalMusicPane(
                    repo = repo,
                    bottomClearance = bottomClearance,
                    onAddFolder = { musicFolderPicker.launch(null) },
                    modifier = Modifier.fillMaxSize().padding(top = padding.calculateTopPadding()),
                )
            } else if (animeOnly && !hasAnimeCards) {
                Box(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding(), bottom = bottomClearance), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.anime_shelf_empty))
                }
            } else if (!animeOnly && collections.isEmpty() && books.isEmpty() && !hasAnimeCards) {
                Box(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding(), bottom = bottomClearance)) {
                    EmptyShelf(onImport = { nav.navigate("import") })
                }
            } else {
                // 文件夹飞出：以当前文件夹 id（顶层为 null）作 AnimatedContent 的 key。
                // 切换时旧文件夹的合集卡片与新文件夹的书卡短暂同场、各有 scope，
                // 同 book id 的封面用 folder-* key 自动算轨迹飞到对应位置，返回收回。
                AnimatedContent(
                    targetState = layer,
                    transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(220)) },
                    // 只在文件夹层级真正切换时才转场：books/collections 是异步加载的，
                    // 先到的那个让 layer 内容变化、folderId 却没变（首次进 APP 就是这种），
                    // 若按整个 layer 判等会误触发整页淡入 + tilt 旋转的"小动画"。
                    contentKey = { it.folderId },
                    label = "folderFly",
                ) { targetLayer ->
                    val acScope = this  // AnimatedContent 的 scope，供 folder-* sharedBounds 配对
                    // 用快照里的数据，退出端保留了进文件夹前的旧合集卡片，旧封面才存在、才飞得起来。
                    val layerCollections = if (animeOnly) emptyList() else targetLayer.collections
                    val layerBooks = if (animeOnly) emptyList() else targetLayer.books
                    val gridState = androidx.compose.foundation.lazy.grid.rememberLazyGridState(
                        initialFirstVisibleItemIndex = vm.gridIndex,
                        initialFirstVisibleItemScrollOffset = vm.gridOffset,
                    )
                    // 离开书架（进阅读器/导入）时记下滚动位置，返回后按此恢复，避免回跳。
                    androidx.compose.runtime.DisposableEffect(Unit) {
                        onDispose {
                            vm.gridIndex = gridState.firstVisibleItemIndex
                            vm.gridOffset = gridState.firstVisibleItemScrollOffset
                        }
                    }
                    val activeLayer = targetLayer.folderId == layer.folderId
                    if (activeLayer) {
                        LaunchedEffect(gridState, layer.folderId) {
                            snapshotFlow { gridState.canScrollBackward }.collect { gridScrolled = it }
                        }
                    }
                    // 首次加载归顶：进入书架时 books/collections 是异步从空填充的（WhileSubscribed 初值空）。
                    // 数据未齐时网格建在空列表上、分多批到达会让首屏停在中途（不是顶部）。
                    // 仅当"没有用户真实保存的滚动位置"（gridIndex==0，即首次/刚清空）时，
                    // 在活跃层数据由空转非空那一刻强制回到顶部一次；用户后续滑动/返回恢复不受影响。
                    val layerItemCount = when {
                        animeOnly -> sortedAnime.size
                        targetLayer.folderId == null -> layerCollections.size + layerBooks.size
                        else -> layerBooks.size
                    }
                    if (activeLayer && vm.gridIndex == 0 && vm.gridOffset == 0) {
                        LaunchedEffect(gridState, layerItemCount, layer.folderId) {
                            if (layerItemCount > 0 && gridState.firstVisibleItemIndex != 0) {
                                gridState.scrollToItem(0)
                            }
                        }
                    }
                    LazyVerticalGrid(
                        state = gridState,
                        columns = GridCells.Adaptive(minSize = 116.dp),
                        modifier = if (activeLayer) {
                            Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection)
                        } else {
                            Modifier.fillMaxSize()
                        },
                        // Content padding scrolls away; a parent top padding would clip covers before the blur.
                        contentPadding = PaddingValues(
                            start = 12.dp, top = padding.calculateTopPadding() + 12.dp,
                            end = 12.dp, bottom = bottomClearance + 12.dp,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        val slots: List<ShelfSlot> = when {
                            animeOnly -> orderShelfSlots(
                                emptyList(), emptyList(), sortedAnime, globalBooks, progressMap, sort, folderSorts,
                            )
                            targetLayer.folderId == null -> orderShelfSlots(
                                layerCollections, layerBooks,
                                if (showAnime) sortedAnime else emptyList(),
                                globalBooks, progressMap, sort, folderSorts,
                            )
                            else -> layerBooks.map { ShelfSlot.BookSlot(it, bookRecent(it, progressMap[it.id])) }
                        }
                        // 文件夹飞出只在"文件夹前面 3 本"用 folder-* key，rank 是书在本层的名次。
                        val bookRank: Map<Long, Int> = slots.filterIsInstance<ShelfSlot.BookSlot>()
                            .mapIndexed { i, s -> s.book.id to i }.toMap()
                        items(slots, key = { it.key }) { slot ->
                            when (slot) {
                                is ShelfSlot.Folder -> CollectionCard(
                                    c = slot.collection, previewBooks = slot.preview,
                                    onClick = { vm.enter(slot.collection.id, slot.collection.name) },
                                    onLongPress = { longPressCollection = slot.collection },
                                    folderScope = acScope,
                                    folderSharedScope = sharedTransitionScope,
                                )
                                is ShelfSlot.BookSlot -> {
                                    val b = slot.book
                                    val index = bookRank[b.id] ?: 0
                                    val expansionRoute = if (openReaderFromShelf != null && activeLayer && !mergeMode &&
                                        (b.mediaType == MediaType.COMIC || b.mediaType == MediaType.NOVEL || b.mediaType == MediaType.AUDIOBOOK)
                                    ) ShelfReaderRoute.Book(b.id) else null
                                    BookCard(
                                        book = b,
                                        progress = progressMap[b.id],
                                        srProgress = SrProgressStore.bookProgress(b.id),
                                        isNetwork = networkBookIds.contains(b.id),
                                        selected = selected.contains(b.id),
                                        mergeMode = mergeMode,
                                        onClick = {
                                            if (mergeMode) {
                                                if (selected.contains(b.id)) selected.remove(b.id) else selected.add(b.id)
                                            } else if (b.mediaType == MediaType.COMIC || b.mediaType == MediaType.NOVEL || b.mediaType == MediaType.AUDIOBOOK) {
                                                vm.markOpenedDeferred(b.id) // 325：延迟记最近，避开打开瞬间的书架重排
                                                if (expansionRoute != null) {
                                                    openReaderFromShelf?.invoke(expansionRoute)
                                                } else if (activeLayer) {
                                                    nav.navigate("reader/${b.id}")
                                                }
                                            } else {
                                                nav.navigate("placeholder/${b.mediaType.name}")
                                            }
                                        },
                                        onLongPress = { longPressBook = b },
                                        expansionRoute = expansionRoute,
                                        sharedTransitionScope = sharedTransitionScope,
                                        animatedVisibilityScope = animatedVisibilityScope,
                                        // 只给前三项绑文件夹飞出 key，避免同一 key 在列表里出现多份
                                        folderScope = if (index < 3) acScope else null,
                                        folderSharedScope = if (index < 3) sharedTransitionScope else null,
                                        // 与合集卡片那叠的层级严格对应：第 1 项 10、第 2 项 9、第 3 项 8
                                        folderZIndex = when (index) {
                                            0 -> 10f
                                            1 -> 9f
                                            else -> 8f
                                        },
                                    )
                                }
                                is ShelfSlot.Anime -> AnimeShelfCard(
                                    slot.entry,
                                    onOpen = { onOpenAnime(slot.entry.key) },
                                    onLongPress = { longPressAnime = slot.entry },
                                    expansionRoute = ShelfReaderRoute.Anime(slot.entry.key),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    longPressBook?.let { b ->
        val shelfContext = androidx.compose.ui.platform.LocalContext.current
        val srProg = SrProgressStore.bookProgress(b.id)
        BookActionSheet(
            book = b,
            backdrop = shelfBackdrop.takeIf { supportsGlass },
            srTouched = srProg.total > 0 || srProg.state != SrState.IDLE,
            srState = srProg.state,
            onDismiss = { longPressBook = null },
            onFavorite = { vm.toggleFavorite(b.id, !b.favorite); longPressBook = null },
            onMerge = { mergeMode = true; selected.add(b.id); longPressBook = null },
            onPreload = {
                vm.preloadBook(b.id) { msg ->
                    android.widget.Toast.makeText(shelfContext, msg, android.widget.Toast.LENGTH_SHORT).show()
                }
                longPressBook = null
            },
            onPauseBook = {
                if (PreloadSrQueue.isPausedBook(b.id)) {
                    PreloadSrQueue.resumeBook(b.id)
                    android.widget.Toast.makeText(shelfContext, "已继续超分", android.widget.Toast.LENGTH_SHORT).show()
                } else {
                    PreloadSrQueue.pauseBook(b.id)
                    android.widget.Toast.makeText(shelfContext, "已暂停超分", android.widget.Toast.LENGTH_SHORT).show()
                }
            },
            onStopBook = {
                PreloadSrQueue.stopBook(b.id)
                android.widget.Toast.makeText(shelfContext, "已停止超分", android.widget.Toast.LENGTH_SHORT).show()
                longPressBook = null
            },
            onDeleteCache = {
                SrDiskCache.clearBook(b.id)
                SrProgressStore.clearBook(b.id)
                android.widget.Toast.makeText(shelfContext, "已删除本书超分缓存", android.widget.Toast.LENGTH_SHORT).show()
                longPressBook = null
            },
            onRestart = {
                // 重新超分：先清掉旧缓存与进度，避免队列命中已完成页而跳过
                SrDiskCache.clearBook(b.id)
                SrProgressStore.clearBook(b.id)
                vm.preloadBook(b.id) { msg ->
                    android.widget.Toast.makeText(shelfContext, msg, android.widget.Toast.LENGTH_SHORT).show()
                }
                longPressBook = null
            },
            onDelete = { vm.deleteBook(b.id); longPressBook = null },
        )
    }

    longPressCollection?.let { c ->
        CollectionActionSheet(
            collection = c,
            onDismiss = { longPressCollection = null },
            onRename = { renameCollection = c; renameText = c.name; longPressCollection = null },
            onDelete = { vm.deleteCollection(c.id); longPressCollection = null },
        )
    }

    longPressAnime?.let { e ->
        AnimeShelfActionSheet(
            entry = e,
            onDismiss = { longPressAnime = null },
            onOpen = { longPressAnime = null; onOpenAnime(e.key) },
            onClearProgress = { animeShelf.clearProgress(e.key); longPressAnime = null },
            onRemove = { animeShelf.remove(e.key); longPressAnime = null },
        )
    }

    renameCollection?.let { c ->
        WindowDialog(
            show = true,
            title = "重命名文件夹",
            onDismissRequest = { renameCollection = null },
        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
                TextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = "文件夹名称",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(16.dp))
                DialogActions(
                    cancelText = "取消",
                    confirmText = "保存",
                    confirmEnabled = renameText.isNotBlank(),
                    onCancel = { renameCollection = null },
                    onConfirm = {
                        val name = renameText.trim()
                        if (name.isNotBlank()) vm.renameCollection(c.id, name)
                        renameCollection = null
                    },
                )
            }
        }
    }

    // 「＋」添加菜单：导入书籍 / 添加歌曲文件夹（歌单进独立音乐页，不混书架书籍）
    OverlayDialog(
        show = showAddMenu,
        title = "添加",
        onDismissRequest = { showAddMenu = false },
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Card(modifier = Modifier.fillMaxWidth(), onClick = {
                showAddMenu = false
                nav.navigate("import")
            }) {
                Row(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.Book, contentDescription = null, tint = MiuixTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text("导入书籍", fontSize = MiuixTheme.textStyles.body1.fontSize)
                        Text("ZIP / PDF / TXT / 图片文件夹", fontSize = MiuixTheme.textStyles.footnote1.fontSize, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    }
                    Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                }
            }
            Card(modifier = Modifier.fillMaxWidth(), onClick = {
                showAddMenu = false
                musicFolderPicker.launch(null)
            }) {
                Row(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.LibraryMusic, contentDescription = null, tint = MiuixTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text("添加歌曲文件夹", fontSize = MiuixTheme.textStyles.body1.fontSize)
                        Text("递归扫描文件夹内音频，进资源库「音乐」标签", fontSize = MiuixTheme.textStyles.footnote1.fontSize, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    }
                    Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                }
            }
        }
    }

    // 扫描结果提示（短暂显示）
    val scanMsg = musicScanMsg
    if (scanMsg != null) {
        LaunchedEffect(scanMsg) {
            kotlinx.coroutines.delay(2600)
            musicScanMsg = null
        }
        OverlayDialog(
            show = true,
            title = "音乐",
            summary = scanMsg,
            onDismissRequest = { musicScanMsg = null },
        ) {
            TextButton(text = "知道了", onClick = { musicScanMsg = null }, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun EmptyShelf(onImport: () -> Unit) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Filled.LocalLibrary, contentDescription = null, modifier = Modifier.size(64.dp), tint = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        Spacer(Modifier.height(16.dp))
        Text("资源库还是空的", fontSize = MiuixTheme.textStyles.title4.fontSize)
        Spacer(Modifier.height(8.dp))
        Text("添加来源文件夹或导入漫画开始阅读", fontSize = MiuixTheme.textStyles.body2.fontSize, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        Spacer(Modifier.height(20.dp))
        Button(onClick = onImport, colors = ButtonDefaults.buttonColorsPrimary()) { Text("导入漫画") }
    }
}

/** 长按漫画的操作弹窗：图标 + 文字的宽行按钮，间距舒适不拥挤 */
@Composable
private fun BookActionSheet(
    book: Book,
    backdrop: Backdrop?,
    srTouched: Boolean,
    srState: String,
    onDismiss: () -> Unit,
    onFavorite: () -> Unit,
    onMerge: () -> Unit,
    onPreload: () -> Unit,
    onPauseBook: () -> Unit,
    onStopBook: () -> Unit,
    onDeleteCache: () -> Unit,
    onRestart: () -> Unit,
    onDelete: () -> Unit,
) {
    // 超分管理二级菜单：点标题才展开，不再一点就开跑
    var srExpanded by remember { mutableStateOf(false) }
    // The root Scaffold popup host draws above the shelf tabs and does not measure with the grid.
    GlassDialog(show = true, title = book.title, backdrop = backdrop, onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 4.dp)) {
            ActionRow(
                icon = if (book.favorite) Icons.Filled.Star else Icons.Filled.StarBorder,
                label = if (book.favorite) "取消收藏" else "收藏",
                onClick = onFavorite,
            )
            HorizontalDivider(Modifier.padding(horizontal = 4.dp))
            ActionRow(icon = Icons.Filled.CallMerge, label = "加入合并", onClick = onMerge)
            HorizontalDivider(Modifier.padding(horizontal = 4.dp))
            if (!srTouched) {
                // 从未超分过：单个「超分」按钮，点了直接开始
                ActionRow(icon = Icons.Filled.AutoAwesome, label = "超分（整本后台）", onClick = onPreload)
            } else {
                // 超分过：可展开菜单，按当前状态列操作
                ActionRow(
                    icon = Icons.Filled.AutoAwesome,
                    label = "超分管理",
                    trailingIcon = if (srExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    onClick = { srExpanded = !srExpanded },
                )
                AnimatedVisibility(
                    visible = srExpanded,
                    enter = expandVertically(animationSpec = tween(SrMotion.MENU_EXPAND_MS)) + fadeIn(),
                    exit = shrinkVertically(animationSpec = tween(SrMotion.MENU_EXPAND_MS)) + fadeOut(),
                ) {
                    Column {
                        when (srState) {
                            SrState.RUNNING -> {
                                HorizontalDivider(Modifier.padding(horizontal = 4.dp))
                                ActionRow(icon = Icons.Filled.Pause, label = "暂停超分", onClick = onPauseBook)
                                HorizontalDivider(Modifier.padding(horizontal = 4.dp))
                                ActionRow(icon = Icons.Filled.Stop, label = "终止超分", onClick = onStopBook)
                            }
                            SrState.PAUSED -> {
                                HorizontalDivider(Modifier.padding(horizontal = 4.dp))
                                ActionRow(icon = Icons.Filled.PlayArrow, label = "继续超分", onClick = onPauseBook)
                                HorizontalDivider(Modifier.padding(horizontal = 4.dp))
                                ActionRow(icon = Icons.Filled.Stop, label = "终止超分", onClick = onStopBook)
                            }
                            else -> {
                                // 已完成 / 已取消 / 出错：重新超分 + 删缓存（红字最底）
                                HorizontalDivider(Modifier.padding(horizontal = 4.dp))
                                ActionRow(icon = Icons.Filled.Refresh, label = "重新超分", onClick = onRestart)
                            }
                        }
                        // 删缓存任何「超分过」状态都给，红字放最底
                        HorizontalDivider(Modifier.padding(horizontal = 4.dp))
                        ActionRow(
                            icon = Icons.Filled.DeleteSweep,
                            label = "删除本书超分缓存",
                            tint = MiuixTheme.colorScheme.error,
                            onClick = onDeleteCache,
                        )
                    }
                }
            }
            HorizontalDivider(Modifier.padding(horizontal = 4.dp))
            ActionRow(icon = Icons.Filled.DeleteOutline, label = "移出书架", tint = MiuixTheme.colorScheme.error, onClick = onDelete)
        }
    }
}

@Composable
private fun ActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: androidx.compose.ui.graphics.Color = MiuixTheme.colorScheme.onSurface,
    trailingIcon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    onClick: () -> Unit,
) {
    BasicComponent(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp)),
        onClick = onClick,
        role = androidx.compose.ui.semantics.Role.Button,
        insideMargin = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
        startAction = { Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp)) },
        endActions = trailingIcon?.let { arrow ->
            { Icon(arrow, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp)) }
        },
    ) {
        Text(label, style = MiuixTheme.textStyles.body1, color = tint)
    }
}

// 预超分进行中的封面环绕微光：时长集中在此，避免散落裸字面量。
private object SrMotion {
    const val ORBIT_MS = 3200   // 彗尾绕边框一圈
    const val BREATH_MS = 2000  // 底光呼吸周期
    const val COMET_SPAN = 0.12f // 亮弧占周长比例
    val AURORA = listOf(
        Color(0xFF4DD0E1), Color(0xFFB388FF), Color(0xFFFF8FB1), Color(0xFFFFB74D), Color(0xFF4DD0E1),
    )
    const val ALPHA_MAX = 0.85f
    const val MENU_EXPAND_MS = 200 // 超分管理二级菜单展开/收起
}

// 沿周长采样：固定彩彩虹带 + 一个随 phase 移动的高亮窗口；reduceMotion 时整圈只留极淡底光。
private fun srAuraStops(phaseDeg: Float, breath: Float, reduceMotion: Boolean): Array<Pair<Float, Color>> {
    val n = 48
    val head = ((phaseDeg / 360f) % 1f + 1f) % 1f
    return Array(n + 1) { i ->
        val t = i.toFloat() / n
        val seg = t * (SrMotion.AURORA.size - 1)
        val idx = seg.toInt().coerceAtMost(SrMotion.AURORA.size - 2)
        val frac = seg - idx
        val base = androidx.compose.ui.graphics.lerp(SrMotion.AURORA[idx], SrMotion.AURORA[idx + 1], frac)
        val alpha = if (reduceMotion) breath else {
            var d = kotlin.math.abs(t - head)
            d = minOf(d, 1f - d)
            val bright = 1f - (d / SrMotion.COMET_SPAN).coerceAtMost(1f)
            breath + bright * (SrMotion.ALPHA_MAX - breath)
        }
        t to base.copy(alpha = alpha)
    }
}

// 彗尾微光：只画描边不叠模糊，phase 在 draw lambda 内读取，零重组。
@Composable
private fun BoxScope.SrAuraGlow() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val reduceMotion = remember {
        runCatching {
            android.provider.Settings.Global.getFloat(
                context.contentResolver,
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f,
            ) == 0f
        }.getOrDefault(false)
    }
    val infinite = rememberInfiniteTransition(label = "srAura")
    val phaseState = infinite.animateFloat(
        initialValue = 0f, targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(SrMotion.ORBIT_MS, easing = LinearEasing)),
        label = "srOrbit",
    )
    val breathState = infinite.animateFloat(
        initialValue = 0.12f, targetValue = 0.18f,
        animationSpec = infiniteRepeatable(tween(SrMotion.BREATH_MS / 2, easing = EaseInOut), RepeatMode.Reverse),
        label = "srBreath",
    )
    Canvas(modifier = Modifier.matchParentSize()) {
        val phase = phaseState.value
        val breath = if (reduceMotion) 0.15f else breathState.value
        val strokePx = 2.5.dp.toPx()
        val inset = strokePx / 2f + 1.dp.toPx()
        drawRoundRect(
            brush = Brush.sweepGradient(colorStops = srAuraStops(phase, breath, reduceMotion)),
            topLeft = androidx.compose.ui.geometry.Offset(inset, inset),
            size = androidx.compose.ui.geometry.Size(size.width - inset * 2f, size.height - inset * 2f),
            cornerRadius = CornerRadius(15.dp.toPx()),
            style = Stroke(width = strokePx),
        )
    }
}

@Composable
private fun BookCard(
    book: Book,
    progress: ReadProgress?,
    srProgress: SrBookProgress,
    isNetwork: Boolean,
    selected: Boolean,
    mergeMode: Boolean,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
    expansionRoute: ShelfReaderRoute.Book? = null,
    sharedTransitionScope: SharedTransitionScope? = null,
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
    // 文件夹飞出：用 AnimatedContent 自己的 scope，与合集卡片封面按 book id 配对
    folderScope: AnimatedVisibilityScope? = null,
    folderSharedScope: SharedTransitionScope? = null,
    // 该封面在文件夹那叠里的层级（列表第 1 项 = 最上层 10，第 2 项 9，第 3 项 8）。
    // 两端层级必须一一对应，否则飞行/落位时同层打平，谁在上面就靠运气。
    folderZIndex: Float = 10f,
) {
    // 封面展开共享元素：书架封面与阅读页根容器绑同一个 key，返回自动收回。
    // sharedBounds 是 SharedTransitionScope 的成员扩展，必须在 with(scope) 内调用，不能顶层 import。
    val coverSharedModifier = if (expansionRoute != null) {
        Modifier.navTransitionSource(
            route = expansionRoute,
            cornerRadius = 14.dp,
            containerColor = MiuixTheme.colorScheme.surfaceVariant,
            sourceKey = "shelf-cover-${book.id}",
        )
    } else if (sharedTransitionScope != null && animatedVisibilityScope != null) {
        with(sharedTransitionScope) {
            Modifier.sharedBounds(
                rememberSharedContentState(key = "cover-${book.id}"),
                animatedVisibilityScope = animatedVisibilityScope,
                // 封面展开飞行全程保持圆角，与阅读页端一致（两端都要设才生效）。
                clipInOverlayDuringTransition = OverlayClip(RoundedCornerShape(14.dp)),
            )
        }
    } else Modifier
    // 文件夹飞出的第二组共享元素：与合集卡片里同 id 封面配对，用 AnimatedContent 的 scope。
    // 与进阅读器的 cover-* 是两套独立 key/scope，互不干扰。
    val folderSharedModifier = if (folderScope != null && folderSharedScope != null) {
        with(folderSharedScope) {
            Modifier.sharedBounds(
                rememberSharedContentState(key = "folder-${book.id}"),
                animatedVisibilityScope = folderScope,
                // 首次进 APP 时 sharedBounds 单独出现（无配对端）会播默认 enter 缩放/淡入 → "小动画"，
                // 关掉 enter/exit 只留 bounds 飞行；zIndexInOverlay 抬高，飞行封面盖在普通书卡之上，
                // 落位转场结束即不再渲染进 overlay，自动恢复正常层级。只作用于 folder-* 这套。
                enter = EnterTransition.None,
                exit = ExitTransition.None,
                zIndexInOverlay = folderZIndex,
            )
        }
    } else Modifier
    val currentClick by rememberUpdatedState(onClick)
    val currentLongPress by rememberUpdatedState(onLongPress)
    // 极简封面流：整张书卡保留一圈极淡的浅灰圆角描边包住封面与文字，不用投影、不用蓝色外框；
    // 封面不加角标，类型与进度合并成一行左对齐纯文字，短书名不再预留两行高度。
    val cardShape = RoundedCornerShape(18.dp)
    val borderColor = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface.copy(alpha = 0.12f)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(MiuixTheme.colorScheme.surface)
            .border(if (selected) 2.dp else 1.dp, borderColor, cardShape)
            .pointerInput(Unit) {
                detectTapGestures(onTap = { currentClick() }, onLongPress = { currentLongPress() })
            }
            .padding(5.dp),
    ) {
        Box {
            AsyncImage(
                model = book.coverPath,
                contentDescription = book.title,
                contentScale = ContentScale.Crop,
                modifier = coverSharedModifier
                    .then(folderSharedModifier)
                    .fillMaxWidth()
                    .aspectRatio(0.72f)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MiuixTheme.colorScheme.surfaceVariant),
            )
            // 超分进行中：封面边缘环绕彗尾微光（绘于封面之上、角标之下；完成即销毁）
            if (srProgress.state == SrState.RUNNING) {
                SrAuraGlow()
            }
            // 只有本地书才标示：网络书是默认来源，不再满屏挂「网」角标；本地书留一个小「本地」提示。
            if (!isNetwork) {
                Box(
                    Modifier.align(Alignment.TopStart).padding(6.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.52f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "本地",
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
            }
            if (book.favorite) {
                Icon(
                    Icons.Filled.Star, contentDescription = "收藏",
                    tint = Color(0xFFFFD54F),
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(18.dp),
                )
            }
            // 超分进行中：封面底部白色进度方块，显示已超分百分比（放 BottomStart）
            val srRunning = srProgress.state == SrState.RUNNING
            val srPaused = srProgress.state == SrState.PAUSED
            val srDone = srProgress.state == SrState.DONE && srProgress.total > 0
            if (srRunning || srPaused) {
                Box(
                    Modifier.align(Alignment.BottomStart).padding(6.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.White.copy(alpha = 0.88f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (srPaused) "超分已暂停 ${srProgress.percent}%" else "超分 ${srProgress.percent}%",
                        color = Color(0xFF1565C0),
                        fontSize = MiuixTheme.textStyles.footnote2.fontSize,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
            // 整本超分完成：右上角小三角角标。收藏星也在 TopEnd，二者水平错开避免叠在一起。
            if (srDone) {
                Box(
                    Modifier.align(Alignment.TopEnd)
                        .padding(top = 6.dp, end = if (book.favorite) 30.dp else 6.dp)
                        .size(20.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xFF1565C0).copy(alpha = 0.92f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Filled.PlayArrow, contentDescription = "已超分",
                        tint = Color.White,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
        Column(
            Modifier.fillMaxWidth().padding(top = 8.dp, start = 2.dp, end = 2.dp, bottom = 2.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                book.title,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                fontSize = MiuixTheme.textStyles.body2.fontSize,
                lineHeight = MiuixTheme.textStyles.body2.fontSize * 1.25f,
                fontWeight = FontWeight.Medium,
                color = MiuixTheme.colorScheme.onSurface,
                modifier = Modifier.fillMaxWidth(),
            )
            val total = book.pageCount
            val read = progress?.pageIndex ?: 0
            val status = when {
                progress == null -> "未读"
                progress.extra == "novel" -> "看到第 ${read + 1} 章"
                total > 0 -> "已读 ${(((read + 1).toDouble() / total) * 100).toInt().coerceIn(0, 100)}%"
                else -> "已读到第 ${read + 1} 页"
            }
            // 类型 + 进度收成一行纯文字，例如「小说 · 看到第 3 章」；未读只留类型，不再用胶囊/标签。
            val meta = if (status == "未读") book.mediaType.label else "${book.mediaType.label} · $status"
            Text(
                meta,
                fontSize = MiuixTheme.textStyles.footnote2.fontSize,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** 长按合集的操作弹窗：重命名 / 删除 */
@Composable
private fun CollectionActionSheet(
    collection: ComicCollection,
    onDismiss: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    // WindowDialog 走独立 Dialog 窗口层，画在悬浮 tab 之上，不被底部 tab 盖住。
    WindowDialog(show = true, title = collection.name, onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            ActionRow(icon = Icons.Filled.Edit, label = "重命名", onClick = onRename)
            HorizontalDivider(Modifier.padding(horizontal = 4.dp))
            ActionRow(
                icon = Icons.Filled.DeleteOutline, label = "删除文件夹（书移到顶层）",
                tint = MiuixTheme.colorScheme.error, onClick = onDelete,
            )
        }
    }
}

/** 318：长按番剧条目的操作弹窗：打开 / 清除观看记录 / 移出书架。 */
@Composable
private fun AnimeShelfActionSheet(
    entry: AnimeShelfEntry,
    onDismiss: () -> Unit,
    onOpen: () -> Unit,
    onClearProgress: () -> Unit,
    onRemove: () -> Unit,
) {
    WindowDialog(show = true, title = entry.title, onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            ActionRow(icon = Icons.Filled.PlayArrow, label = "打开观看", onClick = onOpen)
            HorizontalDivider(Modifier.padding(horizontal = 4.dp))
            ActionRow(icon = Icons.Filled.RestartAlt, label = "清除观看记录", onClick = onClearProgress)
            HorizontalDivider(Modifier.padding(horizontal = 4.dp))
            ActionRow(
                icon = Icons.Filled.DeleteOutline, label = "移出书架",
                tint = MiuixTheme.colorScheme.error, onClick = onRemove,
            )
        }
    }
}

@Composable
private fun CollectionCard(
    c: ComicCollection,
    previewBooks: List<Book>,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
    folderScope: AnimatedVisibilityScope? = null,
    folderSharedScope: SharedTransitionScope? = null,
) {
    // 取消外层圆角矩形底框：只保留封面与标题，整块仍可点击/长按。
    // 外层不再 clip：斜叠封面收回落位时可略微超出网格边界，
    // 否则飞行结束回到布局树那一刻会被裁到格子边框、看着像突然被切掉。
    // 每张封面自己仍有圆角 clip，外观不受影响。
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .pointerInput(Unit) {
                detectTapGestures(onTap = { onClick() }, onLongPress = { onLongPress() })
            },
    ) {
        // 文件夹 cell 撑满网格、跟普通封面一样大（aspectRatio 0.72），三张预览封面叠放。
        // 每张封面各自绑 folder-${book.id} 共享元素（用 AnimatedContent 的 scope），
        // 与进入文件夹后书列表前三项的同 key 封面配对，点击时飞到对应位置。
        Box(Modifier.fillMaxWidth().aspectRatio(0.72f)) {
            // 最底层第三张：旋转最大、偏移最多。
            // 斜角随 folder 转场进度从 16° 平滑收正，和 sharedBounds 绑在同一个图片节点上，
            // 飞出时 overlay 才能带着斜角一起飞，到落位（Visible→PostExit 走完）才归 0。
            if (previewBooks.size >= 3) {
                val m = if (folderScope != null && folderSharedScope != null) {
                    with(folderSharedScope) {
                        Modifier.sharedBounds(
                            rememberSharedContentState(key = "folder-${previewBooks[2].id}"),
                            animatedVisibilityScope = folderScope,
                            enter = EnterTransition.None,
                            exit = ExitTransition.None,
                            zIndexInOverlay = 8f,
                        )
                    }
                } else Modifier
                // 退出（进文件夹）Visible→PostExit：16°→0；进入（返回）PreEnter→Visible：0→16°。
                val tilt3 = if (folderScope != null) {
                    folderScope.transition.animateFloat(
                        transitionSpec = { tween(220) }, label = "folderTilt3",
                    ) { st -> if (st == EnterExitState.Visible) 16f else 0f }
                } else null
                Box(
                    m.matchParentSize()
                        .graphicsLayer {
                            rotationZ = tilt3?.value ?: 16f
                            translationX = 6f
                            translationY = 6f
                        }
                        .shadow(8.dp, RoundedCornerShape(14.dp), ambientColor = Color.Black.copy(alpha = 0.3f))
                        .clip(RoundedCornerShape(14.dp))
                        .background(MiuixTheme.colorScheme.surfaceVariant),
                ) {
                    AsyncImage(
                        model = previewBooks[2].coverPath, contentDescription = null, contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            // 中层第二张：斜角同样随转场进度从 8° 平滑收正，与 sharedBounds 同节点。
            if (previewBooks.size >= 2) {
                val m = if (folderScope != null && folderSharedScope != null) {
                    with(folderSharedScope) {
                        Modifier.sharedBounds(
                            rememberSharedContentState(key = "folder-${previewBooks[1].id}"),
                            animatedVisibilityScope = folderScope,
                            enter = EnterTransition.None,
                            exit = ExitTransition.None,
                            zIndexInOverlay = 9f,
                        )
                    }
                } else Modifier
                val tilt2 = if (folderScope != null) {
                    folderScope.transition.animateFloat(
                        transitionSpec = { tween(220) }, label = "folderTilt2",
                    ) { st -> if (st == EnterExitState.Visible) 8f else 0f }
                } else null
                Box(
                    m.matchParentSize()
                        .graphicsLayer { rotationZ = tilt2?.value ?: 8f }
                        .shadow(8.dp, RoundedCornerShape(14.dp), ambientColor = Color.Black.copy(alpha = 0.3f))
                        .clip(RoundedCornerShape(14.dp))
                        .background(MiuixTheme.colorScheme.surfaceVariant),
                ) {
                    AsyncImage(
                        model = previewBooks[1].coverPath, contentDescription = null, contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            // 上层主图：内缩露出底层边缘形成"一叠"感
            if (previewBooks.isNotEmpty()) {
                val m = if (folderScope != null && folderSharedScope != null) {
                    with(folderSharedScope) {
                        Modifier.sharedBounds(
                            rememberSharedContentState(key = "folder-${previewBooks[0].id}"),
                            animatedVisibilityScope = folderScope,
                            enter = EnterTransition.None,
                            exit = ExitTransition.None,
                            zIndexInOverlay = 10f,
                        )
                    }
                } else Modifier
                Box(
                    Modifier.fillMaxSize().padding(end = 3.dp, bottom = 3.dp)
                        .shadow(10.dp, RoundedCornerShape(14.dp), ambientColor = Color.Black.copy(alpha = 0.35f))
                        .clip(RoundedCornerShape(14.dp)),
                ) {
                    AsyncImage(
                        model = previewBooks[0].coverPath, contentDescription = null, contentScale = ContentScale.Crop,
                        modifier = m.fillMaxSize().background(MiuixTheme.colorScheme.surfaceVariant),
                    )
                }
            } else {
                Box(Modifier.fillMaxSize().background(MiuixTheme.colorScheme.surfaceVariant))
            }
            Icon(Icons.Filled.Folder, contentDescription = null,
                tint = MiuixTheme.colorScheme.onSurface,
                modifier = Modifier.align(Alignment.TopStart).padding(8.dp).size(20.dp))
        }
        Text(c.name, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = MiuixTheme.textStyles.body2.fontSize,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp).padding(top = 6.dp))
    }
}

