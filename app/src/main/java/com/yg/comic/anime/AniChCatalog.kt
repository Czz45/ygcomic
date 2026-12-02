package com.yg.comic.anime

import com.yg.comic.diagnostics.AppDiagnostics
import com.yg.comic.diagnostics.DiagEvent
import com.yg.comic.diagnostics.DiagModule
import com.yg.comic.diagnostics.DiagPhase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.Base64
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * AniCh 核心在 Rust（anich.rs），Kotlin 只做网络接线 + 薄封装。
 * - 域名候选：内置活域名 + 启动拉 GitHub api.json 补充（Rust 合并，失败用内置兜底）；
 * - 首页三档：本季=latest、放送=latest 按 airdate 分星期、热门=list?type=tv（AniCh 无热度概念）；
 * - 详情/选集/直链：detail(JSON)/episodes(pb)/vod(pb) 全交 Rust 解码，直链过滤已在 Rust 做；
 * - 封面：AniCh 返回 wework.qpic.cn，仅放行 https 封面。
 */
/**
 * 域名/时间线缓存（SharedPreferences 等）：启动先用缓存的端点，再后台更新。
 * 回调都可能在 IO 线程调用，实现方自己保证线程安全（SharedPreferences 本身就是）。
 */
internal interface AniChEndpointCache {
    fun readEndpoints(): List<String>
    fun writeEndpoints(endpoints: List<String>)
    fun readRefreshedAt(): Long
    fun writeRefreshedAt(at: Long)
}

/** AniCh `/bangumi/tag` 返回的分类/标签项（名称 + 作品数 + 配图）。 */
internal data class AniChTag(val name: String, val count: Int, val image: String?)

