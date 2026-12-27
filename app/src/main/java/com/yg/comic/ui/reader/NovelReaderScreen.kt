package com.yg.comic.ui.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.border
import androidx.compose.ui.draw.blur
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.layout.onSizeChanged
import kotlinx.coroutines.CoroutineScope
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yg.comic.data.ActivityKind
import com.yg.comic.data.ActivityWork
import com.yg.comic.data.BookRepository
import com.yg.comic.data.ReadingActivityStore
import com.yg.comic.data.SettingsStore
import com.yg.comic.ui.activity.TrackActivity
import com.yg.comic.engine.ReaderChapterLayout
import com.yg.comic.engine.ReaderCharBox
import com.yg.comic.engine.ReaderLayoutSpec
import com.yg.comic.engine.ChineseVariant as VariantEngine
import com.yg.comic.engine.NovelFontResolver
import com.yg.comic.engine.TxtLive
import com.yg.comic.model.ChineseVariant
import com.yg.comic.model.NovelFont
import com.yg.comic.model.NovelSettings
import com.yg.comic.model.NovelThemes
import com.yg.comic.model.NovelWeight
import com.yg.comic.model.PageAnimation
import com.yg.comic.model.ReplaceRule
import com.yg.comic.reader.page.PageSelectionIndex
import com.yg.comic.reader.page.TextPos
import com.yg.comic.reader.page.buildSelectionIndex
import coil3.compose.AsyncImage
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import com.yg.comic.ui.components.DialogActions
import com.yg.comic.ui.components.LargeTitle
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.IconButton as MiuixIconButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.compose.ui.viewinterop.AndroidView
import android.widget.TextView
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.Gravity
import android.content.Context
import android.content.ClipboardManager
import android.content.ClipData
import android.content.Intent
import android.app.SearchManager
import android.os.Build
import kotlin.math.roundToInt

/**
 * 小说阅读器（从零重写）：独立 ViewModel，进度=章节索引+字符偏移。
 * 进入时以「已恢复进度页」直接创建翻页容器，零程序化滚动；只有用户手势翻页才保存进度。
 */
@OptIn(
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
    androidx.compose.foundation.ExperimentalFoundationApi::class,
)
@Composable
fun NovelReaderScreen(
    repo: BookRepository,
    store: SettingsStore,
    bookId: Long,
    onBack: () -> Unit,
    onOpenBook: (Long) -> Unit = {},
    onOpenTtsSettings: () -> Unit = {},
    vm: NovelReaderViewModel = viewModel { NovelReaderViewModel(repo, store, bookId) },
    sharedTransitionScope: SharedTransitionScope? = null,
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
    externalCoverExpansion: Boolean = false,
) {
    if (externalCoverExpansion) {
        // Miuix owns both the source recording and the destination content reveal.
        NovelReaderContent(repo, store, bookId, onBack, onOpenBook, onOpenTtsSettings, vm)
        return
    }
    // 封面展开 container transform：sharedBounds 的 key 绑在从首帧就在的稳定共享层上，
    // 书架小封面 → 全屏这段由 Compose 的 bounds 插值自动完成。
    // 飞行期发白/发灰的根因：小说端共享层里只有「转圈/透明正文」没有实色内容，
    // 飞行时 overlay 里就透出退场书架和 Scaffold 的浅色底 → 整屏发白；
    // 而之前把阅读主题色画在共享节点上，又变成盖住封面的黑灰/白层。
    // 正解（对齐漫画）：共享层里放一张和书架同 key 的封面图铺满，飞行中 overlay 里就是封面在放大；
    // 正文照常后台组合加载（满足"先加载好"），飞完再淡入盖在封面上。
    val outerNs by vm.settings.collectAsState()
    val outerBg = Color(outerNs.background)
    val outerShared = if (sharedTransitionScope != null && animatedVisibilityScope != null) {
        with(sharedTransitionScope) {
            Modifier.sharedBounds(
                rememberSharedContentState(key = "cover-${bookId}"),
                animatedVisibilityScope = animatedVisibilityScope,
                clipInOverlayDuringTransition = OverlayClip(RoundedCornerShape(14.dp)),
            )
        }
    } else Modifier
    // 封面的本地路径（和书架 coverSharedModifier 同一个 model，命中同一份 Coil 缓存）
    var coverPath by remember(bookId) { mutableStateOf<String?>(null) }
    LaunchedEffect(bookId) {
        coverPath = repo.books.first()
            .firstOrNull { it.id == bookId }?.coverPath
    }
    // 飞完(≈NAV_MS 240ms)再做交叉淡入：封面图淡出、阅读主题底和正文淡入。
    // 根容器固定不透明黑底（和漫画一致、不随设置变，杜绝浅色 Scaffold 透出的白和深灰→白突变），
    // 它在共享节点之外、不进 overlay，不会盖住飞行中的封面。
    val reveal = remember { Animatable(0f) }
    // 选字坐标预热状态：每打开一本新书重置为 false（首屏先出正文，charBoxes 后台补）。
    // 用快照状态而非 remember：NovelReaderContent 内的 warm-up LaunchedEffect 要能翻到 true。
    LaunchedEffect(bookId) { _NovelSelWarmUp.value = false }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(200)
        reveal.animateTo(1f, animationSpec = tween(200))
    }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        // 阅读主题底：共享节点之外，飞完淡入，把设置异步读到的「深灰→白」变化藏进淡入过程。
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = reveal.value }
                .background(outerBg)
        )
        // 共享层：从首帧绑 key 作封面飞行落点，overlay 里只有它。
        // 对齐漫画那套丝滑做法：enter 端只放不透明黑底，不另画一张封面图。
        // 之前这里额外画了和书架同款的封面图，和 exit 端正在 fadeOut 的书架封面重叠，
        // 看着就是「两个封面一起飞、且有一个不淡化」。现在书架封面飞过来淡出、黑底承接，
        // 正文在黑底上渐显，飞行期只剩一个正确的封面放大动画。
        Box(outerShared.fillMaxSize().clip(RoundedCornerShape(14.dp)).background(Color.Black)) {
            // 正文飞行期照常组合加载、alpha=0 不可见，落位后淡入盖在黑底上。
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = reveal.value }) {
                NovelReaderContent(repo, store, bookId, onBack, onOpenBook, onOpenTtsSettings, vm)
            }
        }
    }
}

