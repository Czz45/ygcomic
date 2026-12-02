package com.yg.comic.anime

import com.yg.comic.diagnostics.AppDiagnostics
import com.yg.comic.diagnostics.DiagError
import com.yg.comic.diagnostics.DiagEvent
import com.yg.comic.diagnostics.DiagModule
import com.yg.comic.diagnostics.DiagPhase
import com.yg.comic.diagnostics.diagError
import com.yg.comic.diagnostics.elapsedDiag
import java.io.IOException
import java.text.Normalizer
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal enum class BangumiMode { Season, Popular, Schedule, Search }

/** 首页条目来源：AniCh 数字 id 与 bgm subject id 不兼容，点播链路必须分流。 */
internal enum class TitleSource { BGM, ANICH }

internal data class BangumiTitle(
    val id: Int,
    val chinese: String,
    val original: String,
    val cover: String?,
    val airDate: String,
    val summary: String,
    val aliases: List<String> = emptyList(),
    /** AniCh 首页条目来源标记：AniCh 的 id 与 bgm subject id 不通用，点播必须走 AniCh 自己的链路。 */
    val source: TitleSource = TitleSource.BGM,
) {
    val isAniCh get() = source == TitleSource.ANICH
    val title get() = chinese.ifBlank { original }
    val names get() = (listOf(chinese, original) + aliases).filter { it.isNotBlank() }
        .distinctBy(::animeTitleKey).take(5)

    fun matches(title: String): Boolean {
        val key = animeTitleKey(title)
        return key.isNotEmpty() && names.any { animeTitleKey(it) == key }
    }
}

internal data class BangumiPage(val items: List<BangumiTitle>, val nextOffset: Int?)

// Keep words, digits and season suffixes. Never accept substring or fuzzy matches.
private fun animeTitleKey(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC)
    .lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{M}\\p{N}]"), "")

/**
 * 297 假200早判：Content-Type 声明 json 且 body 首字符是 { 或 [ 才算真 JSON。
 * bgm.lat 那种"HTTP200 但返回 HTML 确认页"在这里立刻判失败，不等到 Json.parse。
 */
internal fun looksLikeJsonResponse(contentType: String?, body: String): Boolean {
    if (contentType?.contains("html", ignoreCase = true) == true) return false
    val trimmed = body.trimStart()
    return trimmed.startsWith("{") || trimmed.startsWith("[")
}

/** 297 本地兜底：用 animeTitleKey 对中文名/原名/别名做规范化后包含匹配，query 空返回空。 */
internal fun filterLocalTitles(items: List<BangumiTitle>, query: String): List<BangumiTitle> {
    val key = animeTitleKey(query)
    if (key.isEmpty()) return emptyList()
    return items.filter { title -> title.names.any { name -> animeTitleKey(name).contains(key) } }
}

/**
 * 299 首页慢小优化：首页三档失败时先用已缓存的 [cached] 顶上，别整屏空白干等。
 * - 本轮抓到新数据 [fresh] 非空 → 用新数据（正常路径）；
 * - 搜索模式 → 永不拿缓存冒充搜索结果（搜索必须走全网，范围不能缩水）；
 * - 其余三档失败 → 用缓存先显示。
 * 只决定"显示什么"，不动 296 的镜像主线路/兜底切换逻辑，也不引入新状态机。
 */
internal fun catalogFallbackItems(
    mode: BangumiMode,
    fresh: List<BangumiTitle>,
    cached: List<BangumiTitle>,
): List<BangumiTitle> = when {
    fresh.isNotEmpty() -> fresh
    mode == BangumiMode.Search -> emptyList()
    else -> cached
}

