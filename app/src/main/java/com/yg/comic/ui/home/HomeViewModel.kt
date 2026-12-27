package com.yg.comic.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yg.comic.data.BookRepository
import com.yg.comic.data.BookSourceEntity
import com.yg.comic.data.SettingsStore
import com.yg.comic.data.SourceHealthStore
import com.yg.comic.shared.SearchRules
import com.yg.comic.source.SearchBook
import com.yg.comic.source.fanqie.FanqieProvider
import com.yg.comic.source.SourceOrigin
import com.yg.comic.source.SourceRepository
import com.yg.comic.source.mihon.MihonExtensionManager
import com.yg.comic.source.mihon.MihonSourceProvider
import com.yg.comic.ui.source.SourcedBook
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject

/** 首页书源切换：分组方式（保留供搜索页/详情页按源浏览用） */
enum class SourceGroupMode(val label: String) {
    TYPE("按类型"), GROUP("按分组"), SUBSCRIBE("按订阅"),
}

/** 书源分类（exploreUrl 的一行「标题::url」） */
data class ExploreCategory(val title: String, val url: String)

/** Mihon 一个插件(APK/packageName)聚合：下面挂多个语言源，首页一张卡、浏览页下拉切语言。 */
data class MihonPlugin(val packageName: String, val displayName: String, val sources: List<BookSourceEntity>)

/** 一个聚合分类下，提供它的某个源及其分类地址 */
data class CategorySource(val source: BookSourceEntity, val url: String)

/** 首页平铺的叶子分类：title 去重，sources 为所有提供它的源 */
data class AggregateCategory(val title: String, val sources: List<CategorySource>, val count: Int)

/** 首页上排订阅分组：key=完整订阅链接（唯一，决定分组），displayName=显示名（订阅名/域名） */
data class SubscribeGroup(val key: String, val displayName: String, val sources: List<BookSourceEntity>)

/**
 * 首页数据源（分类广场）：
 * 把各书源 exploreUrl 里的叶子分类抽出来平铺，点一个分类跨所有提供它的源出书；
 * 源不再套在分类结构里，选源收进搜索/详情页。
 */
class HomeViewModel(private val repo: BookRepository) : ViewModel() {

    /** 全部启用的书源 */
    val enabledSources: StateFlow<List<BookSourceEntity>> =
        repo.bookSources.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    // 首页书源排序：与搜索页同口径（网络分层 + 健康度降序 + 组内归一化），受智能排序开关控制。
    private val health = SourceHealthStore(repo.appContext)
    private val settings = SettingsStore(repo.appContext)
    val autoSortEnabled: StateFlow<Boolean> =
        settings.autoSortEnabled.stateIn(viewModelScope, SharingStarted.Eagerly, true)

    /**
     * 首页书源列表排序。netMap 由 Screen 传入（实时网站检测结果：1=通 / 2=不通 / 3=存疑），
     * 避免 VM 重复读 SharedPreferences。关闭智能排序时保持原序。
     */
    fun sortedSources(list: List<BookSourceEntity>, netMap: Map<Long, Int>): List<BookSourceEntity> {
        // 番茄独立源作为首选：排在最前（其余源仍按原口径排序）。
        // 「作为首选」是用户明确要的，不随智能排序开关变化。
        fun isFanqie(src: BookSourceEntity): Boolean =
            src.originType.ifBlank { com.yg.comic.data.originTypeOf(src.subscribeUrl) } == com.yg.comic.data.ORIGIN_FANQIE
        val fanqieFirst = list.filter { isFanqie(it) }
        val rest = list.filterNot { isFanqie(it) }
        if (!autoSortEnabled.value) return fanqieFirst + rest
        val groupAvg = HashMap<String, Double>()
        list.groupBy { SearchRules.groupKeyOf(it.groupName) }.forEach { (g, sub) ->
            groupAvg[g] = sub.map { health.score(it.id) }.average()
        }
        fun tier(id: Long): Int = when (netMap[id]) {
            1 -> 0       // 已测通：最优先
            3 -> 1       // 存疑：其次
            2 -> 3       // 不通：放最后
            else -> 2    // 未检测：介于存疑与不通之间
        }
        return fanqieFirst + rest.sortedWith(
            compareBy<BookSourceEntity> { tier(it.id) }
                .thenByDescending { health.score(it.id, groupAvg[SearchRules.groupKeyOf(it.groupName)]) }
        )
    }

    private val _groupMode = MutableStateFlow(SourceGroupMode.TYPE)
    val groupMode: StateFlow<SourceGroupMode> = _groupMode.asStateFlow()

    private val _selectedSourceId = MutableStateFlow<Long>(0L)
    val selectedSourceId: StateFlow<Long> = _selectedSourceId.asStateFlow()

    // —— 兼容旧字段：保留供其它页面引用，首页不再主打 ——
    private val _categories = MutableStateFlow<List<ExploreCategory>>(emptyList())
    val categories: StateFlow<List<ExploreCategory>> = _categories.asStateFlow()

    private val _selectedCategory = MutableStateFlow<ExploreCategory?>(null)
    val selectedCategory: StateFlow<ExploreCategory?> = _selectedCategory.asStateFlow()

    // —— 分类广场核心 ——
    private val _allCategories = MutableStateFlow<List<AggregateCategory>>(emptyList())
    val allCategories: StateFlow<List<AggregateCategory>> = _allCategories.asStateFlow()