@OptIn(
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
    androidx.compose.foundation.ExperimentalFoundationApi::class,
)
@Composable
private fun NovelReaderContent(
    repo: BookRepository,
    store: SettingsStore,
    bookId: Long,
    onBack: () -> Unit,
    onOpenBook: (Long) -> Unit,
    onOpenTtsSettings: () -> Unit,
    vm: NovelReaderViewModel,
) {
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    val rawText by vm.rawText.collectAsState()
    val chapters by vm.chapters.collectAsState()
    val loaded by vm.loaded.collectAsState()
    val title by vm.title.collectAsState()
    val ns by vm.settings.collectAsState()
    val settingsLoaded by vm.settingsLoaded.collectAsState()
    val savedProgress by vm.savedProgress.collectAsState()
    val netStatus by vm.netStatus.collectAsState()
    val loadError by vm.loadError.collectAsState()
    val origins by vm.origins.collectAsState()
    val sourceIndex by vm.sourceIndex.collectAsState()
    val switchCandidates by vm.switchCandidates.collectAsState()
    val switchLoading by vm.switchLoading.collectAsState()
    val switchMsg by vm.switchMsg.collectAsState()
    // 换源代数/恢复章：换源成功后 epoch 递增，用来强制重置分页状态并定位到恢复章
    val switchEpoch by vm.switchEpoch.collectAsState()
    // 真正的换源计数（普通重开不递增）：章内进度恢复只认它，避免把"每次重开"当成换源而丢掉页码
    val sourceSwitch by vm.sourceSwitch.collectAsState()
    val resumeIndex by vm.resumeIndex.collectAsState()
    val chapterReversed by vm.chapterReversed.collectAsState()
    val smartTocSort by vm.smartTocSort.collectAsState()
    val tocDisplayOrder by vm.tocDisplayOrder.collectAsState()
    // 每章是否「卷标题」（平行于 chapters 的下标）：卷只当分组标题，不是可读章、不占落点。
    val chapterVolumes by vm.chapterVolumes.collectAsState()
    // 每章所属卷名（从标题解析）：目录按卷分组折叠，默认只展开当前卷
    val chapterVolumeNames by vm.chapterVolumeNames.collectAsState()
    // 章节显示用：原始章号 → 用户看到的「第几章」（卷不算号），以及可读章总数。
    // 章号优先取标题里作者写的「第N章」（认中文数字），认不出才退回顺序计数：
    // 源站目录常有空号/重号，《仙逆》第七十三章排在第 62 条、按条数会显示成"第62章"，看着就像位置错了。
    val chapterNoInfo = remember(chapters, chapterVolumes) {
        var n = 0
        val numbers = ArrayList<Int>(chapters.size)
        for (i in chapters.indices) {
            if (chapterVolumes.getOrNull(i) == true) {
                numbers.add(0)
            } else {
                n += 1
                val parsed = com.yg.comic.source.SourceRepository.tocChapterNumber(chapters[i].title)
                numbers.add(if (parsed != null && parsed > 0) parsed else n)
            }
        }
        numbers to n
    }
    // 翻章方向：反序展示时用户往下读=原始章号递减，正序时=递增。
    // currentChapterIndex 内部始终是原始章号（saveProgress/page.chapterIndex 语义不变），这里只改导航方向。
    val chapterStep = if (chapterReversed) -1 else 1
    // 书签（字锚点）：Flow 来自 Repository，按 bookId 过滤
    val bookmarks by repo.bookmarks(bookId).collectAsState(emptyList())
    // 朗读逐字高亮：TTS 播放状态与当前朗读到的字符区间
    val aloudPos by vm.aloudPos.collectAsState()
    val aloudPlaying by vm.aloudPlaying.collectAsState()
    val aloudPaused by vm.aloudPaused.collectAsState()
    // Android 13+ 通知要用户授权，没授权通知栏/锁屏的朗读控制就看不到；点朗读时顺手申请一次
    val notifPermLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { /* 拒绝也不影响朗读，只是没有通知栏控制 */ }

    var chromeVisible by remember { mutableStateOf(false) }
    var showAloudSheet by remember { mutableStateOf(false) }
    var aloudTimerMinutes by remember { mutableIntStateOf(0) }
    val ttsRateNow by store.ttsRate.collectAsState(initial = 1.0f)

    // 定时关闭：到点直接暂停（保留进度，能随时继续）
    LaunchedEffect(aloudTimerMinutes, aloudPlaying) {
        val minutes = aloudTimerMinutes
        if (minutes > 0 && aloudPlaying && !aloudPaused) {
            kotlinx.coroutines.delay(minutes * 60_000L)
            if (aloudTimerMinutes == minutes) {
                vm.pauseAloud()
                aloudTimerMinutes = 0
            }
        }
    }
    var showSettings by remember { mutableStateOf(false) }
    var showChapters by remember { mutableStateOf(false) }
    var showSources by remember { mutableStateOf(false) }
    var showSwitchSheet by remember { mutableStateOf(false) }
    var showBookmarks by remember { mutableStateOf(false) }
    // 书签跳转：目标章的字符偏移，分页派生后定位到含该偏移的页
    var pendingBookmarkOffset by remember { mutableStateOf<Int?>(null) }
    // “加为替换”编辑弹窗：预填选中文字为匹配内容，用户可改匹配/替换为
    var showReplaceEditor by remember { mutableStateOf(false) }
    var replacePattern by remember { mutableStateOf("") }
    var replaceReplacement by remember { mutableStateOf("") }
    // 书内搜索：query 高亮当前页命中；命中列表支持上/下一个并跳页
    var showBookSearch by remember { mutableStateOf(false) }
    var bookSearchQuery by remember { mutableStateOf("") }
    // 用于驱动高亮的 query（渲染端按当前简繁转换，未提交时也可实时高亮）
    var activeSearchQuery by remember { mutableStateOf("") }
    // 命中：章内字符绝对偏移列表 + 当前下标；跳转用 pendingSearchOffset
    var searchHits by remember { mutableStateOf<List<Int>>(emptyList()) }
    var currentHitIdx by remember { mutableIntStateOf(0) }
    var pendingSearchOffset by remember { mutableStateOf<Int?>(null) }

    val paged = ns.animation != PageAnimation.SCROLL

    val textColor = Color(ns.textColor)
    val fontWeight = when (ns.fontWeight) {
        NovelWeight.MEDIUM -> FontWeight.Normal
        NovelWeight.BOLD -> FontWeight.Bold
        NovelWeight.LIGHT -> FontWeight.Light
    }
    val fontFamily = NovelFontResolver.resolve(ns.font)

    // 沉浸式全屏：进入阅读器隐藏状态栏和导航条，只剩文字；退出恢复。
    // 点出控制栏(chromeVisible)时临时显示系统栏，便于用户看到时间/信号并正常操作。
    val context = LocalContext.current
    val view = LocalView.current
    val activity = remember {
        var ctx: android.content.Context = context
        while (ctx is android.content.ContextWrapper && ctx !is android.app.Activity) ctx = ctx.baseContext
        ctx as? android.app.Activity
    }
    val insetsController = remember(activity, view) {
        activity?.let { WindowCompat.getInsetsController(it.window, view) }
    }
    DisposableEffect(chromeVisible) {
        val c = insetsController
        if (chromeVisible) {
            c?.show(WindowInsetsCompat.Type.systemBars())
        } else {
            c?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c?.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose { }
    }
    // 退出阅读器时务必恢复系统栏
    DisposableEffect(Unit) {
        onDispose { insetsController?.show(WindowInsetsCompat.Type.systemBars()) }
    }

    // 高度预算：顶部避让摄像头挖孔(displayCutout)；底部预留「版底信息栏」+ 屏幕最底手势安全区，
    // 让正文最后一行与信息栏都抬离屏幕最底那条手势提示，不被压住。
    // 版底信息栏高度：11sp 文字实测约 15px，16dp 垂直居中即够、贴底不虚占。
    // 原 30dp→24dp→16dp：每降一档都把被白白从正文高度里扣掉的水分挤回正文，页底可多排近一行。
    val footerHeightDp = 16f
    // 屏幕最底安全区：沉浸隐藏导航栏后 systemBars 底为 0，用固定值兜底手势条区域。
    val bottomSafePx = maxOf(WindowInsets.navigationBars.getBottom(density).toFloat(), with(density) { 20.dp.toPx() })
    // 音乐迷你条：播放时出现（正文下方、信息条上方），停止/无曲时隐藏。有它时正文要再上缩一条高度。
    val readerContext = androidx.compose.ui.platform.LocalContext.current
    val musicController = remember { com.yg.comic.music.MusicController.get(readerContext) }
    val musicState by musicController.state.collectAsStateWithLifecycle()
    val musicBarVisible = musicState.hasTrack
    val musicBarHeightDp = if (musicBarVisible) 48f else 0f
    val cutoutTopPx = WindowInsets.displayCutout.getTop(density)
    // 正文可视高度：必须与「渲染容器真实高度」严格一致，否则分页会把边界行算进本页，
    // 而渲染时该行落到容器外被裁成半行残影（翻页后它又是下一页完整首行 → 视觉上「重复」）。
    // 因此不再手算 screenHeight-cutout-footer-bottomSafe，而是由渲染处 BoxWithConstraints 实测回填。
    // 首帧用保守估值先分页，实测到达后（remember key 含 measuredHeight）自动重分页。
    var measuredContentHeightPx by remember { mutableFloatStateOf(0f) }
    val estimatedHeightPx = (with(density) { configuration.screenHeightDp.dp.toPx() }
        - cutoutTopPx
        - with(density) { footerHeightDp.dp.toPx() }
        - with(density) { musicBarHeightDp.dp.toPx() }
        - bottomSafePx
        - with(density) { ns.verticalMargin.dp.toPx() })  // 与 padding(bottom=footerHeightDp+musicBar+bottomSafe) 一致
        .coerceAtLeast(240f)
    val usableHeightPx = if (measuredContentHeightPx > 0f) measuredContentHeightPx else estimatedHeightPx
    // 正文排版宽度：先把「屏宽 - 两倍边距」按整数个字符宽向下取整。
    // 关键：Compose 的 TextAlign.Justify 对中文（词间无空格）不做字间距拉伸，若版心宽度不是
    // 字符宽的整数倍，每行末尾会残留「不足一个字的余量」→ 视觉上右侧永远比左侧多一块空白
    // （用户报的「左右留的距离不一致 / 整页偏左上」）。取整到整字宽后，每行恰好排满版心右缘，
    // 再把版心在屏幕内水平居中（PageText 内 leftPad=(容器-版心)/2），左右留白严格相等。
    val rCharW = with(density) { (ns.fontSize.sp.toPx() + ns.letterSpacing.sp.toPx()) }.coerceAtLeast(1f)
    val fontSizePx = with(density) { ns.fontSize.sp.toPx() }
    val usableWidthPx = run {
        val raw = with(density) { (configuration.screenWidthDp.dp - ns.sideMargin.dp * 2).toPx() }.coerceAtLeast(160f)
        val cols = (raw / rCharW).toInt().coerceAtLeast(1)
        (cols * rCharW).coerceAtLeast(160f)
    }
    val paraSpacingPx = with(density) { ns.paragraphSpacing.dp.toPx() }
    val layout = NovelLayout(usableWidthPx, usableHeightPx, fontSizePx, ns.lineHeightMul, paraSpacingPx, ns.indentFirstLine)
    val pageCapacity = run {
        val font = fontSizePx.coerceAtLeast(8f)
        val lineH = (font * ns.lineHeightMul.coerceIn(1.0f, 4.5f)).coerceAtLeast(8f)
        ((usableWidthPx / font).coerceAtLeast(10f) * (usableHeightPx / lineH).coerceAtLeast(6f)).toInt().coerceIn(12, 6000)
    }

    // 用 Compose 真实文本测量分页：屏幕放几个字就是几个字，与渲染逐字一致，永不溢出/串行。
    val textMeasurer = rememberTextMeasurer()
    val measureStyle = remember(ns.font, ns.fontWeight, ns.fontSize, ns.lineHeightMul, ns.letterSpacing) {
        TextStyle(
            fontFamily = fontFamily,
            fontWeight = fontWeight,
            fontSize = ns.fontSize.sp,
            lineHeight = (ns.fontSize * ns.lineHeightMul).sp,
            // 关键：固定 lineHeight 时 Compose 默认把额外行高按 font metrics 分布到行间，
            // 导致 measure 的 getLineTop 行距 != 实际 Text 渲染行距（大字号下越往下偏差越大 → 行重叠/标题叠字）。
            // 用 Trim.None + Center 强制每行行高恰为 lineHeight，measure 与 render 严格一致。
            lineHeightStyle = androidx.compose.ui.text.style.LineHeightStyle(
                alignment = androidx.compose.ui.text.style.LineHeightStyle.Alignment.Center,
                trim = androidx.compose.ui.text.style.LineHeightStyle.Trim.None,
            ),
            letterSpacing = ns.letterSpacing.sp,
            textAlign = TextAlign.Justify,
        )
    }
    val pageHeightBudget = usableHeightPx.toInt()

    // 移植自 novel-sound 的整段排版引擎：整段排版成行、分页只按行切片、渲染整段裁剪窗口。
    val gapPx = paraSpacingPx.toInt().coerceAtLeast(0)
    val traditional = ns.variant == ChineseVariant.TRADITIONAL
    val layoutSpec = remember(usableWidthPx, usableHeightPx, paraSpacingPx, ns.indentFirstLine, ns.fontSize, ns.lineHeightMul) {
        // 尾部行高补偿：Trim.None + Center 下每段底部含约半行 leading，从段间空隙里减掉，
        // 使段距=0 时两段几乎贴死（用户要求"0 两段紧贴"）。
        val trailingLeadPx = with(density) { (ns.fontSize * (ns.lineHeightMul - 1f) / 2f).dp.toPx() }
        ReaderLayoutSpec(
            width = usableWidthPx,
            pageHeight = usableHeightPx,
            paragraphSpacing = paraSpacingPx,
            firstLineIndent = ns.indentFirstLine,
            justifyText = true,
            trailingLead = trailingLeadPx,
        )
    }
    // measure/render 同源：测量回调用真实 TextMeasurer，样式与文本变换跟渲染端 PageText 完全一致，
    // 这样 TextLayoutResult 的每行边界 == 渲染 Text 的每行边界。
    val measureBlock: (String, Boolean, Boolean) -> TextLayoutResult =
        remember(textMeasurer, measureStyle, usableWidthPx, traditional) {
            { raw, isTitle, indent ->
                val shown = novelDisplay(raw, indent, traditional)
                // 关键：与 novel-sound `painter.layout(minWidth: width, maxWidth: width)` 一致——固定宽度约束
                // （minWidth == maxWidth）。只给 maxWidth 时，TextAlign.Justify 对「没排满的行」不会拉满整宽，
                // 而按实际字数缩窄，段落中间行/首行缩进行就会显示成左右缩进、看似居中的窄行（本 bug 根因）。
                val w = usableWidthPx.toInt().coerceAtLeast(1)
                textMeasurer.measure(
                    AnnotatedString(shown),
                    style = novelStyle(measureStyle, isTitle),
                    constraints = Constraints(minWidth = w, maxWidth = w),
                )
            }
        }
    // 只分页「当前章」，避免整书(几十万字)逐段测量卡死。进度用「章节索引 + 章内字符偏移」。
    val chapterCount = chapters.size
    // switchEpoch 作为 key：换源成功后 VM 递增 epoch，这里强制重新定位到 resumeIndex（恢复章）。
    // 不加 epoch 的话，新源章节数与旧源相同时 key 不变、状态不重置，看起来"换源没生效"。
    // savedProgress 加入 key：VM init 里进度(_savedProgress)与目录(_chapters)异步分批到达，
    // 进度晚于目录一帧到达时，旧 key 不含进度 → currentChapterIndex 初值永久停在 0（每次进书回章首）。
    // savedProgress 会话内只在 init 赋值一次，用户翻章 currentChapterIndex+=1 是 var 直接改、不受 remember 重置影响。
    var currentChapterIndex by remember(chapterCount, settingsLoaded, switchEpoch, savedProgress) {
        mutableIntStateOf(
            // 落点校正：进度/恢复章落在卷标题上时挪到最近的可读章，避免开出空章。
            if (switchEpoch > 0) vm.snapReadable(resumeIndex.coerceIn(0, (chapterCount - 1).coerceAtLeast(0)), chapterStep)
            else vm.snapReadable(savedProgress?.pageIndex?.coerceIn(0, (chapterCount - 1).coerceAtLeast(0)) ?: 0, chapterStep)
        )
    }
    LaunchedEffect(vm, currentChapterIndex) {
        vm.onAloudChapterChanged(currentChapterIndex)
    }
    // 331：后台预抓不再逐章重建 rawText，用户真正切到未展开的章时按需补正文（最多重排这一次）。
    LaunchedEffect(vm, currentChapterIndex) {
        vm.onChapterShown(currentChapterIndex)
    }
    // 当前章分页（仅这一章，秒出）。
    // ★性能关键：key 收敛到「当前章原文」而不是整本 rawText/chapters。
    // 否则每预抓完一批（rebuildNetRaw 改 _chapters）都会让当前章整章重排，翻章/预加载时白卡。
    // 现在只有「当前这一章文本」变（首次加载到正文、切到本章）才重排，其余章节写入一概不触发。
    val currentChapterRaw: String = if (settingsLoaded && rawText.isNotBlank() && chapters.isNotEmpty() &&
        currentChapterIndex in chapters.indices
    ) TxtLive.chapterText(rawText, chapters[currentChapterIndex]) else ""
    // 小说阅读时长：按作品记录，仅当前页前台且正文已就绪时计时；退出 / 进后台自动结算。
    val timedBook by produceState<com.yg.comic.model.Book?>(initialValue = null, bookId) {
        value = runCatching { repo.books.first().firstOrNull { it.id == bookId } }.getOrNull()
    }
    val activityAppContext = LocalContext.current.applicationContext
    val activityStore = remember { ReadingActivityStore.get(activityAppContext) }
    val tempRead = if (bookId <= 0L) com.yg.comic.ui.detail.SharedTempRead.current else null
    val novelWork = when {
        bookId > 0L -> ActivityWork(
            workKey = "book:$bookId",
            kind = ActivityKind.NOVEL,
            title = title.ifBlank { timedBook?.title ?: "小说" },
            subtitle = timedBook?.sourceLabel?.takeIf { it.isNotBlank() } ?: "",
            cover = timedBook?.coverPath,
            progressText = chapters.getOrNull(currentChapterIndex)?.title?.takeIf { it.isNotBlank() } ?: "",
            route = "reader:$bookId",
        )
        tempRead != null -> ActivityWork(
            workKey = "temp-novel:${tempRead.sourceId}:${tempRead.bookUrl}",
            kind = ActivityKind.NOVEL,
            title = title.ifBlank { tempRead.title.ifBlank { "小说" } },
            subtitle = tempRead.sourceName,
            cover = tempRead.coverUrl.takeIf { it.isNotBlank() },
            progressText = chapters.getOrNull(currentChapterIndex)?.title?.takeIf { it.isNotBlank() } ?: "",
            route = "reader:-1",
        )
        else -> null
    }
    TrackActivity(
        store = activityStore,
        work = novelWork,
        active = loaded && currentChapterRaw.isNotBlank(),
    )
    // 选字预热开关作为 key：首屏先出正文（charBoxes 空），预热完成后置 true → 本 remember 重算，
    // 走 warmed 路径正常建 charBoxes（或直接命中缓存），页面用精确坐标重建一次。
    val selWarmedForPages by _NovelSelWarmUp
    val pages: List<NovelPage> = remember(currentChapterRaw, currentChapterIndex, layoutSpec, measureBlock, selWarmedForPages) {
        if (currentChapterRaw.isBlank() || chapters.isEmpty()) emptyList()
        else {
            // 页级 LRU 缓存：同一章 + 同一排版（宽高/字号/行距/字距/段距/缩进）算过一次就直接复用。
            // 典型命中场景：翻回刚看过的章、切到设置改完又切回来、预加载导致当前章文本重来但排版没变。
            // 排版结果（List<NovelPage>）是纯数据，可安全常驻内存。
            val layoutKey = "${layoutSpec.width}|${layoutSpec.pageHeight}|${layoutSpec.paragraphSpacing}|" +
                "${layoutSpec.firstLineIndent}|${layoutSpec.trailingLead}|${traditional}"
            val cacheKey = "$currentChapterIndex|$layoutKey|${currentChapterRaw.hashCode()}"
            NovelPageCache.get(cacheKey)?.let { return@remember it }
            val ch = chapters.getOrNull(currentChapterIndex)
            // 首屏冷启动：先不建 charBoxes（正文先出来，避免逐字 getBoundingBox 卡打开动画）。
            // 预热已完成（_NovelSelWarmUp=true）时正常构建；warm-up 会补建并触发本 remember 重算。
            val warm = _NovelSelWarmUp.value
            ReaderChapterLayout.charBoxesEnabled = warm
            val computed = paginateChapterLaidOut(
                currentChapterRaw, currentChapterIndex, ch?.title ?: "",
                layoutSpec, measureBlock,
                { raw, ind -> novelDisplay(raw, ind, traditional) },
            )
            if (warm) NovelPageCache.put(cacheKey, computed)
            computed
        }
    }

    if (!loaded || pages.isEmpty()) {
        // 加载/失败阶段不再整屏锁死：保留顶部返回/换源/重试入口，失败时直接展示原因与操作按钮，
        // 避免源站超时或目录拉取失败后永久停在骨架屏、连阅读器 UI 都呼不出来。
        val loadFailure = novelReaderLoadErrorText(loadError, netStatus, loaded, pages.isNotEmpty())
        LaunchedEffect(Unit) { chromeVisible = true } // 让系统栏和顶部控制栏可见
        val loadingChromeTint = remember(ns.background) {
            readerChromeTintFor(Color(ns.background))
        }
        fun openSourceSwitch() {
            if (origins.size > 1) {
                showSources = true
            } else {
                vm.searchSwitchSources()
                showSwitchSheet = true
            }
        }
        Box(Modifier.fillMaxSize().background(Color(ns.background))) {
            // 骨架屏：正文/分页还没就绪时，先用几行与正文同排版的灰色占位条顶着，
            // 视觉上"立刻有内容"，不再是一颗黑底转圈空等（用户反馈的"黑圈加载界面"）。
            // 此时系统栏与顶部控制栏可见，骨架整体下移避让状态栏和控制栏。
            Box(
                Modifier.fillMaxSize()
                    .windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout))
                    .padding(top = 64.dp),
            ) {
                ReaderSkeleton(
                    textColor = textColor,
                    sideMarginDp = ns.sideMargin,
                    topMarginDp = ns.verticalMargin,
                    fontSize = ns.fontSize,
                    lineHeightMul = ns.lineHeightMul,
                )
            }
            if (loadFailure.isBlank()) {
                Text(
                    netStatus.ifBlank { "正在加载…" },
                    color = textColor.copy(alpha = 0.7f), fontSize = 12.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.BottomCenter)
                        .windowInsetsPadding(WindowInsets.navigationBars)
                        .padding(start = 24.dp, end = 24.dp, bottom = 32.dp),
                )
            } else {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.25f)))
                Column(
                    modifier = Modifier.align(Alignment.Center)
                        .padding(horizontal = 24.dp)
                        .fillMaxWidth()
                        .widthIn(max = 420.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(MiuixTheme.colorScheme.surfaceVariant)
                        .padding(horizontal = 20.dp, vertical = 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        "加载失败",
                        color = MiuixTheme.colorScheme.onSurface,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        loadFailure,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        fontSize = 14.sp,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(16.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(text = "返回", onClick = onBack, modifier = Modifier.weight(1f))
                        TextButton(text = "换源", onClick = { openSourceSwitch() }, modifier = Modifier.weight(1f))
                        TextButton(text = "重试", onClick = { vm.retryLoad() }, modifier = Modifier.weight(1f))
                    }
                }
            }

            // 顶部控制栏常驻：骨架阶段也能返回/换源；失败时额外提供重试。
            Box(
                Modifier.fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                ReaderTopChrome(
                    tint = loadingChromeTint,
                    title = title.ifBlank { "小说" },
                    onBack = onBack,
                    actions = {
                        if (loadFailure.isNotBlank()) {
                            MiuixIconButton(onClick = { vm.retryLoad() }, modifier = Modifier.size(44.dp)) {
                                Icon(Icons.Filled.Refresh, contentDescription = "重试", tint = loadingChromeTint.content)
                            }
                        }
                        MiuixIconButton(onClick = { openSourceSwitch() }, modifier = Modifier.size(44.dp)) {
                            Icon(Icons.Filled.SwapHoriz, contentDescription = "换源", tint = loadingChromeTint.content)
                        }
                    },
                )
            }

            SourceListSheet(
                show = showSources, origins = origins, current = sourceIndex,
                onSelect = { idx -> showSources = false; vm.switchSource(idx) },
                onDismiss = { showSources = false },
            )
            SwitchSourceSheet(
                show = showSwitchSheet, loading = switchLoading, msg = switchMsg,
                candidates = switchCandidates,
                onSelect = { c -> showSwitchSheet = false; vm.applySwitchCandidate(c) },
                onRefresh = { vm.searchSwitchSources() },
                onDismiss = { showSwitchSheet = false },
            )
        }
        return
    }

    // 换源后的预定位结果（不落库）与保存挂起状态
    val switchRestore by vm.switchRestore.collectAsState()
    val switchSaveHold by vm.switchSaveHold.collectAsState()
    // 定位到哪个字符位置：普通重开读 DB 进度；换源后读 VM 的预定位（旧偏移换算到新源这一章）
    val restoreOffset: Int? = remember(sourceSwitch, savedProgress?.pageIndex, savedProgress?.chapterOffset, switchRestore, currentChapterIndex) {
        if (sourceSwitch > 0) {
            switchRestore?.takeIf { it.toChapter == currentChapterIndex && !it.uncertain && it.toOffset > 0 }?.toOffset
        } else {
            savedProgress?.takeIf { it.pageIndex == currentChapterIndex }?.chapterOffset?.takeIf { it > 0 }
        }
    }

    // 初始页：按「章内首字符偏移」反查所在页（对齐 legado durChapterPos，
    // 字号/行距/换屏改变页数后仍定位到同一处文本），没有目标偏移则第0页。
    val initialPage = remember(currentChapterIndex, pages, restoreOffset) {
        var p = 0
        val off = restoreOffset
        if (off != null && off > 0) {
            for (i in pages.indices) {
                if (pages[i].startOffset <= off) p = i else break
            }
            // 边界兜底：保存的偏移比第一页起始偏移还小（正文前置标题/空行被重排、或偏移落在章首之前）时，
            // 上面的循环会一页都没匹配上、直接回第 0 页，看起来就是"回到章首"。
            // 这种情况改为取"最接近的一页"，也就是第一个 startOffset >= 目标偏移的页。
            if (p == 0 && pages.isNotEmpty() && pages[0].startOffset > off) {
                p = pages.indexOfFirst { it.startOffset >= off }.coerceAtLeast(0)
            }
            android.util.Log.i(
                "YGProgress",
                "initPage ch=$currentChapterIndex off=$off pages=${pages.size} " +
                    "first=${pages.firstOrNull()?.startOffset} last=${pages.lastOrNull()?.startOffset} -> $p",
            )
        }
        p
    }
    // 滚动模式的段落块（标题段 + 正文段）。每段带「章内字符起始偏移」，用于与翻页模式共用
    // 同一份进度语义（存章内字符偏移），恢复时精确落段，不再靠页号↔段号比例换算（会取整漂移到章首）。
    val scrollBlocks = remember(rawText, chapters, currentChapterIndex) {
        if (settingsLoaded && rawText.isNotBlank() && chapters.isNotEmpty()) {
            val ch = chapters[currentChapterIndex.coerceIn(0, chapters.size - 1)]
            val fullChText = TxtLive.chapterText(rawText, ch).replace("\r\n", "\n").replace("\r", "\n")
            val chText = TxtLive.stripLeadingChapterTitle(fullChText, ch.title)
            // 正文段在整章原文里的偏移基准：剥掉标题行后，后续正文起点要加回标题行长度。
            val bodyOffset = fullChText.length - chText.length
            val paras = TxtLive.toParagraphs(chText, autoPara = true)
            // 逐段累计字符偏移：正文段从正文原文里顺序找位置。标题段偏移记 0。
            val out = ArrayList<Pair<String, Boolean>>()
            val starts = ArrayList<Int>()
            if (ch.title.isNotBlank()) { out.add(ch.title to true); starts.add(0) }
            var cursor = 0
            paras.forEach { para ->
                val idx = chText.indexOf(para, cursor)
                val localStart = if (idx >= 0) idx else cursor
                out.add(para to false); starts.add(bodyOffset + localStart)
                cursor = localStart + para.length
            }
            out to starts
        } else emptyList<Pair<String, Boolean>>() to emptyList<Int>()
    }
    val scrollCount = scrollBlocks.first.size
    val scrollBlockStarts = scrollBlocks.second
    // 页号 ↔ 段落索引 的粗换算（仅用于朗读等非精确场景/兜底；进度恢复与保存走字符偏移，不经此换算）。
    fun pageToPara(page: Int): Int {
        if (scrollCount <= 0) return 0
        val n = pages.size.coerceAtLeast(1)
        return if (n <= 1) 0 else ((page.toFloat() / (n - 1)) * (scrollCount - 1)).toInt().coerceIn(0, scrollCount - 1)
    }
    fun paraToPage(para: Int): Int {
        val n = pages.size.coerceAtLeast(1)
        if (scrollCount <= 1 || n <= 1) return 0
        return ((para.toFloat() / (scrollCount - 1)) * (n - 1)).toInt().coerceIn(0, n - 1)
    }
    // 字符偏移 → 滚动段落索引（最后一个 start <= off 的段），供滚动模式精确复原。
    fun offsetToPara(off: Int): Int {
        if (scrollBlockStarts.isEmpty()) return 0
        var idx = 0
        for (i in scrollBlockStarts.indices) {
            if (scrollBlockStarts[i] <= off) idx = i else break
        }
        return idx
    }
    // 无缝跨章：pager 里在「当前章所有页」之后拼上「下一章第 0 页」作为额外一页。
    // 用户滑过最后一页即直接看到下一章正文（无提示界面），再触发切章重置到新章第 0 页——视觉连续。
    // 翻章方向（chapterStep）在上方随反序状态定义；下一章走「最近的可读章」，卷标题不占落点。
    val nextChapterFirstPage: NovelPage? = remember(pages, currentChapterIndex, chapterStep, chapterCount, chapterVolumes, layoutSpec, measureBlock) {
        val nextIdx = vm.nextReadableChapter(currentChapterIndex, chapterStep)
        if (nextIdx >= 0 && nextIdx in chapters.indices) {
            val nch = chapters[nextIdx]
            // 复用页级缓存：下一章整章排过一次就不再重排（只取首屏，命中缓存则零成本）。
            val nextRaw = TxtLive.chapterText(rawText, nch)
            val layoutKey = "${layoutSpec.width}|${layoutSpec.pageHeight}|${layoutSpec.paragraphSpacing}|" +
                "${layoutSpec.firstLineIndent}|${layoutSpec.trailingLead}|${traditional}"
            val cacheKey = "$nextIdx|$layoutKey|${nextRaw.hashCode()}"
            val full = NovelPageCache.get(cacheKey) ?: paginateChapterLaidOut(
                nextRaw, nextIdx, nch.title,
                layoutSpec, measureBlock,
                { raw, ind -> novelDisplay(raw, ind, traditional) },
            ).also { NovelPageCache.put(cacheKey, it) }
            full.firstOrNull()
        } else null
    }
    // 渲染序列：当前章所有页 + （可选）下一章首屏
    val displayPages: List<NovelPage> = remember(pages, nextChapterFirstPage) {
        if (nextChapterFirstPage != null) pages + nextChapterFirstPage else pages
    }
    // switchEpoch 作为 key：换源后即使页数和旧源相同也重建 pager/list 状态，避免停在旧页看起来"没换源"。
    val pagerState: PagerState = remember(displayPages.size, switchEpoch) { PagerState(currentPage = initialPage.coerceIn(0, (displayPages.size - 1).coerceAtLeast(0))) { displayPages.size } }
    // 滚动模式初始段：用字符偏移(restoreOffset)精确落段，而不是页号↔段号比例换算（会取整漂回章首）。
    val initialPara = remember(restoreOffset, scrollBlockStarts) {
        val off = restoreOffset
        if (off != null && off > 0) offsetToPara(off) else 0
    }
    val listState: LazyListState = remember(scrollCount, switchEpoch) { LazyListState(firstVisibleItemIndex = initialPara) }

    // 章内进度一次性恢复：pagerState/listState 的 remember key 不含初始位置，
    // 进度异步晚到使初始页/段变化时容器已建、停在第0。这里在「进度 + 目录 + 分页/段落」都就绪后主动定位一次；
    // progressRestored 守门，避免用户后续翻页被反复拉回。
    val restoreKey = listOf(restoreOffset, switchRestore?.token, switchRestore?.toChapter, pages.size, scrollCount)
    var progressRestored by remember(vm, switchRestore?.token) { mutableStateOf(false) }
    LaunchedEffect(restoreKey, pages, displayPages.size, scrollBlockStarts) {
        if (progressRestored) return@LaunchedEffect
        if (pages.isEmpty()) return@LaunchedEffect
        if (restoreOffset == null) { progressRestored = true; return@LaunchedEffect }
        val targetPage = initialPage
        val targetPara = initialPara
        android.util.Log.i("YGProgress", "restore ch=$currentChapterIndex page=$targetPage para=$targetPara off=$restoreOffset cur=${pagerState.currentPage} scrollCur=${listState.firstVisibleItemIndex}")
        if (targetPage > 0 && pagerState.currentPage != targetPage) pagerState.scrollToPage(targetPage)
        if (targetPara > 0 && listState.firstVisibleItemIndex != targetPara) listState.scrollToItem(targetPara)
        progressRestored = true
    }

    val currentPager = pagerState.currentPage.coerceIn(0, (displayPages.size - 1).coerceAtLeast(0))

    // ===== 选字坐标懒预热 =====
    // 打开阅读页首屏的卡顿主因：HorizontalPager 组合当前首屏页时，PageText 会为每个字符
    // 建 ReaderCharBox（getBoundingBox 逐字，开销大），而且是主线程。做法：
    //  ① 首帧正文先出来（_NovelSelWarmUp=false，charBoxes 留空，PageText 只画 Text，快）
    //  ② 滚动一帧后启动 driver：若当前章无缓存，则延迟 260ms（让打开动画+首帧渲染走完），
    //     逐字建 charBoxes 填进 NovelSelBoxCache（每字后 checkForCancellation 让出主线程，不冻），
    //     完成后置 _NovelSelWarmUp=true，PageText 带 warmed key 重建一次（读缓存，瞬时）。
    //  ③ 翻章的后续页不走此路径：进新章首帧时该章缓存已 warm，普通分支直接命中缓存。
    // 简繁/首行缩进/字号任何影响字宽的组合都在 key 里，命中保证坐标精确。
    val fontSizePxWarm = fontSizePx
    val indentWarm = ns.indentFirstLine
    LaunchedEffect(paged, currentChapterIndex, currentChapterRaw, usableWidthPx, fontSizePxWarm, indentWarm, traditional) {
        if (!paged) return@LaunchedEffect
        if (pages.isEmpty()) return@LaunchedEffect
        // 让打开动画 + 首屏正文渲染先走完，再开始补建坐标，避免把卡顿挪到首帧。
        kotlinx.coroutines.delay(260)
        for (page in pages) {
            val rp = page.readerPage ?: continue
            for (frag in rp.fragments) {
                val block = frag.block
                val key = NovelSelBoxCache.key(
                    chapterIndex = page.chapterIndex,
                    blockStart = block.start,
                    blockText = block.text,
                    indent = block.indent,
                    isTitle = block.isTitle,
                    widthPx = usableWidthPx,
                    fontSizePx = fontSizePxWarm,
                    traditional = traditional,
                )
                if (NovelSelBoxCache.has(key)) continue
                // 用与 measureBlock 完全同源的 measure 回调 + buildCharBoxes 精确复算坐标（缓存已 warm）。
                val boxes = ReaderChapterLayout.buildCharBoxes(
                    block, layoutSpec, measureBlock,
                    { raw, ind -> novelDisplay(raw, ind, traditional) },
                )
                NovelSelBoxCache.put(key, boxes)
                kotlinx.coroutines.yield()
            }
        }
        _NovelSelWarmUp.value = true
    }

    // ===== 朗读（系统 TTS）=====
    // 从整章所有页里取朗读片段（每段=一个段落 block，文本和渲染同源，高亮才对得上）
    //
    // 按「页 + 页内片段」切段，而不是一整段一个任务：
    // 长段落横跨两页时，原来整段只算一个朗读任务，念到页底也不会翻页（一直念完才动），
    // 拆成每页一段后，正好念完这一页就进下一段，跟着翻页。
    fun chapterAloudSegments(): List<NovelReaderViewModel.AloudSegment> {
        val segs = ArrayList<NovelReaderViewModel.AloudSegment>()
        val seen = HashSet<String>()
        for (p in pages) {
            val rp = p.readerPage ?: continue
            for (frag in rp.fragments) {
                val block = frag.block
                val raw = frag.text
                // 片段开头可能是缩进的全角空格，去掉它并把偏移补回去，高亮才不会偏几个字
                val lead = raw.indexOfFirst { !it.isWhitespace() }.let { if (it < 0) 0 else it }
                val text = raw.trim()
                if (text.isBlank()) continue
                // 关键：charBoxes 的 charIndex 是「显示文本 shown」的下标，而 shown 由 novelDisplay 给正文段
                // 补了两个全角空格的首行缩进。这里必须把这两个字符也算进起点，否则高亮整体提前两格
                // （用户看到的「前面多两格、后面少两格」）。
                val indentPad = if (block.indent && !block.text.startsWith("\u3000\u3000")) 2 else 0
                val charStart = frag.start - block.start + lead + indentPad
                if (!seen.add("${block.start}@$charStart")) continue
                segs.add(NovelReaderViewModel.AloudSegment(block.start, text, charStart))
            }
        }
        return segs
    }

    /**
     * 「从当前这一屏念」的起点：找到第一个落在当前页起始偏移之后的朗读段。
     * 之前一律从第 0 段开始，所以点播放会跳回章头；现在从用户正在看的位置接着念。
     */
    fun chapterAloudStart(segs: List<NovelReaderViewModel.AloudSegment>, pageStart: Int): Int {
        val idx = segs.indexOfFirst { it.blockStart + it.charStart >= pageStart }
        return if (idx < 0) 0 else idx
    }

    var spokenChapter by remember(vm) { mutableIntStateOf(-1) }
    // 朗读语速已纳入朗读配置，由 VM 从当前生效配置派生，这里不再用本地值覆盖
    // 已经在朗读时，换到新章（手动翻章或念完自动翻）就自动接着念，不用用户再按一次
    LaunchedEffect(aloudPlaying, currentChapterIndex, pages.size) {
        if (!aloudPlaying) {
            spokenChapter = -1
            return@LaunchedEffect
        }
        if (spokenChapter == currentChapterIndex || pages.isEmpty()) return@LaunchedEffect
        val segs = chapterAloudSegments()
        if (segs.isEmpty()) {
            vm.stopAloud()
            return@LaunchedEffect
        }
        spokenChapter = currentChapterIndex
        vm.startAloud(segs, chapter = currentChapterIndex)
    }

    // 念完当前章的最后一拍 → 自动进入下一章继续念；全书念完就停
    val aloudDone by vm.aloudChapterDone.collectAsState()
    LaunchedEffect(aloudDone) {
        if (aloudDone == 0 || !aloudPlaying) return@LaunchedEffect
        val nextIdx = vm.nextReadableChapter(currentChapterIndex, chapterStep)
        if (nextIdx >= 0) {
            currentChapterIndex = nextIdx
        } else {
            vm.stopAloud()
        }
    }

    // 跟着朗读高亮自动翻页：段已按页拆开，每念完一页的片段就会换段，这里按段在章内的绝对位置找页。
    LaunchedEffect(aloudPos?.blockStart, aloudPos?.charStart) {
        val ap = aloudPos ?: return@LaunchedEffect
        val absPos = ap.blockStart + ap.charStart
        var target = -1
        for (i in pages.indices) {
            val rp = pages[i].readerPage ?: continue
            if (rp.fragments.any { absPos >= it.start && absPos < it.end }) {
                target = i
                break
            }
        }
        if (target >= 0 && target != pagerState.currentPage) {
            runCatching { pagerState.animateScrollToPage(target) }
        }
    }

    // TTS 没就绪 / 没中文语音包：冒个泡提示，别静默
    val aloudErr by vm.aloudError.collectAsState()
    LaunchedEffect(aloudErr) {
        val msg = aloudErr ?: return@LaunchedEffect
        android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_LONG).show()
        vm.clearAloudError()
    }
    // 改字号/重排后 pages.size 会变化，旧页码可能越界——主动把 pager 夹回合法范围，避免中间帧显示「34/11」这类越界页码。
    LaunchedEffect(displayPages.size) {
        val maxIndex = (displayPages.size - 1).coerceAtLeast(0)
        if (pagerState.currentPage > maxIndex) pagerState.scrollToPage(maxIndex)
    }
    val currentSafe = currentPager.coerceIn(0, pages.size - 1)
    val curChapterTitle = pages.getOrNull(currentSafe)?.chapterTitle ?: ""

    // 系统媒体控制（通知栏/锁屏）：标题跟章节走，副标题是书名，换章即时更新
    LaunchedEffect(curChapterTitle, title, aloudPlaying) {
        if (aloudPlaying && curChapterTitle.isNotBlank()) vm.setMediaTitles(curChapterTitle, title)
    }

    // 用户手势翻页结束才保存；滑到「下一章首屏」这一页则切章到下一章第0页（无缝）
    var userDragging by remember(vm) { mutableStateOf(false) }
    fun saveHere(pageInChapter: Int) {
        // 存「章内首字符偏移」而非页号，与 legado durChapterPos 对齐。
        // 翻页模式：取该页首字符偏移 pages[page].startOffset。
        val off = pages.getOrNull(pageInChapter.coerceIn(0, pages.lastIndex))?.startOffset ?: 0
        vm.saveProgress(NovelPage(currentChapterIndex, "", "", off))
    }
    // 滚动模式专用：直接用当前首段的字符偏移落库（不经页号换算，避免漂移）。
    fun saveScrollPara(para: Int) {
        val off = scrollBlockStarts.getOrNull(para.coerceIn(0, (scrollBlockStarts.size - 1).coerceAtLeast(0))) ?: 0
        vm.saveProgress(NovelPage(currentChapterIndex, "", "", off))
    }
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.isScrollInProgress to pagerState.currentPage }.collect { (scrolling, page) ->
            if (scrolling) userDragging = true
            else if (userDragging) {
                userDragging = false
                if (page >= pages.size && nextChapterFirstPage != null) {
                    // 已滑到下一章首屏 → 切章，重置到新章第0页（新页序列与刚才那屏一致，视觉连续）
                    // 反序展示时往原始章号递减方向翻（chapterStep=-1）；卷标题跳过。
                    val nxt = vm.nextReadableChapter(currentChapterIndex, chapterStep)
                    if (nxt >= 0) {
                        currentChapterIndex = nxt
                        saveHere(0)
                    }
                } else if (page in pages.indices) {
                    saveHere(page)
                }
            }
        }
    }
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress to listState.firstVisibleItemIndex }.collect { (scrolling, para) ->
            if (scrolling) userDragging = true
            else if (userDragging) { userDragging = false; saveScrollPara(para) }
        }
    }

    // 退出/切后台兜底保存：进度原来只在"滑动松手"时写库，点返回键过快、只用点按翻页、
    // 或者刚进来没滑动就退出，这一次阅读压根不会落库。这里在离开阅读页、退到后台各补存一次，
    // 保证最后一次位置一定进库，重开能回到原处。
    fun saveCurrentPosition() {
        if (paged) {
            saveHere(pagerState.currentPage.coerceIn(0, pages.lastIndex.coerceAtLeast(0)))
        } else {
            saveScrollPara(listState.firstVisibleItemIndex)
        }
    }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, pages, currentChapterIndex) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) {
                runCatching { saveCurrentPosition() }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            // 离开阅读页（返回书架 / 换书）也补一次
            runCatching { saveCurrentPosition() }
        }
    }

    val scope = rememberCoroutineScope()
    fun flipPage(delta: Int) {
        val target = currentPager + delta
        if (target in 0 until displayPages.size) scope.launch { pagerState.animateScrollToPage(target) }
    }
    fun jumpTo(index: Int) {
        scope.launch { pagerState.animateScrollToPage(index.coerceIn(0, pages.size - 1)) }
    }

    // 书签跳转：分页派生完成后，按字符偏移定位到含该偏移的页（startOffset 最接近且不超过目标）
    LaunchedEffect(pages, pendingBookmarkOffset) {
        val off = pendingBookmarkOffset
        if (off != null && pages.isNotEmpty()) {
            var target = 0
            for (i in pages.indices) {
                if (pages[i].startOffset <= off) target = i else break
            }
            pagerState.scrollToPage(target.coerceIn(0, pages.size - 1))
            pendingBookmarkOffset = null
        }
    }

    // 书内搜索：在当前章正文里找所有命中（章内字符偏移），供计数与跳页。
    // 高亮由各页 PageText 依 activeSearchQuery 用坐标同源独立绘制，与此偏移基准一致（同源分页文本）。
    LaunchedEffect(bookSearchQuery, currentChapterIndex, rawText, chapters) {
        val q = bookSearchQuery
        if (q.isBlank() || currentChapterIndex !in chapters.indices) {
            searchHits = emptyList()
            activeSearchQuery = ""
            currentHitIdx = 0
            return@LaunchedEffect
        }
        val chapterText = TxtLive.chapterText(rawText, chapters[currentChapterIndex])
        val hits = ArrayList<Int>()
        var from = 0
        while (true) {
            val idx = chapterText.indexOf(q, from)
            if (idx < 0) break
            hits.add(idx)
            from = idx + q.length
            if (from >= chapterText.length) break
        }
        searchHits = hits
        activeSearchQuery = q
        currentHitIdx = 0
        if (hits.isNotEmpty()) pendingSearchOffset = hits[0]
    }

    // 书内搜索跳页：与书签跳转同构，按章内字符偏移定位含该命中的页
    LaunchedEffect(pages, pendingSearchOffset) {
        val off = pendingSearchOffset
        if (off != null && pages.isNotEmpty()) {
            var target = 0
            for (i in pages.indices) {
                if (pages[i].startOffset <= off) target = i else break
            }
            pagerState.scrollToPage(target.coerceIn(0, pages.size - 1))
            pendingSearchOffset = null
        }
    }

    Box(
        Modifier.fillMaxSize()
            .background(Color(ns.background))
            .pointerInput(Unit) {
                detectTapGestures(onTap = { chromeVisible = !chromeVisible })
            },
    ) {
        // 背景图铺在正文之下：图上再盖一层「底色遮罩」，保证文字始终可读。
        if (ns.bgImage.isNotBlank()) {
            coil3.compose.AsyncImage(
                model = ns.bgImage,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().blur(ns.bgImageBlur.dp),
            )
            Box(
                Modifier.fillMaxSize()
                    .background(Color(ns.background).copy(alpha = ns.bgImageAlpha.coerceIn(0f, 1f))),
            )
        }
        if (paged) {
            HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize(), beyondViewportPageCount = 1) { pagerIdx ->
                val page = displayPages[pagerIdx]
                val dist = kotlin.math.abs(pagerIdx - pagerState.currentPage).coerceAtMost(1)
                val scale = when (ns.animation) {
                    PageAnimation.SIMULATION -> 1f - dist * 0.06f
                    PageAnimation.COVER -> 1f - dist * 0.03f
                    else -> 1f
                }
                val alpha = when (ns.animation) {
                    PageAnimation.SIMULATION, PageAnimation.COVER -> 1f - dist * 0.35f
                    else -> 1f
                }
                PageText(
                    page = page, ns = ns, textColor = textColor,
                    fontFamily = fontFamily, fontWeight = fontWeight, gapPx = gapPx,
                    contentWidthPx = usableWidthPx,
                    onMeasureContentHeight = { h -> measuredContentHeightPx = h },
                    measureBlock = measureBlock,
                    onCopy = { txt ->
                        val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("选字", txt))
                        android.widget.Toast.makeText(context, "已复制：$txt", android.widget.Toast.LENGTH_SHORT).show()
                    },
                    onSearch = { txt ->
                        val intent = android.content.Intent(android.content.Intent.ACTION_WEB_SEARCH)
                        intent.putExtra(android.app.SearchManager.QUERY, txt)
                        runCatching { context.startActivity(intent) }
                    },
                    onAddBlock = { txt ->
                        // 不再直接删字，弹出可编辑的“替换”弹窗，预填选中文字为匹配内容
                        replacePattern = txt
                        replaceReplacement = ""
                        showReplaceEditor = true
                    },
                    onAddBookmark = { txt ->
                        // 书签字锚点：章序号 + 本页首字符章内偏移；选中文字作摘要
                        scope.launch {
                            repo.addBookmark(bookId, page.chapterIndex, page.chapterTitle, page.startOffset, txt)
                        }
                        android.widget.Toast.makeText(context, "已加书签：$txt", android.widget.Toast.LENGTH_SHORT).show()
                    },
                    searchQuery = activeSearchQuery,
                    aloudPos = aloudPos,
                    modifier = Modifier.fillMaxSize()
                        .windowInsetsPadding(WindowInsets.displayCutout) // 仅避让摄像头挖孔
                        // 页顶页边距（可调）。页底不再叠加页边距——底部只保留页脚区一份，
                        // 否则「页边距 + 页脚区」相加会在每页底部空出一整块（用户报告的页底留白）。
                        // 预算公式 estimatedHeightPx 已同步只扣一份 verticalMargin（仅页顶），二者一致。
                        .padding(top = ns.verticalMargin.dp)
                        // 正文让位 = 信息条高度 + 信息条抬高的手势区(bottomSafe)：正文底边正好贴到
                        // 「抬高后信息条」的上沿，既不重叠也不多留空。信息条自身 align(BottomCenter)+padding(bottom=bottomSafe)。
                        .padding(bottom = footerHeightDp.dp + with(density) { bottomSafePx.toDp() } + musicBarHeightDp.dp)
                        .graphicsLayer { scaleX = scale; scaleY = scale; this.alpha = alpha },
                )
            }
        } else {
            // 滚动模式：整章连续段落（不按页切），与翻页模式共用同一套版心取整居中 + 段落样式，
            // 段间用段落间距，容器用「上下边距 + 左右对称边距」。连续滚动无页缝、长篇不会整章一次性测量爆内存。
            ScrollParagraphList(
                blocks = scrollBlocks.first,
                ns = ns, textColor = textColor, fontFamily = fontFamily, fontWeight = fontWeight,
                usableWidthPx = usableWidthPx,
                paraSpacingPx = paraSpacingPx,
                listState = listState,
                // 滚动内容让位 = 信息条高度 + 信息条抬高的手势区(bottomSafe)，与翻页模式 padding 一致，贴信息条顶不重叠。
                bottomInsetDp = footerHeightDp + with(density) { bottomSafePx.toDp() }.value + musicBarHeightDp,
                modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout),
            )
        }

        // 版底信息栏（常驻）：左页码/进度，右电量。左右边距与正文/额头一致，视觉对齐。
        // chromeVisible 时不显示（让位给底部控制栏）。
        if (!chromeVisible) {
            ChapterFooter(
                chapterTitle = curChapterTitle,
                pageInChapter = currentSafe + 1,
                pageCount = pages.size,
                chapters = chapters,
                currentChapterIndex = currentChapterIndex,
                color = textColor.copy(alpha = 0.5f),
                sideMarginDp = ns.sideMargin,
                heightDp = footerHeightDp,
                // 信息条自身规避小白条：往上抬 bottomSafe，正文因此紧贴其顶、页底不留大空。
                modifier = Modifier.align(Alignment.BottomCenter)
                    .padding(bottom = with(density) { bottomSafePx.toDp() }),
            )
        }

        // 音乐迷你播放条：信息条上方、正文下方。有曲时出现，停止隐藏；有它时正文已上缩一条高度。
        if (!chromeVisible && musicBarVisible) {
            ReaderMusicBar(
                controller = musicController,
                state = musicState,
                textColor = textColor,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(
                        start = ns.sideMargin.dp,
                        end = ns.sideMargin.dp,
                        bottom = with(density) { bottomSafePx.toDp() } + footerHeightDp.dp,
                    ),
            )
        }

        // 换源后正文校验没过：位置可能不准，且自动保存已挂起（旧进度没被覆盖）。
        // 点这条提示表示"就按新源这个位置继续"，之后才恢复落库。
        if (switchSaveHold) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = (footerHeightDp + 18f).dp)
                    .background(Color(0xCC2A2A2A), RoundedCornerShape(12.dp))
                    .clickable { vm.acceptSwitchPosition() }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text(
                    "换源后位置可能不准 · 点此按新源继续",
                    color = textColor,
                    fontSize = 12.sp,
                )
            }
        }

        // 顶部控制栏：悬浮胶囊，配色跟随当前页面底色（浅页更深、深页略浅）。
        val chromeTint = remember(ns.background) {
            readerChromeTintFor(Color(ns.background))
        }
        AnimatedVisibility(
            chromeVisible,
            modifier = Modifier.align(Alignment.TopCenter),
            enter = fadeIn(), exit = fadeOut(),
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
            ReaderTopChrome(
                tint = chromeTint,
                title = title,
                onBack = onBack,
                actions = {
                    MiuixIconButton(onClick = {
                        // 书内搜索：进入时若已有词则保持，聚焦由弹窗内 TextField 处理
                        showBookSearch = true
                    }, modifier = Modifier.size(44.dp)) {
                        Icon(Icons.Filled.Search, contentDescription = "书内搜索", tint = chromeTint.content)
                    }
                    MiuixIconButton(onClick = { vm.searchSwitchSources(); showSwitchSheet = true },
                        modifier = Modifier.size(44.dp)) {
                        Icon(Icons.Filled.SwapHoriz, contentDescription = "换源", tint = chromeTint.content)
                    }
                },
            )
            }
        }

        // 底部控制栏：横向胶囊（翻章 + 章·页 + 细进度线），下面跟一排圆形小按钮。
        // 材质/边框/投影随页面底色变化，与顶部胶囊同一套语言。
        AnimatedVisibility(
            chromeVisible,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = fadeIn(), exit = fadeOut(),
        ) {
            Column(
                Modifier.fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 26.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ReaderChromeCapsule(tint = chromeTint) {
                    MiuixIconButton(
                        onClick = {
                            val target = (currentChapterIndex - 1).coerceAtLeast(0)
                            if (target != currentChapterIndex) {
                                currentChapterIndex = target
                                saveHere(0)
                            }
                        },
                        enabled = currentChapterIndex > 0,
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(Icons.Filled.ChevronLeft, contentDescription = "上一章",
                            tint = chromeTint.content.copy(alpha = if (currentChapterIndex > 0) 1f else 0.35f))
                    }
                    ReaderCapsuleCenter(
                        label = "第${chapterNoInfo.first.getOrNull(currentChapterIndex) ?: (currentChapterIndex + 1)}/${chapterNoInfo.second.coerceAtLeast(1)}章" +
                            " · ${currentSafe + 1}/${pages.size}",
                        fraction = if (pages.isEmpty()) 0f else (currentSafe + 1f) / pages.size,
                        tint = chromeTint,
                        modifier = Modifier.weight(1f),
                        onScrub = { r ->
                            val total = pages.size
                            if (total > 0) jumpTo(((r * total).toInt()).coerceIn(0, total - 1))
                        },
                    )
                    MiuixIconButton(
                        onClick = {
                            val target = (currentChapterIndex + 1).coerceAtMost(chapterCount - 1)
                            if (target != currentChapterIndex) {
                                currentChapterIndex = target
                                saveHere(0)
                            }
                        },
                        enabled = currentChapterIndex < chapterCount - 1,
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(Icons.Filled.ChevronRight, contentDescription = "下一章",
                            tint = chromeTint.content.copy(alpha = if (currentChapterIndex < chapterCount - 1) 1f else 0.35f))
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ReaderChromeCircle(chromeTint, { showChapters = true }, "章节") {
                        Icon(Icons.Filled.List, contentDescription = "章节", tint = chromeTint.content)
                    }
                    ReaderChromeCircle(chromeTint, { showBookmarks = true }, "书签") {
                        Icon(Icons.Filled.Bookmark, contentDescription = "书签", tint = chromeTint.content)
                    }
                    if (origins.size > 1) {
                        ReaderChromeCircle(chromeTint, { showSources = true }, "换源") {
                            Icon(Icons.Filled.SwapHoriz, contentDescription = "换源（${origins.size}）", tint = chromeTint.content)
                        }
                    }
                    // 朗读独立按钮：耳机图标，点一下整章开念，再点停止
                    ReaderChromeCircle(chromeTint, {
                        if (aloudPlaying) {
                            // 朗读中：按一下暂停/继续（停止交给浮条和通知栏）
                            if (aloudPaused) vm.resumeAloud() else vm.pauseAloud()
                        } else {
                            // 从当前屏开头念；念完自动翻页/续章
                            if (android.os.Build.VERSION.SDK_INT >= 33 &&
                                androidx.core.content.ContextCompat.checkSelfPermission(
                                    context, android.Manifest.permission.POST_NOTIFICATIONS
                                ) != android.content.pm.PackageManager.PERMISSION_GRANTED
                            ) {
                                notifPermLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                            }
                            val segs = chapterAloudSegments()
                            if (segs.isNotEmpty()) {
                                spokenChapter = currentChapterIndex
                                vm.startAloud(
                                    segs,
                                    from = chapterAloudStart(segs, pages.getOrNull(currentSafe)?.startOffset ?: 0),
                                    chapter = currentChapterIndex,
                                )
                            }
                        }
                    }, if (aloudPlaying) "暂停朗读" else "朗读") {
                        Icon(
                            when {
                                !aloudPlaying -> Icons.Filled.Headset
                                aloudPaused -> Icons.Filled.PlayArrow
                                else -> Icons.Filled.Pause
                            },
                            contentDescription = if (aloudPlaying) "暂停朗读" else "朗读",
                            tint = chromeTint.content,
                        )
                    }
                    // 设置独立按钮：进入独立的小说阅读设置页
                    ReaderChromeCircle(chromeTint, { showSettings = true }, "设置") {
                        Icon(Icons.Filled.Tune, contentDescription = "设置", tint = chromeTint.content)
                    }
                }
            }
        }

        // 朗读迷你条：跟着底部控制栏一起下沉；点一下展开播放面板（暂停/倍速/定时）
        val barBottom by androidx.compose.animation.core.animateDpAsState(
            if (chromeVisible) 152.dp else 28.dp,
            label = "aloudBarBottom",
        )
        AnimatedVisibility(
            aloudPlaying,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = barBottom),
            enter = fadeIn(), exit = fadeOut(),
        ) {
            FloatingToolbar(
                color = Color(0xE6000000),
                shadowElevation = 8.dp,
                showDivider = false,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clickable { showAloudSheet = true }
                        .padding(start = 14.dp, end = 2.dp, top = 6.dp, bottom = 6.dp),
                ) {
                    Icon(
                        if (aloudPaused) Icons.Filled.PlayArrow else Icons.Filled.Headset,
                        contentDescription = null,
                        tint = Color(0xFF7BD4FF),
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "正在朗读 · " + curChapterTitle,
                        color = Color.White, fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                        maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 168.dp),
                    )
                    if (aloudPaused) {
                        Spacer(Modifier.width(6.dp))
                        Text("已暂停", color = Color(0xFFFFC46B), fontSize = MiuixTheme.textStyles.footnote2.fontSize)
                    } else if (aloudTimerMinutes > 0) {
                        Spacer(Modifier.width(6.dp))
                        Text("${aloudTimerMinutes}分后停", color = Color(0xFFFFC46B), fontSize = MiuixTheme.textStyles.footnote2.fontSize)
                    }
                    IconButton(onClick = { if (aloudPaused) vm.resumeAloud() else vm.pauseAloud() }, modifier = Modifier.size(40.dp)) {
                        Icon(
                            if (aloudPaused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                            contentDescription = if (aloudPaused) "继续朗读" else "暂停朗读", tint = Color.White,
                        )
                    }
                    IconButton(onClick = { vm.stopAloud() }, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Filled.Stop, contentDescription = "停止朗读", tint = Color.White)
                    }
                }
            }
        }

        // 播放面板：定时关闭 / 暂停 / 倍速
        AloudPlayerSheet(
            show = showAloudSheet,
            chapterTitle = curChapterTitle,
            paused = aloudPaused,
            rate = ttsRateNow,
            timerMinutes = aloudTimerMinutes,
            onDismiss = { showAloudSheet = false },
            onToggle = { if (aloudPaused) vm.resumeAloud() else vm.pauseAloud() },
            onStop = { showAloudSheet = false; aloudTimerMinutes = 0; vm.stopAloud() },
            onRate = { r -> vm.setAloudRate(r); runCatching { scope.launch { store.setTtsRate(r) } } },
            onTimer = { m -> aloudTimerMinutes = m },
        )

        NovelSettingsScreen(show = showSettings, ns = ns, store = store, bookId = bookId,
            pageCapacity = pageCapacity, totalPages = pages.size,
            onOpenTtsSettings = onOpenTtsSettings,
            onBack = { showSettings = false })
        ChapterListSheet(show = showChapters, chapters = chapters, currentChapterIndex = currentChapterIndex,
            reversed = chapterReversed, volumeFlags = chapterVolumes, volumeNames = chapterVolumeNames,
            order = tocDisplayOrder, smartSort = smartTocSort,
            onSmartSortChange = { vm.setSmartTocSort(it) },
            onSelect = { ci ->
                showChapters = false
                // 点到的若是卷标题（理论上不可点），也校正到最近的可读章
                currentChapterIndex = vm.snapReadable(ci.coerceIn(0, chapterCount - 1), chapterStep)
                saveHere(0)
            },
            onDismiss = { showChapters = false })
        BookmarkListSheet(show = showBookmarks, bookmarks = bookmarks,
            onSelect = { bm ->
                showBookmarks = false
                val ci = bm.chapterIndex.coerceIn(0, chapterCount - 1)
                currentChapterIndex = ci
                pendingBookmarkOffset = bm.charOffset
                saveHere(0)
            },
            onDelete = { id -> scope.launch { repo.removeBookmark(id) } },
            onDismiss = { showBookmarks = false })
        SourceListSheet(show = showSources, origins = origins, current = sourceIndex,
            onSelect = { idx -> showSources = false; vm.switchSource(idx) },
            onDismiss = { showSources = false })
        SwitchSourceSheet(show = showSwitchSheet, loading = switchLoading, msg = switchMsg,
            candidates = switchCandidates,
            onSelect = { c -> showSwitchSheet = false; vm.applySwitchCandidate(c) },
            onRefresh = { vm.searchSwitchSources() },
            onDismiss = { showSwitchSheet = false })

        // “加为替换”可编辑弹窗：按原文精确匹配，替换为留空即删除匹配文字
        if (showReplaceEditor) {
            OverlayDialog(
                show = true,
                title = "替换",
                summary = "按原文精确匹配（不含正则符号）；替换为留空即删除。",
                onDismissRequest = { showReplaceEditor = false },
            ) {
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 460.dp)
                        .verticalScroll(rememberScrollState()).padding(horizontal = 8.dp)
                ) {
                    TextField(
                        value = replacePattern,
                        onValueChange = { replacePattern = it },
                        label = "匹配内容（原文）",
                        modifier = Modifier.fillMaxWidth().height(88.dp),
                    )
                    Spacer(Modifier.height(10.dp))
                    TextField(
                        value = replaceReplacement,
                        onValueChange = { replaceReplacement = it },
                        label = "替换为（留空即删除）",
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(14.dp))
                    DialogActions(
                        cancelText = "取消",
                        confirmText = "保存",
                        confirmEnabled = replacePattern.isNotBlank(),
                        onCancel = { showReplaceEditor = false },
                        onConfirm = {
                            val pat = replacePattern
                            val rep = replaceReplacement
                            scope.launch {
                                repo.addReplaceRule(ReplaceRule(
                                    name = pat.take(20),
                                    pattern = pat,
                                    replacement = rep,
                                    scope = "",
                                    scopeContent = true,
                                    isRegex = false,
                                ))
                                // 规则落盘后立即让已缓存正文重跑替换并刷新页面
                                vm.repurifyLoadedChapters()
                            }
                            showReplaceEditor = false
                        },
                    )
                }
            }
        }

        // 书内搜索面板：输入词 → 当前章命中 → 黄高亮 + 上/下一个跳页
        if (showBookSearch) {
            OverlayDialog(
                show = true,
                title = "书内搜索",
                summary = "在当前章查找，命中处黄色高亮",
                onDismissRequest = { showBookSearch = false },
            ) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                    TextField(
                        value = bookSearchQuery,
                        onValueChange = { bookSearchQuery = it },
                        label = "搜索词",
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = if (bookSearchQuery.isBlank()) "输入关键词搜索本章"
                               else "命中 ${if (searchHits.isEmpty()) 0 else currentHitIdx + 1} / ${searchHits.size}",
                        fontSize = 14.sp,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth()) {
                        Text(
                            text = "上一个",
                            color = if (searchHits.isNotEmpty()) Color(0xFF1976D2) else Color.Gray,
                            modifier = Modifier.weight(1f).clickable {
                                if (searchHits.isNotEmpty()) {
                                    currentHitIdx = (currentHitIdx - 1 + searchHits.size) % searchHits.size
                                    pendingSearchOffset = searchHits[currentHitIdx]
                                }
                            }.padding(vertical = 10.dp),
                        )
                        Text(
                            text = "下一个",
                            color = if (searchHits.isNotEmpty()) Color(0xFF1976D2) else Color.Gray,
                            modifier = Modifier.weight(1f).clickable {
                                if (searchHits.isNotEmpty()) {
                                    currentHitIdx = (currentHitIdx + 1) % searchHits.size
                                    pendingSearchOffset = searchHits[currentHitIdx]
                                }
                            }.padding(vertical = 10.dp),
                        )
                        Text(
                            text = "关闭",
                            color = Color.White,
                            modifier = Modifier.weight(1f).clickable { showBookSearch = false }.padding(vertical = 10.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * 与 measureBlock 渲染端严格同源的文本变换：简繁 → 首行缩进占位。
 * 新引擎里 measure 回调和 PageText 渲染都走这两个函数，保证行边界一致。
 */
private fun novelDisplay(raw: String, indent: Boolean, traditional: Boolean): String {
    val display = if (traditional) VariantEngine.toTraditional(raw) else raw
    return if (indent && !display.startsWith("　　")) "　　$display" else display
}

/** 标题样式：在正文样式基础上放大 1.35 倍 + 加粗（与 measureBlock / PageText 一致）。
 *  fontSize 与 lineHeight 必须同比放大，否则大字号下 1.35×字号挤在未放大的行高里 → 标题叠字。 */
private fun novelStyle(base: TextStyle, isTitle: Boolean): TextStyle =
    if (isTitle) base.copy(
        fontSize = base.fontSize * 1.35f,
        lineHeight = base.lineHeight * 1.35f,
        fontWeight = FontWeight.Bold,
    ) else base

/**
 * 用移植的 novel-sound 引擎对「一章」分页。
 * 整段先排版成行，分页只按「行」切片，段落永不被字符串切割（见 PageText 整段裁剪渲染）。
 */
private fun paginateChapterLaidOut(
    chapterRaw: String,
    ci: Int,
    title: String,
    spec: ReaderLayoutSpec,
    measure: (String, Boolean, Boolean) -> TextLayoutResult,
    display: (raw: String, indent: Boolean) -> String,
): List<NovelPage> {
    val body = TxtLive.toParagraphs(TxtLive.stripLeadingChapterTitle(chapterRaw, title), autoPara = true)
    val layout = ReaderChapterLayout.build(title, body, spec, measure, display)
    if (layout.pages.isEmpty()) {
        // 空章：至少给一页显示标题（readerPage 为空，PageText 走纯文本兜底）。
        return listOf(NovelPage(ci, title, title, 0))
    }
    return layout.pages.mapIndexed { pageIndex, tp ->
        NovelPage(
            chapterIndex = ci,
            chapterTitle = title,
            text = tp.fragments.joinToString("\n") { it.text },
            startOffset = tp.start, // 与 legado durChapterPos 对齐：本页首字符在章内的绝对偏移，排版/字号/换屏变化后仍稳定
            readerPage = tp,
        )
    }
}

/**
 * 加载失败文案判定：只要正文页还没出来，加载失败原因（或已加载但无正文）必须展示出来；
 * 加载中（未 loaded 且无错误）返回空串，继续显示骨架 + 进度文案。
 */
internal fun novelReaderLoadErrorText(
    loadError: String,
    netStatus: String,
    loaded: Boolean,
    hasPages: Boolean,
): String {
    if (loadError.isNotBlank()) return loadError
    if (hasPages) return ""
    if (loaded) return netStatus.ifBlank { "这本书没有可显示的文本" }
    return ""
}

/**
 * 骨架屏：正文/分页未就绪时的占位。用与正文一致的字号/行高/边距，排若干行长短不一的灰色圆角条，
 * 视觉上像"已经有一页字"而非空等。不做动画，避免转圈抢注意力。
 */
@Composable
private fun ReaderSkeleton(
    textColor: Color,
    sideMarginDp: Float,
    topMarginDp: Float,
    fontSize: Float,
    lineHeightMul: Float,
) {
    val barColor = textColor.copy(alpha = 0.10f)
    val lineH = (fontSize * lineHeightMul.coerceIn(1.0f, 4.5f)).dp
    // 每"段"的行宽比例（模拟自然段），末行短一截。
    val paras = listOf(
        listOf(1f, 1f, 1f, 0.9f, 0.6f),
        listOf(1f, 1f, 0.95f, 0.5f),
        listOf(1f, 1f, 1f, 1f, 0.85f, 0.4f),
        listOf(1f, 1f, 0.7f),
        listOf(1f, 1f, 1f, 0.55f),
        listOf(1f, 1f, 1f, 0.9f, 0.35f),
    )
    Column(
        Modifier.fillMaxSize().padding(horizontal = sideMarginDp.dp, vertical = topMarginDp.dp),
    ) {
        // 标题占位：略粗一点、短一些。
        Box(
            Modifier.padding(bottom = (lineH * 1.4f)).fillMaxWidth(0.42f)
                .height((fontSize * 1.35f).dp)
                .clip(RoundedCornerShape(4.dp)).background(barColor.copy(alpha = 0.16f)),
        )
        paras.forEach { para ->
            para.forEach { frac ->
                Box(
                    Modifier.padding(bottom = (lineH * 0.5f)).fillMaxWidth(frac.coerceAtLeast(0.05f))
                        .height((fontSize * 0.82f).dp)
                        .clip(RoundedCornerShape(3.dp)).background(barColor),
                )
            }
            Spacer(Modifier.height(lineH * 0.7f))
        }
    }
}

/** 版底信息栏：左侧章节/页码/进度，右侧电量。左右边距与正文一致。 */
@Composable
private fun ChapterFooter(
    chapterTitle: String,
    pageInChapter: Int,
    pageCount: Int,
    chapters: List<TxtLive.Chapter>,
    currentChapterIndex: Int,
    color: Color,
    sideMarginDp: Float,
    heightDp: Float,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val battery = rememberBatteryPercent(context)
    // 全书进度：章节起点 + 本章内页占比，归一到全书，避免「第4/11页却显示100%」的困惑。
    val progressPct = if (chapters.isNotEmpty()) {
        val chapterFrac = if (pageCount > 0) pageInChapter.toFloat() / pageCount else 0f
        (((currentChapterIndex + chapterFrac) / chapters.size) * 100f).toInt().coerceIn(0, 100)
    } else 0
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(heightDp.dp)
            .padding(horizontal = sideMarginDp.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = "${chapterTitle} · ${pageInChapter}/${pageCount} · ${progressPct}%",
            color = color,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        Text(text = "电量 $battery%", color = color, fontSize = 11.sp, maxLines = 1)
    }
}

/** 读取系统电量百分比（随电量变化刷新）。 */
@Composable
private fun rememberBatteryPercent(context: android.content.Context): Int {
    var pct by remember { mutableIntStateOf(readBattery(context)) }
    DisposableEffect(context) {
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context?, intent: android.content.Intent?) {
                intent?.let { pct = batteryFrom(it) }
            }
        }
        context.registerReceiver(receiver, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }
    return pct
}

private fun readBattery(context: android.content.Context): Int {
    val i = context.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
    return if (i != null) batteryFrom(i) else 0
}

private fun batteryFrom(intent: android.content.Intent): Int {
    val level = intent.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
    val scale = intent.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1)
    return if (level >= 0 && scale > 0) level * 100 / scale else 0
}

/**
 * 滚动模式：整章连续段落渲染（不按页切）。
 * 与翻页模式共用同一套规则——版心宽度取整到整字宽、在容器内水平居中、段落样式同源，
 * 因此两端对齐 / 首行缩进 / 左右留白与翻页模式完全一致（用户报「滚动模式没适配这轮修复」的根因即此处）。
 * 段间留段落间距，容器四周留「上下边距 + 左右对称边距」，底部再避让信息条安全区。
 */
@Composable
private fun ScrollParagraphList(
    blocks: List<Pair<String, Boolean>>,
    ns: NovelSettings,
    textColor: Color,
    fontFamily: FontFamily,
    fontWeight: FontWeight,
    usableWidthPx: Float,
    paraSpacingPx: Float,
    listState: androidx.compose.foundation.lazy.LazyListState,
    bottomInsetDp: Float,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val traditional = ns.variant == ChineseVariant.TRADITIONAL
    val baseStyle = remember(ns.font, ns.fontWeight, ns.fontSize, ns.lineHeightMul, ns.letterSpacing, textColor) {
        TextStyle(
            fontFamily = fontFamily, fontWeight = fontWeight,
            fontSize = ns.fontSize.sp, lineHeight = (ns.fontSize * ns.lineHeightMul).sp,
            lineHeightStyle = androidx.compose.ui.text.style.LineHeightStyle(
                alignment = androidx.compose.ui.text.style.LineHeightStyle.Alignment.Center,
                // 连续滚动：裁掉每段首/末行多余行高，段距=0 时两段几乎贴死
                trim = androidx.compose.ui.text.style.LineHeightStyle.Trim.Both,
            ),
            letterSpacing = ns.letterSpacing.sp, textAlign = TextAlign.Justify, color = textColor,
        )
    }
    val textWidthPx = usableWidthPx
    val spacingPx = paraSpacingPx.toInt().coerceAtLeast(0)
    BoxWithConstraints(modifier) {
        val containerWidthPx = constraints.maxWidth
        val leftPadPx = ((containerWidthPx - textWidthPx) / 2f).coerceAtLeast(0f)
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize()
                .padding(top = ns.verticalMargin.dp, bottom = bottomInsetDp.dp),
        ) {
            itemsIndexed(blocks) { _, item ->
                val (raw, isTitle) = item
                val shown = if (isTitle) raw else novelDisplay(raw, ns.indentFirstLine, traditional)
                val style = novelStyle(baseStyle, isTitle)
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = with(density) { leftPadPx.toDp() })
                        .padding(bottom = with(density) { spacingPx.toDp() }),
                ) {
                    Text(
                        text = shown,
                        style = style,
                        modifier = Modifier.width(with(density) { textWidthPx.toDp() }),
                    )
                }
            }
        }
    }
}