internal class AniChCatalog(
    private val engine: AnimeEngine,
    private val record: (DiagEvent) -> Unit = { AppDiagnostics.record(it) },
    injectedClient: OkHttpClient? = null,
    private val cache: AniChEndpointCache? = null,
) {
    /**
     * 首页/搜索用的快客户端：单域名最多 5 秒，超时立刻换下一个域名。
     * 309：以前是 15s，两个域名全卡住就是 30 秒起步，手机上表现为一直转圈。
     */
    private val client = injectedClient ?: OkHttpClient.Builder()
        .callTimeout(5, TimeUnit.SECONDS)
        .connectTimeout(4, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    /** 拉详情/选集/直链用的客户端：10 秒，别让点播在弱网上一刀切失败。 */
    private val resolveClient = injectedClient ?: OkHttpClient.Builder()
        .callTimeout(10, TimeUnit.SECONDS)
        .connectTimeout(5, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    /** 后台拉 api.json 用的短超时客户端：3 秒拉不到就放弃，反正有缓存/内置域名兜底。 */
    private val refreshClient = injectedClient ?: OkHttpClient.Builder()
        .callTimeout(3, TimeUnit.SECONDS)
        .connectTimeout(3, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val refreshScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val refreshing = AtomicBoolean(false)

    private val json = Json { ignoreUnknownKeys = true }

    /** 端点优先级：上次成功解析的缓存 → 内置。运行时可被后台刷新覆盖。 */
    private var endpoints: List<String> = cache?.readEndpoints()?.filter { it.isNotBlank() }
        ?.takeIf { it.isNotEmpty() }
        ?: AniChProtocol.BUILTIN_ENDPOINTS

    private var refreshedAt: Long = cache?.readRefreshedAt() ?: 0L

    /**
     * 后台刷新域名，**绝不阻塞首页/搜索**（309）。
     * 每次调用只在超过 [REFRESH_INTERVAL_MS] 且没有在跑的时候才真正发起；失败也算跑过，避免反复干等。
     */
    fun scheduleRefresh(now: Long = System.currentTimeMillis()) {
        if (now - refreshedAt < REFRESH_INTERVAL_MS) return
        if (!refreshing.compareAndSet(false, true)) return
        refreshScope.launch {
            try {
                refreshEndpoints()
            } finally {
                refreshedAt = System.currentTimeMillis()
                cache?.writeRefreshedAt(refreshedAt)
                refreshing.set(false)
            }
        }
    }

    /** 让下次 [scheduleRefresh] 立刻重试（首页兜底后用户点「重试」时用）。 */
    fun invalidateRefreshThrottle() {
        refreshedAt = 0L
        cache?.writeRefreshedAt(0L)
    }

    /**
     * 刷新域名：从 GitHub contents API 拉 api.json（base64）→ 解出 JSON 文本 →
     * 交给 Rust anichResolveApis 合并。失败一律保留缓存/内置兜底，不让首页白屏。
     * 309：改用 3 秒短超时客户端，且只在后台调用，不再出现在首页加载的关键路径上。
     */
    suspend fun refreshEndpoints() = withContext(Dispatchers.IO) {
        val apiJsonUrl = "https://api.github.com/repos/Sle2p/AniCh/contents/api.json"
        try {
            val body = getText(refreshClient, apiJsonUrl, "application/vnd.github+json")
            val content = json.parseToJsonElement(body).jsonObject["content"]?.jsonPrimitive?.contentOrNull
                ?: throw IOException("anich_api_json_no_content")
            val decoded = String(Base64.getDecoder().decode(content.replace("\n", "")), Charsets.UTF_8)
            val refreshed = engine.anichResolveApis(decoded)
            if (refreshed.isNotEmpty()) {
                endpoints = refreshed
                cache?.writeEndpoints(refreshed)
            }
        } catch (_: Exception) {
            // 动态更新失败：保留缓存/内置域名，首页照走。
        }
        record(DiagEvent(DiagModule.ANIME, DiagPhase.CATALOG_ENDPOINT, count = endpoints.size))
    }

    /**
     * 首页三档数据。AniCh 无"热门"排序：本季=latest、热门=list?type=tv（全站 TV 目录）、
     * 放送=latest 按 airdate 分星期。返回空表示这一路失败，交给上层兜底。
     */
    suspend fun browse(mode: BangumiMode, weekday: Int = 0): List<BangumiTitle> =
        browseOrNull(mode, weekday) ?: emptyList()

    /**
     * 首页三档数据。**返回 null = 所有域名都失败**（上层据此切备用源），
     * 返回空表 = 接口正常但这一档没内容（例如放送档某天没有番），不该触发兜底。
     */
    suspend fun browseOrNull(mode: BangumiMode, weekday: Int = 0): List<BangumiTitle>? = withContext(Dispatchers.IO) {
        val path = when (mode) {
            BangumiMode.Popular -> "/bangumi/list?skip=0&type=tv"
            else -> "/bangumi/latest"
        }
        var lastError: Exception? = null
        var succeeded = 0
        for (base in endpoints) {
            try {
                val url = "${base.trimEnd('/')}$path"
                val bodyBytes = getBytes(client, url, "application/octet-stream")
                val byteArrayJson = bytesToJson(bodyBytes)
                val titles = if (mode == BangumiMode.Popular) engine.anichDecodeList(byteArrayJson)
                             else engine.anichDecodeLatest(byteArrayJson)
                succeeded++
                var picked = titles
                if (mode == BangumiMode.Schedule && weekday in 1..7) {
                    picked = titles.filter { weekdayOf(it.airdate) == weekday }
                }
                if (picked.isNotEmpty()) {
                    record(DiagEvent(DiagModule.ANIME, DiagPhase.CATALOG_ROUTE, count = 1))
                    return@withContext picked.map { it.toBangumiTitle() }
                }
                lastError = IOException("anich_empty_catalog")
            } catch (e: Exception) {
                lastError = e
            }
        }
        record(DiagEvent(DiagModule.ANIME, DiagPhase.CATALOG_ROUTE, count = 2,
            error = com.yg.comic.diagnostics.diagError(lastError ?: IOException("anich_exhausted"))))
        if (succeeded > 0) emptyList() else null
    }

    /**
     * 番剧搜索：AniCh 自己的 `/bangumi/search?keyword=&skip=`（与 `/bangumi/list` 同一套 pb，
     * 走 Rust `parse_list` 解码），搜出来的就是 AniCh 库里的条目，点进去能直接播。
     * 注意两个坑（实测）：①`skip` 必须带，漏了就 500 unauthorized；②查无结果也是 500 →
     * 一律当"没有结果"，不当错误抛，避免搜索框报红。
     */
    suspend fun search(query: String, skip: Int = 0): List<BangumiTitle> =
        searchOrNull(query, skip) ?: emptyList()

    /**
     * 同上：null = 所有域名都失败（上层回退 bgm 搜索），空表 = AniCh 库里确实没有这个番。
     */
    suspend fun searchOrNull(query: String, skip: Int = 0): List<BangumiTitle>? = withContext(Dispatchers.IO) {
        val keyword = query.trim()
        if (keyword.isEmpty()) return@withContext emptyList()
        val encoded = java.net.URLEncoder.encode(keyword, "UTF-8")
        var lastError: Exception? = null
        var succeeded = 0
        for (base in endpoints) {
            try {
                val url = "${base.trimEnd('/')}/bangumi/search?keyword=$encoded&skip=${skip.coerceAtLeast(0)}"
                val titles = engine.anichDecodeList(bytesToJson(getBytes(client, url, "application/octet-stream")))
                succeeded++
                if (titles.isNotEmpty()) {
                    record(DiagEvent(DiagModule.ANIME, DiagPhase.SEARCH, count = titles.size))
                    return@withContext titles.map { it.toBangumiTitle() }
                }
                lastError = IOException("anich_empty_search")
            } catch (e: Exception) {
                lastError = e
            }
        }
        record(DiagEvent(DiagModule.ANIME, DiagPhase.SEARCH, count = 0,
            error = com.yg.comic.diagnostics.diagError(lastError ?: IOException("anich_search_exhausted"))))
        // 实测：AniCh 查无结果也返回 500 unauthorized → 走到这里多半是"没这个番"，
        // 但只要有域名是成功响应的，就当真空结果；全都报错才交给上层回退 bgm。
        if (succeeded > 0) emptyList() else null
    }

    /**
     * AniCh 列表接口 `/bangumi/list`（pb，与 latest 同解码），支持类型/语言/年份/分类/标签筛选与分页。
     * 索引=type/lang/year，分类点进去=genre，标签点进去=mark。
     * 返回 null=所有域名都失败；空表=接口正常但该筛选无内容（翻到底/空分类）。
     */
    suspend fun listOrNull(
        skip: Int = 0,
        type: String? = null,
        lang: String? = null,
        year: Int? = null,
        genre: String? = null,
        mark: String? = null,
    ): List<BangumiTitle>? = withContext(Dispatchers.IO) {
        val enc = { v: String -> java.net.URLEncoder.encode(v, "UTF-8") }
        val query = buildString {
            append("skip=").append(skip.coerceAtLeast(0))
            type?.takeIf { it.isNotBlank() }?.let { append("&type=").append(enc(it)) }
            lang?.takeIf { it.isNotBlank() }?.let { append("&lang=").append(enc(it)) }
            year?.takeIf { it > 0 }?.let { append("&year=").append(it) }
            genre?.takeIf { it.isNotBlank() }?.let { append("&genre=").append(enc(it)) }
            mark?.takeIf { it.isNotBlank() }?.let { append("&mark=").append(enc(it)) }
        }
        val path = "/bangumi/list?$query"
        var lastError: Exception? = null
        var succeeded = 0
        for (base in endpoints) {
            try {
                val url = "${base.trimEnd('/')}$path"
                val titles = engine.anichDecodeList(bytesToJson(getBytes(client, url, "application/octet-stream")))
                succeeded++
                if (titles.isNotEmpty()) {
                    record(DiagEvent(DiagModule.ANIME, DiagPhase.CATALOG_ROUTE, count = titles.size))
                    return@withContext titles.map { it.toBangumiTitle() }
                }
                lastError = IOException("anich_empty_list")
            } catch (e: Exception) {
                lastError = e
                // 实测：AniCh 某些空筛选（无数据的年份/语言）也返回 500 → 视为"端点可达但空"。
                if (e.message == "anich_http_500") succeeded++
            }
        }
        record(DiagEvent(DiagModule.ANIME, DiagPhase.CATALOG_ROUTE, count = 0,
            error = com.yg.comic.diagnostics.diagError(lastError ?: IOException("anich_list_exhausted"))))
        if (succeeded > 0) emptyList() else null
    }

    /**
     * AniCh 分类/标签：`/bangumi/tag?type=genre|mark&skip=`，返回 JSON 数组 [{name,count,image}]。
     * 分类页=genre、标签页=mark。返回 null=全域名失败；空表=无数据。
     */
    suspend fun tagsOrNull(type: String, skip: Int = 0): List<AniChTag>? = withContext(Dispatchers.IO) {
        val safeType = if (type == "mark") "mark" else "genre"
        var lastError: Exception? = null
        var succeeded = 0
        for (base in endpoints) {
            try {
                val url = "${base.trimEnd('/')}/bangumi/tag?type=$safeType&skip=${skip.coerceAtLeast(0)}"
                val text = getText(client, url, "application/json")
                val tags = json.parseToJsonElement(text).jsonArray.mapNotNull { el ->
                    val o = el.jsonObject
                    val name = o["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    AniChTag(name, o["count"]?.jsonPrimitive?.intOrNull ?: 0, o["image"]?.jsonPrimitive?.contentOrNull)
                }
                succeeded++
                return@withContext tags
            } catch (e: Exception) {
                lastError = e
                if (e.message == "anich_http_500") succeeded++
            }
        }
        record(DiagEvent(DiagModule.ANIME, DiagPhase.CATALOG_ROUTE, count = 0,
            error = com.yg.comic.diagnostics.diagError(lastError ?: IOException("anich_tag_exhausted"))))
        if (succeeded > 0) emptyList() else null
    }

    /** 详情：AniCh detail JSON → Rust 解码 → AniChDetail。 */
    suspend fun detail(id: Int): AniChDetail = withContext(Dispatchers.IO) {
        val body = getFirstText("/bangumi/detail/$id", "application/json")
        engine.anichDecodeDetail(body)
    }

    /** 剧集列表：AniCh episodes pb → Rust 解码 → AniChEpisode 列表。 */
    suspend fun episodes(id: Int): List<AniChEpisode> = withContext(Dispatchers.IO) {
        val bytes = getFirstBytes("/bangumi/episodes/$id", "application/octet-stream")
        engine.anichDecodeEpisodes(bytesToJson(bytes))
    }

    /** 直链：AniCh vod pb(JSON数组文字) → Rust 解码+过滤 → 真线路列表。 */
    suspend fun vod(id: Int, episode: Int): List<AniChVodLink> = withContext(Dispatchers.IO) {
        val body = getFirstText("/vod/$id/$episode", "application/json")
        engine.anichDecodeVod(body)
    }

    /** 当前域名列表（诊断/测试用）。 */
    fun currentEndpoints(): List<String> = endpoints.toList()

    /**
     * 把 AniCh VOD 真线路转成播放器可用的 AnimeVariant。
     * mediaType 按 URL 后缀推（hls/mp4）— 纯接线，与 Rust infer_play_media_type 同规则。
     */
    fun vodLinksToVariants(links: List<AniChVodLink>, episodeNumber: Int): List<AnimeVariant> =
        links.mapIndexed { index, link ->
            val lower = link.url.substringBefore('?').lowercase()
            val mediaType = when {
                lower.contains(".m3u8") -> "hls"
                lower.contains(".mp4") -> "mp4"
                else -> null
            }
            AnimeVariant(
                sourceId = "anich:$episodeNumber:$index",
                sourceName = link.caption.ifBlank { "AniCh线路${index + 1}" },
                mediaUrl = link.url,
                pageUrl = null,
                mediaType = mediaType,
            )
        }

    private fun getFirstBytes(path: String, accept: String): ByteArray {
        var lastError: Exception? = null
        for (base in endpoints) {
            try {
                return getBytes(resolveClient, "${base.trimEnd('/')}$path", accept)
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw lastError ?: IOException("anich_no_endpoints")
    }

    private fun getFirstText(path: String, accept: String): String =
        String(getFirstBytes(path, accept), Charsets.UTF_8)

    private fun AniChTitle.toBangumiTitle(): BangumiTitle = BangumiTitle(
        id = id,
        chinese = title,
        original = "",
        cover = image?.takeIf { it.startsWith("https://", true) },
        airDate = if (airdate > 0) formatAirdate(airdate) else "",
        summary = name,
        source = TitleSource.ANICH,
    )

    private fun getBytes(http: OkHttpClient, url: String, accept: String): ByteArray {
        val response = http.newCall(Request.Builder().url(url)
            .header("User-Agent", AniChProtocol.USER_AGENT)
            .header("Accept", accept).build()).execute()
        response.use {
            if (!it.isSuccessful) throw IOException("anich_http_${it.code}")
            return it.body?.bytes() ?: throw IOException("anich_empty_body")
        }
    }

    private fun getText(http: OkHttpClient, url: String, accept: String): String =
        String(getBytes(http, url, accept), Charsets.UTF_8)

    private companion object {
        /** 域名配置最多半小时刷一次；期间不重复拉 GitHub，避免每次打开首页都干等。 */
        const val REFRESH_INTERVAL_MS = 30L * 60L * 1000L
    }
}

/** protobuf 字节数组转 [1,2,3] JSON 文字，避免二进制过 JNI。 */
internal fun bytesToJson(bytes: ByteArray): String =
    bytes.joinToString(prefix = "[", postfix = "]") { (it.toInt() and 0xff).toString() }

/** AniCh airdate 是 unix 秒（double）。返回本地日历的周几（1=周日..7=周六，与 java Calendar 一致）。 */
internal fun weekdayOf(airdateSeconds: Double): Int {
    if (airdateSeconds <= 0) return 0
    val cal = Calendar.getInstance(TimeZone.getDefault()).apply {
        timeInMillis = (airdateSeconds * 1000).toLong()
    }
    return cal.get(Calendar.DAY_OF_WEEK)
}

/** 放送档显示的日期文字（yyyy-MM-dd）。 */
internal fun formatAirdate(airdateSeconds: Double): String {
    if (airdateSeconds <= 0) return ""
    val cal = Calendar.getInstance(TimeZone.getDefault()).apply {
        timeInMillis = (airdateSeconds * 1000).toLong()
    }
    return "%04d-%02d-%02d".format(cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH))
}
