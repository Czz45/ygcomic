package com.yg.comic.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoStories
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.LocalLibrary
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.zIndex
import com.yg.comic.ui.shelf.ShelfFilterOverlay
import com.yg.comic.ui.shelf.rememberShelfFilterMenu
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.navArgument
import androidx.navigation.toRoute
import androidx.navigation.compose.*
import com.yg.comic.anime.AnimeShelfStore
import com.yg.comic.data.ActivityWork
import com.yg.comic.data.MusicTrackEntity
import com.yg.comic.data.ReadingActivityStore
import com.yg.comic.ui.activity.ActivityHistoryScreen
import com.yg.comic.ui.activity.ReadingStatsScreen
import com.yg.comic.ui.anime.AnimePane
import com.yg.comic.ui.anime.AnimeShelfRoute
import com.yg.comic.data.BookRepository
import com.yg.comic.data.SettingsStore
import com.yg.comic.ui.shelf.ShelfScreen
import com.yg.comic.ui.shelf.ShelfViewModel
import com.yg.comic.ui.home.HomeScreen
import com.yg.comic.ui.settings.AboutScreen
import com.yg.comic.ui.settings.AppearanceDataSettingsScreen
import com.yg.comic.ui.settings.ComicSrSettingsScreen
import com.yg.comic.ui.settings.ContentSourceSettingsScreen
import com.yg.comic.ui.settings.ReadingSettingsScreen
import com.yg.comic.ui.settings.SettingsScreen
import com.yg.comic.ui.settings.TtsSettingsScreen
import com.yg.comic.ui.reader.ReaderScreen
import com.yg.comic.ui.imports.ImportScreen
import com.yg.comic.music.MusicController
import com.yg.comic.music.lyrics.rememberStageCoverArt
import com.yg.comic.ui.placeholder.PlaceholderScreen
import com.yg.comic.ui.reader.AudiobookPlayerScreen
import com.yg.comic.ui.detail.BookDetailScreen
import com.yg.comic.ui.detail.BookDetailViewModel
import com.yg.comic.ui.detail.SharedBookDetail
import com.yg.comic.ui.drama.DramaDetailScreen
import com.yg.comic.ui.drama.DramaPlayerScreen
import com.yg.comic.ui.drama.DramaSearchScreen
import com.yg.comic.ui.source.SourcedBook
import kotlinx.coroutines.isActive
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.nav.core.rememberNavBackStack
import top.yukonga.miuix.kmp.theme.MiuixTheme

sealed class Tab(val route: String, val label: String, val icon: ImageVector) {
    data object Home : Tab("home", "首页", Icons.Filled.AutoStories)
    data object Shelf : Tab("shelf", "资源库", Icons.Filled.LocalLibrary)
    data object Settings : Tab("settings", "设置", Icons.Filled.Settings)
}

private val TABS = listOf(Tab.Home, Tab.Shelf, Tab.Settings)
// 首页顶部分类里「音乐」的下标（小说/听书/漫画/短剧/番剧/音乐）
private const val HOME_TAB_MUSIC = 5

// 转场：进入页「轻微放大 + 淡入」有推进感；退出页仅淡出不缩放不位移。
// 关键：退出页不位移，才不会在转场期间「推动」身后的页面造成变动感。
internal const val NAV_MS = 240
private const val ENTER_SCALE = 0.94f
private fun enterNav() = fadeIn(tween(NAV_MS)) + scaleIn(initialScale = ENTER_SCALE, animationSpec = tween(NAV_MS))
private fun exitNav() = fadeOut(tween(NAV_MS))
private fun popEnterNav() = fadeIn(tween(NAV_MS)) + scaleIn(initialScale = ENTER_SCALE, animationSpec = tween(NAV_MS))
private fun popExitNav() = fadeOut(tween(NAV_MS))

