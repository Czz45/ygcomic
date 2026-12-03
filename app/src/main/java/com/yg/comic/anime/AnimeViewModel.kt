package com.yg.comic.anime

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.MainThread
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.yg.comic.BuildConfig
import com.yg.comic.R
import com.yg.comic.diagnostics.AppDiagnostics
import com.yg.comic.diagnostics.DiagEvent
import com.yg.comic.diagnostics.DiagModule
import com.yg.comic.diagnostics.DiagPhase
import com.yg.comic.diagnostics.diagError
import com.yg.comic.diagnostics.elapsedDiag
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlin.coroutines.coroutineContext

internal data class AnimeCatalogState(
    val mode: BangumiMode = BangumiMode.Season,
    val query: String = "",
    val weekday: Int = BangumiCatalog.today().dayOfWeek.value,
    val items: List<BangumiTitle> = emptyList(),
    val offset: Int? = 0,
    val loading: Boolean = false,
    val failed: Boolean = false,
)

/** 315：点番卡片时记下的封面矩形（根坐标，px），供播放页把封面图"从卡片位置放大到播放器区域"。 */
internal data class CoverRect(val left: Float, val top: Float, val width: Float, val height: Float)

internal data class AnimeUiState(
    val busy: Boolean = true,
    val sourceCount: Int = 0,
    val enabledRuleCount: Int = 0,
    val report: AnimeResult? = null,
    val catalog: AnimeCatalogState = AnimeCatalogState(),
    val subject: BangumiTitle? = null,
    /** 315：进入播放页时封面起飞的起点矩形（来自被点的目录卡片），无则用页内淡入兜底。 */
    val coverOrigin: CoverRect? = null,
    val detailChapters: AnimeDetailChapters = AnimeDetailChapters(),
    val sites: Map<String, AnimeResult> = emptyMap(),
    val searchingSites: Boolean = false,
    val retryingSites: Set<String> = emptySet(),
    val findingSiteFailed: Boolean = false,
    val switchingSite: Boolean = false,
    val pendingSiteSwitch: AnimePendingSiteSwitch? = null,
    val show: AnimeShow? = null,
    val episode: AnimeEpisode? = null,
    val history: AnimeHistory = AnimeHistory(),
    val attempt: AnimeAttempt? = null,
    val resolvingEpisode: Boolean = false,
    /** 点番剧后自动选源、直接进播放：等待期间显示播放器骨架，就绪后自动进第一集/续播集。 */
    val autoEnterPlay: Boolean = false,
    /** "自动检测播放可用"开关：开则并发探测挑能播的源，关则退回 294 直接播。 */
    val autoProbe: Boolean = true,
    /** 首页三档主数据源：true=AniCh（默认），false=Kazumi 镜像+bgm 兜底（301 现状）。搜索恒走 bgm。 */
    val useAniChCatalog: Boolean = true,
    /** 309：AniCh 全部域名不可用、已自动改走备用源（首页 Kazumi / 搜索 bgm），界面给轻提示。 */
    val catalogFallback: Boolean = false,
    /** 并发探测进行中，显示加载动画。 */
    val probing: Boolean = false,
    /** 337 番剧首页：最近更新（AniCh latest）与热门（AniCh list?type=tv）两份真实数据，供轮播+网格。 */
    val homeRecent: List<BangumiTitle> = emptyList(),
    val homePopular: List<BangumiTitle> = emptyList(),
    val homeLoading: Boolean = false,
    val homeFailed: Boolean = false,
    @StringRes val problem: Int? = null,
    @StringRes val playMessage: Int? = null,
    val diagnosticReport: String? = null,
) {
    val hasSources get() = sourceCount > 0 || enabledRuleCount > 0
}

/** 339 番剧首页「推荐/索引/分类/标签」四档浏览状态（单独一条流，避免每次 copy 主 AnimeUiState）。 */
internal data class AnimeBrowseState(
    val recommend: List<BangumiTitle> = emptyList(),
    val recommendLoading: Boolean = false,
    val recommendFailed: Boolean = false,
    val indexItems: List<BangumiTitle> = emptyList(),
    val indexLoading: Boolean = false,
    val indexFailed: Boolean = false,
    val indexType: String = "",
    val indexLang: String = "",
    val indexYear: Int = BangumiCatalog.today().year,
    val genreTags: List<AniChTag> = emptyList(),
    val markTags: List<AniChTag> = emptyList(),
    val tagsLoading: Boolean = false,
    val tagsFailed: Boolean = false,
    val tagListOpen: Boolean = false,
    val tagListKind: String = "genre",
    val tagListTitle: String = "",
    val tagListItems: List<BangumiTitle> = emptyList(),
    val tagListLoading: Boolean = false,
    val tagListFailed: Boolean = false,
)