    /** 有可浏览分类的书源ID集合：首页只展示这类源，没有发现分类的源在首页屏蔽掉 */
    private val _browsableSourceIds = MutableStateFlow<Set<Long>>(emptySet())
    val browsableSourceIds: StateFlow<Set<Long>> = _browsableSourceIds.asStateFlow()

    /** 有可浏览分类的漫画源ID集合：漫画tab同样屏蔽没有分类的漫画源 */
    private val _comicBrowsableSourceIds = MutableStateFlow<Set<Long>>(emptySet())
    val comicBrowsableSourceIds: StateFlow<Set<Long>> = _comicBrowsableSourceIds.asStateFlow()

    /** 听书tab：已启用的音频源（sourceType==1）ID 集合 */
    private val _audioBrowsableSourceIds = MutableStateFlow<Set<Long>>(emptySet())
    val audioBrowsableSourceIds: StateFlow<Set<Long>> = _audioBrowsableSourceIds.asStateFlow()

    private val _selectedCategoryTitle = MutableStateFlow("")
    val selectedCategoryTitle: StateFlow<String> = _selectedCategoryTitle.asStateFlow()

    private val _books = MutableStateFlow<List<SourcedBook>>(emptyList())
    val books: StateFlow<List<SourcedBook>> = _books.asStateFlow()

    private val _exploring = MutableStateFlow(false)
    val exploring: StateFlow<Boolean> = _exploring.asStateFlow()

    private val _message = MutableStateFlow("")
    val message: StateFlow<String> = _message.asStateFlow()

    // —— Mihon 浏览页筛选：描述与当前值都是纯 JSON 数组串，类型由 UI 解析，不碰扩展类型 ——
    private val _filterJson = MutableStateFlow("[]")
    val filterJson: StateFlow<String> = _filterJson.asStateFlow()

    private var exploreJob: Job? = null

    init {
        // 书源列表变化时重建聚合分类（IO 解析 JSON，避免卡主线程）
        viewModelScope.launch(Dispatchers.IO) {
            enabledSources.collect { sources -> rebuildCategories(sources) }
        }
    }

    fun setGroupMode(mode: SourceGroupMode) {
        _groupMode.value = mode
    }

    /** 当前分组方式下的分组列表：(分组名, 该书源集合) —— 保留 */
    fun grouped(sources: List<BookSourceEntity>, mode: SourceGroupMode): List<Pair<String, List<BookSourceEntity>>> {
        val enabled = sources.filter { it.enabled }
        val byKey = when (mode) {
            SourceGroupMode.TYPE -> enabled.groupBy { typeLabel(it.sourceType) }
            SourceGroupMode.GROUP -> enabled.groupBy { it.groupName.ifBlank { "未分组" } }
            // 订阅分组显示名字而非链接：导入时存的名字优先，老数据回退订阅域名，再退"手动添加"。
            SourceGroupMode.SUBSCRIBE -> enabled.groupBy { subscribeDisplayName(it) }
        }
        return byKey.toList().sortedBy { it.first }
    }

    /**
     * 首页上排订阅分组：按完整订阅链接分组（天然唯一），显示名单独算。
     * 修复「导入多个订阅只显示一组」——旧版按显示名分组，多个订阅 host 相同（或都没填名字）
     * 会全部聚成一组；改用 subscribeUrl 作 key 后，每个订阅链接各占一组。
     */
    fun subscribeGroups(sources: List<BookSourceEntity>): List<SubscribeGroup> {
        val enabled = sources.filter { it.enabled }
        return enabled.groupBy { it.subscribeUrl }
            .toList()
            .map { (key, list) -> SubscribeGroup(key, subscribeDisplayName(list.first()), list) }
            .sortedBy { it.displayName }
    }

    /** 订阅显示名：导入时填的名字优先，老数据回退订阅链接域名，都没有则"手动添加"。 */
    private fun subscribeDisplayName(src: BookSourceEntity): String {
        if (src.subscribeName.isNotBlank()) return src.subscribeName
        if (src.subscribeUrl.isNotBlank()) {
            val host = runCatching { java.net.URI(src.subscribeUrl).host }.getOrNull()
            if (!host.isNullOrBlank()) return host
        }
        return "手动添加"
    }

    /**
     * 重命名订阅组：按订阅链接（分组 key）定位该组所有源，统一改显示名。
     * 用 subscribeUrl 而非显示名定位，避免多个订阅显示名相同时误改整批。
     */
    fun renameSubscribe(key: String, newName: String) {
        if (newName.isBlank()) return
        val ids = enabledSources.value.filter { it.subscribeUrl == key }.map { it.id }
        if (ids.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) { repo.renameSubscribe(ids, newName) }
    }

    fun typeLabel(type: Int): String = when (type) {
        0 -> "文字"
        1 -> "音频"
        2 -> "漫画"
        3 -> "下载"
        4 -> "视频"
        else -> "其他"
    }

    private data class CatBucket(val title: String, val sources: MutableList<CategorySource>)