/**
 * 渲染一页（整块移植 novel-sound reader_paged_view.dart 的核心）：
 * 每个 ReaderPageFragment 对应一个「行窗口」——整段 Text 只画一次，用裁剪 + 位移只显示该页的行区间。
 * 段落永不被字符串切割，因此两端对齐/避头尾/缩进不会因为跨页重排而错位（measure/render 严格同源）。
 */
/**
 * 系统原生 TextView 正文页（用户拍板：换系统选字）。
 * 长按交给系统 TextView 原生处理（双选柄 / 松手可拖 / 落点精准），
 * 菜单照 legado ContentSelectConfig 做「复制 / 查询 / 加屏蔽词 / 分享」——YGComic 具备能力的四项。
 * 与 Rust 书源引擎无关，仅替换 Kotlin 阅读显示层。
 */
@Composable
private fun SystemTextPage(
    page: NovelPage,
    ns: NovelSettings,
    textColor: Color,
    fontWeight: FontWeight,
    modifier: Modifier = Modifier,
    onAddBlock: (String) -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val traditional = ns.variant == ChineseVariant.TRADITIONAL
    val bodyText = remember(page.text, traditional) {
        if (traditional) VariantEngine.toTraditional(page.text) else page.text
    }
    val typeface = remember(ns.font, fontWeight) {
        NovelFontResolver.resolveTypeface(ns.font, fontWeight.weight >= FontWeight.Bold.weight)
    }
    val tint = textColor.toArgb()
    val sidePadPx = with(density) { ns.sideMargin.dp.toPx().roundToInt() }
    val letterSpacingEm = ns.letterSpacing
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            TextView(ctx).apply {
                setTextIsSelectable(true)
                gravity = Gravity.TOP or Gravity.START
                highlightColor = 0x6633B5E5.toInt()
                setCustomSelectionActionModeCallback(object : ActionMode.Callback {
                    override fun onCreateActionMode(mode: ActionMode?, menu: Menu?): Boolean {
                        menu?.clear()
                        menu?.add(0, 1, 0, "复制")
                        menu?.add(0, 2, 1, "查询")
                        menu?.add(0, 3, 2, "加为替换")
                        menu?.add(0, 4, 3, "分享")
                        return true
                    }
                    override fun onPrepareActionMode(mode: ActionMode?, menu: Menu?): Boolean = false
                    override fun onActionItemClicked(mode: ActionMode?, item: MenuItem?): Boolean {
                        val s = selectionStart
                        val e = selectionEnd
                        if (s < 0 || e <= s || e > text.length) return false
                        val sel = text.subSequence(s, e).toString()
                        when (item?.itemId) {
                            1 -> {
                                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("选字", sel))
                            }
                            2 -> {
                                val intent = Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, sel)
                                runCatching { ctx.startActivity(intent) }
                            }
                            3 -> onAddBlock(sel)
                            4 -> {
                                val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, sel)
                                runCatching { ctx.startActivity(Intent.createChooser(intent, "分享")) }
                            }
                            else -> return false
                        }
                        mode?.finish()
                        return true
                    }
                    override fun onDestroyActionMode(mode: ActionMode?) {}
                })
            }
        },
        update = { tv ->
            tv.text = bodyText
            tv.textSize = ns.fontSize
            tv.setLineSpacing(0f, ns.lineHeightMul)
            tv.typeface = typeface
            tv.setTextColor(tint)
            tv.setPadding(sidePadPx, 0, sidePadPx, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                tv.letterSpacing = letterSpacingEm
            }
        },
    )
}

