package com.yg.comic.ui.anime

import android.app.Application
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.PersistableBundle
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import top.yukonga.miuix.kmp.nav.core.NavDisplay
import top.yukonga.miuix.kmp.nav.core.NavDisplayEffects
import top.yukonga.miuix.kmp.nav.core.rememberNavBackStack
import top.yukonga.miuix.kmp.nav.transition.NavTransitions
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yg.comic.R
import com.yg.comic.anime.AnimeEpisode
import com.yg.comic.anime.AnimeResume
import com.yg.comic.anime.AnimeShelfEntry
import com.yg.comic.anime.AnimeShow
import com.yg.comic.anime.AnimeSourceRow
import com.yg.comic.anime.AnimeSourceStatus
import com.yg.comic.anime.AnimeWatchExpansion
import com.yg.comic.anime.AnimeWatchModel
import com.yg.comic.anime.alternativeEpisodeRoads
import com.yg.comic.anime.animeEpisodeNumberLabel
import com.yg.comic.anime.animeEpisodeStrip
import com.yg.comic.anime.animeNextEpisodeIndex
import com.yg.comic.anime.animeWatchRoads
import com.yg.comic.anime.animeWatchSources
import com.yg.comic.anime.animeLineChips
import com.yg.comic.anime.animeForceCatalogUnderPlayer
import com.yg.comic.anime.animeFullscreenActive
import com.yg.comic.anime.animeBackEnabled
import com.yg.comic.anime.animeStartInPlay
import com.yg.comic.anime.animeShowsShelfIntermediate
import com.yg.comic.anime.highlightKeyForPlayingSource
import com.yg.comic.anime.highlightedSourceKey
import com.yg.comic.anime.onEpisodeRoad
import com.yg.comic.anime.selectableSources
import com.yg.comic.anime.AnimeShelfStore
import com.yg.comic.anime.AnimeUiState
import com.yg.comic.anime.AnimeViewModel
import com.yg.comic.ui.NAV_MS
import java.util.Locale
import kotlinx.coroutines.flow.first
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CircularProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun AnimePane(
    shelf: AnimeShelfStore,
    modifier: Modifier = Modifier,
    shelfKey: String? = null,
    onReturnFromShelf: () -> Unit = {},
    onOpenSources: () -> Unit = {},
    onPlayerActiveChange: (Boolean) -> Unit = {},
    openDirectlyToPlay: Boolean = false,
    bottomClearance: Dp = 0.dp,
) {
    val app = LocalContext.current.applicationContext as Application
    val vm: AnimeViewModel = viewModel { AnimeViewModel(app) }
    val state by vm.state.collectAsStateWithLifecycle()
    val entries by shelf.entries.collectAsStateWithLifecycle()
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importSources(uri)
    }
    DisposableEffect(vm) { onDispose { vm.leavePane() } }
    // 304/314：播放态变化时上报给 AppRoot，隐藏首页顶栏 + 全局底栏，让播放页成为独立全屏界面。
    // 314：进入播放（含选源/加载阶段）就立即算"播放态"，否则加载时上方还露着首页顶栏、看着不是独立页。
    val playerActive = state.episode != null ||
        ((state.autoEnterPlay || state.probing) && state.subject != null && shelfKey == null)
    val reportPlayerActive by rememberUpdatedState(onPlayerActiveChange)
    DisposableEffect(Unit) { onDispose { reportPlayerActive(false) } }
    // 325：从书架打开时把「最近」写入推迟 450ms，避开打开动作/转场期间的书架重排。
    LaunchedEffect(shelfKey) {
        if (shelfKey != null) { kotlinx.coroutines.delay(450); shelf.touchOpened(shelfKey) }
    }
    LaunchedEffect(shelfKey) {
        vm.refreshHistory()
        if (shelfKey == null) vm.ensureCatalog()
        vm.refreshRules()
        if (shelfKey != null) {
            // 307：VM 是 Activity 作用域的，从书架二次进入时 show 往往已经加载过，
            // 这时也要接着上次那集播，不能停在剧集列表让用户再点一次。
            if (vm.state.first { !it.busy }.show?.key != shelfKey) {
                vm.openSavedShow(shelfKey)
            } else {
                vm.resumeSaved(shelfKey)
            }
        } else if (vm.state.value.subject != null && vm.state.value.show == null) {
            vm.refreshSubjectSources()
        }
    }
    val catalogStateHolder = rememberSaveableStateHolder()
    DisposableEffect(state.subject?.id) {
        val detailKey = state.subject?.id?.let { "anime-detail:$it" }
        // Removing an active key also prevents the exiting AnimatedContent from saving it again.
        onDispose { detailKey?.let(catalogStateHolder::removeState) }
    }
    val episode = state.episode
    val show = state.show
    // 329：书架直达播放走"单页直达"结构——不经内层 NavDisplay、不渲染任何中间页/兜底页，
    // 直接全屏渲染 AnimeWatchPane（自带"正在加载本集…"加载态），由外层 ShelfReaderTrial 的
    // ShelfReaderRoute.Anime Expansion 负责整页展开；返回键与返回按钮统一直接回书架。
    // 这样无论 episode 有没有加载出来，场上永远只有播放页这一份内容，绝不会出现
    // "返回书架 / 正在读取番剧源…" 那个中间页，也不会白屏。
    if (animeDirectEarlyReturn(openDirectlyToPlay, shelfKey)) {
        DisposableEffect(Unit) {
            reportPlayerActive(true)
            onDispose { reportPlayerActive(false) }
        }
        BackHandler { onReturnFromShelf() }
        Box(Modifier.fillMaxSize().background(MiuixTheme.colorScheme.surface)) {
            AnimeWatchPane(episode, state, vm, shelf, entries, Modifier, onExit = { onReturnFromShelf() })
        }
        return
    }
    // ===== 332/343 平板视界：最短边 ≥600dp 且非书架直达时进入平板专用分支 =====
    // 340：用「最短边」判断平板，手机横屏（最短边约 393dp）不走这里。
    // 343：竖屏平板不再左右分栏（单列显示首页/详情/播放页）；横屏列表与详情保留左右两栏，
    // 但进入播放后隐藏左侧首页，只保留播放页（内部横屏再按 播放器 + 信息 两栏），避免三栏。
    val widePane = animeTabletTwoPane(
        androidx.compose.ui.platform.LocalConfiguration.current.smallestScreenWidthDp, shelfKey, openDirectlyToPlay,
    )
    if (widePane) {
        val configuration = androidx.compose.ui.platform.LocalConfiguration.current
        val tabletLandscape = animeIsLandscape(configuration.screenWidthDp, configuration.screenHeightDp)
        val playingWide = episode != null
        val hasDetail = state.subject != null || episode != null
        val reportWide by rememberUpdatedState(onPlayerActiveChange)
        DisposableEffect(playingWide) {
            reportWide(playingWide)
            onDispose { reportWide(false) }
        }
        BackHandler(enabled = true) {
            when {
                playingWide -> vm.dismissSubject()
                state.subject != null -> vm.dismissSubject()
                else -> vm.selectShow(null)
            }
        }
        val tabletImport: () -> Unit = {
            importer.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
        }
        SharedTransitionLayout(Modifier.fillMaxSize()) {
            val shared = this
            // 343：竖屏（无论目录/详情）与横屏播放都走单列页面；横屏播放时不再把左侧首页留在屏幕上。
            // 这里用同一个 Box 承载 AnimeWatchPane，竖横屏旋转时播放页不会被搬去别的组合位置重建。
            if (!tabletLandscape || playingWide) {
                Box(Modifier.fillMaxSize().background(MiuixTheme.colorScheme.surface)) {
                    if (episode != null) {
                        AnimeWatchPane(episode, state, vm, shelf, entries, Modifier.fillMaxSize(), onExit = { vm.dismissSubject() })
                    } else {
                        AnimatedContent(
                            targetState = state.subject,
                            modifier = Modifier.fillMaxSize()
                                .windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility),
                            contentKey = { it?.id ?: 0 },
                            label = "tablet-anime-single",
                        ) { subj ->
                            val visibility = this
                            if (subj == null) {
                                catalogStateHolder.SaveableStateProvider("tablet-catalog") {
                                    AnimeHomePane(
                                        state, vm, tabletImport, Modifier.fillMaxSize(), shared, visibility,
                                        bottomClearance, enableNavTransition = false,
                                    )
                                }
                            } else {
                                catalogStateHolder.SaveableStateProvider("tablet-detail:${subj.id}") {
                                    AnimeSubjectPane(
                                        subj, state, vm, shelf,
                                        entries.any { it.key == state.detailChapters.selectedKey },
                                        onOpenSources, Modifier.fillMaxSize(), shared, visibility,
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                Row(Modifier.fillMaxSize().background(MiuixTheme.colorScheme.surface)) {
                    Box(
                        Modifier.fillMaxWidth(if (hasDetail) ANIME_TABLET_LIST_WEIGHT else 1f).fillMaxHeight()
                            .windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility),
                    ) {
                        // 345：左侧恒为番剧首页列表，内容与 subject 无关。原来用 AnimatedContent(targetState=state.subject)
                        // 会在 subject 由 null→非null 的过渡帧里同时组合「旧内容(null)」和「新内容(非null)」，
                        // 两帧都注册同一个 SaveableStateProvider("wide-catalog") →
                        // IllegalArgumentException: Key wide-catalog was used multiple times → 平板上点番剧闪退。
                        // 改成固定 targetState=Unit（不再随 subject 切换），只保留单一内容节点，同时仍提供
                        // AnimatedVisibilityScope 供内部 sharedElement 使用。
                        AnimatedContent(
                            targetState = Unit,
                            modifier = Modifier.fillMaxSize(),
                            label = "tablet-anime-list",
                        ) {
                            val visibility = this
                            catalogStateHolder.SaveableStateProvider("wide-catalog") {
                                AnimeHomePane(state, vm, tabletImport, Modifier.fillMaxSize(), shared, visibility, bottomClearance, enableNavTransition = false)
                            }
                        }
                    }
                    if (hasDetail) {
                        Box(Modifier.weight(1f).fillMaxHeight().background(MiuixTheme.colorScheme.surface)) {
                            AnimatedContent(
                                targetState = state.subject,
                                modifier = Modifier.fillMaxSize(),
                                contentKey = { it?.id ?: 0 },
                                label = "tablet-anime-detail",
                            ) { subj ->
                                val visibility = this
                                if (subj != null) {
                                    catalogStateHolder.SaveableStateProvider("wide-detail:${subj.id}") {
                                        AnimeSubjectPane(
                                            subj, state, vm, shelf,
                                            entries.any { it.key == state.detailChapters.selectedKey },
                                            onOpenSources, Modifier.fillMaxSize(), shared, visibility,
                                        )
                                    }
                                } else {
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        Text("从左侧选择番剧开始播放", style = MiuixTheme.textStyles.body2)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        return
    }
    // 323/328：唯一真源——导航栈顶是不是 Play。路由在 = 在播放页（全屏、不露底栏、返回有效）。
    // 328：书架直达模式在初始化栈时就带上 Play——第一帧栈顶即真实 Play，NavDisplay 直接渲染播放页加载态，
    // 不再有"空白 Catalog 帧"（327 白屏根因）。删掉 bootPlaying 首帧假播放态。
    val animeStack = rememberNavBackStack<AnimeWatchRoute>(*animeInitialRouteStack(openDirectlyToPlay, shelfKey).toTypedArray())
    val playing = animeStack.lastOrNull() is AnimeWatchRoute.Play
    val watching = playing
    // 323：全屏态用 playing 驱动；退出收回动画期间用 leaving 兜住，避免底栏在收回途中提前闪回。
    var leaving by remember { mutableStateOf(false) }
    LaunchedEffect(playing) {
        if (playing) leaving = false
        else if (leaving) { kotlinx.coroutines.delay(360); leaving = false }
    }
    val fullscreen = animeFullscreenActive(playing, leaving)
    LaunchedEffect(fullscreen) { reportPlayerActive(fullscreen) }

    // 321：退出播放页 = 让状态回到"非播放"，NavDisplay 顶层的 Play 路由随之弹出，
    // 由 Miuix NavTransitions.Expansion 反向把整页收回原卡片（不再手写壳、不手算矩形）。
    fun exitPlayer() {
        // 328：书架直达模式——无条件回书架。先 pop Play（能触发收回就更平滑），
        // 然后不管 episode/subject 是否已加载，都调 onReturnFromShelf()，绝不会因"还没加载"而卡住返回。
        if (openDirectlyToPlay && shelfKey != null) {
            if (animeStack.lastOrNull() is AnimeWatchRoute.Play) {
                leaving = true
                animeStack.removeAt(animeStack.lastIndex)
            }
            onReturnFromShelf()
            return
        }
        // 普通首页/目录路径：保持 323 原逻辑。
        if (animeStack.lastOrNull() is AnimeWatchRoute.Play) {
            leaving = true
            animeStack.removeAt(animeStack.lastIndex)
        }
        when {
            episode != null -> if (shelfKey == null) vm.dismissSubject() else onReturnFromShelf()
            state.subject?.isAniCh == true -> vm.dismissSubject()
            else -> vm.cancelAutoEnterPlay()
        }
    }
    // 323：返回判断一律基于 playing（路由顶是否为 Play）——在播放页时返回永远有效，
    // 不再因为 subject/episode 已被清空而失效（"快速进入返回失效"的根因之一）。
    BackHandler(enabled = animeBackEnabled(playing, state.subject != null, state.show != null, shelfKey != null)) {
        when {
            playing -> exitPlayer()
            state.subject != null -> vm.dismissSubject()
            else -> vm.selectShow(null)
        }
    }
    // 323：路由增删改成显式动作——进入播放（playerActive 由 false→true）只 add(Play) 一次；
    // 退出统一由 exitPlayer() pop。删掉"playerActive 变 false 就自动 removeAt"：
    // 它会在 Expansion 正向动画没跑完时抽走 entry，正是"卡半截 + 返回失效"的元凶。
    // VM 侧取消播放时页面留在 Play 里显示加载/失败文案，由用户返回，状态始终自洽。
    LaunchedEffect(playerActive, state.subject?.id) {
        if (playerActive && !openDirectlyToPlay) {
            val id = state.subject?.id?.toString() ?: return@LaunchedEffect
            val route = AnimeWatchRoute.Play(id)
            val top = animeStack.lastOrNull()
            when {
                top !is AnimeWatchRoute.Play -> animeStack.add(route)
                top.key != id -> animeStack[animeStack.lastIndex] = route
            }
        }
    }
    NavDisplay(
        backStack = animeStack,
        modifier = modifier.fillMaxSize(),
        onBack = { if (playing) exitPlayer() },
        transition = NavTransitions.None,
        // 322：backdrop 必须用主题面底色，不能用 Color.Black——目录 entry 透明，黑色 backdrop 会把整页透成黑。
        effects = NavDisplayEffects(dimAmount = 0f, backdropColor = MiuixTheme.colorScheme.surface),
    ) {
        entry<AnimeWatchRoute.Catalog> {
            // 322：目录页自身铺主题面底色，作为 Expansion 源页与退出落点，保证首页不是黑底。
            // 324：目录/剧集列表/加载页统一在这里吃系统栏 inset；下面的 Play entry 不吃 inset，从而播放页全屏铺满。
            Box(Modifier.fillMaxSize().background(MiuixTheme.colorScheme.surface)
                .windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility)) {
        // 320 单层壳铁律：播放态时把底层真实首页/详情「完全移出组合」，场上只剩整页壳这一份内容节点。
        // 319 把底层一直留在组合里 → 壳从卡片放大/收回的过程中，壳四周露出的正是底层那层
        // （AniCh 点番先进详情，露出来的就是番剧详情）→ 用户看到的"残留页面"。
        // 现在壳是唯一节点；退出时壳反向收回，动画结束那一帧 onClosingFinished 才把底层装回来，
        // 而且落点页与底层页统一是「卡片所在的目录页」（dismissSubject 后 subject=null → 目录）。
        if (shelfKey == null) {
            SharedTransitionLayout(Modifier.fillMaxSize()) {
                val shared = this
                AnimatedContent(
                    // 320：AniCh 番不再经过老详情页（选集/播放来源/复制诊断那套）——目标永远锁 null=目录，
                    // 退出播放直接回番剧目录页，老详情页对 AniCh 条目不可达。Kazumi 条目维持原详情页行为。
                    targetState = if (animeForceCatalogUnderPlayer(watching, state.subject?.isAniCh == true)) null else state.subject,
                    modifier = Modifier.fillMaxSize(),
                    transitionSpec = { fadeIn(tween(NAV_MS)) togetherWith fadeOut(tween(NAV_MS)) },
                    contentKey = { it?.id ?: 0 },
                    label = "anime-catalog-detail",
                ) { subject ->
                    if (subject == null) {
                        val visibility = this
                        catalogStateHolder.SaveableStateProvider("anime-catalog") {
                            AnimeHomePane(state, vm, { importer.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
                                Modifier.fillMaxSize(), shared, visibility, bottomClearance)
                        }
                    } else {
                        val visibility = this
                        catalogStateHolder.SaveableStateProvider("anime-detail:${subject.id}") {
                            AnimeSubjectPane(subject, state, vm, shelf, entries.any { it.key == state.detailChapters.selectedKey },
                                onOpenSources, Modifier.fillMaxSize(), shared, visibility)
                        }
                    }
                }
            }
        }
        // 1) 非播放的中间页（剧集列表 / 书架加载）叠在首页之上；播放时隐藏，避免挡住整页壳。
        // 327：书架直达播放时绝不再渲染剧集列表/加载页——否则会闪出"详情页"（有概率落进去的元凶）。
        // 328：直达模式若意外落到 Catalog（top 非 Play，正常不该发生），画全屏加载+返回书架，绝不空白。
        if (animeShowsShelfIntermediate(playing, openDirectlyToPlay)) {
            when {
                show != null && (state.subject == null || shelfKey != null) -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            AnimeButton(
                                stringResource(if (shelfKey == null) R.string.anime_return_sources else R.string.anime_return_shelf),
                                onClick = if (shelfKey == null) ({ vm.selectShow(null) }) else onReturnFromShelf,
                            )
                            Text(stringResource(R.string.anime_title_season, show.title, show.season),
                                style = MiuixTheme.textStyles.title3)
                            val saved = entries.any { it.key == show.key }
                            // 310：已收藏就用主色 + 勾，一眼看得出状态；再点一次取消。
                            AnimeButton(
                                stringResource(if (saved) R.string.anime_shelf_saved else R.string.anime_add_to_shelf),
                                primary = saved,
                            ) {
                                if (saved) vm.removeFromShelf(show) else vm.addToShelf(show)
                            }
                        }
                    }
                    state.history.entries.firstOrNull { it.showKey == show.key }?.let { recent ->
                        show.episodes.firstOrNull { it.key == recent.episodeKey }?.let { resumable ->
                            item {
                                AnimeRow(stringResource(R.string.anime_continue), animeResumeDetail(recent, episodeTitle(resumable))) { vm.play(resumable) }
                            }
                        }
                    }
                    items(show.episodes, key = { it.key }) { item ->
                        val source = item.variants.joinToString(" · ") { it.sourceName }
                        val road = item.roadIndex?.let { stringResource(R.string.anime_episode_road, it) }
                        AnimeRow(episodeTitle(item), listOfNotNull(source, road).joinToString(" · ")) { vm.play(item) }
                    }
                }
                shelfKey != null -> Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    AnimeButton(stringResource(R.string.anime_return_shelf), onClick = onReturnFromShelf)
                    val problem = state.problem
                    if (state.busy || problem == null) {
                        CircularProgressIndicator()
                        AnimeSummary(stringResource(R.string.anime_loading), announce = true)
                    } else {
                        AnimeSummary(stringResource(problem), announce = true)
                        AnimeDiagnosticButton(state.diagnosticReport)
                        AnimeButton(stringResource(R.string.anime_retry), onClick = { vm.openSavedShow(shelfKey) })
                        if (entries.any { it.key == shelfKey }) {
                            AnimeButton(stringResource(R.string.anime_remove_from_shelf)) {
                                shelf.remove(shelfKey)
                                onReturnFromShelf()
                            }
                        }
                    }
                }
            }
        }
            }
        }
        entry<AnimeWatchRoute.Play>(transition = if (openDirectlyToPlay) NavTransitions.None else NavTransitions.Expansion) {
            Box(Modifier.fillMaxSize().background(MiuixTheme.colorScheme.surface)) {
                AnimeWatchPane(
                    episode, state, vm, shelf, entries, Modifier,
                    onExit = { exitPlayer() },
                )
            }
        }
    }
}

@Composable
private fun AnimeSearchPane(state: AnimeUiState, vm: AnimeViewModel, onImport: () -> Unit, modifier: Modifier) {
    var query by rememberSaveable { mutableStateOf("") }
    val keyboard = LocalSoftwareKeyboardController.current
    val canSearch = state.hasSources && !state.busy && query.isNotBlank()
    val search = {
        if (canSearch) {
            keyboard?.hide()
            vm.search(query)
        }
    }
    val report = state.report
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                AnimeButton(stringResource(R.string.anime_import_sources), enabled = !state.busy, onClick = onImport)
                Column(Modifier.weight(1f)) {
                    if (state.sourceCount > 0) AnimeSummary(stringResource(R.string.anime_source_count, state.sourceCount))
                    if (state.enabledRuleCount > 0) AnimeSummary(stringResource(R.string.kazumi_enabled_count, state.enabledRuleCount))
                }
            }
        }
        if (state.hasSources) {
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    TextField(
                        value = query,
                        onValueChange = { query = it.take(160) },
                        modifier = Modifier.weight(1f),
                        label = stringResource(R.string.anime_search_label),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { search() }),
                    )
                    AnimeButton(stringResource(R.string.anime_search), enabled = canSearch, primary = true, onClick = search)
                }
            }
        }
        state.history.entries.firstOrNull()?.takeIf { state.hasSources }?.let { recent ->
            item {
                AnimeRow(stringResource(R.string.anime_continue), animeResumeDetail(recent), enabled = !state.busy) {
                    vm.resume(recent)
                }
            }
        }
        state.problem?.let { id -> item { AnimeSummary(stringResource(id), announce = true) } }
        if (state.busy) item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator()
                AnimeSummary(stringResource(R.string.anime_loading), announce = true)
            }
        } else if (!state.hasSources && state.problem == null) {
            item { AnimeSummary(stringResource(R.string.anime_no_active_rule)) }
        } else if (report != null && state.problem == null) {
            report.problems.forEach { problem ->
                item {
                    val reason = kazumiSearchProblem(problem.code)
                    AnimeSummary(if (reason == null) stringResource(R.string.anime_source_failed, problem.name)
                        else stringResource(R.string.kazumi_search_source_error, problem.name, stringResource(reason)), announce = true)
                }
            }
            if (report.shows.isEmpty()) item {
                val message = when {
                    report.availableSources.isEmpty() -> R.string.anime_sources_failed
                    report.problems.isNotEmpty() -> R.string.kazumi_search_partial_empty
                    else -> R.string.anime_search_empty
                }
                AnimeSummary(stringResource(message), announce = true)
            }
            items(report.shows, key = { it.key }) { show ->
                val source = show.sourceNames.joinToString(" · ")
                val playbackProblem = show.playbackProblem
                val subtitle = if (playbackProblem == null) source else
                    "$source · ${stringResource(kazumiCapability(playbackProblem))}"
                AnimeRow(stringResource(R.string.anime_title_season, show.title, show.season),
                    subtitle, enabled = !state.busy && playbackProblem == null) { vm.chooseShow(show) }
            }
        }
    }
}