    /** 按源作者自带的分组标签(groupName)铺开分类：一源可属多类，标签可叠加；小说tab只放文字源 */
    private fun rebuildCategories(sources: List<BookSourceEntity>) {
        val byTitle = LinkedHashMap<String, CatBucket>()
        // 首页只展示「有可浏览分类」的源：逐个解析 exploreUrl，空的源屏蔽掉。
        _browsableSourceIds.value = sources.filter { it.enabled && it.sourceType == 0 }
            .filter { parseExploreCategories(it.json).isNotEmpty() }
            .map { it.id }
            .toSet()
        // 漫画tab：列出所有已启用的漫画源（sourceType==2）。
        // 不再按站名黑名单过滤（用户 m31908 已推翻），也不再按有无分类过滤——
        // 之前只留「有分类」的导致只剩 8 个源（用户 m32950 嫌少）。无分类的源点进去会提示用顶部搜索。
        _comicBrowsableSourceIds.value = sources.filter { it.enabled && it.sourceType == 2 }
            .map { it.id }
            .toSet()
        // 听书tab：列出所有已启用的音频源（sourceType==1）。
        _audioBrowsableSourceIds.value = sources.filter { it.enabled && it.sourceType == 1 }
            .map { it.id }
            .toSet()
        for (src in sources.filter { it.enabled && it.sourceType == 0 }) {
            val tags = src.groupName.split(Regex("[,;，；]"))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .ifEmpty { listOf("未分组") }
            for (tag in tags) {
                val bucket = byTitle.getOrPut(tag) { CatBucket(tag, mutableListOf()) }
                if (bucket.sources.none { it.source.id == src.id }) {
                    // url 留空：点分类时再展开该源自己的全部发现分类
                    bucket.sources.add(CategorySource(src, ""))
                }
            }
        }
        _allCategories.value = byTitle.values
            .map { AggregateCategory(it.title, it.sources, it.sources.size) }
            .sortedWith(compareByDescending<AggregateCategory> { it.count }.thenBy { it.title })
    }

    /** 点一个平铺分类：跨所有提供它的源并发 explore，合并去重出书 */
    fun selectCategoryByTitle(title: String) {
        exploreJob?.cancel()
        val cat = _allCategories.value.firstOrNull { it.title == title || normKey(it.title) == normKey(title) }
            ?: return
        _selectedCategoryTitle.value = cat.title
        exploreJob = viewModelScope.launch(Dispatchers.IO) {
            _exploring.value = true
            _message.value = ""
            val sem = Semaphore(12)
            // 分类来自源作者分组标签：每个源 url 留空，展开该源自己的全部分类逐个 explore
            val exploreTasks = mutableListOf<Pair<String, BookSourceEntity>>()
            for (cs in cat.sources) {
                val urls = if (cs.url.isNotBlank()) listOf(cs.url)
                           else parseExploreCategories(cs.source.json).map { it.url }.ifEmpty { listOf("") }
                for (u in urls) exploreTasks.add(u to cs.source)
            }
            val pairs: List<Pair<SearchBook, BookSourceEntity>> = coroutineScope {
                exploreTasks.map { (url, src) ->
                    async(Dispatchers.IO) {
                        sem.withPermit {
                            runCatching { SourceRepository.explore(src.json, url, 1) }
                                .getOrNull()?.getOrNull().orEmpty()
                                .map { book -> book to src }
                        }
                    }
                }.awaitAll().flatten()
            }
            val merged = mergeBooks(pairs)
            _books.value = merged
            _exploring.value = false
            if (merged.isEmpty()) _message.value = "「${cat.title}」暂未搜到书籍，换一个分类试试"
        }
    }

    /** 按书名+作者去重，同书多源合并为 origins，保留主源用于进详情页 */
    private fun mergeBooks(pairs: List<Pair<SearchBook, BookSourceEntity>>): List<SourcedBook> {
        val groups = LinkedHashMap<String, MutableList<Pair<SearchBook, BookSourceEntity>>>()
        for (pair in pairs) {
            val key = normKey(pair.first.name) + "|" + normKey(pair.first.author)
            if (key == "|") continue
            groups.getOrPut(key) { mutableListOf() }.add(pair)
        }
        return groups.values.map { group ->
            val (primary, primarySource) = group.first()
            val origins = LinkedHashMap<Long, SourceOrigin>()
            for ((book, source) in group) {
                origins.putIfAbsent(
                    source.id,
                    SourceOrigin(source.id, source.json, source.name, book.bookUrl, "")
                )
            }
            SourcedBook(primary, primarySource, origins.values.toList(), 0)
        }
    }

    private fun normKey(s: String): String = s.trim()
        .trim('《', '》', '〈', '〉', '「', '」', '『', '』')
        .replace(Regex("\\s+"), "")
        .lowercase()

    // —— 以下保留旧的按源浏览入口，供搜索页/详情页按源使用 ——

    /** 首页切换项目时清掉钻取态，避免上一个项目选中的源/书串到新项目。 */
    fun clearBrowseState() {
        exploreJob?.cancel()
        _selectedSourceId.value = 0L
        _books.value = emptyList()
        _selectedCategory.value = null
        _selectedCategoryTitle.value = ""
    }

    /** Mihon 扩展源的浏览标签：热门/最近更新走引擎现成接口，筛选点开筛选面板。全部不造数据。 */
    private val mihonBrowseCategories = listOf(
        ExploreCategory("热门", "popular"),
        ExploreCategory("最近更新", "latest"),
        ExploreCategory("筛选", "filter"),
    )