internal class BangumiCatalog(
    private val record: (DiagEvent) -> Unit = { AppDiagnostics.record(it) },
    injectedClient: OkHttpClient? = null,
    private val useKazumiMirror: Boolean = true,
    private val searchTimeoutMs: Long = 6_000L,
) {
    private val host = "https://api.bgm.tv/".toHttpUrl()
    // 国内镜像优先，原站兜底；只切 host，路径/查询结构完全不变。
    private val hosts = listOf("https://api.bgm.lat/", "https://api.bgm.tv/").map { it.toHttpUrl() }
    // 首页三档主线路：原版自建缓存镜像，实测热门 0.15s / 本季 0.72s。搜索不走这里（要签名我们没有）。
    private val kazumiHost = "https://api.kazumi.fyi/".toHttpUrl()
    private val client = injectedClient ?: OkHttpClient.Builder()
        .addInterceptor(AppDiagnostics.network(DiagModule.ANIME))
        .callTimeout(12, TimeUnit.SECONDS)
        .followRedirects(false).build()

    suspend fun browse(
        mode: BangumiMode, query: String, day: Int, offset: Int,
        localItems: List<BangumiTitle> = emptyList(),
    ): BangumiPage {
        // 本季/热门/放送三档主线路走原版自建镜像 api.kazumi.fyi（实测 0.15~0.72s，远快于 bgm 官方）。
        // 热门=popular/subjects、本季+放送=calendar/season（按星期分组）；社区镜像无 SLA，
        // 失败/超时/坏数据一律兜底回原 bgm /calendar 链路，绝不白屏。搜索仍走 bgm.tv（kazumi 搜索要签名）。
        if (mode == BangumiMode.Schedule || mode == BangumiMode.Season || mode == BangumiMode.Popular) {
            if (useKazumiMirror) {
                val mirrored = tryKazumiHome(mode, day, offset)
                if (mirrored != null) return mirrored
                record(DiagEvent(DiagModule.ANIME, DiagPhase.CATALOG_ROUTE, count = 2))
            }
            val root = fetch(Request.Builder().url(host.newBuilder().addPathSegment("calendar").build()))
            val page = calendarPage(root, mode, day, offset)
            record(DiagEvent(DiagModule.ANIME, DiagPhase.CATALOG_ENDPOINT, count = 1))
            return page
        }
        if (mode == BangumiMode.Search) return search(query, "match", null, offset, localItems)
        val url = host.newBuilder().addPathSegments("v0/subjects")
            .addQueryParameter("type", "2").addQueryParameter("sort", "rank")
            .addQueryParameter("limit", "24").addQueryParameter("offset", offset.toString()).build()
        return page(fetch(Request.Builder().url(url)), offset)
    }

    /**
     * 339-C「推荐」：bgm 全年代评分榜（GET /v0/subjects?type=2&sort=rank 分页）。
     * 与「最近更新」（AniCh latest）明确区分，是 bgm 公开库的真实 ranking，不拿 latest 凑数。
     */
    suspend fun rank(offset: Int = 0, limit: Int = 30): BangumiPage {
        val url = host.newBuilder().addPathSegments("v0/subjects")
            .addQueryParameter("type", "2").addQueryParameter("sort", "rank")
            .addQueryParameter("limit", limit.toString())
            .addQueryParameter("offset", offset.toString()).build()
        return page(fetch(Request.Builder().url(url)), offset)
    }

    /**
     * 339-C「索引」：bgm 按年份 + 平台标签做真实筛选（POST /v0/search/subjects，
     * filter.tag + filter.air_date）。bgm 的 /v0/subjects 不支持 tag 过滤，
     * 只有 search 接口的 filter.tag 生效，这里走它保证「筛选」是真的。
     */
    suspend fun index(offset: Int = 0, year: Int = 0, platform: String? = null, limit: Int = 30): BangumiPage {
        val filterObj = buildJsonObject {
            put("type", buildJsonArray { add(JsonPrimitive(2)) })
            val tag = platform?.trim().orEmpty()
            if (tag.isNotEmpty()) put("tag", buildJsonArray { add(JsonPrimitive(tag)) })
            if (year > 0) put("air_date", buildJsonArray {
                add(JsonPrimitive(">=$year-01-01"))
                add(JsonPrimitive("<${year + 1}-01-01"))
            })
        }
        val body = buildJsonObject {
            put("keyword", "")
            put("sort", "rank")
            put("filter", filterObj)
        }.toString()
        return page(postSubjects(body, offset, limit), offset)
    }

    suspend fun detail(id: Int): BangumiTitle {
        val url = host.newBuilder().addPathSegments("v0/subjects/$id").build()
        return parseTitle(fetch(Request.Builder().url(url))) ?: throw IOException("invalid subject")
    }

    /**
     * 搜索加速（297）：全网搜索能力保留，只压等待时间。
     * 1) hosts 并发竞速——谁先返回"真 JSON"用谁，假200 HTML 早判失败；
     * 2) 总超时 searchTimeoutMs（默认 6s），超时/全失败用本地首页数据按番名过滤兜底，绝不白屏。
     */
    private suspend fun search(
        query: String, order: String, period: JsonArray?, offset: Int,
        localItems: List<BangumiTitle>,
    ): BangumiPage {
        val body = buildJsonObject {
            put("keyword", query)
            put("sort", order)
            put("filter", buildJsonObject {
                put("type", buildJsonArray { add(JsonPrimitive(2)) })
                if (period != null) put("air_date", period)
            })
        }.toString().toRequestBody("application/json".toMediaType())

        val winner = withTimeoutOrNull(searchTimeoutMs) {
            coroutineScope {
                val results = Channel<Result<JsonElement>>(Channel.UNLIMITED)
                val jobs = hosts.map { candidate ->
                    launch(Dispatchers.IO) {
                        val url = candidate.newBuilder().addPathSegments("v0/search/subjects")
                            .addQueryParameter("limit", "24").addQueryParameter("offset", offset.toString()).build()
                        val request = Request.Builder().url(url).post(body)
                            .header("User-Agent", "Czz45/YGComic (Android; https://github.com/Czz45)")
                            .header("Accept", "application/json").build()
                        results.send(fetchOnceStrict(request))
                    }
                }
                var firstSuccess: JsonElement? = null
                var received = 0
                while (firstSuccess == null && received < hosts.size) {
                    val result = results.receive()
                    received++
                    if (result.isSuccess) firstSuccess = result.getOrNull()
                }
                jobs.forEach { it.cancel() }
                firstSuccess
            }
        }
        if (winner != null) {
            record(DiagEvent(DiagModule.ANIME, DiagPhase.CATALOG_ENDPOINT, count = 1))
            return page(winner, offset)
        }
        // 全网搜索全失败/超时 → 本地首页数据过滤兜底（秒出，不白屏）
        record(DiagEvent(DiagModule.ANIME, DiagPhase.CATALOG_ROUTE, count = hosts.size + 1))
        return BangumiPage(filterLocalTitles(localItems, query), null)
    }

    /** 搜索专用：拿到响应先判"真 JSON"再解析，假200 HTML 立刻失败，不等到解析阶段。 */
    private suspend fun fetchOnceStrict(request: Request): Result<JsonElement> = suspendCancellableCoroutine { continuation ->
        val start = System.nanoTime()
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                record(DiagEvent(DiagModule.ANIME, DiagPhase.LOAD, diagError(e), elapsedMs = elapsedDiag(start)))
                continuation.resume(Result.failure(e))
            }
            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    response.use {
                        if (!it.isSuccessful) throw IOException("catalog HTTP ${it.code}")
                        val source = it.body?.source() ?: throw IOException("empty catalog")
                        if (source.request(2_000_001L)) throw IOException("oversized catalog")
                        val raw = source.readUtf8()
                        if (!looksLikeJsonResponse(it.header("Content-Type"), raw)) {
                            throw IOException("catalog non-json (fake 200)")
                        }
                        Json.parseToJsonElement(raw)
                    }
                }
                result.exceptionOrNull()?.let { e ->
                    record(DiagEvent(
                        DiagModule.ANIME, DiagPhase.LOAD,
                        error = if (response.code !in 200..299) DiagError.HTTP else diagError(e),
                        status = response.code.takeIf { code -> code !in 200..299 },
                        elapsedMs = elapsedDiag(start),
                    ))
                }
                continuation.resume(result)
            }
        })
    }

    /** POST /v0/search/subjects：按 hosts 顺序试，返回首个成功 JSON（供 index 的 tag/年份筛选）。 */
    private suspend fun postSubjects(body: String, offset: Int, limit: Int): JsonElement {
        val reqBody = body.toRequestBody("application/json".toMediaType())
        var lastError: Exception? = null
        for ((index, candidate) in hosts.withIndex()) {
            try {
                val url = candidate.newBuilder().addPathSegments("v0/search/subjects")
                    .addQueryParameter("limit", limit.toString())
                    .addQueryParameter("offset", offset.toString()).build()
                val request = Request.Builder().url(url).post(reqBody)
                    .header("User-Agent", "Czz45/YGComic (Android; https://github.com/Czz45)")
                    .header("Accept", "application/json").build()
                val result = fetchOnce(request)
                if (result.isSuccess) return result.getOrThrow()
                lastError = result.exceptionOrNull() as? Exception
            } catch (e: Exception) {
                lastError = e
            }
            if (index + 1 < hosts.size) {
                record(DiagEvent(DiagModule.ANIME, DiagPhase.CATALOG_ROUTE, count = index + 2))
            }
        }
        throw lastError ?: IOException("catalog exhausted")
    }

    private fun page(root: JsonElement, offset: Int): BangumiPage {
        val obj = root as? JsonObject ?: throw IOException("invalid catalog")
        val data = obj["data"] as? JsonArray ?: throw IOException("missing catalog items")
        if (data.isEmpty()) {
            record(DiagEvent(DiagModule.ANIME, DiagPhase.LOAD, DiagError.EMPTY))
        }
        val end = offset + data.size
        val total = obj.int("total") ?: end
        return BangumiPage(data.mapNotNull(::parseTitle).distinctBy { it.id }, end.takeIf { data.isNotEmpty() && end < total })
    }

    /**
     * /calendar 返回 [{weekday:{id}, items:[subject...]}, ...]。三档排序/过滤区分：
     * 本季=全部条目按 air_date 降序、热门=按 collection.doing 降序、放送=只取指定星期。
     * 兼容旧 v0/subjects 结构（JsonObject.data）——让既有诊断/回退测试零改动仍通过。
     */
    private fun calendarPage(root: JsonElement, mode: BangumiMode, day: Int, offset: Int): BangumiPage {
        if (root is JsonObject && root["data"] is JsonArray) return page(root, offset)
        val groups = root as? JsonArray ?: throw IOException("invalid calendar")
        val entries = groups.asSequence().mapNotNull { it as? JsonObject }.flatMap { group ->
            val items = if (mode == BangumiMode.Schedule) {
                if ((group["weekday"] as? JsonObject)?.int("id") != day) emptySequence()
                else (group["items"] as? JsonArray).orEmpty().asSequence()
            } else (group["items"] as? JsonArray).orEmpty().asSequence()
            items.mapNotNull { it as? JsonObject }.map { obj ->
                obj to ((obj["collection"] as? JsonObject)?.int("doing") ?: 0)
            }
        }.toList()
        val parsed = entries.mapNotNull { (obj, doing) -> parseTitle(obj)?.let { it to doing } }
        val titles = when (mode) {
            BangumiMode.Popular -> parsed.sortedByDescending { it.second }
            BangumiMode.Season -> parsed.sortedByDescending { it.first.airDate }
            else -> parsed
        }.map { it.first }.distinctBy { it.id }
        if (titles.isEmpty()) record(DiagEvent(DiagModule.ANIME, DiagPhase.LOAD, DiagError.EMPTY))
        return BangumiPage(titles, null)
    }

    /** 尝试镜像主线路；成功且解析出条目返回页，任何失败/空数据返回 null 交给调用方兜底。 */
    private suspend fun tryKazumiHome(mode: BangumiMode, day: Int, offset: Int): BangumiPage? {
        val url = when (mode) {
            BangumiMode.Popular -> kazumiHost.newBuilder().addPathSegments("kazumi/v1/popular/subjects").build()
            BangumiMode.Season, BangumiMode.Schedule -> {
                val (start, end) = seasonRange(today())
                kazumiHost.newBuilder().addPathSegments("kazumi/v1/calendar/season")
                    .addQueryParameter("start", start).addQueryParameter("end", end).build()
            }
            else -> return null
        }
        val request = Request.Builder().url(url)
            .header("User-Agent", "Czz45/YGComic (Android; https://github.com/Czz45)")
            .header("Accept", "application/json").build()
        val root = fetchOnce(request).getOrNull() ?: return null
        val page = runCatching {
            if (mode == BangumiMode.Popular) kazumiPopularPage(root)
            else kazumiSeasonCalendarPage(root, mode, day)
        }.getOrNull() ?: return null
        if (page.items.isEmpty()) {
            record(DiagEvent(DiagModule.ANIME, DiagPhase.LOAD, DiagError.EMPTY))
            return null
        }
        record(DiagEvent(DiagModule.ANIME, DiagPhase.CATALOG_ENDPOINT, count = 1))
        return page
    }

    /**
     * 镜像热门：{data:[subject...]}，中文名 nameCN，封面 lain.bgm.tv。
     * 无 collection.doing，退化为接口默认顺序（不硬造"在追人数"排序）。
     */
    private fun kazumiPopularPage(root: JsonElement): BangumiPage {
        val obj = root as? JsonObject ?: throw IOException("invalid kazumi popular")
        val data = obj["data"] as? JsonArray ?: throw IOException("missing kazumi popular items")
        val titles = data.mapNotNull(::parseTitle).distinctBy { it.id }
        return BangumiPage(titles, null)
    }

    /**
     * 镜像本季/放送：{"1".."7":[{"subject":{...}}...]}，按星期分组。
     * 本季=全部条目按 date 降序；放送=只取 day 对应星期。中文名 nameCN/name_cn，
     * 封面是 api.bgm.tv/v0/subjects/{id}/image（新白名单）。
     */
    private fun kazumiSeasonCalendarPage(root: JsonElement, mode: BangumiMode, day: Int): BangumiPage {
        val obj = root as? JsonObject ?: throw IOException("invalid kazumi calendar")
        val keys = if (mode == BangumiMode.Schedule) listOf(day.toString()) else listOf("1", "2", "3", "4", "5", "6", "7")
        val entries = keys.flatMap { key ->
            val list = obj[key] as? JsonArray ?: return@flatMap emptyList()
            list.asSequence().mapNotNull { wrapper ->
                (wrapper as? JsonObject)?.get("subject")
            }.toList()
        }
        val parsed = entries.mapNotNull(::parseTitle).distinctBy { it.id }
        val titles = if (mode == BangumiMode.Season) parsed.sortedByDescending { it.airDate } else parsed
        return BangumiPage(titles, null)
    }

    /** 原版 anime_season.dart 的季度算法：今天所在季度的起止（YYYY-MM-DD）。 */
    private fun seasonRange(today: LocalDate): Pair<String, String> {
        val season = (today.monthValue - 1) / 3 // 0=冬(1-3) 1=春(4-6) 2=夏(7-9) 3=秋(10-12)
        val end = LocalDate.of(today.year, (season + 1) * 3, 1)
        val startMonth = season * 3
        val start = if (startMonth == 0) LocalDate.of(today.year - 1, 12, 1)
        else LocalDate.of(today.year, startMonth, 1)
        return start.toString() to end.toString()
    }

    private suspend fun fetch(builder: Request.Builder): JsonElement {
        val baseUrl = builder.build().url
        var lastError: Throwable? = null
        for ((index, candidate) in hosts.withIndex()) {
            val url = baseUrl.newBuilder().host(candidate.host).build()
            val request = builder.url(url)
                .header("User-Agent", "Czz45/YGComic (Android; https://github.com/Czz45)")
                .header("Accept", "application/json").build()
            val result = fetchOnce(request)
            if (result.isSuccess) return result.getOrThrow()
            lastError = result.exceptionOrNull()
            if (index + 1 < hosts.size) {
                record(DiagEvent(DiagModule.ANIME, DiagPhase.CATALOG_ROUTE, count = index + 2))
            }
        }
        throw lastError ?: IOException("catalog exhausted")
    }

    private suspend fun fetchOnce(request: Request): Result<JsonElement> = suspendCancellableCoroutine { continuation ->
        val start = System.nanoTime()
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                record(DiagEvent(DiagModule.ANIME, DiagPhase.LOAD, diagError(e), elapsedMs = elapsedDiag(start)))
                continuation.resume(Result.failure(e))
            }
            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    response.use {
                        if (!it.isSuccessful) throw IOException("catalog HTTP ${it.code}")
                        val source = it.body?.source() ?: throw IOException("empty catalog")
                        if (source.request(2_000_001L)) throw IOException("oversized catalog")
                        Json.parseToJsonElement(source.readUtf8())
                    }
                }
                result.exceptionOrNull()?.let { e ->
                    record(DiagEvent(
                        DiagModule.ANIME, DiagPhase.LOAD,
                        error = if (response.code !in 200..299) DiagError.HTTP else diagError(e),
                        status = response.code.takeIf { code -> code !in 200..299 },
                        elapsedMs = elapsedDiag(start),
                    ))
                }
                continuation.resume(result)
            }
        })
    }

    companion object {
        fun today(): LocalDate = LocalDate.now(ZoneId.of("Asia/Tokyo"))
    }
}