@Composable
private fun AnimeWatchPane(episode: AnimeEpisode?, state: AnimeUiState, vm: AnimeViewModel,
    shelf: AnimeShelfStore, entries: List<AnimeShelfEntry>, modifier: Modifier,
    onExit: () -> Unit) {
    var expansion by remember { mutableStateOf(AnimeWatchExpansion()) }
    val attempt = state.attempt
    val playingSourceName = attempt?.target?.sourceName
    val watchShow = state.show
    val saved = watchShow?.let { show -> entries.any { it.key == show.key } } ?: false
    val title = episode?.showTitle ?: state.subject?.title.orEmpty()
    val cover = state.subject?.cover
    // 315：老书架数据没存封面，进播放页拿到封面后回填一次（只补空）。
    val savedShowKey = watchShow?.key
    LaunchedEffect(savedShowKey, cover) {
        if (saved && savedShowKey != null && !cover.isNullOrBlank()) shelf.setCover(savedShowKey, cover)
    }
    val showEpisodes = state.show?.episodes.orEmpty()
    val episodes = episode?.let { showEpisodes.onEpisodeRoad(it) }.orEmpty()
    val strip = episode?.let { animeEpisodeStrip(episodes, it.key) }
    val allSources = episode?.let {
        animeWatchSources(state.sites, state.retryingSites, state.searchingSites, it.showKey)
    }.orEmpty()
    // 只列出能搜到的可用源：错误/不可用/检测中一律剔除（用户要求）；在播源排最前。
    val sources = selectableSources(allSources, playingSourceName)
    // 高亮按"当前真正在播的源名"判定，不再用 episode.showKey（换源后它可能是旧源）。
    val highlightKey = highlightKeyForPlayingSource(sources, playingSourceName)
    // 313：换源只列真正的源/站点；没有别的可用源时按钮置灰写明"当前源无备选"，不拿集数/线路冒充。
    val roads = episode?.let { animeWatchRoads(it, showEpisodes.alternativeEpisodeRoads(it)) }.orEmpty()
    // 318：同一集的多条直链映射成「线路1/线路2…」chip（去重 + 画质副信息），页面与换源面板共用。
    val lineChips = episode?.let { animeLineChips(it.variants, attempt?.target?.sourceId) }.orEmpty()

    // 306：播放器 + 上方状态栏避让区固定不动且整块黑底；只有播放器下方的内容区可滚动，
    // 避免整页 verticalScroll 把播放器一起滚出屏幕。
    // 315：最外层改用 Box，好让「封面飞行」覆盖层能画在这一层之上（单层壳：整页只有这一份飞行节点）。
    Box(modifier.fillMaxSize().background(MiuixTheme.colorScheme.surface)) {
        // 331/332：番剧播放页两栏仅在「平板横屏」启用；手机横竖屏、平板竖屏都走单列。
        // 343：用 shortestWidth 判断平板 + 当前是否横屏；不再只看最短边导致平板竖屏也被拆成两栏。
        // 播放器/信息改成同一个 BoxWithConstraints 内定位（播放器始终在同一组合位置），
        // 竖横屏切换或全屏强制转横屏时不会把 AnimeVideo 挪去另一分支重建。
        val watchConfig = androidx.compose.ui.platform.LocalConfiguration.current
        val wideWatch = animeUsesWideTwoColumn(
            watchConfig.smallestScreenWidthDp,
            animeIsLandscape(watchConfig.screenWidthDp, watchConfig.screenHeightDp),
        )
        var watchContentExpanded by remember { mutableStateOf(true) }
        var fsRequest by remember { mutableIntStateOf(0) }
        val playerArea: @Composable (Boolean) -> Unit = { fill ->
        Box(if (fill) Modifier.fillMaxSize().background(Color.Black) else Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
            // 312：番剧封面做一层压暗的模糊大图当背景（模糊只在换封面时算一次并缓存），替掉纯黑。
            AnimePlayerBackdrop(cover = cover, modifier = Modifier.matchParentSize())
            // 313：加载/选源阶段（episode 还没就绪）也在同一个播放器壳里出占位，不再跳到另一张过渡页。
            if (attempt == null || episode == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    val statusProblem = state.problem
                    when {
                        state.findingSiteFailed -> AnimeSummary(stringResource(R.string.anime_no_playable_source), announce = true)
                        statusProblem != null -> AnimeSummary(stringResource(statusProblem), announce = true)
                        attempt == null && episode != null && !state.resolvingEpisode && !state.autoEnterPlay && !state.probing ->
                            AnimeButton(stringResource(R.string.anime_retry), primary = true, onClick = vm::retry)
                        else -> CircularProgressIndicator()
                    }
                }
            } else {
                // 308：把"下一集"告知播放器，播完自动连播用（同一线路内按顺序取下一集）
                val nextEpisode = animeNextEpisodeIndex(episodes.indexOfFirst { it.key == episode.key }, episodes.size)
                    ?.let { episodes[it] }
                AnimeVideo(attempt, vm, episode.showTitle, onNext = nextEpisode?.let { next -> { vm.play(next) } }, fill = fill, fullscreenRequestKey = fsRequest)
            }
            // 306：返回不再回番剧详情，直接回来源页（首页目录 / 书架）。
            // 311：换成玻璃圆钮，播放器里只留这一枚，不抢画面。
            WatchGlassButton(
                contentDescription = stringResource(R.string.anime_return_episodes),
                modifier = Modifier.align(Alignment.TopStart).padding(10.dp),
                onClick = onExit,
            ) {
                Icon(Icons.Filled.ArrowBack, contentDescription = null, tint = Color.White,
                    modifier = Modifier.size(18.dp))
            }
        }
        }
        val watchContent: @Composable (Modifier) -> Unit = { contentModifier ->
        Column(contentModifier.background(AnimeWatchStyle.Background)
            .verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // 状态提示常在（失败/解析中消息不能被折叠藏掉）。
            state.playMessage?.let {
                Text(stringResource(it), color = AnimeWatchStyle.Gold, fontSize = 12.sp, lineHeight = 17.sp,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }

            // 311：标题 21sp 加粗，下面一行灰色元信息（来源用金色细边框标签）。
            Text(title, color = AnimeWatchStyle.Ink, fontSize = 21.sp,
                fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)

            if (episode == null) {
                // 313：加载/选源阶段与播放同处一个壳，这里只补状态文案，不再单开过渡页。
                val statusProblem = state.problem
                AnimeSummary(
                    stringResource(
                        when {
                            state.findingSiteFailed -> R.string.anime_no_playable_source
                            statusProblem != null -> statusProblem
                            state.probing -> R.string.anime_probing
                            else -> R.string.anime_loading_video
                        }
                    ),
                    announce = true,
                )
                if (state.findingSiteFailed || statusProblem != null) {
                    AnimeButton(stringResource(R.string.anime_retry), primary = true, onClick = { vm.refreshSubjectSources() })
                    AnimeDiagnosticButton(state.diagnosticReport)
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    attempt?.let { active ->
                        Box(Modifier.clip(RoundedCornerShape(6.dp)).background(AnimeWatchStyle.GoldBg)
                            .border(1.dp, AnimeWatchStyle.GoldBorder, RoundedCornerShape(6.dp))
                            .padding(horizontal = 7.dp, vertical = 2.dp)) {
                            Text(active.target.sourceName, color = AnimeWatchStyle.Gold, fontSize = 11.sp, maxLines = 1)
                        }
                    }
                    Text(episodeTitle(episode), color = AnimeWatchStyle.Ink2, fontSize = 12.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }

                // 310：加入时立刻把当前集/源/进度记进书架；已收藏则蓝色选中态，再点取消。
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (watchShow != null) {
                        WatchPill(
                            stringResource(if (saved) R.string.anime_shelf_saved else R.string.anime_add_to_shelf),
                            primary = !saved,
                            selected = saved,
                        ) {
                            if (saved) vm.removeFromShelf(watchShow) else vm.addToShelf(watchShow)
                        }
                    }
                    // 318：换源按钮永远可点——面板里同时给「线路 / 备用源 / 重新探测」，
                    // 没有别的源也能点开重探，不再灰掉写"当前源无备选"。
                    WatchPill(stringResource(R.string.anime_watch_switch_source), gold = expansion.sourcesExpanded) {
                        expansion = expansion.openSources()
                    }
                    state.diagnosticReport?.let { WatchDiagnosticPill(it) }
                }

                // 318：线路 chips 用「线路1/线路2…」命名（旧版直接用 variant.sourceName=caption，
                // 同集多条直链显示成一模一样的「第01集·1080P」，像重复的集）。
                if (lineChips.isNotEmpty() || roads.isNotEmpty()) {
                    WatchSectionLabel(stringResource(R.string.anime_watch_roads))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (lineChips.isNotEmpty()) {
                            items(lineChips, key = { it.sourceId }) { line ->
                                WatchChip(text = line.label,
                                    current = line.current,
                                    enabled = !state.switchingSite) { vm.switchSource(line.sourceId, line.lineIndex) }
                            }
                        } else {
                            items(roads, key = { it.key }) { road ->
                                AnimeRoadChip(road = road, current = road.key == episode.key,
                                    enabled = !state.switchingSite) { vm.play(road) }
                            }
                        }
                    }
                }

                // 换源后需要选线路时保留原交互（不折叠，避免用户漏看）
                state.pendingSiteSwitch?.let { pending ->
                    Text(stringResource(R.string.anime_switch_pick_road, episode.number),
                        color = AnimeWatchStyle.Ink, fontSize = 13.sp,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    pending.choices.forEach { choice ->
                        WatchPill(stringResource(R.string.anime_episode_road, requireNotNull(choice.roadIndex)),
                            modifier = Modifier.fillMaxWidth()) { vm.chooseSiteRoad(pending.generation, choice.key) }
                    }
                    WatchPill(stringResource(R.string.anime_switch_cancel_road),
                        modifier = Modifier.fillMaxWidth()) { vm.cancelSiteRoad(pending.generation) }
                }

                // 集数：横向 chip 条（一屏约 7 集）+ 最右下拉按钮；点开网格显示全部集数
                if (strip != null && strip.showDropdown) {
                    WatchSectionLabel(stringResource(R.string.anime_detail_episodes), "${strip.chips.size}")
                    AnimeEpisodeStrip(strip = strip, expanded = expansion.episodesExpanded,
                        onToggle = { expansion = expansion.toggleEpisodes() },
                        onPick = { vm.play(it) })
                }

                // 简介：收起来只占一行灰字 + 右侧“展开⌄”，点整行展开/收起（306 的折叠范围不变）。
                state.subject?.summary?.takeIf { it.isNotBlank() }?.let { summary ->
                    Row(modifier = Modifier.fillMaxWidth().clickable { expansion = expansion.toggleDetail() }
                        .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.anime_watch_summary), color = AnimeWatchStyle.Ink,
                            fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            stringResource(if (expansion.detailExpanded) R.string.anime_watch_collapse_short
                                else R.string.anime_watch_expand_short),
                            color = AnimeWatchStyle.Ink3, fontSize = 11.5.sp, modifier = Modifier.weight(1f),
                        )
                        Icon(
                            if (expansion.detailExpanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                            contentDescription = stringResource(if (expansion.detailExpanded)
                                R.string.anime_watch_detail_collapse else R.string.anime_watch_detail_expand),
                            tint = AnimeWatchStyle.Ink3, modifier = Modifier.size(16.dp),
                        )
                    }
                    if (!expansion.detailExpanded) {
                        Text(summary, color = AnimeWatchStyle.Ink2, fontSize = 12.sp, lineHeight = 18.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    } else {
                        Text(summary, color = AnimeWatchStyle.Ink2, fontSize = 12.sp, lineHeight = 18.sp,
                            maxLines = 8, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        }
        // 343：播放器始终固定在同一个 BoxWithConstraints 的第一个子节点调用，宽屏只是改它的尺寸、
        // 信息列位置（右侧/下方）。竖横屏切换只改尺寸，不移动 AnimeVideo 组合位置，ExoPlayer 与全屏 Dialog 保持。
        val playerFraction by animateFloatAsState(
            targetValue = if (wideWatch && watchContentExpanded) ANIME_WIDE_PLAYER_WEIGHT else 1f,
            animationSpec = tween(320), label = "animeWidePlayerFrac",
        )
        val sideCorner by animateDpAsState(
            targetValue = if (wideWatch && watchContentExpanded) 14.dp else 0.dp,
            animationSpec = tween(320), label = "animeWidePlayerCorner",
        )
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val playerWidth = if (wideWatch) maxWidth * playerFraction else maxWidth
            val playerHeight = if (wideWatch) maxHeight else maxWidth * (9f / 16f)
            Box(
                Modifier.size(playerWidth, playerHeight)
                    .clip(RoundedCornerShape(topEnd = sideCorner, bottomEnd = sideCorner))
                    .background(Color.Black),
            ) {
                playerArea(true)
                if (wideWatch) {
                    Column(
                        Modifier.align(Alignment.CenterEnd).padding(end = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        WatchGlassButton(
                            contentDescription = if (watchContentExpanded) "收起详情" else "展开详情",
                            onClick = { watchContentExpanded = !watchContentExpanded },
                        ) {
                            Icon(
                                if (watchContentExpanded) Icons.Filled.ChevronRight else Icons.Filled.ChevronLeft,
                                contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp),
                            )
                        }
                        WatchGlassButton(
                            contentDescription = "全屏",
                            onClick = { fsRequest++ },
                        ) {
                            Icon(Icons.Filled.Fullscreen, contentDescription = null, tint = Color.White,
                                modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
            if (wideWatch) {
                if ((1f - playerFraction) > 0.001f) {
                    Box(Modifier.fillMaxSize().padding(start = playerWidth)) {
                        watchContent(Modifier.fillMaxSize())
                    }
                }
            } else {
                Box(Modifier.fillMaxSize().padding(top = playerHeight)) {
                    watchContent(Modifier.fillMaxSize())
                }
            }
        }

    }

    // 318：换源面板 = 线路（点切）+ 备用源（Kazumi 探测的其它站点，空也说明清楚）+ 手动重新探测。
    // 一个源都没有时按钮依然可点进来重探，不再用禁用的「当前源无备选」挡住入口。
    OverlayBottomSheet(show = expansion.sourcesExpanded,
        title = stringResource(R.string.anime_watch_switch_source),
        onDismissRequest = { expansion = expansion.dismissSources() }) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (lineChips.isNotEmpty()) {
                Text(stringResource(R.string.anime_watch_roads), color = AnimeWatchStyle.Ink2,
                    fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(lineChips, key = { it.sourceId }) { line ->
                        WatchChip(text = line.label, current = line.current,
                            enabled = !state.switchingSite) {
                            vm.switchSource(line.sourceId, line.lineIndex)
                            expansion = expansion.dismissSources()
                        }
                    }
                }
            }
            Text(stringResource(R.string.anime_watch_backup_sources), color = AnimeWatchStyle.Ink2,
                fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            if (state.switchingSite) AnimeSummary(stringResource(R.string.anime_switching_site), announce = true)
            if (sources.isEmpty() && !state.switchingSite && !state.searchingSites) {
                Text(stringResource(R.string.anime_watch_no_backup_source),
                    color = AnimeWatchStyle.Ink3, fontSize = 12.sp)
            }
            if (sources.isEmpty() && state.searchingSites) {
                Text(stringResource(R.string.anime_probing), color = AnimeWatchStyle.Ink3, fontSize = 12.sp)
            }
            sources.forEach { row ->
                AnimeWatchSourceRow(row = row, switching = state.switchingSite,
                    highlighted = row.key == highlightKey, vm = vm,
                    onPicked = { expansion = expansion.dismissSources() })
            }
            PrimaryBlueButton(stringResource(R.string.anime_watch_retry_probe),
                enabled = !state.searchingSites && !state.switchingSite,
                onClick = { vm.refreshSubjectSources() })
        }
    }
}

/** 线路平铺的一枚 chip：当前线路蓝色高亮且禁用点击，其余可点切线路。 */
@Composable
private fun AnimeRoadChip(road: AnimeEpisode, current: Boolean, enabled: Boolean, onPick: () -> Unit) {
    val label = road.roadIndex?.let { stringResource(R.string.anime_episode_road, it) }
        ?: stringResource(R.string.anime_watch_roads)
    WatchChip(text = label, current = current, enabled = enabled, onClick = onPick)
}

/** 换源列表的一行：无封面，只显示源名 + 联通三态，当前源蓝色高亮，失败原因收在副标题小字。 */
@Composable
private fun AnimeWatchSourceRow(
    row: AnimeSourceRow,
    switching: Boolean,
    highlighted: Boolean,
    vm: AnimeViewModel,
    onPicked: () -> Unit,
) {
    val (title, detail) = when (row.status) {
        AnimeSourceStatus.AVAILABLE ->
            row.label.ifBlank { stringResource(R.string.anime_watch_source_available) } to
                (if (row.current) stringResource(R.string.anime_watch_source_current) else stringResource(R.string.anime_watch_source_available))
        AnimeSourceStatus.UNAVAILABLE ->
            row.label to listOfNotNull(
                stringResource(R.string.anime_watch_source_unavailable),
                row.problemCode?.let(::kazumiSearchProblem)?.let { stringResource(it) },
            ).joinToString(" · ")
        AnimeSourceStatus.CHECKING ->
            (row.label.ifBlank { stringResource(R.string.anime_watch_source_checking) }) to stringResource(R.string.anime_watch_source_checking)
    }
    val canSelect = row.status == AnimeSourceStatus.AVAILABLE && !row.current && !switching && row.show != null
    val rowBg = if (highlighted) MiuixTheme.colorScheme.primary.copy(alpha = 0.12f) else Color.Transparent
    val titleColor = if (highlighted) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onBackground
    Row(modifier = Modifier.fillMaxWidth().background(rowBg)
        .then(if (canSelect) Modifier.clickable { onPicked(); row.show?.let { vm.switchSite(it) } } else Modifier)
        .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, color = titleColor, fontWeight = if (highlighted) FontWeight.Bold else FontWeight.Normal,
                style = MiuixTheme.textStyles.headline1, maxLines = 2, overflow = TextOverflow.Ellipsis)
            AnimeSummary(detail)
        }
        if (highlighted) {
            Text(stringResource(R.string.anime_watch_source_current), color = titleColor,
                style = MiuixTheme.textStyles.footnote1)
        }
    }
}

/** 集数横向条 + 最右固定下拉按钮；展开后用网格显示全部集数。 */
@Composable
private fun AnimeEpisodeStrip(
    strip: com.yg.comic.anime.AnimeEpisodeStrip,
    expanded: Boolean,
    onToggle: () -> Unit,
    onPick: (AnimeEpisode) -> Unit,
) {
    if (!expanded) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BoxWithConstraints(modifier = Modifier.weight(1f)) {
                val chipWidth = (maxWidth - 8.dp) / AnimeWatchModel.EPISODE_CHIPS_PER_ROW
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(strip.chips, key = { it.key }) { ep ->
                        AnimeEpisodeChip(ep, current = ep.key == strip.chips.getOrNull(strip.currentIndex)?.key,
                            width = chipWidth, onPick = onPick)
                    }
                }
            }
            WatchGlassButton(
                contentDescription = stringResource(R.string.anime_watch_expand_episodes),
                onClick = onToggle,
            ) {
                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null,
                    tint = AnimeWatchStyle.Ink2, modifier = Modifier.size(18.dp))
            }
        }
    } else {
        WatchPill(stringResource(R.string.anime_watch_collapse_episodes),
            modifier = Modifier.fillMaxWidth()) { onToggle() }
        LazyVerticalGrid(columns = GridCells.Fixed(AnimeWatchModel.EPISODE_GRID_COLUMNS),
            modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            gridItems(strip.chips, key = { it.key }) { ep ->
                AnimeEpisodeChip(ep, current = ep.key == strip.chips.getOrNull(strip.currentIndex)?.key,
                    width = null, onPick = onPick)
            }
        }
    }
}

@Composable
private fun AnimeEpisodeChip(ep: AnimeEpisode, current: Boolean, width: androidx.compose.ui.unit.Dp?, onPick: (AnimeEpisode) -> Unit) {
    // 305 修复：窄 chip 下只放纯数字（01/02/03），长文本会被裁光看不到字。
    // 311：换成等宽数字的自绘 chip，当前集蓝色描边，不再依赖 Miuix Button 的默认内边距。
    WatchChip(
        text = animeEpisodeNumberLabel(ep.number),
        current = current,
        width = width,
        modifier = if (width == null) Modifier.fillMaxWidth() else Modifier,
        onClick = { onPick(ep) },
    )
}

/** 复制诊断到剪贴板（311 把这段逻辑抽出来，普通按钮和播放页胶囊共用） */
private fun copyDiagnostic(context: android.content.Context, label: String, report: String) {
    val clip = ClipData.newPlainText(label, report)
    clip.description.extras = PersistableBundle().apply {
        putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
    }
    context.getSystemService(ClipboardManager::class.java)?.let { clipboard ->
        clipboard.setPrimaryClip(clip)
        Toast.makeText(context, R.string.anime_diagnostic_copied, Toast.LENGTH_SHORT).show()
    }
}

@Composable
internal fun AnimeDiagnosticButton(report: String?) {
    if (report == null) return
    val context = LocalContext.current
    val label = stringResource(R.string.anime_copy_diagnostic)
    AnimeButton(label) { copyDiagnostic(context, label, report) }
}

/** 311：播放页操作行里的“复制诊断”胶囊，跟其它两个胶囊同一套外观。 */
@Composable
private fun WatchDiagnosticPill(report: String) {
    val context = LocalContext.current
    val label = stringResource(R.string.anime_copy_diagnostic)
    WatchPill(label) { copyDiagnostic(context, label, report) }
}

@Composable
internal fun AnimeButton(
    text: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = false,
    onClick: () -> Unit,
) {
    Button(
        enabled = enabled,
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp),
        colors = if (primary) ButtonDefaults.buttonColorsPrimary() else ButtonDefaults.buttonColors(),
    ) { Text(text, maxLines = 2, overflow = TextOverflow.Ellipsis) }
}

@Composable
internal fun AnimeRow(title: String, detail: String, enabled: Boolean = true, onClick: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth(), onClick = if (enabled) onClick else null) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MiuixTheme.textStyles.headline1, maxLines = 2, overflow = TextOverflow.Ellipsis)
            AnimeSummary(detail)
        }
    }
}