    /** 是否 Mihon 扩展源（其书源 json 里 provider=mihon，无 exploreUrl，不能用普通分类那套）。 */
    fun isMihonSource(src: BookSourceEntity): Boolean =
        runCatching { JSONObject(src.json).optString("provider") }.getOrDefault("") == "mihon"

    /** Mihon 源按插件(APK/packageName)去重计数：一个插件下多个语言源只算一个。 */
    fun mihonPluginCount(sources: List<BookSourceEntity>): Int =
        sources.mapNotNull { src ->
            runCatching { JSONObject(src.json).optString("packageName") }.getOrNull()
                ?.takeIf { it.isNotBlank() }
        }.distinct().size

    /** Mihon 源按 packageName 聚合：一个插件一张卡，卡名取组内首个源的 name；顺序跟随入参。 */
    fun mihonPluginGroups(sources: List<BookSourceEntity>): List<MihonPlugin> {
        val groups = LinkedHashMap<String, MutableList<BookSourceEntity>>()
        sources.forEach { src ->
            val pkg = runCatching { JSONObject(src.json).optString("packageName") }.getOrDefault("")
            val key = pkg.ifBlank { "id:${src.id}" } // 无包名的老源各自成卡，保证不丢
            groups.getOrPut(key) { mutableListOf() }.add(src)
        }
        return groups.map { (pkg, list) -> MihonPlugin(pkg, list.first().name, list) }
    }

    /** 语言显示名：读 json.lang（书源工程师写入的显示名 Deutsch/English/中文）；空串表示老源/无字段。 */
    fun mihonLangLabel(src: BookSourceEntity): String =
        runCatching { JSONObject(src.json).optString("lang") }.getOrDefault("")

    /**
     * 语言下拉最终显示名（a 代码兜底）：先读入库 json.lang；老源没这个字段时，
     * 拿 packageName + sourceId 去本地已加载扩展运行时查 CatalogueSource.lang 转显示名；
     * 仍取不到返回空串，UI 回退 src.name。sourceId 在 json 里是字符串数字。
     */
    fun mihonLangResolved(src: BookSourceEntity): String {
        val stored = mihonLangLabel(src)
        if (stored.isNotBlank()) return stored
        val pkg = runCatching { JSONObject(src.json).optString("packageName") }.getOrDefault("")
        val sid = runCatching { JSONObject(src.json).optString("sourceId") }.getOrDefault("")
        if (pkg.isBlank() || sid.isBlank()) return ""
        return MihonExtensionManager.sourceLangName(pkg, sid).orEmpty()
    }

    /** 某个 Mihon 源所在的插件组（供浏览页"切换语言"下拉列出同插件各语言源）。 */
    fun mihonPluginOf(src: BookSourceEntity?, sources: List<BookSourceEntity>): MihonPlugin? {
        if (src == null) return null
        val pkg = runCatching { JSONObject(src.json).optString("packageName") }.getOrDefault("")
        val key = pkg.ifBlank { "id:${src.id}" }
        return mihonPluginGroups(sources).firstOrNull { it.packageName == key }
    }

    fun selectSource(src: BookSourceEntity) {
        exploreJob?.cancel()
        _selectedSourceId.value = src.id
        // 立即清空上一次源的书籍列表，避免异步加载期间残留显示上次的书（用户 m32950）
        _books.value = emptyList()
        val cats = if (isMihonSource(src)) mihonBrowseCategories else parseExploreCategories(src.json)
        _categories.value = cats
        if (cats.isEmpty()) {
            _selectedCategory.value = null
            _books.value = emptyList()
        } else {
            // 点进书源直接加载首个分类的书：上方选分类、下方浏览，不再多一层"选分类"页。
            _selectedCategory.value = cats.first()
            // 筛选标签不触发浏览，交给 UI 展开筛选面板。
            if (cats.first().url != "filter") loadCategory(src, cats.first(), 1)
        }
    }

    fun selectCategory(cat: ExploreCategory) {
        val src = currentSource() ?: return
        _selectedCategory.value = cat
        // 筛选标签只切选中态、不重新浏览：UI 会展开筛选面板，面板里选完再走带筛选的加载。
        if (cat.url == "filter") return
        loadCategory(src, cat, 1)
    }