/** Network/catalog IO runs off main. Player callbacks and history mutations stay ordered on main. */
@MainThread
internal class AnimeViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("anime_engine", Context.MODE_PRIVATE)
    private val engine = AnimeEngine()
    private val rules = KazumiStore.from(app, engine)
    // 307：书架记住"看到哪一集/哪个源/第几秒"，与书架 UI 共用同一个 store 实例。
    private val shelf = AnimeShelfStore.from(app)
    private val session = AnimePlaybackSession()
    private val diagnostic = AnimeDiagnostic(BuildConfig.VERSION_NAME, SystemClock::elapsedRealtime)
    private var chapterDiagnostic: Pair<String, String>? = null
    private var playerDiagnostic: Pair<Long, String>? = null
    private var unresolvedEpisode: AnimeEpisode? = null
    // 346：同一部番内记住用户选中的线路（用稳定 lineIndex，不用会随集数变化的 sourceId）。
    // 换集/连播时优先沿用；退出该番/换番时清空。
    private var preferredLineShowKey: String? = null
    private var preferredLineIndex: Int? = null
    // 300 修复②：自动探测清过 pageUrl 的集只用于自动流程；另存一份原始带 pageUrl 的集，供用户手动重试重新解析。
    private var probeRetryEpisode: AnimeEpisode? = null
    private val _state = MutableStateFlow(AnimeUiState())
    val state = _state.asStateFlow()
    private val _browse = MutableStateFlow(AnimeBrowseState())
    val browse = _browse.asStateFlow()

    private var config: AnimeConfig? = null
    private var knownRules: JsonObject? = null
    private var locateJob: Job? = null
    private var resolveJob: Job? = null
    private var playhead: Pair<Long, () -> Long>? = null
    private val catalog = BangumiCatalog()
    private val anichCatalog = AniChCatalog(engine, cache = object : AniChEndpointCache {
        override fun readEndpoints(): List<String> =
            prefs.getString(ANICH_ENDPOINTS, null)?.split('\n')?.filter { it.isNotBlank() } ?: emptyList()

        override fun writeEndpoints(endpoints: List<String>) {
            prefs.edit().putString(ANICH_ENDPOINTS, endpoints.joinToString("\n")).apply()
        }

        override fun readRefreshedAt(): Long = prefs.getLong(ANICH_ENDPOINTS_AT, 0L)

        override fun writeRefreshedAt(at: Long) {
            prefs.edit().putLong(ANICH_ENDPOINTS_AT, at).apply()
        }
    })
    private var catalogJob: Job? = null
    // 297 搜索兜底：记住首页三档已加载的番剧，外网搜索失败/超时时按番名本地过滤。
    private var homeItems: List<BangumiTitle> = emptyList()
    private var siteJob: Job? = null
    private var switchJob: Job? = null
    private var switchGeneration = 0L
    private var detailGeneration = 0L
    private val detailSelection = AnimeDetailSelection()
    private var detailChapterJob: Job? = null
    private val siteRetries = mutableMapOf<String, Job>()
    private var probeJob: Job? = null

    init {
        operation(R.string.anime_invalid_config) {
            _state.update {
                it.copy(
                    history = AnimeEngine.loadHistory(prefs.getString(HISTORY, null)),
                    autoProbe = AnimeProbePolicy.autoProbeEnabled(prefs.getString(AnimeProbePolicy.KEY_AUTO_PROBE, null)),
                    useAniChCatalog = AniChSourcePolicy.useAniCh(prefs.getString(AniChSourcePolicy.KEY, null)),
                )
            }
            val saved = prefs.getString(CONFIG, null) ?: return@operation
            val loaded = withContext(Dispatchers.IO) { engine.validate(saved) }
            config = loaded
            _state.update { it.copy(sourceCount = loaded.sourceCount) }
        }
        // 309：域名刷新改成后台一件小事，App 启动顺手跑一次（30 分钟内不重复），不挡首页。
        anichCatalog.scheduleRefresh()
    }

    /** 首页三档主数据源切换：true=AniCh，false=切回 301 现状。搜索恒走 bgm，不受影响。 */
    fun setPrimarySource(useAniCh: Boolean) {
        prefs.edit().putString(AniChSourcePolicy.KEY,
            if (useAniCh) AniChSourcePolicy.SOURCE_ANICH else AniChSourcePolicy.SOURCE_KAZUMI).apply()
        _state.update { it.copy(useAniChCatalog = useAniCh) }
        // 切源后重载三档；保留搜索结果不动。
        val current = _state.value.catalog
        if (current.mode != BangumiMode.Search) loadCatalog(AnimeCatalogState(mode = current.mode, weekday = current.weekday), false)
    }

    /** 309：兜底提示上的「重试」——清掉刷新节流，立刻再试一次 AniCh。 */
    fun retryAniChSource() {
        anichCatalog.invalidateRefreshThrottle()
        anichCatalog.scheduleRefresh()
        val current = _state.value.catalog
        loadCatalog(AnimeCatalogState(mode = current.mode, query = current.query, weekday = current.weekday), false)
    }

    fun ensureCatalog() {
        val current = _state.value.catalog
        if (current.items.isEmpty() && !current.loading && !current.failed && current.offset == 0) loadCatalog(current, false)
    }

    /**
     * 337 番剧首页：并发拉「最近更新」（AniCh latest）+「热门」（AniCh list?type=tv）。
     * 两路都走真实接口，AniCh 全挂时退回现有备用源（catalog.browse），缺哪个就空哪个，绝不造假。
     */
    fun loadHome() {
        _state.update { it.copy(homeLoading = true, homeFailed = false) }
        viewModelScope.launch {
            val useAniCh = _state.value.useAniChCatalog
            val recent = async { runCatching { fetchHomeList(BangumiMode.Season, useAniCh) }.getOrDefault(emptyList()) }
            val popular = async { runCatching { fetchHomeList(BangumiMode.Popular, useAniCh) }.getOrDefault(emptyList()) }
            val r = recent.await()
            val p = popular.await()
            if (r.isNotEmpty()) homeItems = r
            _state.update {
                it.copy(homeRecent = r, homePopular = p, homeLoading = false, homeFailed = r.isEmpty() && p.isEmpty())
            }
        }
    }

    private suspend fun fetchHomeList(mode: BangumiMode, useAniCh: Boolean): List<BangumiTitle> =
        withContext(Dispatchers.IO) {
            if (useAniCh) {
                anichCatalog.scheduleRefresh()
                anichCatalog.browseOrNull(mode, _state.value.catalog.weekday)
                    ?: catalog.browse(mode, "", _state.value.catalog.weekday, 0, homeItems).items
            } else {
                catalog.browse(mode, "", _state.value.catalog.weekday, 0, homeItems).items
            }
        }

    // ── 339 番剧首页四档（推荐/索引/分类/标签）：全部走 AniCh 真实接口，不造假 ──
    fun loadRecommend(force: Boolean = false) {
        val cur = _browse.value
        if (cur.recommendLoading) return
        if (!force && cur.recommend.isNotEmpty()) return
        _browse.update { it.copy(recommendLoading = true, recommendFailed = false) }
        viewModelScope.launch {
            // 339-C：推荐改用 bgm 公开库全年代评分榜（真实 ranking），不再复用 AniCh latest。
            val page = runCatching { withContext(Dispatchers.IO) { catalog.rank(0, 30) } }.getOrNull()
            _browse.update {
                it.copy(recommendLoading = false, recommend = page?.items ?: it.recommend,
                    recommendFailed = page == null)
            }
        }
    }

    fun loadIndex(force: Boolean = false) {
        val cur = _browse.value
        if (cur.indexLoading) return
        if (!force && cur.indexItems.isNotEmpty()) return
        _browse.update { it.copy(indexLoading = true, indexFailed = false) }
        val platform = cur.indexType.ifBlank { null }
        val year = cur.indexYear
        viewModelScope.launch {
            // 339-C：索引改用 bgm 公开库按「年份 + 平台 tag」真实筛选（search 接口 filter.tag 生效）。
            val page = runCatching {
                withContext(Dispatchers.IO) { catalog.index(0, year = year, platform = platform, limit = 30) }
            }.getOrNull()
            _browse.update { it.copy(indexLoading = false, indexItems = page?.items ?: emptyList(), indexFailed = page == null) }
        }
    }

    fun setIndexType(type: String) {
        if (_browse.value.indexType == type) return
        _browse.update { it.copy(indexType = type) }
        loadIndex(force = true)
    }

    fun setIndexLang(lang: String) {
        if (_browse.value.indexLang == lang) return
        _browse.update { it.copy(indexLang = lang) }
        loadIndex(force = true)
    }

    fun setIndexYear(year: Int) {
        if (_browse.value.indexYear == year) return
        _browse.update { it.copy(indexYear = year) }
        loadIndex(force = true)
    }

    fun loadTags(force: Boolean = false) {
        val cur = _browse.value
        if (cur.tagsLoading) return
        if (!force && (cur.genreTags.isNotEmpty() || cur.markTags.isNotEmpty())) return
        _browse.update { it.copy(tagsLoading = true, tagsFailed = false) }
        viewModelScope.launch {
            val g = runCatching { anichCatalog.tagsOrNull("genre") }.getOrNull()
            val m = runCatching { anichCatalog.tagsOrNull("mark") }.getOrNull()
            _browse.update {
                it.copy(
                    tagsLoading = false,
                    genreTags = g ?: it.genreTags,
                    markTags = m ?: it.markTags,
                    tagsFailed = g == null && m == null,
                )
            }
        }
    }

    fun openTagList(kind: String, name: String) {
        _browse.update {
            it.copy(tagListOpen = true, tagListKind = kind, tagListTitle = name,
                tagListLoading = true, tagListFailed = false, tagListItems = emptyList())
        }
        viewModelScope.launch {
            val r = runCatching {
                if (kind == "mark") anichCatalog.listOrNull(skip = 0, mark = name)
                else anichCatalog.listOrNull(skip = 0, genre = name)
            }.getOrNull()
            _browse.update { it.copy(tagListLoading = false, tagListItems = r ?: emptyList(), tagListFailed = r == null) }
        }
    }

    fun retryTagList() {
        val cur = _browse.value
        if (cur.tagListTitle.isNotBlank()) openTagList(cur.tagListKind, cur.tagListTitle)
    }

    fun closeTagList() {
        _browse.update { it.copy(tagListOpen = false, tagListItems = emptyList(), tagListTitle = "") }
    }

    fun browse(mode: BangumiMode, query: String = "", weekday: Int = _state.value.catalog.weekday) {
        loadCatalog(AnimeCatalogState(mode = mode, query = query.trim().take(160), weekday = weekday), false)
    }

    fun nextCatalogPage() {
        val current = _state.value.catalog
        if (!current.loading && current.offset != null) loadCatalog(current, current.items.isNotEmpty())
    }

    private fun loadCatalog(request: AnimeCatalogState, append: Boolean) {
        catalogJob?.cancel()
        val offset = if (append) request.offset ?: return else 0
        _state.update { it.copy(catalog = request.copy(loading = true, failed = false)) }
        catalogJob = viewModelScope.launch {
            val start = System.nanoTime()
            try {
                // AniCh：三档数据与**番剧搜索**都走 AniCh 自己的库（搜索结果必须和首页同一套，
                // 否则点进去 id 对不上、播不了）；开关拨回 Kazumi 时全部回到 301 的 bgm 路径。
                val useAniCh = _state.value.useAniChCatalog &&
                    (request.mode != BangumiMode.Search || request.query.isNotBlank())
                var fellBack = false
                val page = if (useAniCh) {
                    // 309：域名刷新只丢到后台（启动/30 分钟一次），首页路径上绝不再 await 它——
                    // 以前这里同步拉 GitHub，手机连不上就干等 15 秒，看着就是一直转圈。
                    anichCatalog.scheduleRefresh()
                    val items = withContext(Dispatchers.IO) {
                        if (request.mode == BangumiMode.Search) {
                            anichCatalog.searchOrNull(request.query, offset)
                        } else {
                            anichCatalog.browseOrNull(request.mode, request.weekday)
                        }
                    }
                    if (items == null) {
                        // AniCh 所有域名都不通（null=失败，空表=确实没内容）：立刻改走现有备用源，
                        // 首页走 Kazumi/bgm 那套，搜索走 bgm，至少不白屏、不无限转圈。
                        fellBack = true
                        AppDiagnostics.record(DiagEvent(DiagModule.ANIME, DiagPhase.CATALOG_FALLBACK,
                            count = if (request.mode == BangumiMode.Search) 2 else 1))
                        catalog.browse(request.mode, request.query, request.weekday, offset, homeItems)
                    } else {
                        // AniCh 搜索分页游标 = 上一页最后一条的 id（skip），非连续页则不给 offset。
                        val next = if (request.mode == BangumiMode.Search && items.size >= SEARCH_PAGE_SIZE) {
                            items.last().id
                        } else {
                            null
                        }
                        com.yg.comic.anime.BangumiPage(items = items, nextOffset = next)
                    }
                } else {
                    catalog.browse(request.mode, request.query, request.weekday, offset, homeItems)
                }
                val merged = (request.items + page.items).distinctBy { item -> item.id }
                if (request.mode != BangumiMode.Search && merged.isNotEmpty()) homeItems = merged
                _state.update { it.copy(catalog = request.copy(items = merged,
                    offset = page.nextOffset, loading = false, failed = false), catalogFallback = fellBack) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                AppDiagnostics.record(DiagEvent(
                    DiagModule.ANIME, DiagPhase.LOAD, diagError(error), elapsedMs = elapsedDiag(start),
                ))
                // 299 首页慢小优化：三档失败先用已缓存数据顶上，搜索失败仍不拿缓存冒充（范围不缩水）。
                val fallback = catalogFallbackItems(request.mode, request.items, homeItems)
                _state.update { it.copy(catalog = request.copy(items = fallback,
                    loading = false, failed = fallback.isEmpty())) }
            }
        }
    }

    /** 点番剧进详情：默认走自动进播放（选源→自动进第一集/续播集），不再停在详情页。 */
    fun openSubject(title: BangumiTitle, autoEnterPlay: Boolean = true, coverOrigin: CoverRect? = null) {
        locateJob?.cancel()
        cancelSites()
        closePlayer()
        clearLinePreference()
        detailSelection.open(title.id)
        _state.update { it.copy(subject = title, detailChapters = detailSelection.current, show = null,
            sites = emptyMap(), findingSiteFailed = false, problem = null, autoEnterPlay = autoEnterPlay,
            coverOrigin = coverOrigin) }
        // AniCh 第二阶段：AniCh 条目的 id 是它自己的数字 id，与 bgm subject id 不兼容。
        // 必须走 AniCh detail/episodes/vod 链路，不能拿这个 id 去 findSites() 找 Kazumi 源。
        if (title.isAniCh) {
            openAniChSubject(title)
        } else {
            findSites(title)
        }
    }

    /**
     * 339-C：点「推荐 / 索引」的 bgm 条目 → 用番名去 AniCh 搜索匹配可播放番剧。
     * 命中：切到 AniCh 条目、走 AniCh 播放链路（自动进第一集/续播集）；
     * 未命中：给明确提示（不空态、不造假），停在播放页可重试。
     */
    fun openRankedSubject(title: BangumiTitle, coverOrigin: CoverRect? = null) {
        locateJob?.cancel()
        cancelSites()
        closePlayer()
        clearLinePreference()
        _state.update { it.copy(subject = title, detailChapters = AnimeDetailChapters(), show = null,
            sites = emptyMap(), findingSiteFailed = false, problem = null, autoEnterPlay = true,
            searchingSites = true, coverOrigin = coverOrigin) }
        detailChapterJob?.cancel()
        detailChapterJob = viewModelScope.launch {
            val names = (listOf(title.title) + title.original).filter { it.isNotBlank() }.distinct()
            var matched: BangumiTitle? = null
            for (name in names) {
                val hits = runCatching { withContext(Dispatchers.IO) { anichCatalog.searchOrNull(name) } }.getOrNull()
                matched = hits?.firstOrNull()
                if (matched != null) break
            }
            if (matched == null) {
                _state.update { it.copy(searchingSites = false, findingSiteFailed = false,
                    problem = R.string.anime_no_anich_match) }
                return@launch
            }
            // 命中：把 subject 换成 AniCh 条目（id 换成 AniCh id），交给 AniCh 播放链路。
            _state.update { it.copy(subject = matched) }
            detailSelection.open(matched.id)
            openAniChSubject(matched)
        }
    }

    /**
     * AniCh 番详情：拉 episodes 拿集数，构造一个 AnimeShow（key=anich:{id}），
     * 每集一个占位 variant（mediaUrl=anich://{id}/{ep}，pageUrl=null），灌进 detailSelection，
     * 走现有 autoEnterReadyEpisode→playAt→prepareEpisode 链路。真直链在 prepareEpisode 里实时拉 vod。
     */
    private fun openAniChSubject(title: BangumiTitle) {
        val showKey = "anich:${title.id}"
        val trace = beginDiagnostic("AniCh", title.title)
        detailChapterJob?.cancel()
        detailChapterJob = viewModelScope.launch {
            try {
                val anichShow = buildAniChShow(showKey, title.title, 1, title.id)
                val request = detailSelection.offer(title.id, listOf(anichShow))
                val display = anichShow
                if (detailSelection.ready(request ?: return@launch, display)) {
                    _state.update { it.copy(detailChapters = detailSelection.current) }
                    if (_state.value.autoEnterPlay) autoEnterReadyEpisode(display)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                diagnosticFailed(trace, AnimeDiagStep.CHAPTERS_FAILED, AnimeEngineException("anich_episodes_failed"))
                _state.update { it.copy(problem = R.string.anime_search_failed) }
            }
        }
    }

    /**
     * 用 AniCh 的 episodes 构造一个可直接喂给播放链路的 AnimeShow：
     * key=anich:{id}，每集一个占位 variant（mediaUrl=anich://{id}/{ep}），真直链在播放前实时拉 vod。
     * 详情页与书架续播共用这一段，避免两套构造逻辑漂移。
     */
    private suspend fun buildAniChShow(showKey: String, title: String, season: Int, id: Int): AnimeShow {
        val episodes = withContext(Dispatchers.IO) { anichCatalog.episodes(id) }.filter { it.available }
        if (episodes.isEmpty()) throw AnimeEngineException("anich_no_episodes")
        return AnimeShow(
            key = showKey,
            title = title,
            season = season,
            sourceNames = listOf("AniCh"),
            episodes = episodes.map { ep ->
                AnimeEpisode(
                    key = "$showKey:${ep.number}",
                    showKey = showKey,
                    showTitle = title,
                    number = ep.number,
                    title = ep.title.ifBlank { "第${ep.number}集" },
                    variants = listOf(AnimeVariant(
                        sourceId = "anich:${ep.number}",
                        sourceName = "AniCh",
                        mediaUrl = "anich://$id/${ep.number}",
                        pageUrl = null,
                    )),
                )
            },
        )
    }

    /** 放弃自动进播放/探测、回到详情页手动选源（骨架上的"选源"按钮）。 */
    fun cancelAutoEnterPlay() {
        probeJob?.cancel()
        probeJob = null
        _state.update { it.copy(autoEnterPlay = false, probing = false) }
    }

    fun dismissSubject() {
        locateJob?.cancel()
        cancelSites()
        closePlayer()
        clearLinePreference()
        probeJob?.cancel()
        probeJob = null
        _state.update { it.copy(subject = null, detailChapters = detailSelection.current, show = null,
            sites = emptyMap(), searchingSites = false, retryingSites = emptySet(), findingSiteFailed = false,
            problem = null, autoEnterPlay = false, probing = false) }
    }

    fun refreshSubjectSources() {
        val title = _state.value.subject ?: return
        cancelSiteSearches()
        if (_state.value.detailChapters.request == null) detailSelection.open(title.id)
        _state.update { it.copy(findingSiteFailed = false) }
        findSites(title)
    }

    private fun cancelSites() {
        cancelSiteSearches()
        detailSelection.close()
        detailChapterJob?.cancel()
        detailChapterJob = null
    }

    private fun cancelSiteSearches() {
        detailGeneration++
        siteJob?.cancel()
        siteRetries.values.forEach { it.cancel() }
        siteRetries.clear()
    }

    private fun publishDetailSite(generation: Long, subject: BangumiTitle, id: String, report: AnimeResult) {
        if (generation != detailGeneration || _state.value.subject?.id != subject.id) return
        val sites = _state.value.sites + (id to report)
        val candidates = sites.values.flatMap { it.shows }
        val request = detailSelection.offer(subject.id, candidates)
        _state.update { it.copy(sites = sites, detailChapters = detailSelection.current) }
        if (request != null) {
            loadDetailChapters(request, candidates.first { it.key == request.sourceKey }, subject.title)
        }
    }

    private fun tryNextDetailSource(request: AnimeDetailRequest, title: String) {
        if (!detailSelection.fail(request)) return
        val candidates = _state.value.sites.values.flatMap { it.shows }
        val next = detailSelection.offer(request.subjectId, candidates)
        _state.update { it.copy(detailChapters = detailSelection.current) }
        if (next != null) {
            loadDetailChapters(next, candidates.first { it.key == next.sourceKey }, title)
        }
    }

    fun chooseDetailSource(sourceKey: String) {
        val current = _state.value
        val subject = current.subject ?: return
        if (current.episode != null) return
        val candidate = current.sites.values.asSequence().flatMap { it.shows.asSequence() }
            .firstOrNull { it.key == sourceKey } ?: return
        val request = detailSelection.choose(subject.id, candidate)
        _state.update { it.copy(detailChapters = detailSelection.current) }
        if (request != null) loadDetailChapters(request, candidate, subject.title)
    }

    fun retryDetailSource() {
        val current = _state.value
        val subject = current.subject ?: return
        val candidate = current.sites.values.asSequence().flatMap { it.shows.asSequence() }
            .firstOrNull { it.key == current.detailChapters.selectedKey && it.playbackProblem == null } ?: return
        val request = detailSelection.retry(subject.id) ?: return
        loadDetailChapters(request, candidate, subject.title)
    }

    private fun loadDetailChapters(request: AnimeDetailRequest, candidate: AnimeShow, title: String) {
        detailChapterJob?.cancel()
        _state.update { it.copy(detailChapters = detailSelection.current) }
        val trace = beginDiagnostic(candidate.sourceNames.firstOrNull(), title)
        chapterDiagnostic = candidate.key to trace
        diagnostic.record(trace, AnimeDiagStep.SELECT_SOURCE)
        val activeConfig = config
        detailChapterJob = viewModelScope.launch {
            try {
                val loaded = loadDiagnosticChapters(trace) { onResponse ->
                    if (!candidate.key.startsWith("kazumi:") && candidate.episodes.isNotEmpty()) candidate
                    else withContext(Dispatchers.IO) {
                        val report = if (candidate.key.startsWith("kazumi:")) rules.locate(candidate.key, observe = onResponse)
                            else engine.locateShow(activeConfig, candidate.key)
                        report.shows.singleOrNull { it.key == request.sourceKey }
                    }?.takeIf { it.episodes.isNotEmpty() } ?: throw AnimeEngineException("kazumi_no_episodes")
                }
                val display = loaded.copy(title = title, episodes = loaded.episodes.map { it.copy(showTitle = title) })
                if (detailSelection.ready(request, display)) {
                    _state.update { it.copy(detailChapters = detailSelection.current) }
                    if (_state.value.autoEnterPlay) autoEnterReadyEpisode(display)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                tryNextDetailSource(request, title)
            }
        }
    }

    fun playDetailEpisode(key: String) {
        val current = _state.value
        val subject = current.subject ?: return
        val detail = current.detailChapters
        val show = detail.show ?: return
        if (current.episode != null || detail.request?.subjectId != subject.id) return
        val episode = detail.episodeForPlayback(key) ?: return
        _state.update { it.copy(show = show) }
        play(episode)
    }

    /** 自动进播放：选源、集数就绪后，按续播优先否则第一线路第一集直接进播放。 */
    private fun autoEnterReadyEpisode(show: AnimeShow) {
        val current = _state.value
        val subject = current.subject ?: return
        val detail = current.detailChapters
        if (current.episode != null || detail.show == null || detail.request?.subjectId != subject.id) return
        val key = autoEnterEpisodeKey(show, current.history) ?: return
        val episode = detail.episodeForPlayback(key) ?: return
        _state.update { it.copy(show = show, autoEnterPlay = false) }
        if (current.autoProbe) {
            startAutoProbe(show, episode)
        } else {
            play(episode)
        }
    }

    /** "自动检测播放可用"开关，写入设置并即时生效。 */
    fun setAutoProbe(enabled: Boolean) {
        prefs.edit().putString(AnimeProbePolicy.KEY_AUTO_PROBE, if (enabled) "true" else "false").apply()
        _state.update { it.copy(autoProbe = enabled) }
        if (!enabled) {
            probeJob?.cancel()
            probeJob = null
            _state.update { it.copy(probing = false) }
        }
    }

    /**
     * 并发探测：对每个可播源起独立嗅探实例拿直链，合并进 base 的 variants，
     * 交给现有 fail()→plan() 链路串行尝试（出首帧即停）。全失败/超时降级回 base。
     */
    private fun startAutoProbe(baseShow: AnimeShow, baseEpisode: AnimeEpisode) {
        probeJob?.cancel()
        probeJob = viewModelScope.launch {
            _state.update { it.copy(probing = true) }
            try {
                // 300 修复②：探测前留一份原始带 pageUrl 的集，供用户手动重试重新解析（自动流程仍用清过的临时集）。
                probeRetryEpisode = baseEpisode.takeIf { it.variants.any { v -> v.pageUrl != null } }
                // 300 修复①：搜索结果的集数为空，先 locate 各源拿完整集数再对集，别在空列表里找。
                val candidates = buildProbeCandidates(baseShow, baseEpisode)
                // 探测实例用 6s 短超时（正式播放共用 sniffer 仍 15s，KazumiStore.from 不传参）。
                val factory = AnimeSnifferFactory {
                    KazumiWebViewSniffer(getApplication(), AnimeProbePolicy.probeSniffTimeoutSeconds())
                }
                val prober = AnimeSourceProber(factory, { ep, sniffer ->
                    rules.resolve(ep, ep.useLegacyParser, snifferOverride = sniffer)
                })
                val outcomes = withTimeoutOrNull(PROBE_TOTAL_MS) { prober.probe(candidates) }
                ensureActive()
                _state.update { it.copy(probing = false) }
                val safeOutcomes = outcomes.orEmpty()
                // 299 补诊断：探测全失败→短路时记一条，下次日志一眼看出，不用再从 no_matching_episode 反推。
                AnimeSourceProber.probeExhausted(safeOutcomes, candidates.size)?.let { AppDiagnostics.record(it) }
                // 全失败时清掉 pageUrl 走快路径，别让正式阶段再对同样的源重复嗅探 15s。
                val merged = AnimeSourceProber.probeFallbackEpisode(baseEpisode, safeOutcomes)
                play(merged)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // 探测异常不白屏，降级回 294 的直接试源链路。
                _state.update { it.copy(probing = false) }
                play(baseEpisode)
            }
        }
    }

    /**
     * 300 修复①：构造探测候选。搜索结果里的 show.episodes 是空的，
     * 必须先按手动换源同款 locate 到各源完整集数，再按 number + roadIndex 对集。
     * 单个源 locate 失败只跳过该源，不让整批探测作废（A 源失败仍试到 B 源）。
     */
    private suspend fun buildProbeCandidates(baseShow: AnimeShow, baseEpisode: AnimeEpisode): List<AnimeProbeCandidate> {
        val shows = _state.value.sites.values.flatMap { it.shows }
            .filter { it.playbackProblem == null && it.key != baseShow.key }
            .distinctBy { it.key }
        // 并发 locate 各源完整集数（跟 switchSite 的 rules.locate 同款），每个源失败只跳过自己。
        val loaded = coroutineScope {
            shows.map { show ->
                async(Dispatchers.IO) {
                    runCatching {
                        rules.locate(show.key).shows.firstOrNull { it.key == show.key }
                    }.getOrNull()
                }
            }.mapNotNull { it.await() }
        }
        val base = AnimeProbeCandidate(baseShow.key, baseEpisode)
        return alignProbeCandidates(base, loaded)
    }

    private fun findSites(title: BangumiTitle) {
        val generation = detailGeneration
        _state.update { it.copy(searchingSites = true, retryingSites = emptySet()) }
        siteJob = viewModelScope.launch {
            try {
                val registry = withContext(Dispatchers.IO) { rules.snapshot() }
                val detailed = withTimeoutOrNull(2500) {
                    try { catalog.detail(title.id) } catch (error: CancellationException) { throw error } catch (_: Exception) { null }
                }?.takeIf { it.id == title.id } ?: title
                if (generation != detailGeneration) return@launch
                _state.update { it.copy(subject = detailed) }
                rules.searchEvents(config, detailed.names, registry, match = { detailed.matches(it.title) }).collect { result ->
                    publishDetailSite(generation, detailed, result.id, result.report)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                if (generation == detailGeneration) _state.update { it.copy(findingSiteFailed = true) }
            } finally {
                if (generation == detailGeneration) _state.update { it.copy(searchingSites = false) }
            }
        }
    }

    fun retrySite(id: String) {
        val title = _state.value.subject ?: return
        if (siteRetries[id]?.isActive == true) return
        val generation = detailGeneration
        _state.update { it.copy(retryingSites = it.retryingSites + id) }
        siteRetries[id] = viewModelScope.launch {
            try {
                val registry = withContext(Dispatchers.IO) { rules.snapshot() }
                rules.searchEvents(config, title.names, registry, id) { title.matches(it.title) }.collect { result ->
                    publishDetailSite(generation, title, id, result.report)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                if (generation == detailGeneration) _state.update { it.copy(findingSiteFailed = true) }
            } finally {
                if (generation == detailGeneration) _state.update { it.copy(retryingSites = it.retryingSites - id) }
            }
        }
    }

    fun importSources(uri: Uri) {
        if (_state.value.busy) return
        operation(R.string.anime_invalid_config) {
            val current = config
            val next = withContext(Dispatchers.IO) { engine.importSources(current, readConfigFile(uri)) }
            closePlayer()
            prefs.edit().putString(CONFIG, next.payload.toString()).apply()
            config = next
            _state.update { it.copy(sourceCount = next.sourceCount, report = null, show = null) }
        }
    }

    fun refreshHistory() {
        val history = AnimeEngine.loadHistory(prefs.getString(HISTORY, null))
        _state.update { it.copy(history = history) }
    }

    suspend fun refreshRules() {
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val snapshot = rules.snapshot()
                snapshot to (snapshot?.let { engine.kazumiSummary(it).enabledCount } ?: 0)
            }
        }
        val (snapshot, count) = result.getOrNull() ?: run {
            _state.update { it.copy(problem = R.string.kazumi_invalid_registry, enabledRuleCount = 0) }
            return
        }
        if (knownRules == snapshot && _state.value.enabledRuleCount == count) return
        knownRules = snapshot
        _state.update { current ->
            current.copy(
                enabledRuleCount = count,
                report = null,
                show = current.show?.takeUnless { it.key.startsWith("kazumi:") },
            )
        }
    }

    fun openSavedShow(key: String) {
        // AniCh 条目（key=anich:{id}）不能交给 Kazumi 的 locateShow（它不是 Kazumi 的 key，
        // 303 之前就是在这里失败 → 加书架后点不开）。改用 AniCh 自己的 episodes 重建剧集，
        // 并直接续播书架记住的集/源/进度。
        if (key.startsWith("anich:")) openSavedAniChShow(key) else openShowChapters(key, null)
    }

    /**
     * 从书架进到**已经加载过**的那部番（VM 是 Activity 作用域的，剧集列表还在）时，
     * 直接接着上次那集播，不停在剧集列表让用户再点一次。
     * 已经在播就不打断；AniCh 才强制指定线路，Kazumi 靠 history 里按集记住的源，避免线路 id 过期播不了。
     */
    fun resumeSaved(key: String) {
        val current = _state.value
        if (current.episode != null) return
        val show = current.show?.takeIf { it.key == key } ?: return
        val entry = shelf.find(key)
        val target = show.episodes.firstOrNull { it.key == entry?.episodeKey }
            ?: entry?.episodeNumber?.takeIf { it > 0 }?.let { number -> show.episodes.firstOrNull { it.number == number } }
            ?: show.episodes.firstOrNull()
            ?: return
        val sourceId = entry?.sourceId?.takeIf { show.key.startsWith("anich:") }
        playAt(target, entry?.positionMs?.takeIf { it > 0 }, null, sourceId)
    }

    /**
     * 从书架打开 AniCh 番：重建剧集 → 直接播上次那集。
     * 集按 key 找，找不到按集号兜底（集列表变过也能落在同一集）。
     */
    private fun openSavedAniChShow(key: String) {
        if (_state.value.busy) return
        val entry = shelf.find(key)
        val anichId = key.removePrefix("anich:").toIntOrNull()
        if (anichId == null) {
            _state.update { it.copy(problem = R.string.anime_shelf_unavailable) }
            return
        }
        val trace = beginDiagnostic("AniCh", entry?.title)
        chapterDiagnostic = key to trace
        locateJob = operation(R.string.anime_shelf_unavailable) {
            val show = buildAniChShow(key, entry?.title ?: "AniCh", entry?.season ?: 1, anichId)
            closePlayback(trace)
            _state.update { it.copy(show = show, subject = null, problem = null) }
            // 327：统一按"key→集号→第一集"选续播集，缺失/失效都落到第一集，绝不回退到列表/详情。
            val target = animePickResumeKey(show.episodes, entry?.episodeKey, entry?.episodeNumber)?.let { k ->
                show.episodes.firstOrNull { it.key == k }
            }
            if (target != null) {
                playAt(target, entry?.positionMs?.takeIf { it > 0 }, trace, entry?.sourceId)
            }
        }
    }

    private fun beginDiagnostic(source: String?, title: String?, number: Int? = null): String {
        _state.update { it.copy(diagnosticReport = null) }
        return diagnostic.begin(source, title, number?.takeIf { it > 0 })
    }

    private fun diagnosticFailed(id: String, step: AnimeDiagStep, error: Exception) {
        diagnostic.record(id, step, AnimeDiagDetail.engine((error as? AnimeEngineException)?.code))
        diagnostic.report(id)?.let { report -> _state.update { it.copy(diagnosticReport = report) } }
    }

    private suspend fun loadDiagnosticChapters(id: String, work: suspend ((AnimeDiagDetail) -> Unit) -> AnimeShow): AnimeShow {
        diagnostic.record(id, AnimeDiagStep.CHAPTER_REQUEST)
        try {
            return work { diagnostic.record(id, AnimeDiagStep.CHAPTER_RESPONSE, it) }.also {
                diagnostic.record(id, AnimeDiagStep.CHAPTERS_READY, AnimeDiagDetail.count(it.episodes.size))
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            diagnosticFailed(id, AnimeDiagStep.CHAPTERS_FAILED, error)
            throw error
        }
    }

    private fun openShowChapters(key: String, searchTitle: String?, source: String? = null) {
        if (_state.value.busy) return
        val activeConfig = config
        val trace = beginDiagnostic(source, searchTitle)
        chapterDiagnostic = key to trace
        diagnostic.record(trace, AnimeDiagStep.SELECT_SOURCE)
        locateJob = operation(R.string.anime_shelf_unavailable) {
            val show = loadDiagnosticChapters(trace) { onResponse ->
                val report = withContext(Dispatchers.IO) {
                    if (key.startsWith("kazumi:")) rules.locate(key, observe = onResponse) else engine.locateShow(activeConfig, key)
                }
                report.shows.singleOrNull { it.key == key } ?: throw AnimeEngineException("missing_saved_show")
            }
            closePlayback(trace)
            val displayShow = if (searchTitle.isNullOrBlank()) show else show.copy(
                title = searchTitle,
                episodes = show.episodes.map { it.copy(showTitle = searchTitle) },
            )
            _state.update { it.copy(show = displayShow, problem = null) }
        }
    }

    fun search(query: String) {
        if (_state.value.busy || !_state.value.hasSources || query.isBlank()) return
        val activeConfig = config
        locateJob = operation(R.string.anime_search_failed) {
            val report = withContext(Dispatchers.IO) {
                val registry = if (_state.value.enabledRuleCount > 0) rules.snapshot() else null
                rules.search(activeConfig, query, registry)
            }
            _state.update { it.copy(report = report, show = null) }
        }
    }

    fun chooseShow(show: AnimeShow) {
        if (_state.value.busy || show.playbackProblem != null) return
        if (show.key.startsWith("kazumi:")) {
            openShowChapters(show.key, show.title, show.sourceNames.singleOrNull() ?: show.sourceNames.firstOrNull())
        } else {
            selectShow(show)
            val trace = beginDiagnostic(show.sourceNames.singleOrNull(), show.title)
            chapterDiagnostic = show.key to trace
            diagnostic.record(trace, AnimeDiagStep.SELECT_SOURCE)
            diagnostic.record(trace, AnimeDiagStep.CHAPTERS_READY, AnimeDiagDetail.count(show.episodes.size))
        }
    }

    fun selectShow(show: AnimeShow?) {
        closePlayer()
        _state.update { it.copy(show = show, problem = null) }
    }

    fun resume(entry: AnimeResume) {
        val activeConfig = config
        if (_state.value.busy) return
        _state.value.report?.shows?.firstOrNull { show -> show.episodes.any { it.key == entry.episodeKey } }
            ?.let { show ->
                selectShow(show)
                play(show.episodes.first { it.key == entry.episodeKey })
                return
            }
        locateJob = operation(R.string.anime_resume_unavailable) {
            val report = withContext(Dispatchers.IO) {
                if (entry.episodeKey.startsWith("kazumi:")) rules.locate(entry.showKey, entry.episodeKey)
                else engine.locate(activeConfig, entry.episodeKey)
            }
            val show = report.shows.firstOrNull { it.key == entry.showKey }
            val episode = show?.episodes?.firstOrNull { it.key == entry.episodeKey }
            if (episode == null) {
                _state.update { it.copy(problem = R.string.anime_resume_unavailable) }
            } else {
                selectShow(show)
                play(episode)
            }
        }
    }

    fun play(episode: AnimeEpisode) = playAt(episode, null)

    /**
     * @param sourceId 指定线路（书架续播用书架记住的那条）。该线路在新拉回的直链里不存在时，
     *   下面 prepareAniChEpisode 会丢弃它退回默认线路，不会因为记的线路过期就播不了。
     */
    private fun playAt(episode: AnimeEpisode, positionMs: Long?, trace: String? = null, sourceId: String? = null) {
        val existing = trace ?: chapterDiagnostic?.takeIf { it.first == episode.showKey }?.second
        chapterDiagnostic = null
        closePlayback(existing)
        session.select(episode.key)
        unresolvedEpisode = episode.takeIf { it.variants.any { variant -> variant.pageUrl != null } }
        _state.update { it.copy(episode = episode, problem = null) }
        // 346：本次没有显式指定线路（如换集/连播）时，沿用用户在该番里选中的线路，按 lineIndex 映射到本集直链。
        val effectiveSource = sourceId ?: preferredSourceIdFor(episode)
        prepareEpisode(episode, session.options(effectiveSource).copy(positionMs = positionMs), existing)
    }

    /** 346：把该番记住的 lineIndex 映射到本集 variants 里对应的 sourceId；没记住或本集没有该线路返回 null。 */
    private fun preferredSourceIdFor(episode: AnimeEpisode): String? {
        if (preferredLineShowKey != episode.showKey) return null
        val index = preferredLineIndex ?: return null
        return episode.variants.withIndex()
            .firstOrNull { (i, v) -> animeVariantLineIndex(v, i) == index }?.value?.sourceId
    }

    /** 346：清掉某番记住的线路偏好（退出该番/换番时调用）。 */
    private fun clearLinePreference() {
        preferredLineShowKey = null
        preferredLineIndex = null
    }

    fun switchSite(site: AnimeShow) {
        val current = _state.value
        val previous = current.episode ?: return
        if (site.key == previous.showKey || site.playbackProblem != null || current.switchingSite) return
        val previousSeason = current.show?.takeIf { it.key == previous.showKey }?.season ?: 0
        val generation = ++switchGeneration
        val trace = beginDiagnostic(site.sourceNames.firstOrNull(), site.title, previous.number.takeIf { it > 0 })
        diagnostic.record(trace, AnimeDiagStep.SELECT_SOURCE)
        fun stillCurrent() = generation == switchGeneration && _state.value.episode?.key == previous.key
        fun unavailable(code: String, @StringRes message: Int) {
            diagnosticFailed(trace, AnimeDiagStep.CHAPTERS_FAILED, AnimeEngineException(code))
            _state.update { it.copy(playMessage = message) }
        }
        _state.update { it.copy(switchingSite = true, pendingSiteSwitch = null, playMessage = null) }
        if (previous.number <= 0 || previousSeason <= 0 || site.season != previousSeason) {
            if (previous.number <= 0) unavailable("episode_number_unknown", R.string.anime_switch_episode_number_unknown)
            else unavailable("episode_season_mismatch", R.string.anime_switch_episode_season_mismatch)
            _state.update { it.copy(switchingSite = false) }
            return
        }
        switchJob = viewModelScope.launch {
            try {
                val targetShow = if (site.key.startsWith("kazumi:")) loadDiagnosticChapters(trace) { onResponse ->
                    withContext(Dispatchers.IO) { rules.locate(site.key, observe = onResponse).shows.singleOrNull { it.key == site.key } }
                        ?: throw AnimeEngineException("missing_saved_show")
                } else site
                if (!stillCurrent() || targetShow == null) return@launch
                when (val match = targetShow.matchSwitchEpisode(previous.number, previousSeason)) {
                    is AnimeSwitchMatch.Unique -> finishSiteSwitch(targetShow, match.episode, trace)
                    is AnimeSwitchMatch.ChooseRoad -> {
                        diagnostic.record(trace, AnimeDiagStep.SWITCH_ROAD_CHOICES, AnimeDiagDetail.count(match.episodes.size))
                        val pending = AnimePendingSiteSwitch(generation, previous.key, targetShow, match.episodes, trace)
                        _state.update { it.copy(pendingSiteSwitch = pending) }
                    }
                    AnimeSwitchMatch.UnknownNumber -> unavailable("episode_number_unknown", R.string.anime_switch_episode_number_unknown)
                    AnimeSwitchMatch.SeasonMismatch -> unavailable("episode_season_mismatch", R.string.anime_switch_episode_season_mismatch)
                    AnimeSwitchMatch.Missing -> unavailable("no_matching_episode", R.string.anime_switch_episode_unavailable)
                    AnimeSwitchMatch.Ambiguous -> unavailable("episode_match_ambiguous", R.string.anime_switch_episode_ambiguous)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                if (stillCurrent()) _state.update { it.copy(playMessage = R.string.anime_switch_episode_unavailable) }
            } finally {
                if (stillCurrent()) {
                    switchJob = null
                    _state.update { it.copy(switchingSite = false) }
                }
            }
        }
    }

    fun chooseSiteRoad(generation: Long, key: String) {
        val current = _state.value
        val pending = current.pendingSiteSwitch?.takeIf { it.generation == generation } ?: return
        val episode = pending.choose(switchGeneration, current.episode?.key, key) ?: return
        finishSiteSwitch(pending.show, episode, pending.trace)
    }

    fun cancelSiteRoad(generation: Long) {
        if (_state.value.pendingSiteSwitch?.generation != generation) return
        switchGeneration++
        _state.update { it.copy(pendingSiteSwitch = null) }
    }

    private fun finishSiteSwitch(show: AnimeShow, episode: AnimeEpisode, trace: String) {
        val position = playhead?.second?.invoke()?.takeIf { it >= 0 } ?: session.options().positionMs
        switchJob = null
        _state.update { it.copy(show = show) }
        playAt(episode, position, trace)
    }

    private fun prepareEpisode(episode: AnimeEpisode, options: AnimePlanOptions, existingTrace: String? = null) {
        val selected = options.manualSource?.let { id -> episode.variants.firstOrNull { it.sourceId == id } }
            ?: episode.variants.singleOrNull() ?: episode.variants.firstOrNull()
        val trace = existingTrace ?: beginDiagnostic(selected?.sourceName, episode.showTitle, episode.number)
        diagnostic.record(trace, AnimeDiagStep.SELECT_EPISODE, episode = episode.number.takeIf { it > 0 })

        // AniCh 第二阶段：占位 mediaUrl=anich://{id}/{ep} 的变体，要先实时拉 vod 换真直链。
        // 防串集：拉回后检查当前 episode.key 仍是本集，否则丢弃（用户已切集）。
        if (episode.variants.any { it.mediaUrl.startsWith("anich://") }) {
            prepareAniChEpisode(episode, options, trace)
            return
        }
        if (episode.variants.none { it.pageUrl != null }) {
            openAttempt(episode, options, trace = trace)
            return
        }
        resolveJob?.cancel()
        rules.cancelSniff()
        diagnostic.record(trace, AnimeDiagStep.RESOLVE_REQUEST)
        _state.update { it.copy(resolvingEpisode = true, playMessage = R.string.anime_loading_video) }
        resolveJob = viewModelScope.launch {
            try {
                val resolved = withContext(Dispatchers.IO) {
                    rules.resolve(episode, episode.useLegacyParser, observe = { diagnostic.record(trace, AnimeDiagStep.MEDIA_RESPONSE, it) })
                }
                if (_state.value.episode?.key != episode.key) return@launch
                diagnostic.record(trace, AnimeDiagStep.RESOLVE_READY, AnimeDiagDetail.count(resolved.variants.size))
                _state.update { it.copy(episode = resolved) }
                openAttempt(resolved, options, trace = trace)
                _state.update { it.copy(resolvingEpisode = false) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                diagnosticFailed(trace, AnimeDiagStep.RESOLVE_FAILED, error)
                _state.update {
                    it.copy(resolvingEpisode = false, playMessage = when ((error as? AnimeEngineException)?.code) {
                        "kazumi_unsupported_media", "kazumi_media_no_standard_tags", "kazumi_media_candidates_filtered" ->
                            R.string.kazumi_unsupported_media
                        "kazumi_rule_disabled_or_missing" -> R.string.kazumi_disabled
                        "kazumi_unsupported_player", "kazumi_unsupported_chapters" -> R.string.anime_rule_cannot_play
                        "kazumi_access_restricted" -> R.string.kazumi_access_restricted
                        else -> R.string.kazumi_network_failed
                    })
                }
            }
        }
    }

    /**
     * AniCh 占位集（mediaUrl=anich://{id}/{ep}）→ 实时拉 vod 真直链 → 灌进 episode → openAttempt。
     * 防串集：vod 拉回后检查 _state.value.episode?.key 仍是本集，否则丢弃。
     */
    private fun prepareAniChEpisode(episode: AnimeEpisode, options: AnimePlanOptions, trace: String) {
        resolveJob?.cancel()
        _state.update { it.copy(resolvingEpisode = true, playMessage = R.string.anime_loading_video) }
        resolveJob = viewModelScope.launch {
            try {
                val (anichId, anichEp) = withContext(Dispatchers.IO) {
                    val raw = episode.variants.first { it.mediaUrl.startsWith("anich://") }.mediaUrl
                    val parts = raw.removePrefix("anich://").split("/")
                    parts[0].toInt() to parts[1].toInt()
                }
                val links = withContext(Dispatchers.IO) { anichCatalog.vod(anichId, anichEp) }
                if (_state.value.episode?.key != episode.key) return@launch
                val realVariants = anichCatalog.vodLinksToVariants(links, anichEp)
                if (realVariants.isEmpty()) throw AnimeEngineException("anich_no_vod")
                diagnostic.record(trace, AnimeDiagStep.RESOLVE_READY, AnimeDiagDetail.count(realVariants.size))
                val resolved = episode.copy(variants = realVariants)
                _state.update { it.copy(episode = resolved) }
                // 书架续播可能记住一条现在已不存在的线路：对不上就丢掉。
                val explicit = options.manualSource?.takeIf { id -> realVariants.any { it.sourceId == id } }
                // 346：没有显式线路时，沿用该番记住的 lineIndex（映射到本集直链）；本集没有该线路才回退默认。
                val preferredSid = preferredLineIndex
                    ?.takeIf { preferredLineShowKey == episode.showKey }
                    ?.let { idx ->
                        realVariants.withIndex()
                            .firstOrNull { (i, v) -> animeVariantLineIndex(v, i) == idx }?.value?.sourceId
                    }
                val effective = options.copy(manualSource = explicit ?: preferredSid)
                openAttempt(resolved, effective, trace = trace)
                _state.update { it.copy(resolvingEpisode = false) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                diagnosticFailed(trace, AnimeDiagStep.RESOLVE_FAILED, error)
                _state.update {
                    it.copy(resolvingEpisode = false, playMessage = R.string.kazumi_network_failed)
                }
            }
        }
    }

    fun switchSource(sourceId: String, lineIndex: Int? = null) {
        val current = _state.value
        val episode = current.episode ?: return
        // 346：记住用户在番内选中的线路（稳定 lineIndex），下一集/连播沿用；退出该番/换番清空。
        if (lineIndex != null) {
            preferredLineShowKey = episode.showKey
            preferredLineIndex = lineIndex
        }
        if (sourceId == current.attempt?.target?.sourceId) return
        saveActive()
        prepareEpisode(episode, session.options(sourceId))
    }

    /** 346：详情页记住每部番选中的线路（roadIndex），换集/返回不重置。 */
    fun preferredDetailRoad(showKey: String): Int? = detailSelection.preferredRoad(showKey)
    fun rememberDetailRoad(showKey: String, road: Int) = detailSelection.rememberRoad(showKey, road)

    fun retry() {
        val episode = _state.value.episode ?: return
        // 300 修复②：手动重试优先拿回当前这集探测前的原始入口（带 pageUrl）重新解析；
        // 用 key 过滤，绝不捡上一集的数据；自动流程失败不会走到这里（无自动重试）。
        val original = probeRetryEpisode?.takeIf { it.key == episode.key }
            ?: unresolvedEpisode?.takeIf { it.key == episode.key }
        prepareEpisode(retryEpisodeForPlayback(episode, original), session.retry())
    }

    fun attach(token: Long, currentPosition: () -> Long) {
        if (_state.value.attempt?.token == token) playhead = token to currentPosition
    }

    fun detach(token: Long, position: Long) {
        checkpoint(token, position)
        if (playhead?.first == token) playhead = null
    }

    fun playerPreparing(token: Long) {
        diagnostic.record(playerDiagnostic?.takeIf { it.first == token }?.second, AnimeDiagStep.PLAYER_PREPARE)
    }

    fun firstFrame(token: Long, position: Long) {
        val checkpoint = session.firstFrame(token, position) ?: return
        diagnostic.record(playerDiagnostic?.takeIf { it.first == token }?.second, AnimeDiagStep.FIRST_FRAME)
        save(checkpoint)
        _state.update { it.copy(playMessage = null) }
    }

    fun checkpoint(token: Long, position: Long) {
        session.checkpoint(token, position)?.let(::save)
    }

    fun fail(token: Long, position: Long, @StringRes reason: Int = R.string.anime_startup_failed, errorCode: Int? = null) {
        val current = _state.value
        val episode = current.episode ?: return
        if (current.attempt?.token != token) return
        checkpoint(token, position)
        val retry = session.fail(token, position) ?: return
        val trace = playerDiagnostic?.takeIf { it.first == token }?.second
        diagnostic.record(trace, AnimeDiagStep.PLAYER_FAILED, AnimeDiagDetail.player(errorCode))
        diagnostic.report(trace)?.let { report -> _state.update { it.copy(diagnosticReport = report) } }
        openAttempt(episode, retry, R.string.anime_switching_source, terminalMessage = reason, trace = trace)
    }

    fun closePlayer() {
        chapterDiagnostic = null
        probeRetryEpisode = null
        closePlayback(null)
    }

    private fun closePlayback(keepTrace: String?) {
        diagnostic.discardUnless(keepTrace)
        switchGeneration++
        switchJob?.cancel()
        switchJob = null
        resolveJob?.cancel()
        resolveJob = null
        probeJob?.cancel()
        probeJob = null
        rules.cancelSniff()
        saveActive()
        playhead = null
        playerDiagnostic = null
        session.select(null)
        unresolvedEpisode = null
        _state.update { it.copy(episode = null, attempt = null, playMessage = null, resolvingEpisode = false,
            switchingSite = false, pendingSiteSwitch = null, diagnosticReport = null, coverOrigin = null) }
    }

    fun leavePane() {
        locateJob?.cancel()
        cancelSites()
        catalogJob?.cancel()
        closePlayer()
        clearLinePreference()
        rules.releaseSniff()
        _state.update { it.copy(detailChapters = detailSelection.current, searchingSites = false,
            retryingSites = emptySet(), catalog = it.catalog.copy(loading = false)) }
    }

    private fun openAttempt(episode: AnimeEpisode, options: AnimePlanOptions, @StringRes message: Int? = null,
        @StringRes terminalMessage: Int? = null, trace: String? = null,
    ) {
        try {
            val target = engine.plan(episode, _state.value.history, options)
            val attempt = session.start(target) ?: throw AnimeEngineException("invalid_episode_key")
            val activeTrace = if (terminalMessage != null || diagnostic.report(trace) == null) {
                beginDiagnostic(target.sourceName, episode.showTitle, episode.number)
            } else requireNotNull(trace)
            playerDiagnostic = attempt.token to activeTrace
            diagnostic.record(activeTrace, AnimeDiagStep.PLAYER_TARGET, AnimeDiagDetail.target(target.mediaType))
            _state.update { it.copy(attempt = attempt, playMessage = message ?: R.string.anime_loading_video) }
        } catch (error: AnimeEngineException) {
            if (trace != null) diagnosticFailed(trace, AnimeDiagStep.PLAN_FAILED, error)
            // A failed manual selection must not tear down a valid existing player.
            val keep = options.manualSource != null && _state.value.attempt != null
            if (!keep) playhead = null
            _state.update {
                it.copy(
                    attempt = if (keep) it.attempt else null,
                    playMessage = if (error.code == "no_matching_episode") terminalMessage ?: R.string.anime_no_playable_source
                    else R.string.anime_engine_unavailable,
                )
            }
        }
    }

    private fun saveActive() {
        val (token, readPosition) = playhead ?: return
        checkpoint(token, readPosition())
    }

    /**
     * 310：从播放页/详情页加入书架时，立刻把"当前集 / 当前播的源 / 当前进度"写进书架。
     * 不能只加个空壳等下一次进度回调——刚加入就退出会把位置丢掉。
     */
    fun addToShelf(show: AnimeShow) {
        shelf.setSaved(show, _state.value.subject?.cover, value = true)
        val current = _state.value
        val episode = current.episode?.takeIf { it.showKey == show.key } ?: return
        val attempt = current.attempt
        val position = if (attempt != null && playhead?.first == attempt.token) {
            runCatching { playhead?.second?.invoke() ?: 0L }.getOrDefault(0L)
        } else {
            0L
        }
        shelf.remember(show.key, episode.key, episode.number, attempt?.target?.sourceId, position)
    }

    fun removeFromShelf(show: AnimeShow) {
        shelf.setSaved(show, value = false)
    }

    private fun save(checkpoint: AnimeCheckpoint) {
        val current = _state.value
        val episode = current.episode?.takeIf { it.key == checkpoint.episodeKey } ?: return
        val previous = current.history.entries.firstOrNull()
        if (previous?.episodeKey == episode.key && previous.sourceId == checkpoint.sourceId &&
            previous.positionMs == checkpoint.positionMs
        ) return
        try {
            val updated = engine.record(episode, current.history, checkpoint)
            prefs.edit().putString(HISTORY, AnimeEngine.serializeHistory(updated)).apply()
            _state.update { it.copy(history = updated) }
            // 307：书架条目同步记住"看到哪集/哪个源/第几秒"，换源换线路后这里会被新的播放回调刷新。
            shelf.remember(episode.showKey, episode.key, episode.number, checkpoint.sourceId, checkpoint.positionMs)
        } catch (_: AnimeEngineException) {
            // Playback continues even if the progress bridge fails.
        }
    }

    private fun operation(@StringRes onError: Int, work: suspend () -> Unit): Job = viewModelScope.launch {
        _state.update { it.copy(busy = true, problem = null) }
        try {
            work()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            _state.update {
                it.copy(problem = when ((error as? AnimeEngineException)?.code) {
                    "native_unavailable" -> R.string.anime_engine_unavailable
                    "too_many_sources" -> R.string.anime_source_limit
                    else -> onError
                })
            }
        } finally {
            _state.update { it.copy(busy = false) }
        }
    }

    private suspend fun readConfigFile(uri: Uri): String {
        val input = getApplication<Application>().contentResolver.openInputStream(uri)
            ?: throw IOException("missing config")
        return input.use { stream ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                coroutineContext.ensureActive()
                val read = stream.read(buffer)
                if (read < 0) break
                if (output.size() + read > 2 * 1024 * 1024) throw IOException("oversized config")
                output.write(buffer, 0, read)
            }
            output.toByteArray().decodeToString(throwOnInvalidSequence = true)
        }
    }

    private companion object {
        const val CONFIG = "source_config"
        const val HISTORY = "history"
        /** 上次成功解析到的 AniCh 域名（换行分隔）与刷新时间，309 起来先用缓存不干等。 */
        const val ANICH_ENDPOINTS = "anich_endpoints"
        const val ANICH_ENDPOINTS_AT = "anich_endpoints_at"
        /** 并发探测总超时：超时就降级回 294 的直接试源，绝不白屏干等。 */
        const val PROBE_TOTAL_MS = 25_000L
        /** AniCh 搜索一页大致条数，够一页才给下一页游标。 */
        const val SEARCH_PAGE_SIZE = 20
    }
}