// 阅读页进出用纯淡入淡出：封面展开交给 sharedBounds 共享元素转场，
// 这里若再叠加 scale 会和共享 morph 打架，故去掉缩放。
private fun readerEnter() = fadeIn(tween(NAV_MS))
private fun readerExit() = fadeOut(tween(NAV_MS))
private fun readerPopEnter() = fadeIn(tween(NAV_MS))
private fun readerPopExit() = fadeOut(tween(NAV_MS))

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun AppRoot(store: SettingsStore) {
    val context = LocalContext.current
    val app = context.applicationContext as com.yg.comic.YGComicApp
    val repo = remember { app.repo }
    val activityStore = remember { ReadingActivityStore.get(app) }
    val musicController = remember { MusicController.get(app) }
    val musicState by musicController.state.collectAsStateWithLifecycle()
    val showFloatingMusicButton = musicState.hasTrack && musicState.current != null
    // 收起动画期间继续展示上一首的封面与信息，避免槽位缩回时突然空白或重置重来。
    var lastFloatingTrack by remember { mutableStateOf<MusicTrackEntity?>(null) }
    LaunchedEffect(musicState.current?.trackUri, musicState.current?.coverArt, musicState.current?.folderUri) {
        musicState.current?.let { lastFloatingTrack = it }
    }
    val displayedFloatingTrack = musicState.current ?: lastFloatingTrack
    // 圆钮封面与单层壳展开转场共用同一份预加载封面，点开瞬间不闪白、不重新解码。
    val floatingArt = rememberStageCoverArt(
        context,
        trackUri = if (displayedFloatingTrack?.coverArt.isNullOrBlank()) displayedFloatingTrack?.trackUri else null,
        coverUrl = displayedFloatingTrack?.coverArt,
    )
    val floatingRotationKey = displayedFloatingTrack?.trackUri.orEmpty() + "|" +
        displayedFloatingTrack?.coverArt.orEmpty()
    var floatingRotation by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(floatingRotationKey) { floatingRotation = 0f }
    LaunchedEffect(floatingRotationKey, musicState.playing, musicState.current != null) {
        if (!musicState.playing || musicState.current == null) return@LaunchedEffect
        var lastFrame = withFrameNanos { it }
        while (isActive) {
            val now = withFrameNanos { it }
            val dt = ((now - lastFrame) / 1_000_000_000f).coerceIn(0f, 0.1f)
            lastFrame = now
            floatingRotation = (floatingRotation + dt * 36f) % 360f
        }
    }
    // 右下圆钮实测矩形（根坐标），供播放页单层壳圆形展开转场定位圆心/重建圆壳视觉。
    var floatingButtonBounds by remember { mutableStateOf<Rect?>(null) }
    // 播放页转场期间底栏保持压在 NavHost 之下，退出收缩到圆钮尺寸后再显形，避免圆钮提前盖在播放页上。
    var shellTransitionRunning by remember { mutableStateOf(false) }
    // 首次启动灌入内置默认屏蔽池（库空才灌，不覆盖用户自定义）
    LaunchedEffect(Unit) {
        repo.ensureDefaultReplaceRules()
        // 一次性迁移：把旧版被覆盖成"异次元 (N)"的源名改回真实网站名（仅首次，带标记）
        repo.migrateYiciyuanSourceNames()
    }
    // 书架 VM 提升到 Activity 作用域：合集树层级跨导航（进阅读页/导入页再返回）保留，不被 popBackStack 销毁。
    val shelfVm: ShelfViewModel = viewModel { ShelfViewModel(repo, store) }
    val animeShelf = remember(app) { AnimeShelfStore.from(app) }
    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route ?: Tab.Home.route
    val openLyrics = {
        shellTransitionRunning = true
        navController.navigate("lyrics") { launchSingleTop = true }
    }
    // 历史 / 统计里点某部作品：按类型回到对应内容（书 → 阅读/听书页，番剧 → 番剧播放链路，音乐 → 首页音乐分类）。
    var pendingHomeTab by remember { mutableStateOf<Int?>(null) }
    val openActivityWork: (ActivityWork) -> Unit = { work ->
        val route = work.route
        when {
            route.startsWith("reader:") -> {
                val id = route.removePrefix("reader:").toLongOrNull()
                if (id != null) navController.navigate("reader/$id") { launchSingleTop = true }
            }
            route.startsWith("anime:") -> {
                val key = route.removePrefix("anime:")
                if (key.isNotBlank()) navController.navigate(AnimeShelfRoute(key)) { launchSingleTop = true }
            }
            route.startsWith("drama:") -> {
                val seriesId = route.removePrefix("drama:").substringBefore("/").substringBefore(":")
                if (seriesId.isNotBlank()) navController.navigate("drama_detail/$seriesId") { launchSingleTop = true }
            }
            else -> {
                pendingHomeTab = HOME_TAB_MUSIC
                navController.navigate(Tab.Home.route) {
                    popUpTo(Tab.Home.route) { inclusive = false }
                    launchSingleTop = true
                }
            }
        }
    }
    // 外部共享进来的书源（开源阅读分享 / 文件打开）：一旦到达就跳到书源页，由该页消费并导入。
    val sharedPending by com.yg.comic.ui.source.SharedSource.pending.collectAsState()
    LaunchedEffect(sharedPending) {
        if (sharedPending != null && currentRoute != "book_source") {
            navController.navigate("book_source") { launchSingleTop = true }
        }
    }
    val shelfReaderStack = if (USE_MIUIX_SHELF_READER_TRIAL) {
        rememberNavBackStack<ShelfReaderRoute>(ShelfReaderRoute.Shelf)
    } else null
    val shelfReaderOpen = currentRoute == Tab.Shelf.route && (shelfReaderStack?.size ?: 0) > 1
    val tabRoute = currentRoute.takeIf { route -> TABS.any { it.route == route } }
    // 304：番剧进入播放态时 AnimePane 上报 active，隐藏全局底栏（播放页成为独立全屏界面）。
    var animePlayerActive by remember { mutableStateOf(false) }
    val showTabs = tabRoute != null && !shelfReaderOpen && !animePlayerActive
    var lastTabRoute by remember { mutableStateOf(Tab.Home.route) }
    SideEffect { if (tabRoute != null) lastTabRoute = tabRoute }
    val shelfFilter = rememberShelfFilterMenu()
    LaunchedEffect(currentRoute, shelfReaderOpen) {
        if (currentRoute != Tab.Shelf.route || shelfReaderOpen) shelfFilter.dismiss()
    }
    val pageBackdrop = rememberLayerBackdrop()
    val capturePages = tabRoute != null && isRuntimeShaderSupported()
    val density = LocalDensity.current
    var tabBarHeightPx by remember { mutableIntStateOf(0) }
    val shelfBottomClearance = maxOf(
        with(density) { tabBarHeightPx.toDp() },
        WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout).asPaddingValues().calculateBottomPadding(),
    )
    // 关键修复：Scaffold 的 content inset 与 NavHost 的 modifier 必须完全恒定，不依赖 currentRoute。
    // 之前按 fullBleed 切换会在转场瞬间突变，正在 fadeOut 的书架页跟着重排「跑位」。
    // 状态栏/导航栏避让下放到各页面用 systemBarsIgnoringVisibility（不受状态栏显隐影响）。
    // tab 纯悬浮覆盖：不放 Scaffold.floatingToolbar（miuix 该槽是内联占位、会挤压内容高度），
    // 改为外层 Box 叠加在 Scaffold 之上，只悬浮盖住底部、不占布局、不顶内容、不裁切内容。
    // tab 悬浮层放在 Scaffold 内部（内容层之上）而不是叠在整个 Scaffold 外面：
    // miuix 的弹窗（OverlayDialog）由 Scaffold 内置的 MiuixPopupHost 绘制，那层在 Scaffold 之上、
    // 却在"Scaffold 外面的兄弟节点"之下 —— 之前 tab 放在 Scaffold 外面，弹窗就被 tab 盖住。
    // 挪进内容层后顺序变成 页面内容 → tab → 弹窗，弹窗永远在 tab 上方。
    Scaffold(
        contentWindowInsets = WindowInsets(0),
    ) { _ ->
        Box(Modifier.fillMaxSize()) {
        // 332：启动自动检查更新（发现新版本弹全局窗口）。挂在这里不影响主内容与导航。
        StartupUpdateGate(store)
        // 封面展开共享元素转场：书架封面 → 阅读页，用 sharedBounds 做 container transform。
        // NavHost 必须是 SharedTransitionLayout 的内容，两个 scope 才能跨页面配对。
        SharedTransitionLayout(
            Modifier.fillMaxSize()
                .then(if (capturePages) Modifier.layerBackdrop(pageBackdrop) else Modifier)
                .background(MiuixTheme.colorScheme.surface),
        ) {
        // NavHost 恒定 fillMaxSize：padding 由各页面自己按 IgnoringVisibility 处理，
        // 转场期间此 modifier 不变，退场页面不再因 inset 突变而跳动。
        NavHost(
            navController = navController,
            startDestination = Tab.Home.route,
            modifier = Modifier.fillMaxSize(),
            enterTransition = { enterNav() },
            exitTransition = { exitNav() },
            popEnterTransition = { popEnterNav() },
            popExitTransition = { popExitNav() },
        ) {
            composable(Tab.Home.route) {
                // 324：inset 由 HomeScreen 内部按页面/播放态自行处理；外层不再二次 inset，也不再铺黑色
                // （黑色背景会在转场时露出上下黑边，正是"背景乱变"的来源之一）。
                Box(Modifier.fillMaxSize()) {
                    HomeScreen(navController, repo, animeShelf,
                    animePlayerActive = animePlayerActive,
                    onPlayerActiveChange = { animePlayerActive = it },
                    bottomClearance = shelfBottomClearance,
                    onOpenLyrics = openLyrics,
                    pendingHomeTab = pendingHomeTab,
                    onPendingHomeTabConsumed = { pendingHomeTab = null })
                }
            }
            composable(Tab.Shelf.route) {
                val shelf: @Composable () -> Unit = {
                    Box(Modifier.fillMaxSize().windowInsetsPadding(
                        WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal),
                    )) {
                        ShelfScreen(
                            repo, store, navController, shelfVm,
                            animeShelf = animeShelf,
                            bottomClearance = shelfBottomClearance,
                            filterMenu = shelfFilter,
                            onOpenAnime = { key -> shelfReaderStack?.let { if (it.size == 1) it.add(ShelfReaderRoute.Anime(key)) } },
                            sharedTransitionScope = this@SharedTransitionLayout,
                            animatedVisibilityScope = this@composable.takeIf { shelfReaderStack == null },
                            shelfBackEnabled = !shelfReaderOpen,
                            openReaderFromShelf = shelfReaderStack?.let { stack ->
                                { route -> if (stack.size == 1) stack.add(route) }
                            },
                        )
                    }
                }
                if (shelfReaderStack == null) {
                    shelf()
                } else {
                    ShelfReaderTrial(
                        stack = shelfReaderStack,
                        repo = repo,
                        store = store,
                        onOpenTtsSettings = { navController.navigate("tts_settings") },
                        animeShelf = animeShelf,
                        onOpenSources = { navController.navigate("kazumi_sources") },
                        onPlayerActiveChange = { animePlayerActive = it },
                        shelf = shelf,
                    )
                }
            }
            // 从右下圆钮进入播放页：保留原来的「单层壳」——一帧只有一份目标页内容节点，
            // 直接裁切 destination 自身，不叠第二套页面；壳内把圆钮同款外壳（描边+包围环+封面）
            // 随圆形半径同步整件放大，页面中段淡入接替封面，不再是静态页面开洞。
            // NavHost 这里不再做淡入淡出，否则圆壳会跟着整页从透明淡进来；时长由内容里的
            // transition.animateFloat 驱动，气泡式进入/退出完全由壳的进度控制。
            composable(
                route = "lyrics",
                enterTransition = { EnterTransition.None },
                exitTransition = { ExitTransition.None },
                popEnterTransition = { EnterTransition.None },
                popExitTransition = { ExitTransition.None },
            ) {
                DisposableEffect(Unit) {
                    onDispose {
                        // 等播放页节点真正离场后，底栏才回到 NavHost 上层。
                        shellTransitionRunning = false
                    }
                }
                val revealProgress by transition.animateFloat(
                    transitionSpec = {
                        tween(LYRICS_REVEAL_DURATION_MS, easing = FastOutSlowInEasing)
                    },
                    label = "lyricsShellReveal",
                ) { state -> if (state == EnterExitState.Visible) 1f else 0f }
                SingleShellReveal(
                    progress = revealProgress,
                    buttonBounds = floatingButtonBounds,
                    coverArt = displayedFloatingTrack?.coverArt,
                    coverBitmap = floatingArt.crisp,
                    playing = musicState.playing && musicState.current != null,
                    rotation = floatingRotation,
                ) {
                    com.yg.comic.music.lyrics.LyricsScreen(
                        store = store,
                        onBack = { navController.popBackStack() },
                    )
                }
            }
            // 听书播放页走同一套单层壳展开：听书圆钮点击只进听书播放页，绝不落到歌词页。
            composable(
                route = "audiobook_player/{bookId}",
                arguments = listOf(navArgument("bookId") { type = NavType.LongType }),
                enterTransition = { EnterTransition.None },
                exitTransition = { ExitTransition.None },
                popEnterTransition = { EnterTransition.None },
                popExitTransition = { ExitTransition.None },
            ) { entry ->
                val bookId = entry.arguments?.getLong("bookId") ?: -1L
                DisposableEffect(Unit) {
                    onDispose { shellTransitionRunning = false }
                }
                val revealProgress by transition.animateFloat(
                    transitionSpec = {
                        tween(LYRICS_REVEAL_DURATION_MS, easing = FastOutSlowInEasing)
                    },
                    label = "audiobookShellReveal",
                ) { state -> if (state == EnterExitState.Visible) 1f else 0f }
                SingleShellReveal(
                    progress = revealProgress,
                    buttonBounds = floatingButtonBounds,
                    coverArt = displayedFloatingTrack?.coverArt,
                    coverBitmap = floatingArt.crisp,
                    playing = musicState.playing && musicState.current != null,
                    rotation = floatingRotation,
                ) {
                    AudiobookPlayerScreen(
                        repo = repo,
                        store = store,
                        bookId = bookId,
                        onBack = { navController.popBackStack() },
                    )
                }
            }
            composable(Tab.Settings.route) {
                Box(Modifier.fillMaxSize().windowInsetsPadding(
                    WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout).only(WindowInsetsSides.Top),
                )) {
                    SettingsScreen(repo, store, navController, bottomClearance = shelfBottomClearance)
                }
            }
            composable("settings_content") {
                Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility)) {
                    ContentSourceSettingsScreen(repo, store, navController)
                }
            }
            composable("settings_reading") {
                Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility)) {
                    ReadingSettingsScreen(repo, store, navController)
                }
            }
            composable("settings_sr") {
                Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility)) {
                    ComicSrSettingsScreen(store, navController)
                }
            }
            composable("settings_appearance") {
                Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility)) {
                    AppearanceDataSettingsScreen(repo, store, navController)
                }
            }
            composable("settings_about") {
                Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility)) {
                    AboutScreen(repo, store, navController)
                }
            }
            composable(
                route = "reader/{bookId}",
                enterTransition = { readerEnter() },
                exitTransition = { readerExit() },
                popEnterTransition = { readerPopEnter() },
                popExitTransition = { readerPopExit() },
            ) { entry ->
                val id = entry.arguments?.getString("bookId")?.toLongOrNull() ?: 0L
                ReaderScreen(
                    repo, store, id,
                    onBack = { navController.popBackStack() },
                    onOpenBook = { nextId ->
                        navController.navigate("reader/$nextId") {
                            popUpTo("reader/$id") { inclusive = true }
                            launchSingleTop = true
                        }
                    },
                    onOpenTtsSettings = { navController.navigate("tts_settings") },
                    sharedTransitionScope = this@SharedTransitionLayout,
                    animatedVisibilityScope = this@composable,
                )
            }
            composable<AnimeShelfRoute> { entry ->
                val route = entry.toRoute<AnimeShelfRoute>()
                // 324：AnimePane 内部对目录/加载内容自行加 inset，播放页全屏铺满；外层不再二次 inset/黑底。
                AnimePane(
                    shelf = animeShelf,
                    modifier = Modifier.fillMaxSize(),
                    shelfKey = route.showKey,
                    onReturnFromShelf = { navController.popBackStack() },
                    onPlayerActiveChange = { animePlayerActive = it },
                )
            }
            composable("import") { ImportScreen(repo, onBack = { navController.popBackStack() }) }
            composable(
                "search?key={key}&sourceType={sourceType}",
                arguments = listOf(
                    navArgument("key") { type = NavType.StringType; nullable = true; defaultValue = null },
                    navArgument("sourceType") { type = NavType.IntType; defaultValue = -1 },
                ),
            ) { entry ->
                Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility)) {
                    com.yg.comic.ui.source.SearchScreen(
                        repo = repo,
                        onBack = { navController.popBackStack() },
                        onOpenBook = { id -> navController.navigate("reader/$id") },
                        onOpenDetail = { sb: SourcedBook ->
                            SharedBookDetail.post(sb)
                            navController.navigate("book_detail")
                        },
                        initialKey = entry.arguments?.getString("key"),
                        sourceTypeFilter = entry.arguments?.getInt("sourceType") ?: -1,
                    )
                }
            }
            composable("book_detail") {
                val sb = SharedBookDetail.current
                if (sb != null) {
                    val detailVm: BookDetailViewModel = viewModel { BookDetailViewModel(repo, sb) }
                    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility)) {
                        BookDetailScreen(
                            vm = detailVm,
                            onBack = { navController.popBackStack() },
                            onOpenBook = { id -> navController.navigate("reader/$id") },
                        )
                    }
                }
            }
            composable("activity_history") {
                Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility)) {
                    ActivityHistoryScreen(
                        store = activityStore,
                        onBack = { navController.popBackStack() },
                        onOpenWork = openActivityWork,
                    )
                }
            }
            composable("reading_stats") {
                Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility)) {
                    ReadingStatsScreen(
                        store = activityStore,
                        onBack = { navController.popBackStack() },
                        onOpenWork = openActivityWork,
                    )
                }
            }
            composable("kazumi_sources") {
                Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility)) {
                    com.yg.comic.ui.source.BookSourceScreen(
                        repo = repo,
                        onBack = { navController.popBackStack() },
                        onOpenShelf = {
                            shelfVm.gridIndex = 0; shelfVm.gridOffset = 0
                            navController.navigate(Tab.Shelf.route) { launchSingleTop = true }
                        },
                        openKazumi = true,
                    )
                }
            }
            composable("book_source") {
                Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility)) {
                    com.yg.comic.ui.source.BookSourceScreen(
                        repo = repo,
                        onBack = { navController.popBackStack() },
                        onOpenShelf = {
                            shelfVm.gridIndex = 0; shelfVm.gridOffset = 0
                            navController.navigate(Tab.Shelf.route) {
                                popUpTo(Tab.Home.route) { inclusive = false }
                                launchSingleTop = true
                            }
                        },
                    )
                }
            }
            composable("replace_rules") {
                Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility)) {
                    com.yg.comic.ui.replace.ReplaceRuleScreen(
                        repo = repo,
                        onBack = { navController.popBackStack() },
                    )
                }
            }
            composable("tts_settings") {
                Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility)) {
                    TtsSettingsScreen(store = store, onBack = { navController.popBackStack() })
                }
            }
            composable("placeholder/{type}") { entry ->
                PlaceholderScreen(entry.arguments?.getString("type") ?: "NOVEL") {
                    navController.popBackStack()
                }
            }
            composable(
                "drama_search?key={key}",
                arguments = listOf(
                    navArgument("key") { type = NavType.StringType; nullable = true; defaultValue = "" },
                ),
            ) { entry ->
                val key = entry.arguments?.getString("key").orEmpty()
                Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility)) {
                    DramaSearchScreen(
                        initialQuery = key,
                        onBack = { navController.popBackStack() },
                        onOpen = { seriesId ->
                            if (seriesId.isNotBlank()) navController.navigate("drama_detail/$seriesId")
                        },
                    )
                }
            }
            composable(
                "drama_detail/{seriesId}",
                arguments = listOf(navArgument("seriesId") { type = NavType.StringType }),
            ) { entry ->
                val seriesId = entry.arguments?.getString("seriesId").orEmpty()
                Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility)) {
                    DramaDetailScreen(
                        seriesId = seriesId,
                        onBack = { navController.popBackStack() },
                        onPlay = { ep ->
                            navController.navigate("drama_player/$seriesId/${ep.index}")
                        },
                    )
                }
            }
            composable(
                "drama_player/{seriesId}/{episode}",
                arguments = listOf(
                    navArgument("seriesId") { type = NavType.StringType },
                    navArgument("episode") { type = NavType.IntType },
                ),
                enterTransition = { readerEnter() },
                exitTransition = { readerExit() },
                popEnterTransition = { readerPopEnter() },
                popExitTransition = { readerPopExit() },
            ) { entry ->
                val seriesId = entry.arguments?.getString("seriesId").orEmpty()
                val episode = entry.arguments?.getInt("episode") ?: 1
                DramaPlayerScreen(
                    seriesId = seriesId,
                    initialEpisode = episode,
                    store = activityStore,
                    onBack = { navController.popBackStack() },
                )
            }
        }
        } // SharedTransitionLayout
        // Fade in place. The last measured clearance survives the exit.
        AnimatedVisibility(
            visible = showTabs,
            // 378：进入播放页时底栏必须在 NavHost 之下，退出收缩到圆钮尺寸后再回到上层；
            // 弹窗/筛选层始终在底栏上方（zIndex 只在转场期间临时降到 -1）。
            modifier = Modifier.align(Alignment.BottomCenter)
                .zIndex(if (showTabs && !shellTransitionRunning) 0f else -1f),
            enter = fadeIn(tween(NAV_MS)),
            exit = fadeOut(tween(140)),
        ) {
            Box(Modifier.onSizeChanged { tabBarHeightPx = it.height }.then(
                if (showTabs) Modifier else Modifier.clearAndSetSemantics { hideFromAccessibility() },
            )) {
                PillTabBar(
                    tabs = TABS,
                    currentRoute = tabRoute ?: lastTabRoute,
                    backdrop = pageBackdrop.takeIf { capturePages },
                    onSelect = { tab ->
                        if (showTabs && !shelfFilter.show) {
                            // 332：从别的 tab 首次进入书架时，把上次残留的网格滚动位置清零，
                            // 让书架首屏从顶部开始；阅读器往返不经过这里（currentRoute 恒为 Tab.Shelf），
                            // 所以仍能靠 ShelfViewModel 里保存的位置恢复。
                            if (tab == Tab.Shelf) { shelfVm.gridIndex = 0; shelfVm.gridOffset = 0 }
                            navController.navigate(tab.route) {
                                popUpTo(Tab.Home.route) { inclusive = false }
                                launchSingleTop = true
                            }
                        }
                    },
                    // 376：无音频时槽位平滑收为 0；有音频时圆钮淡入、轻微放大回弹，胶囊宽度同步缓动，不跳出、不重置。
                    endSlotWidth = FLOATING_MUSIC_BUTTON_DP.dp,
                    endSlotVisible = showFloatingMusicButton,
                    endSlot = {
                        Box(
                            Modifier.onGloballyPositioned { coords ->
                                val bounds = coords.boundsInRoot()
                                if (floatingButtonBounds != bounds) floatingButtonBounds = bounds
                            },
                        ) {
                            val cur = displayedFloatingTrack
                            val isAudiobook = cur?.folderUri?.startsWith("audiobook:") == true
                            FloatingMusicCoverButton(
                                trackUri = cur?.trackUri,
                                playing = musicState.playing && musicState.current != null,
                                rotation = floatingRotation,
                                coverArt = cur?.coverArt,
                                isAudiobook = isAudiobook,
                                art = floatingArt,
                                onClick = {
                                    // 筛选层开着时先收起再进目标页，绝不静默吞掉点击。
                                    if (shelfFilter.show) shelfFilter.dismiss()
                                    // 以正在展示的曲目判断，避免状态短暂切换时圆钮点击落到错误页面。
                                    val folder = (musicState.current ?: displayedFloatingTrack)?.folderUri.orEmpty()
                                    if (folder.startsWith("audiobook:")) {
                                        // 听书时点击圆钮只进听书播放页，走单层壳展开；绝不打开音乐歌词页。
                                        val queueId = folder.removePrefix("audiobook:")
                                        val audiobookId = queueId.toLongOrNull()?.takeIf { it > 0L } ?: -1L
                                        shellTransitionRunning = true
                                        navController.navigate("audiobook_player/$audiobookId") {
                                            launchSingleTop = true
                                        }
                                    } else {
                                        openLyrics()
                                    }
                                },
                            )
                        }
                    },
                )
            }
        }
        // The full-screen menu overlays the tab without taking space in the top bar.
        if (currentRoute == Tab.Shelf.route) {
            ShelfFilterOverlay(shelfFilter, shelfVm, pageBackdrop.takeIf { capturePages })
        }
    }
}
}