@Composable
private fun PageText(
    page: NovelPage,
    ns: NovelSettings,
    textColor: Color,
    fontFamily: FontFamily,
    fontWeight: FontWeight,
    gapPx: Int,
    modifier: Modifier = Modifier,
    contentWidthPx: Float = 0f,
    onMeasureContentHeight: ((Float) -> Unit)? = null,
    // 长按选字（照搬 legado 逐字坐标内核）：measureBlock 与渲染同源，用于坐标反查。
    // 选中后在本页内直接弹出浮动菜单+可拖手柄，动作通过三个回调上报。
    measureBlock: (String, Boolean, Boolean) -> TextLayoutResult,
    onCopy: (String) -> Unit,
    onSearch: (String) -> Unit,
    onAddBlock: (String) -> Unit,
    onAddBookmark: (String) -> Unit = {},
    // 书内搜索：命中词高亮（坐标同源，与选字蓝框独立），传已按当前简繁转换后的词
    searchQuery: String = "",
    // 朗读逐字高亮：当前朗读到的字符区间（坐标同源，与选字/搜索独立），null 表示未在朗读
    aloudPos: NovelReaderViewModel.AloudPos? = null,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val traditional = ns.variant == ChineseVariant.TRADITIONAL
    val imgRegex = remember { Regex("""(<img\b[^>]*?\bsrc\s*=\s*["']?([^"'\s>]+)["']?[^>]*>)|(!\[[^\]]*\]\(([^)]+)\))""", RegexOption.IGNORE_CASE) }
    // 选字坐标层懒预热：正文首屏先画出来（纯 Text 渲染，快），选字坐标（charBoxes）留空。
    // 首帧后发布给阅读页，_NovelSelWarmUp 在离开「打开动画+首帧」的卡顿窗口后逐字补建后台缓存，
    // 补完后本页用缓存重建一次（几乎瞬时）。翻页的后续页不走此路径，首帧即建（不再卡）。
    val selWarmed by _NovelSelWarmUp
    val fontSizePx = remember(ns.fontSize) { with(density) { ns.fontSize.sp.toPx() } }
    val baseStyle = remember(ns.font, ns.fontWeight, ns.fontSize, ns.lineHeightMul, ns.letterSpacing, textColor) {
        TextStyle(
            fontFamily = fontFamily, fontWeight = fontWeight,
            fontSize = ns.fontSize.sp, lineHeight = (ns.fontSize * ns.lineHeightMul).sp,
            lineHeightStyle = androidx.compose.ui.text.style.LineHeightStyle(
                alignment = androidx.compose.ui.text.style.LineHeightStyle.Alignment.Center,
                trim = androidx.compose.ui.text.style.LineHeightStyle.Trim.None,
            ),
            letterSpacing = ns.letterSpacing.sp, textAlign = TextAlign.Justify,
            color = textColor,
        )
    }
    val readerPage = page.readerPage
    if (readerPage == null || readerPage.fragments.isEmpty()) {
        // 兜底（空章/旧数据）：整页文本渲染
        val text = if (traditional) VariantEngine.toTraditional(page.text) else page.text
        TextRender(text, baseStyle, imgRegex, context, modifier)
        return
    }

    // 忠实复刻 novel-sound ReaderPagedView 的像素直排：
    // 每个 fragment = 该页的行窗口 [firstLine..lastLine]。整段 Text 只画一次（固定像素尺寸 (宽, block.height)），
    // 用「每个 fragment 各自的裁切窗口」只显示该页行区间——ClipRect 到 fragment.height，再平移 -sourceTop。
    // 关键：必须逐 fragment 裁剪（不是靠整页容器裁切）！否则本页末段之后、属于下一页的行仍会画在本页
    // 容器底部、露出半行残影（翻页后它又是下一页首行 → 视觉「重复」，即用户报告的 bug）。
    // 选字坐标：首屏 page.readerPage 的 charBoxes 可能为空（预热未完成），此处从 NovelSelBoxCache 取；
    // 取到则用带坐标的读者页替换，供选字/搜索/朗读高亮；取不到则退回原页（此时选字暂不可用，正文正常）。
    val renderReaderPage = remember(readerPage, traditional, selWarmed) {
        val rp = readerPage
        if (rp == null) null
        else if (rp.fragments.isEmpty() || rp.fragments.all { it.block.charBoxes.isNotEmpty() }) rp
        else {
            val rebuilt = rp.fragments.map { frag ->
                val b = frag.block
                val boxes = if (b.text.isEmpty()) emptyList() else NovelSelBoxCache.get(
                    NovelSelBoxCache.key(
                        page.chapterIndex, b.start, b.text, b.indent, b.isTitle,
                        contentWidthPx, fontSizePx, traditional,
                    ),
                ) ?: emptyList()
                if (boxes.isEmpty()) frag else frag.copy(block = b.copy(charBoxes = boxes))
            }
            rp.copy(fragments = rebuilt)
        }
    }
    BoxWithConstraints(modifier.clipToBounds()) {
        val containerWidthPx = constraints.maxWidth
        // 正文排版宽度必须与实测量宽严格一致（否则行边界重排、左右边距不对称、整页偏左上）。
        // 用 contentWidthPx（= 分页时的 usableWidthPx），并把它在容器里水平居中：左右边距相等。
        val textWidthPx = if (contentWidthPx > 0f) contentWidthPx.toInt() else containerWidthPx
        val leftPadPx = ((containerWidthPx - textWidthPx) / 2).coerceAtLeast(0)
        // 实测正文可视高度，回填给分页用（只在翻页模式、首屏测量时上报，避免每页重复写状态）。
        val maxH = constraints.maxHeight
        remember(maxH, containerWidthPx, textWidthPx) {
            if (maxH > 0) onMeasureContentHeight?.invoke(maxH.toFloat())
            Unit
        }
        // 照搬 legado 选字内核：把当前页逐字坐标建成 TextPage，长按命中字、拖动扩展选区。
        // 选区状态必须带页标识做 key：HorizontalPager 换章/翻页会复用同一个 composable，
        // 无 key 时旧选区残留 → 换章后正文仍显示蓝色高亮。带 key 后换页自动重置。
        val selPageKey = Triple(page.chapterIndex, page.startOffset, readerPage)
        var selStart by remember(selPageKey) { mutableStateOf<TextPos?>(null) }
        var selEnd by remember(selPageKey) { mutableStateOf<TextPos?>(null) }
        var showMenu by remember(selPageKey) { mutableStateOf(false) }
        // 坐标同源版：选字索引直接读排版阶段存的 charBoxes，不再二次 measure。
        // 只依赖 readerPage（charBoxes/baseTop 已随排版生成）与 leftPadPx。
        val selIndex = remember(readerPage, leftPadPx, selWarmed) {
            buildSelectionIndex(renderReaderPage ?: readerPage, leftPadPx)
        }
        // 当前选中的文本（页内闭环，供手柄拖动与浮动菜单使用）。
        val selText = remember(selStart, selEnd, selIndex) {
            val s = selStart; val e = selEnd
            if (s != null && e != null) selIndex.selectedText(s, e).trim() else ""
        }
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(selIndex) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { off ->
                            showMenu = false
                            val p = selIndex.hit(off.x, off.y)
                            selStart = p; selEnd = p
                        },
                        onDrag = { change, _ ->
                            val p = selIndex.hit(change.position.x, change.position.y)
                            if (p != null) selEnd = p
                            change.consume()
                        },
                        onDragEnd = {
                            // pointerInput 的 key 是 selIndex（拖动中不变），lambda 捕获的 selText 是组合时快照 ""，
                            // 直接读 MutableState 实时值判断，否则 showMenu 永远不置 true、手柄与菜单不出现。
                            val s = selStart
                            val e = selEnd
                            if (s != null && e != null) showMenu = true
                        },
                        onDragCancel = {},
                    )
                }
                .drawBehind {
                    // 书内搜索命中：黄色高亮（与选字蓝框独立，坐标同源）
                    // charBoxes 基于显示层文本（已转繁体），故查询词需同样转换后才能匹配
                    val displayQuery = if (traditional) VariantEngine.toTraditional(searchQuery) else searchQuery
                    if (displayQuery.isNotEmpty()) {
                        for (r in selIndex.searchRects(displayQuery)) {
                            drawRect(
                                color = Color(0x66FFC107),
                                topLeft = Offset(r[0], r[1]),
                                size = Size(r[2] - r[0], r[3] - r[1]),
                            )
                        }
                    }
                    // 朗读逐字高亮：橙色（坐标同源，按段 blockStart 匹配 charBoxes，与选字/搜索独立）
                    if (aloudPos != null) {
                        val ap = aloudPos
                        for (frag in (renderReaderPage ?: readerPage).fragments) {
                            val block = frag.block
                            if (block.start != ap.blockStart) continue
                            for (box in block.charBoxes) {
                                if (box.charIndex < ap.charStart || box.charIndex >= ap.charEnd) continue
                                val line = block.lines.getOrNull(box.lineIndex) ?: continue
                                val y = frag.top + (line.top - frag.sourceTop) + block.baseTop
                                drawRect(
                                    color = Color(0x66FF9800),
                                    topLeft = Offset(leftPadPx + box.left, y),
                                    size = Size(box.right - box.left, line.height),
                                )
                            }
                        }
                    }
                    val s = selStart; val e = selEnd
                    if (s != null && e != null) {
                        // 按行合并连续字，避免逐字矩形叠加产生的阶梯错层。
                        for (r in selIndex.selectionRowRects(s, e)) {
                            drawRect(
                                color = Color(0x6633B5E5),
                                topLeft = Offset(r[0], r[1]),
                                size = Size(r[2] - r[0], r[3] - r[1]),
                            )
                        }
                    }
                },
        ) {
            for (frag in (renderReaderPage ?: readerPage).fragments) {
                val block = frag.block
                val shown = novelDisplay(block.text, block.indent, traditional)
                val style = novelStyle(baseStyle, block.isTitle)
                val fragHeightPx = frag.height.toInt().coerceAtLeast(1)
                val sourceTopPx = frag.sourceTop.toInt()
                val topPx = frag.top.toInt()
                val blockHeightPx = block.height.toInt().coerceAtLeast(1)
                // fragment 行窗口：宽度固定 textWidthPx 并水平居中（leftPadPx），高度锁定 = frag.height，裁切。
                Box(
                    Modifier
                        .offset { IntOffset(leftPadPx, topPx) }
                        .width(with(density) { textWidthPx.toDp() })
                        .height(with(density) { fragHeightPx.toDp() })
                        .clipToBounds(),
                ) {
                    Layout(
                        content = { Text(text = shown, style = style) },
                    ) { measurables, _ ->
                        val pl = measurables[0].measure(Constraints.fixed(textWidthPx, blockHeightPx))
                        layout(textWidthPx, fragHeightPx) {
                            pl.place(x = 0, y = -sourceTopPx)
                        }
                    }
                }
            }
            // 选区可拖手柄 + 浮动小菜单（页内坐标闭环，不遮挡整屏、不遮挡正文）。
            val s = selStart; val e = selEnd
            if (showMenu && s != null && e != null) {
                val anchors = selIndex.handleAnchors(s, e)
                if (anchors != null) {
                    val anchorsState = androidx.compose.runtime.rememberUpdatedState(anchors)
                    val handleDp = 16.dp
                    val handlePx = with(density) { handleDp.toPx() }
                    val half = handlePx / 2f
                    // 起点手柄（可拖动改 selStart）。
                    Box(
                        Modifier
                            .offset { IntOffset(anchors[0].roundToInt() - half.roundToInt(), anchors[1].roundToInt() - half.roundToInt()) }
                            .size(handleDp)
                            .clip(RoundedCornerShape(50))
                            .background(Color(0xFF1976D2))
                            .pointerInput(selIndex) {
                                detectDragGestures(
                                    onDragStart = {},
                                    onDrag = { change, _ ->
                                        // change.position 相对手柄 Box 左上角；手柄页坐标基准 = anchors - half。
                                        val a = anchorsState.value
                                        val p = selIndex.hit(
                                            a[0] - half + change.position.x,
                                            a[1] - half + change.position.y,
                                        )
                                        if (p != null) selStart = p
                                        change.consume()
                                    },
                                    onDragEnd = {},
                                    onDragCancel = {},
                                )
                            },
                    )
                    // 终点手柄（可拖动改 selEnd）。
                    Box(
                        Modifier
                            .offset { IntOffset(anchors[2].roundToInt() - half.roundToInt(), anchors[3].roundToInt() - half.roundToInt()) }
                            .size(handleDp)
                            .clip(RoundedCornerShape(50))
                            .background(Color(0xFF1976D2))
                            .pointerInput(selIndex) {
                                detectDragGestures(
                                    onDragStart = {},
                                    onDrag = { change, _ ->
                                        // change.position 相对手柄 Box 左上角；手柄页坐标基准 = anchors - half。
                                        val a = anchorsState.value
                                        val p = selIndex.hit(
                                            a[2] - half + change.position.x,
                                            a[3] - half + change.position.y,
                                        )
                                        if (p != null) selEnd = p
                                        change.consume()
                                    },
                                    onDragEnd = {},
                                    onDragCancel = {},
                                )
                            },
                    )
                    // 浮动小菜单：优先显示在选区下方，空间不足则上方；水平方向 clamp 在页宽内。
                    // 固定菜单宽度并用真实像素做 clamp，避免按写死的 228f 估算导致右侧越界。
                    val menuWidthDp = 320.dp
                    val menuWidthPx = with(density) { menuWidthDp.toPx() }
                    val menuH = 44f
                    val below = anchors[3] + 12f
                    val menuTop = if (below + menuH <= maxH) below else (anchors[1] - menuH - 12f).coerceAtLeast(0f)
                    val menuLeft = anchors[0].roundToInt().coerceIn(
                        0,
                        (containerWidthPx - menuWidthPx).coerceAtLeast(0f).roundToInt(),
                    )
                    Row(
                        Modifier
                            .width(menuWidthDp)
                            .offset { IntOffset(menuLeft, menuTop.roundToInt()) }
                            .background(Color(0xEE263238), RoundedCornerShape(8.dp))
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = "复制", color = Color.White, fontSize = 14.sp,
                            modifier = Modifier
                                .weight(1f)
                                .clickable {
                                    if (selText.isNotEmpty()) onCopy(selText)
                                    showMenu = false
                                }
                                .padding(vertical = 8.dp),
                        )
                        Text(
                            text = "查询", color = Color.White, fontSize = 14.sp,
                            modifier = Modifier
                                .weight(1f)
                                .clickable {
                                    if (selText.isNotEmpty()) onSearch(selText)
                                    showMenu = false
                                }
                                .padding(vertical = 8.dp),
                        )
                        Text(
                            text = "加为替换", color = Color.White, fontSize = 14.sp,
                            modifier = Modifier
                                .weight(1f)
                                .clickable {
                                    if (selText.isNotEmpty()) onAddBlock(selText)
                                    showMenu = false
                                }
                                .padding(vertical = 8.dp),
                        )
                        Text(
                            text = "加书签", color = Color.White, fontSize = 14.sp,
                            modifier = Modifier
                                .weight(1f)
                                .clickable {
                                    if (selText.isNotEmpty()) onAddBookmark(selText)
                                    showMenu = false
                                }
                                .padding(vertical = 8.dp),
                        )
                    }
                }
            }
        }
    }
}