@Composable
internal fun AnimeSummary(text: String, announce: Boolean = false) {
    Text(text, modifier = if (announce) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary, style = MiuixTheme.textStyles.footnote1)
}

@Composable
internal fun episodeTitle(episode: AnimeEpisode): String = when {
    episode.roadIndex != null && episode.title != null -> episode.title
    episode.number <= 0 -> episode.title ?: stringResource(R.string.anime_episode_unknown)
    episode.title != null -> stringResource(R.string.anime_episode_title, episode.number, episode.title)
    else -> stringResource(R.string.anime_episode, episode.number)
}

@Composable
internal fun animeResumeDetail(recent: AnimeResume, currentLabel: String? = null): String {
    val time = animeTime(recent.positionMs)
    return when {
        currentLabel != null -> "${recent.showTitle} · $currentLabel · $time"
        recent.episodeNumber > 0 -> stringResource(R.string.anime_continue_detail, recent.showTitle, recent.episodeNumber, time)
        else -> stringResource(R.string.anime_continue_unnumbered, recent.showTitle, time)
    }
}

internal fun animeTime(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1_000
    return if (seconds >= 3_600) String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3_600, seconds / 60 % 60, seconds % 60)
    else String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}

internal fun kazumiSearchProblem(code: String): Int? = when (code) {
    "kazumi_timeout" -> R.string.kazumi_search_timeout_problem
    "kazumi_tls_failed" -> R.string.kazumi_search_secure_problem
    "kazumi_nonpublic_address" -> R.string.kazumi_search_host_problem
    "kazumi_vpn_dns_failed" -> R.string.kazumi_vpn_dns_failed
    "kazumi_redirect", "kazumi_cross_origin_page" -> R.string.kazumi_search_redirect_problem
    "kazumi_search_response", "kazumi_invalid_html", "kazumi_page_too_large", "kazumi_page_too_complex" -> R.string.kazumi_search_response_problem
    "kazumi_http_401", "kazumi_http_403", "kazumi_http_407", "kazumi_access_restricted" -> R.string.kazumi_access_restricted
    "kazumi_http_429" -> R.string.kazumi_rate_limited
    "kazumi_unsupported_rule", "kazumi_unsupported_selector", "kazumi_unsupported_search_mode", "kazumi_unsupported_search_api" -> R.string.kazumi_search_unsupported_problem
    else -> when {
        code.startsWith("kazumi_http_") -> R.string.kazumi_search_http_problem
        code.startsWith("kazumi_") -> R.string.kazumi_search_network_problem
        else -> null
    }
}