    /** 打开 Mihon 筛选面板：从扩展取筛选项描述（纯 JSON 数组串）。IO 线程，失败给空数组。 */
    fun loadMihonFilters() {
        val src = currentSource() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            _filterJson.value = MihonSourceProvider.exploreFilters(src.json).getOrElse { "[]" }
        }
    }

    /** 应用筛选浏览：把 UI 改完 state 的整个 JSON 数组原样回传引擎，出书。 */
    fun applyMihonFilters(filtersJson: String) {
        val src = currentSource() ?: return
        exploreJob?.cancel()
        exploreJob = viewModelScope.launch(Dispatchers.IO) {
            _exploring.value = true
            _message.value = ""
            val list = MihonSourceProvider.exploreWithFilters(src.json, filtersJson, 1)
                .getOrElse { emptyList() }
            _books.value = list.map { it to src }.let { pairs -> mergeBooks(pairs) }
            _filterJson.value = filtersJson
            _exploring.value = false
            if (list.isEmpty()) _message.value = "没有符合条件的作品，换个筛选试试"
        }
    }

    private fun currentSource(): BookSourceEntity? =
        enabledSources.value.firstOrNull { it.id == _selectedSourceId.value }

    /** 从书源 JSON 的 exploreUrl 字段解析分类列表，对齐 legado exploreKinds 的三种形态 */
    private fun parseExploreCategories(json: String): List<ExploreCategory> = try {
        val obj = JSONObject(json)
        val raw = obj.optString("exploreUrl", "")
            .ifBlank { obj.optString("bookSourceExploreUrl", "") }
        val trimmed = raw.trim()
        when {
            trimmed.isEmpty() -> emptyList()
            trimmed.startsWith("[") -> {
                val arr = JSONArray(trimmed)
                (0 until arr.length()).mapNotNull { i ->
                    val item = arr.optJSONObject(i) ?: return@mapNotNull null
                    val title = item.optString("title", "").ifBlank { item.optString("name", "") }
                    val url = item.optString("url", "")
                    if (url.isBlank()) return@mapNotNull null
                    ExploreCategory(title.ifBlank { url }, url)
                }
            }
            trimmed.startsWith("@js:", true) || trimmed.startsWith("<js", true) -> emptyList()
            else -> trimmed.split(Regex("(&&|\\n)+")).mapNotNull { seg ->
                val s = seg.trim()
                if (s.isEmpty()) return@mapNotNull null
                val idx = s.indexOf("::")
                if (idx >= 0) {
                    val title = s.substring(0, idx).trim()
                    val url = s.substring(idx + 2).trim()
                    if (url.isNotEmpty()) ExploreCategory(title.ifBlank { url }, url) else null
                } else {
                    ExploreCategory("分类", s)
                }
            }
        }
    } catch (e: Exception) {
        emptyList()
    }

    private fun loadCategory(src: BookSourceEntity, cat: ExploreCategory, page: Int) {
        exploreJob?.cancel()
        exploreJob = viewModelScope.launch(Dispatchers.IO) {
            _exploring.value = true
            _message.value = ""
            val result = runCatching { SourceRepository.explore(src.json, cat.url, page) }
                .getOrElse { Result.failure(it) }
            result.onSuccess { list ->
                _books.value = list.map { it to src }.let { pairs -> mergeBooks(pairs) }
                if (list.isEmpty()) _message.value = "该分类暂无书籍"
            }.onFailure { e ->
                _books.value = emptyList()
                _message.value = "加载失败：${e.message ?: "未知错误"}"
            }
            _exploring.value = false
        }
    }

    fun clearMessage() { _message.value = "" }

    // ═══════════════════ 新首页推荐流（番茄推荐 + 七猫榜单）═══════════════════
    // 用户 m08807：新首页 = 番茄PC免签推荐流 + 七猫榜单。这一块是纯展示数据（不做书源浏览钻取）：
    //  - 番茄区：书名/作者/分类/封面 全部来自番茄网页端公开 API（FanqieProvider.explore）
    //  - 七猫区：来自 www.qimao.com 首页 SSR 的 4 个榜单盒（QimaoRank），只做卡片不做书源
    // 两个区独立加载，互不阻塞；失败静默（保留空态），不抛给用户。

    /** 番茄推荐区：一个分类 = 一组书（番茄推荐 / 番茄榜单 / 最近更新） */
    data class FanqieSection(val title: String, val books: List<SearchBook>)

    /** 七猫榜单区（见 QimaoRank.RankBox） */
    private val _fanqieSections = MutableStateFlow<List<FanqieSection>>(emptyList())
    val fanqieSections: StateFlow<List<FanqieSection>> = _fanqieSections.asStateFlow()

    private val _qimaoBoxes = MutableStateFlow<List<com.yg.comic.source.qimao.QimaoRank.RankBox>>(emptyList())
    val qimaoBoxes: StateFlow<List<com.yg.comic.source.qimao.QimaoRank.RankBox>> = _qimaoBoxes.asStateFlow()

    private val _recommendLoading = MutableStateFlow(false)
    val recommendLoading: StateFlow<Boolean> = _recommendLoading.asStateFlow()

    private val _recommendLoaded = MutableStateFlow(false)
    val recommendLoaded: StateFlow<Boolean> = _recommendLoaded.asStateFlow()

    private var recommendJob: Job? = null

    /**
     * 拉新首页推荐流（番茄三个区 + 七猫四个榜单盒）。幂等：已加载过则直接返回（force=true 可重拉）。
     * 三个番茄区的地址取自内置 fanqie_sources.json 的 exploreUrl 约定（与书源里的分类一致）：
     *   番茄推荐 /api/rank/recommend/list?type=2&limit=30
     *   番茄榜单 /api/author/misc/top_book_list/v1/?limit=30
     *   最近更新 /api/rank/recent/update/list?limit=30
     */
    fun loadRecommendFlow(force: Boolean = false) {
        if (_recommendLoading.value) return
        if (_recommendLoaded.value && !force) return
        recommendJob?.cancel()
        recommendJob = viewModelScope.launch(Dispatchers.IO) {
            _recommendLoading.value = true
            try {
                // 番茄三个区：直接走 FanqieProvider.explore（不用找源实体，独立于书源表）
                val fanqieUrls = listOf(
                    "番茄推荐" to "https://fanqienovel.com/api/rank/recommend/list?type=2&limit=30&offset=0",
                    "番茄榜单" to "https://fanqienovel.com/api/author/misc/top_book_list/v1/?limit=30&offset=0",
                    "最近更新" to "https://fanqienovel.com/api/rank/recent/update/list?limit=30&offset=0",
                )
                val sections = coroutineScope {
                    fanqieUrls.map { (t, u) ->
                        async(Dispatchers.IO) {
                            runCatching { FanqieProvider.explore("", u, 1) }.getOrNull()?.getOrNull()
                                ?.let { list -> FanqieSection(t, list) }.takeIf { it != null && it.books.isNotEmpty() }
                        }
                    }.awaitAll().filterNotNull()
                }
                if (sections.isNotEmpty()) _fanqieSections.value = sections

                val boxes = runCatching { com.yg.comic.source.qimao.QimaoRank.fetchRankBoxes() }.getOrNull() ?: emptyList()
                if (boxes.isNotEmpty()) _qimaoBoxes.value = boxes
                _recommendLoaded.value = sections.isNotEmpty() || boxes.isNotEmpty()
                // 封面补齐：榜单只有每盒第 1 条带 <img>、番茄「最近更新」区也没有封面。
                // 先发布无封面数据（首屏不等），后台补齐后再重发。
                backfillRecommendCovers(sections, boxes)
            } finally {
                _recommendLoading.value = false
            }
        }
    }

    /**
     * 封面补齐：对 coverUrl 为空的推荐书并发查封面，成功后合并回 StateFlow 重发。
     *
     * - 七猫榜单：只有每盒第 1 条 SSR 带 <img>，其余 35 条无封面 → QimaoProvider.coverBySearch(书名, bookId)
     * - 番茄「最近更新」：/api/rank/recent/update/list 数据里没有封面字段 → /api/book/info 的 thumbUri
     *
     * 只对空封面书发请求；限并发 6，失败静默（保留无封面原样）。
     */
    private suspend fun backfillRecommendCovers(
        sections: List<FanqieSection>,
        boxes: List<com.yg.comic.source.qimao.QimaoRank.RankBox>,
    ) {
        val sem = Semaphore(6)
        // 七猫榜单：bookUrl = "qm:<bookId>"
        val qmNeed = boxes.flatMap { it.books }.filter { it.coverUrl.isBlank() && it.bookUrl.startsWith("qm:") }
        if (qmNeed.isNotEmpty()) {
            val covers = coroutineScope {
                qmNeed.map { b ->
                    async(Dispatchers.IO) {
                        sem.withPermit {
                            runCatching {
                                com.yg.comic.source.qimao.QimaoProvider.coverBySearch(b.name, b.bookUrl.removePrefix("qm:"))
                            }.getOrNull()?.let { b.bookUrl to it }
                        }
                    }
                }.awaitAll().filterNotNull().toMap()
            }
            if (covers.isNotEmpty()) {
                _qimaoBoxes.value = _qimaoBoxes.value.map { box ->
                    box.copy(books = box.books.map { b -> covers[b.bookUrl]?.let { b.copy(coverUrl = it) } ?: b })
                }
            }
        }
        // 番茄「最近更新」：bookUrl = "fy:<bookId>"
        val fyNeed = sections.flatMap { it.books }.filter { it.coverUrl.isBlank() && it.bookUrl.startsWith("fy:") }
        if (fyNeed.isNotEmpty()) {
            val covers = coroutineScope {
                fyNeed.map { b ->
                    async(Dispatchers.IO) {
                        sem.withPermit {
                            runCatching { FanqieProvider.coverById(b.bookUrl.removePrefix("fy:")) }
                                .getOrNull()?.let { b.bookUrl to it }
                        }
                    }
                }.awaitAll().filterNotNull().toMap()
            }
            if (covers.isNotEmpty()) {
                _fanqieSections.value = _fanqieSections.value.map { sec ->
                    sec.copy(books = sec.books.map { b -> covers[b.bookUrl]?.let { b.copy(coverUrl = it) } ?: b })
                }
            }
        }
    }

    // ═══════════════════ 368：听书 / 漫画封面推荐流（独立状态，不与小说钻取态互串）═══════════════════

    private val _audioFeedKey = MutableStateFlow("fanqie") // "fanqie" 或 "src:<id>"
    val audioFeedKey: StateFlow<String> = _audioFeedKey.asStateFlow()

    private val _audioFeedCat = MutableStateFlow(HomeFeedHelper.AUDIO_CATEGORIES.first())
    val audioFeedCat: StateFlow<String> = _audioFeedCat.asStateFlow()

    private val _audioFeedBooks = MutableStateFlow<List<SourcedBook>>(emptyList())
    val audioFeedBooks: StateFlow<List<SourcedBook>> = _audioFeedBooks.asStateFlow()

    private val _audioFeedLoading = MutableStateFlow(false)
    val audioFeedLoading: StateFlow<Boolean> = _audioFeedLoading.asStateFlow()

    private val _audioFeedError = MutableStateFlow("")
    val audioFeedError: StateFlow<String> = _audioFeedError.asStateFlow()

    private val _audioFeedLoadingMore = MutableStateFlow(false)
    val audioFeedLoadingMore: StateFlow<Boolean> = _audioFeedLoadingMore.asStateFlow()

    private val _audioFeedHasMore = MutableStateFlow(false)
    val audioFeedHasMore: StateFlow<Boolean> = _audioFeedHasMore.asStateFlow()

    private var audioFeedJob: Job? = null
    private var audioFeedLoadedKey: String = ""
    private var audioFeedPage: Int = 0
    private var audioFeedSeed: Long = 0L
    private val _audioFeedAppendError = MutableStateFlow("")
    val audioFeedAppendError: StateFlow<String> = _audioFeedAppendError.asStateFlow()

    /** 听书非番茄源可用分类胶囊（无分类时由 UI 用关键词搜索胶囊兜底） */
    fun audioSourceCategories(src: BookSourceEntity): List<ExploreCategory> =
        if (HomeFeedHelper.isFanqieAudioSource(src)) emptyList()
        else parseExploreCategories(src.json).filter { it.url.isNotBlank() && it.url != "filter" }

    fun loadAudioFeed(
        src: BookSourceEntity?,
        categoryKey: String? = null,
        force: Boolean = false,
        allSources: List<BookSourceEntity> = enabledSources.value,
    ) {
        val isFanqie = src == null || HomeFeedHelper.isFanqieAudioSource(src)
        val entity = if (isFanqie) HomeFeedHelper.fanqieAudioEntity(allSources) else src!!
        val sourceKey = if (isFanqie) "fanqie" else "src:${entity.id}"
        val cat = categoryKey?.takeIf { it.isNotBlank() } ?: run {
            if (isFanqie) {
                // 从其它源的分类 URL 切回番茄听书时，不能拿上一个源的 URL 当番茄搜索词，须回落到合法分类关键词
                _audioFeedCat.value.takeIf { prev -> HomeFeedHelper.AUDIO_CATEGORIES.contains(prev) }
                    ?: HomeFeedHelper.AUDIO_CATEGORIES.first()
            } else audioSourceCategories(entity).firstOrNull()?.url ?: HomeFeedHelper.AUDIO_CATEGORIES.first()
        }
        _audioFeedKey.value = sourceKey
        _audioFeedCat.value = cat
        val cacheKey = "$sourceKey|$cat"
        if (!force && audioFeedLoadedKey == cacheKey && _audioFeedBooks.value.isNotEmpty()) return

        audioFeedJob?.cancel()
        audioFeedPage = 0
        audioFeedSeed = System.nanoTime()
        _audioFeedAppendError.value = ""
        _audioFeedLoadingMore.value = false
        _audioFeedHasMore.value = isFanqie
        audioFeedJob = viewModelScope.launch(Dispatchers.IO) {
            _audioFeedLoading.value = true
            _audioFeedError.value = ""
            if (_audioFeedBooks.value.isEmpty() || audioFeedLoadedKey != cacheKey) {
                _audioFeedBooks.value = emptyList()
            }
            try {
                val result: Result<List<SourcedBook>> = runCatching {
                    if (isFanqie) {
                        HomeFeedHelper.loadFanqieAudioRecommend(cat, 20, 0, emptySet(), audioFeedSeed)
                            .map { b -> SourcedBook(b, entity) }
                            .distinctBy { it.book.bookUrl }
                    } else {
                        val cats = audioSourceCategories(entity)
                        val books: List<SearchBook> = when {
                            cat.startsWith("kw:") -> SourceRepository.search(entity.json, cat.removePrefix("kw:"), 1).getOrThrow()
                            cats.isNotEmpty() -> SourceRepository.explore(entity.json, cat, 1).getOrThrow()
                            else -> SourceRepository.search(entity.json, cat, 1).getOrThrow()
                        }.filter { it.bookUrl.isNotBlank() }
                        mergeBooks(books.map { it to entity })
                    }
                }
                result.onSuccess { list ->
                    _audioFeedBooks.value = list
                    if (list.isNotEmpty()) {
                        audioFeedLoadedKey = cacheKey
                        _audioFeedHasMore.value = isFanqie
                    } else {
                        _audioFeedHasMore.value = false
                        _audioFeedError.value = "「${cat.removePrefix("kw:")}」暂未找到有声书，可换分类或点重试"
                    }
                }.onFailure { e ->
                    if (_audioFeedBooks.value.isEmpty()) {
                        _audioFeedError.value = "听书加载失败：${e.message ?: "网络异常"}"
                    }
                    _audioFeedHasMore.value = false
                }
            } finally {
                _audioFeedLoading.value = false
            }
        }
    }

    /** 听书「换一批」：保持当前分类但换随机种子重新拉取，保证内容与顺序都变化。 */
    fun refreshAudioFeed(src: BookSourceEntity?, allSources: List<BookSourceEntity> = enabledSources.value) {
        loadAudioFeed(src, categoryKey = _audioFeedCat.value, force = true, allSources = allSources)
    }

    /** 听书列表滑到底部时继续加载下一页（只对番茄听书分页，其它源不重复拉第一页）。 */
    fun loadMoreAudioFeed(src: BookSourceEntity?, allSources: List<BookSourceEntity> = enabledSources.value) {
        val isFanqie = src == null || HomeFeedHelper.isFanqieAudioSource(src)
        if (!isFanqie) return
        if (_audioFeedLoading.value || _audioFeedLoadingMore.value || !_audioFeedHasMore.value) return
        if (audioFeedPage >= 24) {
            _audioFeedHasMore.value = false
            return
        }
        val entity = HomeFeedHelper.fanqieAudioEntity(allSources)
        val cat = _audioFeedCat.value
        val existing = _audioFeedBooks.value
        audioFeedJob = viewModelScope.launch(Dispatchers.IO) {
            _audioFeedLoadingMore.value = true
            _audioFeedAppendError.value = ""
            try {
                var page = audioFeedPage
                var merged = existing
                var loadedAny = false
                // 某一页被有声过滤后为空时自动再翻一页，最多连续尝试 3 页，避免用户滑到底没反应。
                for (attempt in 0 until 3) {
                    if (page >= 24) break
                    page += 1
                    val exclude = merged.mapNotNull { sb ->
                        sb.book.bookUrl.substringAfterLast(":", "").takeIf { it.isNotBlank() }
                    }.toSet()
                    val more = HomeFeedHelper.loadFanqieAudioRecommend(cat, 20, page, exclude, audioFeedSeed)
                        .map { b -> SourcedBook(b, entity) }
                    val next = (merged + more).distinctBy { it.book.bookUrl }
                    audioFeedPage = page
                    if (next.size > merged.size) {
                        merged = next
                        _audioFeedBooks.value = merged
                        loadedAny = true
                        break
                    }
                }
                _audioFeedHasMore.value = loadedAny && audioFeedPage < 24
            } catch (e: Exception) {
                _audioFeedAppendError.value = "加载更多失败，点此重试"
            } finally {
                _audioFeedLoadingMore.value = false
            }
        }
    }

    private val _comicFeedSourceKey = MutableStateFlow("auto") // "auto" = 精选漫画源；其余 "src:<id>"
    val comicFeedSourceKey: StateFlow<String> = _comicFeedSourceKey.asStateFlow()

    private val _comicFeedCat = MutableStateFlow("")
    val comicFeedCat: StateFlow<String> = _comicFeedCat.asStateFlow()

    private val _comicFeedBooks = MutableStateFlow<List<SourcedBook>>(emptyList())
    val comicFeedBooks: StateFlow<List<SourcedBook>> = _comicFeedBooks.asStateFlow()

    private val _comicFeedLoading = MutableStateFlow(false)
    val comicFeedLoading: StateFlow<Boolean> = _comicFeedLoading.asStateFlow()

    private val _comicFeedError = MutableStateFlow("")
    val comicFeedError: StateFlow<String> = _comicFeedError.asStateFlow()

    private var comicFeedJob: Job? = null
    private var comicFeedLoadedKey: String = ""

    /** 漫画源分类胶囊：Mihon 给「热门/最近更新」，普通源给 exploreUrl 分类（过滤 filter 占位项） */
    fun comicSourceCategories(src: BookSourceEntity): List<ExploreCategory> =
        if (isMihonSource(src)) listOf(ExploreCategory("热门", "popular"), ExploreCategory("最近更新", "latest"))
        else parseExploreCategories(src.json).filter { it.url.isNotBlank() && it.url != "filter" }

    fun loadComicFeed(src: BookSourceEntity?, categoryUrl: String? = null, force: Boolean = false, sourceKeyOverride: String? = null) {
        if (src == null) {
            _comicFeedSourceKey.value = "auto"
            _comicFeedBooks.value = emptyList()
            _comicFeedError.value = "当前体系还没有可用的漫画源，请到书源页启用漫画源"
            return
        }
        val sourceKey = sourceKeyOverride ?: "src:${src.id}"
        val cats = comicSourceCategories(src)
        val cat = categoryUrl?.takeIf { it.isNotBlank() } ?: run {
            if (isMihonSource(src)) "popular" else cats.firstOrNull()?.url.orEmpty()
        }
        _comicFeedSourceKey.value = sourceKey
        _comicFeedCat.value = cat
        val cacheKey = "$sourceKey|$cat"
        if (!force && comicFeedLoadedKey == cacheKey && _comicFeedBooks.value.isNotEmpty()) return

        comicFeedJob?.cancel()
        comicFeedJob = viewModelScope.launch(Dispatchers.IO) {
            _comicFeedLoading.value = true
            _comicFeedError.value = ""
            if (comicFeedLoadedKey != cacheKey || _comicFeedBooks.value.isEmpty()) {
                _comicFeedBooks.value = emptyList()
            }
            try {
                val result: Result<List<SourcedBook>> = runCatching {
                    val books: List<SearchBook> = when {
                        cat.startsWith("kw:") -> SourceRepository.search(src.json, cat.removePrefix("kw:"), 1).getOrThrow()
                        cat.isNotBlank() -> SourceRepository.explore(src.json, cat, 1).getOrThrow()
                        else -> SourceRepository.search(src.json, HomeFeedHelper.COMIC_FALLBACK_KEYWORDS.first(), 1).getOrThrow()
                    }.filter { it.bookUrl.isNotBlank() }
                    mergeBooks(books.map { it to src })
                }
                result.onSuccess { list ->
                    _comicFeedBooks.value = list
                    if (list.isNotEmpty()) comicFeedLoadedKey = cacheKey
                    else _comicFeedError.value = "该来源暂时没有返回书籍，可换分类/源或点重试"
                }.onFailure { e ->
                    _comicFeedBooks.value = emptyList()
                    _comicFeedError.value = "漫画加载失败：${e.message ?: "网络异常"}"
                }
            } finally {
                _comicFeedLoading.value = false
            }
        }
    }
}