/** 兜底整页渲染（空章/旧数据）：无图片直接一个 Text；含图片则拆图文段（图片本身不参与测量，属罕见边界）。 */
@Composable
private fun TextRender(
    text: String,
    style: TextStyle,
    imgRegex: Regex,
    context: android.content.Context,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        if (!imgRegex.containsMatchIn(text)) {
            Text(text = text, style = style)
            return@Column
        }
        var last = 0
        for (m in imgRegex.findAll(text)) {
            if (m.range.first > last) {
                val seg = text.substring(last, m.range.first)
                if (seg.isNotBlank()) Text(text = seg, style = style)
            }
            val ref = m.groupValues[2].ifBlank { m.groupValues[4] }
            Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                coil3.compose.AsyncImage(model = imageModel(context, ref), contentDescription = null, modifier = Modifier.fillMaxWidth())
            }
            last = m.range.last + 1
        }
        if (last < text.length) {
            val seg = text.substring(last)
            if (seg.isNotBlank()) Text(text = seg, style = style)
        }
    }
}

private fun imageModel(context: android.content.Context, ref: String): Any {
    val trimmed = ref.trim().trim('"', '\'')
    return when {
        trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true) -> trimmed
        trimmed.startsWith("content://", true) -> android.net.Uri.parse(trimmed)
        trimmed.startsWith("file://", true) -> trimmed.removePrefix("file://")
        else -> {
            val f = java.io.File(trimmed)
            if (f.isAbsolute && f.exists()) f else java.io.File(context.filesDir, "library/${trimmed.trimStart('/')}")
        }
    }
}