private fun parseTitle(value: JsonElement): BangumiTitle? {
    val obj = value as? JsonObject ?: return null
    if (obj.int("type")?.let { it != 2 } == true) return null
    val id = obj.int("id")?.takeIf { it > 0 } ?: return null
    val cn = obj.text("name_cn").ifBlank { obj.text("nameCN") }.trim()
    val jp = obj.text("name").trim()
    if (cn.isEmpty() && jp.isEmpty()) return null
    val images = obj["images"] as? JsonObject
    val cover = listOf("common", "medium", "large", "grid").firstNotNullOfOrNull { key ->
        normalizeCover(images?.text(key))
    }
    val aliases = (obj["infobox"] as? JsonArray).orEmpty().asSequence().mapNotNull { it as? JsonObject }
        .filter { it.text("key") in setOf("别名", "其他译名", "其它译名", "英文名") }
        .flatMap { row -> when (val v = row["value"]) {
            is JsonArray -> v.asSequence().mapNotNull { (it as? JsonObject)?.text("v") ?: (it as? JsonPrimitive)?.contentOrNull }
            is JsonPrimitive -> sequenceOf(v.contentOrNull.orEmpty())
            else -> emptySequence()
        } }.map { it.trim() }.filter { it.length in 2..160 }.take(8).toList()
    return BangumiTitle(id, cn, jp, cover, obj.text("date").ifBlank { obj.text("air_date") }, obj.text("summary"), aliases)
}

// 封面白名单（精确前缀，防 SSRF）：lain.bgm.tv/lat 图片 host，以及镜像 calendar/season 返回的
// api.bgm.tv/v0/subjects/{id}/image 官方图片路径。http 一律升级 https。
private fun normalizeCover(raw: String?): String? {
    val value = raw?.trim().takeUnless { it.isNullOrEmpty() } ?: return null
    val https = if (value.startsWith("http://", ignoreCase = true)) "https://" + value.removePrefix("http://") else value
    val allowed = listOf("https://lain.bgm.tv/", "https://lain.bgm.tv:443/",
        "https://lain.bgm.lat/", "https://lain.bgm.lat:443/",
        "https://api.bgm.tv/v0/subjects/", "https://api.bgm.tv:443/v0/subjects/")
    return https.takeIf { url -> allowed.any(url::startsWith) }
}

private fun JsonObject.text(key: String): String = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
private fun JsonObject.int(key: String): Int? = (get(key) as? JsonPrimitive)?.intOrNull