/**
 * 小说阅读设置（独立页面）：从阅读器底部控制栏的「设置」按钮进入，不再用底部弹层。
 * 顶部固定「本书独立设置」与本页排版信息，下面按分组切换，一屏只看一组，滚动量比原来折叠式少一半。
 */
@Composable
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
private fun NovelSettingsScreen(
    show: Boolean,
    ns: NovelSettings,
    store: SettingsStore,
    bookId: Long,
    pageCapacity: Int,
    totalPages: Int,
    onOpenTtsSettings: () -> Unit = {},
    onBack: () -> Unit,
) {
    if (!show) return
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    // 朗读配置在独立的朗读设置页里改；这里只显示当前生效配置名
    val activeTtsProfile by store.activeTtsProfile.collectAsState(com.yg.comic.tts.TtsProfile())
    val overrides by store.novelOverrides.collectAsState(initial = emptyMap())
    val hasOverride = overrides.containsKey(bookId)

    // 所有修改都走这里：本书独立时写覆盖表，否则写全局默认。
    fun apply(newNs: NovelSettings) {
        scope.launch {
            if (hasOverride) store.setNovelBookOverride(bookId, newNs)
            else store.setNovelSettingsAll(newNs)
        }
    }

    val pickImage = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            apply(ns.copy(bgImage = uri.toString()))
        }
    }

    val tabs = listOf("外观", "排版", "字体", "翻页", "文本", "朗读")
    var tab by remember { mutableIntStateOf(0) }

    // 设置页打开时拦截系统返回：先关设置页回到小说内部，而不是直接 pop 退回书架。
    androidx.activity.compose.BackHandler(enabled = show) { onBack() }

    Scaffold { inner ->
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                // 吃 Scaffold 顶部 inset（状态栏），避免标题被状态栏压住；底部留 24dp。
                .padding(top = inner.calculateTopPadding())
                .padding(bottom = 24.dp)
        ) {
            LargeTitle(title = "小说阅读设置", onBack = onBack)

            Text(
                "当前排版 · 每页约 $pageCapacity 字 · 全文 $totalPages 页",
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 2.dp, bottom = 8.dp),
            )

            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                BasicComponent(
                    title = "本书独立设置",
                    summary = if (hasOverride) "只改这本书，不跟随全局默认" else "跟随全局默认，改动会应用到所有书",
                    endActions = {
                        Switch(checked = hasOverride, onCheckedChange = { on ->
                            scope.launch {
                                if (on) store.setNovelBookOverride(bookId, ns)
                                else store.setNovelBookOverride(bookId, null)
                            }
                        })
                    },
                )
            }

            TabRow(
                tabs = tabs,
                selectedTabIndex = tab,
                onTabSelected = { tab = it },
                modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 8.dp),
            )

            when (tab) {
                // ===== 外观 =====
                0 -> Column {
                    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                        Column {
                            Text(
                                "背景预设",
                                style = MiuixTheme.textStyles.body2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.padding(start = 16.dp, top = 10.dp, bottom = 6.dp),
                            )
                            val currentTheme = NovelThemes.match(ns.textColor, ns.background)
                            val customThemes by store.novelCustomThemes.collectAsState(initial = emptyList())
                            androidx.compose.foundation.layout.FlowRow(
                                Modifier.fillMaxWidth().padding(horizontal = 14.dp).padding(bottom = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                NovelThemes.PRESETS.forEach { theme ->
                                    val selected = theme.id == currentTheme
                                    Box(
                                        Modifier
                                            .size(64.dp, 44.dp)
                                            .clip(RoundedCornerShape(14.dp))
                                            .then(
                                                if (selected) Modifier.border(
                                                    2.dp, MiuixTheme.colorScheme.primary, RoundedCornerShape(14.dp),
                                                ) else Modifier.border(
                                                    1.dp, MiuixTheme.colorScheme.onSurface.copy(alpha = 0.12f),
                                                    RoundedCornerShape(14.dp),
                                                )
                                            )
                                            .background(Color(theme.background))
                                            .clickable {
                                                apply(ns.copy(background = theme.background, textColor = theme.textColor))
                                            },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(theme.name, color = Color(theme.textColor), fontSize = 11.sp, maxLines = 1)
                                    }
                                }
                                // 用户自定义预设：点击套用，长按删除
                                customThemes.forEach { (tc, bg) ->
                                    val selected = (tc and 0xFFFFFFFFL) == (ns.textColor and 0xFFFFFFFFL) &&
                                        (bg and 0xFFFFFFFFL) == (ns.background and 0xFFFFFFFFL)
                                    var delConfirm by remember { mutableStateOf(false) }
                                    Box(
                                        Modifier
                                            .size(64.dp, 44.dp)
                                            .clip(RoundedCornerShape(14.dp))
                                            .then(
                                                if (selected) Modifier.border(
                                                    2.dp, MiuixTheme.colorScheme.primary, RoundedCornerShape(14.dp),
                                                ) else Modifier.border(
                                                    1.dp, MiuixTheme.colorScheme.onSurface.copy(alpha = 0.12f),
                                                    RoundedCornerShape(14.dp),
                                                )
                                            )
                                            .background(Color(bg))
                                            .combinedClickable(
                                                onClick = { apply(ns.copy(background = bg, textColor = tc)) },
                                                onLongClick = { delConfirm = true },
                                            ),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text("自定义", color = Color(tc), fontSize = 11.sp, maxLines = 1)
                                    }
                                    if (delConfirm) {
                                        OverlayDialog(
                                            show = true,
                                            title = "删除这个预设？",
                                            onDismissRequest = { delConfirm = false },
                                        ) {
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                                TextButton(text = "取消", onClick = { delConfirm = false }, modifier = Modifier.weight(1f))
                                                TextButton(
                                                    text = "删除",
                                                    onClick = {
                                                        scope.launch { store.removeNovelCustomTheme(tc, bg) }
                                                        delConfirm = false
                                                    },
                                                    modifier = Modifier.weight(1f),
                                                )
                                            }
                                        }
                                    }
                                }
                                // ＋ 保存当前配色为预设
                                Box(
                                    Modifier
                                        .size(64.dp, 44.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .border(1.dp, MiuixTheme.colorScheme.onSurface.copy(alpha = 0.25f), RoundedCornerShape(14.dp))
                                        .clickable {
                                            scope.launch { store.addNovelCustomTheme(ns.textColor, ns.background) }
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        Icons.Filled.Add, contentDescription = "保存当前配色为预设",
                                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.size(22.dp),
                                    )
                                }
                            }
                        }
                    }

                    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Column {
                            val recentBg by store.novelRecentBg.collectAsState(initial = emptyList())
                            val recentText by store.novelRecentText.collectAsState(initial = emptyList())
                            ColorPaletteRow(
                                label = "底色",
                                value = ns.background,
                                presets = BG_PALETTE,
                                recents = recentBg,
                                scope = scope,
                            ) { picked, keep ->
                                apply(ns.copy(background = picked))
                                if (keep) scope.launch { store.addNovelRecentBg(picked) }
                            }
                            HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                            ColorPaletteRow(
                                label = "文字色",
                                value = ns.textColor,
                                presets = TEXT_PALETTE,
                                recents = recentText,
                                scope = scope,
                            ) { picked, keep ->
                                apply(ns.copy(textColor = picked))
                                if (keep) scope.launch { store.addNovelRecentText(picked) }
                            }
                            HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Button(onClick = {
                                    pickImage.launch(androidx.activity.result.PickVisualMediaRequest(
                                        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly))
                                }) {
                                    Text(if (ns.bgImage.isBlank()) "选择背景图" else "更换背景图")
                                }
                                if (ns.bgImage.isNotBlank()) {
                                    Spacer(Modifier.width(8.dp))
                                    Button(onClick = { apply(ns.copy(bgImage = "")) }) { Text("清除") }
                                }
                            }
                            if (ns.bgImage.isNotBlank()) {
                                NumSlider("图片模糊", ns.bgImageBlur, 0f..40f, { "${it.toInt()}" }) {
                                    apply(ns.copy(bgImageBlur = it))
                                }
                                NumSlider("底色遮罩", ns.bgImageAlpha * 100f, 0f..100f, { "${it.toInt()}%" }) {
                                    apply(ns.copy(bgImageAlpha = (it / 100f).coerceIn(0f, 1f)))
                                }
                                Text(
                                    "遮罩越重字越清楚、图越淡；0% 是原图直铺。",
                                    style = MiuixTheme.textStyles.footnote1,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp),
                                )
                            }
                        }
                    }
                }

                // ===== 排版 =====
                1 -> Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    Column {
                        NumSlider("字号", ns.fontSize, 12f..96f, { "${it.toInt()}" }) { apply(ns.copy(fontSize = it)) }
                        NumSlider("行距", ns.lineHeightMul, 1.0f..5.0f, { String.format("%.1f", it) }) { apply(ns.copy(lineHeightMul = it)) }
                        NumSlider("字距", ns.letterSpacing, 0f..20f, { String.format("%.1f", it) }) { apply(ns.copy(letterSpacing = it)) }
                        NumSlider("段距", ns.paragraphSpacing, 0f..120f, { "${it.toInt()}" }) { apply(ns.copy(paragraphSpacing = it)) }
                        NumSlider("左右边距", ns.sideMargin, 0f..120f, { "${it.toInt()}" }) { apply(ns.copy(sideMargin = it)) }
                        NumSlider("上下边距", ns.verticalMargin, 0f..120f, { "${it.toInt()}" }) { apply(ns.copy(verticalMargin = it)) }
                        HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                        SwitchRow("首行缩进", ns.indentFirstLine) { apply(ns.copy(indentFirstLine = it)) }
                        SwitchRow("自动分段", ns.autoParagraph) { apply(ns.copy(autoParagraph = it)) }
                    }
                }

                // ===== 字体 =====
                2 -> Column {
                    TabRow(
                        tabs = NovelWeight.entries.map { it.label },
                        selectedTabIndex = NovelWeight.entries.indexOf(ns.fontWeight).coerceAtLeast(0),
                        onTabSelected = { apply(ns.copy(fontWeight = NovelWeight.entries[it])) },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    )
                    Spacer(Modifier.height(10.dp))
                    TabRow(
                        tabs = NovelFont.entries.map { it.label },
                        selectedTabIndex = NovelFont.entries.indexOf(ns.font).coerceAtLeast(0),
                        onTabSelected = { apply(ns.copy(font = NovelFont.entries[it])) },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    )
                }

                // ===== 翻页 =====
                3 -> TabRow(
                    tabs = PageAnimation.entries.map { it.label },
                    selectedTabIndex = PageAnimation.entries.indexOf(ns.animation).coerceAtLeast(0),
                    onTabSelected = { apply(ns.copy(animation = PageAnimation.entries[it])) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                )

                // ===== 文本 =====
                4 -> TabRow(
                    tabs = ChineseVariant.entries.map { it.label },
                    selectedTabIndex = ChineseVariant.entries.indexOf(ns.variant).coerceAtLeast(0),
                    onTabSelected = { apply(ns.copy(variant = ChineseVariant.entries[it])) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                )

                // ===== 朗读 =====
                else -> Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    Column {
                        BasicComponent(
                            title = "当前朗读配置",
                            summary = activeTtsProfile.name,
                        )
                        HorizontalDivider(Modifier.padding(start = 16.dp))
                        BasicComponent(
                            title = "前往朗读设置",
                            summary = "引擎 / 服务 / 音色 / 试听都在那一页",
                            onClick = onOpenTtsSettings,
                            endActions = {
                                Icon(
                                    Icons.Filled.ChevronRight, contentDescription = null,
                                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                            },
                        )
                    }
                }
            }
        }
    }
}

/** 十六进制颜色输入行：#RRGGBB / #AARRGGBB，输入合法才生效。 */
@Composable
private fun HexColorRow(label: String, value: Long, onApply: (Long) -> Unit) {
    var text by remember(value) { mutableStateOf(String.format("#%06X", value and 0xFFFFFF)) }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = MiuixTheme.textStyles.body2.fontSize, modifier = Modifier.width(96.dp))
        Box(
            Modifier.size(28.dp).clip(RoundedCornerShape(8.dp))
                .background(Color(value))
                .border(1.dp, MiuixTheme.colorScheme.onSurface.copy(alpha = 0.2f), RoundedCornerShape(8.dp)),
        )
        Spacer(Modifier.width(10.dp))
        androidx.compose.material3.OutlinedTextField(
            value = text,
            onValueChange = { t ->
                text = t
                val hex = t.removePrefix("#")
                val parsed = when (hex.length) {
                    6 -> hex.toLongOrNull(16)?.let { 0xFF000000L or it }
                    8 -> hex.toLongOrNull(16)
                    else -> null
                }
                if (parsed != null) onApply(parsed)
            },
            singleLine = true,
            label = { Text("颜色") },
            modifier = Modifier.weight(1f),
        )
    }
}

/** 底色调色盘预设（偏纸感/护眼系深~浅） */
private val BG_PALETTE = listOf(
    0xFF2B2B2BL, 0xFF1A1713L, 0xFF101418L, 0xFF243024L, 0xFF2A2E3AL,
    0xFFFFFFFFL, 0xFFF5F1E8L, 0xFFE3EFE0L, 0xFFE6EAF2L, 0xFFF0E4CCL,
    0xFFFBE7C6L, 0xFFF6D6D6L, 0xFFD9E8F5L, 0xFFEADFF2L, 0xFF2E2A24L,
)
/** 文字色调色盘预设 */
private val TEXT_PALETTE = listOf(
    0xFFCFC8BCL, 0xFFFFFFFFL, 0xFF2B2B2BL, 0xFF3E3226L, 0xFF243024L,
    0xFF5B4636L, 0xFF1A1713L, 0xFF7A6A55L, 0xFF4A5A6AL, 0xFF6A3B3BL,
    0xFF8A6D3BL, 0xFF3B5A3BL, 0xFF3B3B6AL, 0xFF6A3B5AL, 0xFF9AA0A6L,
)

/** 调色盘中一格色块：选中态描边 */
@Composable
private fun ColorSwatch(color: Long, selected: Boolean, size: Dp = 34.dp, onClick: () -> Unit) {
    val shape = RoundedCornerShape(9.dp)
    Box(
        Modifier
            .size(size)
            .clip(shape)
            .background(Color(color))
            .then(
                if (selected) Modifier.border(2.dp, MiuixTheme.colorScheme.primary, shape)
                else Modifier.border(1.dp, MiuixTheme.colorScheme.onSurface.copy(alpha = 0.15f), shape)
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            Icon(
                Icons.Filled.Check, contentDescription = null,
                tint = if (isLight(color)) Color.Black else Color.White,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/** 判断颜色偏亮 → 决定对勾/文字用黑还是白 */
private fun isLight(argb: Long): Boolean {
    val r = ((argb shr 16) and 0xFF) / 255f
    val g = ((argb shr 8) and 0xFF) / 255f
    val b = (argb and 0xFF) / 255f
    return (0.299f * r + 0.587f * g + 0.114f * b) > 0.6f
}

/**
 * 颜色一行（清爽版）：左标签，右侧当前色大色块 + 十六进制。
 * 点色块直接弹调色盘；调色盘里下方才放预设色 / 最近色，界面不再堆一堆色卡。
 */
@Composable
private fun ColorPaletteRow(
    label: String,
    value: Long,
    presets: List<Long>,
    recents: List<Long>,
    scope: kotlinx.coroutines.CoroutineScope,
    onPick: (color: Long, remember: Boolean) -> Unit,
) {
    var showPicker by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = MiuixTheme.textStyles.body2.fontSize, color = MiuixTheme.colorScheme.onSurface)
        Spacer(Modifier.weight(1f))
        Text(
            String.format("#%06X", value and 0xFFFFFF),
            fontSize = MiuixTheme.textStyles.footnote1.fontSize,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.width(10.dp))
        // 当前色大色块：点击开调色盘
        Box(
            Modifier
                .size(52.dp, 32.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(Color(value))
                .border(1.dp, MiuixTheme.colorScheme.onSurface.copy(alpha = 0.2f), RoundedCornerShape(9.dp))
                .clickable { showPicker = true },
        )
    }
    if (showPicker) {
        ColorPickerDialog(
            initial = value,
            presets = presets,
            recents = recents,
            onDismiss = { showPicker = false },
        ) { picked, remember ->
            onPick(picked, remember)
            showPicker = false
        }
    }
}

/**
 * 自定义取色盘：色相条 + 饱和度/明暗方块 + 实时预览 + 预设色行 + 最近色行 + 「记住」开关。
 * 用 HSV 模型画，拖动/点击实时取色。
 */
@Composable
private fun ColorPickerDialog(
    initial: Long,
    presets: List<Long>,
    recents: List<Long>,
    onDismiss: () -> Unit,
    onConfirm: (color: Long, remember: Boolean) -> Unit,
) {
    val hsv = remember {
        val h = FloatArray(3)
        android.graphics.Color.colorToHSV(initial.toInt(), h)
        FloatArray(3) { h[it] }
    }
    var curHsv by remember { mutableStateOf(hsv) }
    var rememberColor by remember { mutableStateOf(true) }
    val curColor = remember(curHsv) { Color(android.graphics.Color.HSVToColor(curHsv)) }
    val curLong = remember(curColor) { curColor.toArgb().toLong() and 0xFFFFFFFFL }

    OverlayDialog(
        show = true,
        title = "自定义颜色",
        onDismissRequest = onDismiss,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
            // 预览
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(curColor)
                    .border(1.dp, MiuixTheme.colorScheme.onSurface.copy(alpha = 0.2f), RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    String.format("#%06X", curLong and 0xFFFFFF),
                    color = if (isLight(curLong)) Color.Black else Color.White,
                    fontSize = 14.sp,
                )
            }
            Spacer(Modifier.height(12.dp))
            // 饱和度/明暗方块
            SaturationValueBox(
                hue = curHsv[0],
                sat = curHsv[1],
                value = curHsv[2],
                modifier = Modifier.fillMaxWidth().height(140.dp),
            ) { s, v ->
                curHsv = floatArrayOf(curHsv[0], s, v)
            }
            Spacer(Modifier.height(10.dp))
            // 色相条
            HueBar(hue = curHsv[0], modifier = Modifier.fillMaxWidth().height(24.dp)) { hue ->
                curHsv = floatArrayOf(hue, curHsv[1], curHsv[2])
            }
            Spacer(Modifier.height(12.dp))
            // 预设色行（点击直接把取色盘切到该色）
            Text("预设色", fontSize = MiuixTheme.textStyles.footnote1.fontSize, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            Spacer(Modifier.height(6.dp))
            androidx.compose.foundation.layout.FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                presets.forEach { c ->
                    ColorSwatch(c, selected = (c and 0xFFFFFFFFL) == curLong) {
                        val h = FloatArray(3)
                        android.graphics.Color.colorToHSV(c.toInt(), h)
                        curHsv = floatArrayOf(h[0], h[1], h[2])
                    }
                }
            }
            if (recents.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text("最近使用", fontSize = MiuixTheme.textStyles.footnote1.fontSize, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                Spacer(Modifier.height(6.dp))
                androidx.compose.foundation.layout.FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    recents.forEach { c ->
                        ColorSwatch(c, selected = (c and 0xFFFFFFFFL) == curLong) {
                            val h = FloatArray(3)
                            android.graphics.Color.colorToHSV(c.toInt(), h)
                            curHsv = floatArrayOf(h[0], h[1], h[2])
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = rememberColor, onCheckedChange = { rememberColor = it })
                Spacer(Modifier.width(10.dp))
                Text("记住这个颜色", fontSize = MiuixTheme.textStyles.body2.fontSize, color = MiuixTheme.colorScheme.onSurface)
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(text = "取消", onClick = onDismiss, modifier = Modifier.weight(1f))
                TextButton(
                    text = "使用",
                    onClick = { onConfirm(curLong, rememberColor) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/** HSV 饱和度(S 横)×明度(V 纵) 选择方块 */
@Composable
private fun SaturationValueBox(
    hue: Float,
    sat: Float,
    value: Float,
    modifier: Modifier = Modifier,
    onChange: (s: Float, v: Float) -> Unit,
) {
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    Box(
        modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, 1f, 1f))))
            .background(
                androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(Color.White, Color.Transparent))
            )
            .background(
                androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Transparent, Color.Black))
            )
            .onSizeChanged { boxSize = it }
            .pointerInput(Unit) {
                detectTapGestures { off ->
                    if (boxSize.width > 0 && boxSize.height > 0) {
                        onChange(
                            (off.x / boxSize.width).coerceIn(0f, 1f),
                            (off.y / boxSize.height).coerceIn(0f, 1f),
                        )
                    }
                }
            },
    ) {
        // 指示点
        if (boxSize.width > 0) {
            val cx = sat * boxSize.width
            val cy = value * boxSize.height
            Box(
                Modifier
                    .size(20.dp)
                    .offset { androidx.compose.ui.unit.IntOffset((cx - 20.dp.toPx() / 2).toInt(), (cy - 20.dp.toPx() / 2).toInt()) }
                    .border(2.dp, Color.White, androidx.compose.foundation.shape.CircleShape)
                    .background(Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, sat, value))), androidx.compose.foundation.shape.CircleShape),
            )
        }
    }
}

/** 色相条 */
@Composable
private fun HueBar(hue: Float, modifier: Modifier = Modifier, onChange: (hue: Float) -> Unit) {
    var w by remember { mutableStateOf(0) }
    val hueColors = remember {
        (0..360 step 60).map { Color(android.graphics.Color.HSVToColor(floatArrayOf(it.toFloat(), 1f, 1f))) }
    }
    Box(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(androidx.compose.ui.graphics.Brush.horizontalGradient(hueColors))
            .onSizeChanged { w = it.width }
            .pointerInput(Unit) {
                detectTapGestures { off ->
                    if (w > 0) onChange((off.x / w).coerceIn(0f, 1f) * 360f)
                }
            },
    ) {
        if (w > 0) {
            Box(
                Modifier
                    .offset { androidx.compose.ui.unit.IntOffset(((hue / 360f) * w - 4.dp.toPx()).toInt(), 0) }
                    .width(8.dp).fillMaxHeight()
                    .background(Color.White, RoundedCornerShape(4.dp)),
            )
        }
    }
}

@Composable
private fun NumSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, format: (Float) -> String, onChange: (Float) -> Unit) {
    // 拖动中只更新本地显示值，不触发重排；松手(onValueChangeFinished)才写设置 → 不卡
    var local by remember(value) { mutableStateOf(value) }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, fontSize = MiuixTheme.textStyles.body2.fontSize, color = MiuixTheme.colorScheme.onSurface)
            Spacer(Modifier.weight(1f))
            Text(format(local), fontSize = MiuixTheme.textStyles.body2.fontSize, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
        Slider(
            value = local,
            onValueChange = { local = it },
            onValueChangeFinished = { onChange(local) },
            valueRange = range,
        )
    }
}

@Composable
private fun SegRow(label: String, labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    ReaderSegRow(label = label, labels = labels, selected = selected, onSelect = onSelect)
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Text(label, modifier = Modifier.weight(1f), fontSize = MiuixTheme.textStyles.body2.fontSize)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun ChapterListSheet(
    show: Boolean,
    chapters: List<TxtLive.Chapter>,
    currentChapterIndex: Int,
    reversed: Boolean,
    volumeFlags: List<Boolean> = emptyList(),
    volumeNames: List<String> = emptyList(),
    order: List<Int> = emptyList(),
    smartSort: Boolean = false,
    onSmartSortChange: (Boolean) -> Unit = {},
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    // 反序/智能排序只改抽屉展示顺序与点选映射：内部 currentChapterIndex 仍是原始章号，saveProgress 语义不变。
    // order 为空（未开智能排序或尚未构建）时退回原来的正反序映射，行为与旧版一致。
    val displayOrder = if (order.size == chapters.size) order else chapters.indices.toList().let { if (reversed) it.reversed() else it }
    // 卷标题只当分组标题：不占「章」数、不可点击；标题里按可读章数统计，用户数得对得上。
    val readableCount = if (volumeFlags.size == chapters.size) volumeFlags.count { !it } else chapters.size

    // 按卷分组：书名目录里「第三卷 扬名修魔海 第一百四十一章」这类前缀已被剥进卷名，
    // 连续同一卷的章归一组，组头可折叠；无卷的章归到无头分组（老书/短篇不显示空标题）。
    data class TocSection(val name: String, val indices: List<Int>)
    val sections = remember(show, displayOrder, volumeFlags, volumeNames) {
        val res = ArrayList<TocSection>()
        var curName = "__init__"
        var bucket = ArrayList<Int>()
        fun flush() {
            if (bucket.isNotEmpty()) res.add(TocSection(if (curName == "__init__") "" else curName, bucket.toList()))
            bucket = ArrayList()
        }
        for (ci in displayOrder) {
            val isVol = volumeFlags.getOrNull(ci) == true
            val name = volumeNames.getOrNull(ci).orEmpty()
            if (isVol) {
                flush()
                curName = chapters.getOrNull(ci)?.title.orEmpty().ifBlank { name }
                continue
            }
            if (name != curName) { flush(); curName = name }
            bucket.add(ci)
        }
        flush()
        res
    }
    // 默认只展开当前章所在的那一卷，其余收起——2000+ 章的目录一屏能扫完。
    val expanded = remember(show, sections, currentChapterIndex) {
        mutableStateMapOf<Int, Boolean>().apply {
            sections.forEachIndexed { i, s -> put(i, s.indices.contains(currentChapterIndex)) }
        }
    }
    // 打开目录直接落到当前章（折叠后列表更短，不滚就等于每次从头翻）
    val listState = rememberLazyListState()
    val currentFlat = remember(show, sections, currentChapterIndex) {
        var pos = 0
        var found = -1
        sections.forEachIndexed { si, sec ->
            if (sec.name.isNotEmpty()) pos += 1
            val open = sec.name.isEmpty() || sec.indices.contains(currentChapterIndex)
            if (open) {
                val local = sec.indices.indexOf(currentChapterIndex)
                if (local >= 0) found = pos + local
                pos += sec.indices.size
            }
        }
        found
    }
    LaunchedEffect(show, currentFlat) {
        if (show && currentFlat >= 0) listState.scrollToItem(currentFlat)
    }

    OverlayBottomSheet(show = show, title = "章节（$readableCount）", onDismissRequest = onDismiss) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("智能排序", fontSize = MiuixTheme.textStyles.body2.fontSize, modifier = Modifier.weight(1f))
            Switch(checked = smartSort, onCheckedChange = onSmartSortChange)
        }
        Text(
            "开启后按章号理顺，第一章在前；关闭则保持书源原顺序",
            fontSize = MiuixTheme.textStyles.footnote1.fontSize,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        LazyColumn(state = listState, modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
            sections.forEachIndexed { si, sec ->
                if (sec.name.isNotEmpty()) {
                    val open = expanded[si] == true
                    item(key = "vol-$si-${sec.name}") {
                        Row(
                            Modifier.fillMaxWidth()
                                .pointerInput(si) { detectTapGestures { expanded[si] = !open } }
                                .padding(start = 10.dp, end = 12.dp, top = 14.dp, bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(if (open) "▾ " else "▸ ", color = MiuixTheme.colorScheme.primary,
                                fontSize = MiuixTheme.textStyles.body1.fontSize)
                            Text(
                                sec.name,
                                color = MiuixTheme.colorScheme.primary,
                                fontWeight = FontWeight.Medium,
                                fontSize = MiuixTheme.textStyles.body1.fontSize, maxLines = 1,
                                modifier = Modifier.weight(1f),
                            )
                            Text("${sec.indices.size} 章",
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                fontSize = MiuixTheme.textStyles.footnote1.fontSize)
                        }
                        HorizontalDivider()
                    }
                }
                if (sec.name.isEmpty() || expanded[si] == true) {
                    items(sec.indices, key = { "ch-$it-$si" }) { chapterIndex ->
                        val ch = chapters.getOrNull(chapterIndex) ?: return@items
                        val isVolume = volumeFlags.getOrNull(chapterIndex) == true
                        val selected = !isVolume && chapterIndex == currentChapterIndex
                        Row(
                            Modifier.fillMaxWidth()
                                .background(if (selected) MiuixTheme.colorScheme.primary.copy(alpha = 0.12f) else Color.Transparent)
                                .then(
                                    if (isVolume) Modifier
                                    else Modifier.pointerInput(chapterIndex) { detectTapGestures { onSelect(chapterIndex) } }
                                )
                                .padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                ch.title,
                                color = when {
                                    selected -> MiuixTheme.colorScheme.primary
                                    else -> MiuixTheme.colorScheme.onBackground
                                },
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                fontSize = MiuixTheme.textStyles.body1.fontSize, maxLines = 1,
                            )
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}

/** 书签列表：按章锚点定位，点条目跳转、点右侧删除 */
@Composable
private fun BookmarkListSheet(
    show: Boolean,
    bookmarks: List<com.yg.comic.data.BookmarkEntity>,
    onSelect: (com.yg.comic.data.BookmarkEntity) -> Unit,
    onDelete: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    OverlayBottomSheet(show = show, title = "书签（${bookmarks.size}）", onDismissRequest = onDismiss) {
        if (bookmarks.isEmpty()) {
            Text("还没有书签，长按正文选字后可「加书签」", color = MiuixTheme.colorScheme.onBackground,
                modifier = Modifier.fillMaxWidth().padding(16.dp))
        } else {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                items(bookmarks, key = { it.id }) { bm ->
                    Row(
                        Modifier.fillMaxWidth()
                            .pointerInput(bm.id) { detectTapGestures { onSelect(bm) } }
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(bm.chapterTitle.ifBlank { "第 ${bm.chapterIndex + 1} 章" },
                                color = MiuixTheme.colorScheme.onBackground,
                                fontWeight = FontWeight.Medium, fontSize = MiuixTheme.textStyles.body1.fontSize,
                                maxLines = 1)
                            Text(bm.snippet, color = MiuixTheme.colorScheme.onBackground.copy(alpha = 0.6f),
                                fontSize = 13.sp, maxLines = 2)
                        }
                        IconButton(onClick = { onDelete(bm.id) }) {
                            Icon(Icons.Filled.Delete, contentDescription = "删除书签", tint = Color.White)
                        }
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}

/** 换源列表：同一本书来自多个书源时可选其一重新加载目录与正文 */
@Composable
private fun SourceListSheet(
    show: Boolean,
    origins: List<com.yg.comic.source.SourceOrigin>,
    current: Int,
    onSelect: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    OverlayBottomSheet(show = show, title = "换源（${origins.size} 个来源）", onDismissRequest = onDismiss) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
            itemsIndexed(origins) { i, origin ->
                val selected = i == current
                Row(
                    Modifier.fillMaxWidth()
                        .background(if (selected) MiuixTheme.colorScheme.primary.copy(alpha = 0.12f) else Color.Transparent)
                        .pointerInput(i) { detectTapGestures { onSelect(i) } }
                        .padding(horizontal = 12.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            origin.sourceName.ifBlank { "来源 ${i + 1}" },
                            color = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onBackground,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                            fontSize = MiuixTheme.textStyles.body1.fontSize, maxLines = 1,
                        )
                        Text(
                            origin.bookUrl,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            fontSize = MiuixTheme.textStyles.footnote1.fontSize, maxLines = 1,
                        )
                    }
                    if (selected) {
                        Text("当前", color = MiuixTheme.colorScheme.primary,
                            fontSize = MiuixTheme.textStyles.footnote1.fontSize)
                    }
                }
                HorizontalDivider()
            }
        }
    }
}

/** 联网换源：按书名+作者搜所有启用书源得到的候选，选一个切过去 */
@Composable
private fun SwitchSourceSheet(
    show: Boolean,
    loading: Boolean,
    msg: String,
    candidates: List<NovelReaderViewModel.SwitchCandidate>,
    onSelect: (NovelReaderViewModel.SwitchCandidate) -> Unit,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
) {
    OverlayBottomSheet(show = show, title = "联网换源（同名同作者）", onDismissRequest = onDismiss) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (loading) "正在搜索…" else msg,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                modifier = Modifier.weight(1f),
            )
            TextButton(text = if (loading) "搜索中" else "重新搜索", onClick = { if (!loading) onRefresh() })
        }
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 460.dp)) {
            itemsIndexed(candidates) { _, c ->
                Card(
                    Modifier.fillMaxWidth()
                        .pointerInput(c.bookUrl) { detectTapGestures { onSelect(c) } }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.Top) {
                            AsyncImage(
                                model = c.coverUrl.ifBlank { null },
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .width(64.dp)
                                    .height(90.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(MiuixTheme.colorScheme.surfaceVariant),
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    c.name.ifBlank { "未命名" },
                                    color = MiuixTheme.colorScheme.onBackground,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = MiuixTheme.textStyles.title4.fontSize,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                                )
                                if (c.author.isNotBlank()) Text(
                                    "作者：${c.author}",
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    fontSize = MiuixTheme.textStyles.footnote1.fontSize, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val meta = buildString {
                                    if (c.kind.isNotBlank()) append(c.kind)
                                    if (c.wordCount.isNotBlank()) {
                                        if (isNotBlank()) append("  ·  ")
                                        append(c.wordCount)
                                    }
                                }
                                if (meta.isNotBlank()) Text(
                                    meta,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    fontSize = MiuixTheme.textStyles.footnote1.fontSize, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (c.lastChapter.isNotBlank()) Text(
                                    "最新：${c.lastChapter}",
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    fontSize = MiuixTheme.textStyles.footnote1.fontSize, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (c.intro.isNotBlank()) Text(
                            c.intro,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            fontSize = MiuixTheme.textStyles.footnote1.fontSize,
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                        val originLabel = if (c.moreSources.isNotEmpty()) {
                            "来源：${c.sourceName.ifBlank { "未知源" }} 等 ${c.moreSources.size + 1} 个源"
                        } else {
                            "来源：${c.sourceName.ifBlank { "未知源" }}"
                        }
                        Text(
                            originLabel,
                            color = MiuixTheme.colorScheme.primary,
                            fontSize = MiuixTheme.textStyles.footnote1.fontSize, maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                }
            }
        }
    }
}

/** 长按选字后的动作菜单：复制 / 查询 / 加为屏蔽词（照搬 legado 选字闭环的落地动作）。 */
@Composable
private fun TextSelectionMenuSheet(
    show: Boolean,
    text: String,
    onCopy: () -> Unit,
    onSearch: () -> Unit,
    onAddBlock: () -> Unit,
    onDismiss: () -> Unit,
) {
    OverlayBottomSheet(show = show, title = "选中文本", onDismissRequest = onDismiss) {
        Text(
            text = text,
            color = MiuixTheme.colorScheme.onSurface,
            fontSize = MiuixTheme.textStyles.body1.fontSize,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        )
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
        ) {
            TextButton(text = "复制", onClick = onCopy)
            TextButton(text = "查询", onClick = onSearch)
            TextButton(text = "加为替换", onClick = onAddBlock)
        }
    }
}


/** 朗读播放面板：从迷你条点开，含暂停/继续、倍速、定时关闭。 */
@androidx.compose.runtime.Composable
private fun AloudPlayerSheet(
    show: Boolean,
    chapterTitle: String,
    paused: Boolean,
    rate: Float,
    timerMinutes: Int,
    onDismiss: () -> Unit,
    onToggle: () -> Unit,
    onStop: () -> Unit,
    onRate: (Float) -> Unit,
    onTimer: (Int) -> Unit,
) {
    val rates = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
    val rateIndex = rates.indexOfFirst { kotlin.math.abs(it - rate) < 0.01f }.let { if (it < 0) 1 else it }
    val timers = listOf(0, 5, 15, 30, 60)
    val timerIndex = timers.indexOfFirst { it == timerMinutes }.let { if (it < 0) 0 else it }
    val rateLabels = listOf("0.75x", "1.0x", "1.25x", "1.5x", "2.0x")
    val timerLabels = listOf("不开启", "5分", "15分", "30分", "60分")
    OverlayBottomSheet(show = show, title = "朗读播放", onDismissRequest = onDismiss) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 20.dp)) {
            Text(
                chapterTitle.ifBlank { "正在朗读" },
                style = MiuixTheme.textStyles.body2,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.padding(bottom = 12.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = onToggle,
                    colors = ButtonDefaults.buttonColorsPrimary(),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (paused) "继续朗读" else "暂停朗读")
                }
                Button(
                    onClick = onStop,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("停止")
                }
            }

            SmallTitle(text = "倍速", modifier = Modifier.padding(top = 16.dp, bottom = 6.dp))
            TabRow(
                tabs = rateLabels,
                selectedTabIndex = rateIndex,
                onTabSelected = { onRate(rates[it]) },
                modifier = Modifier.fillMaxWidth(),
            )

            SmallTitle(text = "定时关闭", modifier = Modifier.padding(top = 16.dp, bottom = 6.dp))
            TabRow(
                tabs = timerLabels,
                selectedTabIndex = timerIndex,
                onTabSelected = { onTimer(timers[it]) },
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                "定时到点会暂停朗读，进度保留，回来点一下就能接着念。",
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(top = 12.dp),
            )
        }
    }
}

/** 阅读器底部音乐迷你条：上一首/播放暂停/下一首/循环 + 歌名。播时现，停时藏（由父组件按 hasTrack 控制显隐）。 */
@Composable
private fun ReaderMusicBar(
    controller: com.yg.comic.music.MusicController,
    state: com.yg.comic.music.MusicController.PlaybackState,
    textColor: Color,
    modifier: Modifier = Modifier,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val track = state.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(40.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(textColor.copy(alpha = 0.08f))
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                track?.title ?: "未在播放",
                color = textColor.copy(alpha = 0.9f),
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (state.durationMs > 0) {
                Text(
                    "${fmtMs(state.positionMs)} / ${fmtMs(state.durationMs)}",
                    color = textColor.copy(alpha = 0.5f),
                    fontSize = 10.sp,
                    maxLines = 1,
                )
            }
        }
        Box(
            Modifier.size(36.dp).clip(RoundedCornerShape(50)).clickable { controller.prev(context) },
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Filled.SkipPrevious, contentDescription = "上一首", tint = textColor, modifier = Modifier.size(22.dp)) }
        Box(
            Modifier.size(40.dp).clip(RoundedCornerShape(50)).clickable { controller.toggle(context) },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (state.playing) Icons.Filled.PauseCircle else Icons.Filled.PlayCircle,
                contentDescription = if (state.playing) "暂停" else "播放",
                tint = textColor, modifier = Modifier.size(30.dp),
            )
        }
        Box(
            Modifier.size(36.dp).clip(RoundedCornerShape(50)).clickable { controller.next(context) },
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Filled.SkipNext, contentDescription = "下一首", tint = textColor, modifier = Modifier.size(22.dp)) }
        Box(
            Modifier.size(36.dp).clip(RoundedCornerShape(50)).clickable { controller.toggleLoopMode() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (state.loopMode == com.yg.comic.music.MusicController.LoopMode.ONE) Icons.Filled.RepeatOne else Icons.Filled.Repeat,
                contentDescription = "循环模式", tint = textColor.copy(alpha = 0.7f), modifier = Modifier.size(20.dp),
            )
        }
    }
}

private fun fmtMs(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(total / 60, total % 60)
}

/**
 * 页级 LRU 缓存：按「章号 + 排版签名 + 章文本hash」缓存已排版页（List<NovelPage>，纯数据）。
 * 目的：切回已看过的章、改设置再切回来、预加载触发当前章 remember 失效但排版未变时，直接命中不重排。
 * 容量 8 章，够覆盖最近来回翻的窗口；每章页数据为文本级，内存开销小。
 * 线程安全：缓存读写都在 Compose 组合线程（remember 内），简单加锁兜底以防其他线程误用。
 */
private object NovelPageCache {
    private const val MAX = 8
    private val map = object : LinkedHashMap<String, List<NovelPage>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<NovelPage>>?): Boolean = size > MAX
    }
    @Synchronized fun get(key: String): List<NovelPage>? = map[key]
    @Synchronized fun put(key: String, value: List<NovelPage>) { map[key] = value }
    @Synchronized fun clear() = map.clear()
}

/** 全局选字坐标预热开关：false = 首屏先出正文（charBoxes 为空），后台预热完成后置 true 再重建。 */
private val _NovelSelWarmUp = androidx.compose.runtime.mutableStateOf(false)

/**
 * 选字坐标缓存：把「逐字 ReaderCharBox」按 章 + 段起点 + 段文本 + 排版参数 缓存。
 * 首屏打开的卡顿主因是 PageText 首帧逐字 getBoundingBox；预热后翻页/重建直接命中，几乎瞬时。
 * key 含 width/fontSize/traditional/indent/isTitle，任一排版要素变化自动失效重算。
 */
private object NovelSelBoxCache {
    private const val MAX = 256
    private val map = object : LinkedHashMap<String, List<ReaderCharBox>>(MAX, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<ReaderCharBox>>?): Boolean = size > MAX
    }
    fun key(
        chapterIndex: Int, blockStart: Int, blockText: String, indent: Boolean, isTitle: Boolean,
        widthPx: Float, fontSizePx: Float, traditional: Boolean,
    ): String = "$chapterIndex|$blockStart|${blockText.hashCode()}|$indent|$isTitle|" +
        "${widthPx.toInt()}|${fontSizePx.toInt()}|$traditional"

    @Synchronized fun has(key: String): Boolean = map.containsKey(key)
    @Synchronized fun get(key: String): List<ReaderCharBox>? = map[key]
    @Synchronized fun put(key: String, value: List<ReaderCharBox>) { map[key] = value }
}
