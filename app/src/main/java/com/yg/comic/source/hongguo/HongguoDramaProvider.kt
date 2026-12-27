package com.yg.comic.source.hongguo

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** 红果短剧/番茄短剧卡片（首页网格用）。 */
data class DramaCard(
    val seriesId: String,
    val title: String,
    val cover: String,
    val intro: String = "",
    val tags: List<String> = emptyList(),
    val episodeCount: Int = 0,
    val episodeText: String = "",
    val heatText: String = "",
    val section: String = "",
)

/** 短剧搜索结果的一页；nextCursor 由服务端给出，下一页需要原样带回。 */
data class DramaSearchPage(
    val items: List<DramaCard> = emptyList(),
    val nextCursor: String = "",
    val hasMore: Boolean = false,
)

/** 短剧分集；接入 openhongguo 后为全量分集。 */
data class DramaEpisode(
    val index: Int,
    val vid: String,
    val title: String,
    val playable: Boolean = true,
)

data class DramaDetail(
    val card: DramaCard,
    val episodes: List<DramaEpisode>,
    val totalEpisodes: Int,
    val playableEpisodes: Int,
    val actors: List<String> = emptyList(),
    val score: String = "",
)

data class DramaCategory(val label: String, val key: String)

/** 一集单文件 MP4 的播放来源；keyHex 为空表示未加密。direct=true 表示官网兜底直链，不走本地代理。 */
data class DramaPlaySource(
    val url: String,
    val backupUrl: String = "",
    val keyHex: String = "",
    val size: Long = 0L,
    val direct: Boolean = false,
)

/**
 * 红果短剧（番茄短剧）数据源：
 *  - 首页/分类：红果官网 SSR 列表（已能拿到全量推荐卡片）；
 *  - 详情/全量分集/播放：openhongguo（Apache-2.0）官方匿名接口，全部集数可播；
 *  - 兜底：官网匿名详情只开放前 3 集，仅在 openhongguo 暂不可用时降级使用。
 */
object HongguoDramaProvider {
    const val HOST = "https://hongguoduanju.com"
    private const val UA =
        "Mozilla/5.0 (Linux; Android 13; K3511) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    val CATEGORIES = listOf(
        DramaCategory("推荐", "home"),
        DramaCategory("真人剧", "real-drama"),
        DramaCategory("漫剧", "comic-drama"),
        DramaCategory("AI剧", "ai-drama"),
    )

    suspend fun loadFeed(categoryKey: String, page: Int): List<DramaCard> = withContext(Dispatchers.IO) {
        val key = categoryKey.ifBlank { "home" }
        if (key == "home") {
            if (page > 0) emptyList() else parseHomeCards(get("$HOST/"))
        } else {
            val p = page.coerceAtLeast(0) + 1
            parseCategoryCards(get("$HOST/category/$key?page=$p"), key)
        }
    }

    fun attach(context: android.content.Context) {
        OpenHongguoDramaSource.attach(context)
    }

    fun cachedDetail(seriesId: String): DramaDetail? = OpenHongguoDramaSource.cachedDetail(seriesId)

    /** 按关键词搜索短剧（openhongguo 官方匿名搜索接口）；cursor 为空表示第一页。 */
    suspend fun search(keyword: String, cursor: String? = null): DramaSearchPage = withContext(Dispatchers.IO) {
        OpenHongguoDramaSource.search(keyword.trim(), cursor)
    }

    /** 补全搜索结果缺失的封面、热度和集数文案（getSeries 轻量详情）。 */
    suspend fun enrichCard(seriesId: String): DramaCard? = withContext(Dispatchers.IO) {
        OpenHongguoDramaSource.enrichCard(seriesId)
    }

    suspend fun loadDetail(seriesId: String): DramaDetail = withContext(Dispatchers.IO) {
        if (!seriesId.matches(Regex("\\d{1,24}"))) error("短剧 ID 无效")
        OpenHongguoDramaSource.cachedDetail(seriesId)?.let { return@withContext it }
        val primary = runCatching { OpenHongguoDramaSource.loadDetail(seriesId) }
        primary.getOrNull()?.let { return@withContext it }
        parseDetail(get("$HOST/detail?series_id=$seriesId"))
            ?: error(primary.exceptionOrNull()?.message ?: "短剧详情解析失败，可能已下架或页面改版")
    }

    /** 取流：openhongguo 返回官方 CDN 的加密 MP4 地址与内容密钥；失败再尝试官网前 3 集直链。 */
    suspend fun loadPlaySource(seriesId: String, vid: String): DramaPlaySource = withContext(Dispatchers.IO) {
        val primary = runCatching { OpenHongguoDramaSource.resolvePlay(vid) }
        primary.getOrNull()?.let { return@withContext it }
        val fallback = runCatching { DramaPlaySource(url = loadPlayUrl(seriesId, vid), keyHex = "", direct = true) }
        fallback.getOrNull() ?: error(
            primary.exceptionOrNull()?.message
                ?: fallback.exceptionOrNull()?.message
                ?: "未取到可播放地址，请稍后重试",
        )
    }

    private suspend fun loadPlayUrl(seriesId: String, vid: String): String = withContext(Dispatchers.IO) {
        val playerUrl = "$HOST/player/$seriesId/$vid"
        val playerHtml = get(playerUrl)
        val itemId = parseEpisodeItemId(playerHtml, vid)
            ?: error("该集暂未开放网页播放（官网只开放前 3 集）")
        val body = JSONObject().put("vid", vid).put("item_id", itemId).toString()
        val response = postJson("$HOST/api/video/protected/fallback-play-info", body, playerUrl)
        val url = parseFallbackUrl(response)
        if (url.isBlank()) error("未取到可播放地址，请稍后重试")
        url
    }

    // ---------- 解析（internal 供单测直接覆盖） ----------

    internal fun parseHomeCards(html: String): List<DramaCard> {
        val root = extractRouterData(html) ?: return emptyList()
        val loader = root.optJSONObject("loaderData") ?: return emptyList()
        val page = loader.optJSONObject("page") ?: findAnyObjectWithArray(loader, "homeSections") ?: return emptyList()
        val out = LinkedHashMap<String, DramaCard>()
        val sections = page.optJSONArray("homeSections")
        if (sections != null) {
            for (i in 0 until sections.length()) {
                val sec = sections.optJSONObject(i) ?: continue
                val tab = sec.optString("tab_name").ifBlank { sec.optString("tab_type") }
                val list = sec.optJSONArray("video_list") ?: continue
                for (j in 0 until list.length()) {
                    val o = list.optJSONObject(j) ?: continue
                    val card = cardFromObject(o, sec.optString("tab_type"), tab) ?: continue
                    out.putIfAbsent(card.seriesId, card)
                }
            }
        }
        // 首页 banner 里也有单独的剧，补进推荐流但排在后面。
        for (bannerKey in listOf("bannerList", "mBannerList")) {
            val arr = page.optJSONArray(bannerKey) ?: continue
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val card = cardFromObject(o, "all", "热播") ?: continue
                out.putIfAbsent(card.seriesId, card)
            }
        }
        return out.values.toList()
    }

    internal fun parseCategoryCards(html: String, sectionKey: String): List<DramaCard> {
        val root = extractRouterData(html) ?: return emptyList()
        val loader = root.optJSONObject("loaderData") ?: return emptyList()
        val page = findAnyObjectWithArray(loader, "recommendList") ?: return emptyList()
        val arr = page.optJSONArray("recommendList") ?: return emptyList()
        val out = ArrayList<DramaCard>()
        val seen = HashSet<String>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val card = cardFromObject(o, sectionKey, "") ?: continue
            if (seen.add(card.seriesId)) out.add(card)
        }
        return out
    }

    internal fun parseDetail(html: String): DramaDetail? {
        val root = extractRouterData(html) ?: return null
        val loader = root.optJSONObject("loaderData") ?: return null
        val page = loader.optJSONObject("detail_page")
            ?: loader.keys().asSequence().mapNotNull { loader.optJSONObject(it) }.firstOrNull { it.optJSONObject("seriesDetail") != null }
            ?: return null
        val sd = page.optJSONObject("seriesDetail") ?: return null
        val seriesId = sd.optString("series_id").ifBlank { return null }
        val title = sd.optString("series_name").ifBlank { sd.optString("series_title") }
        val tags = stringList(sd.optJSONArray("tags"))
        val total = sd.optInt("episode_cnt", 0)
        val vidArr = sd.optJSONArray("vid_list")
        val episodes = ArrayList<DramaEpisode>()
        if (vidArr != null) {
            for (i in 0 until vidArr.length()) {
                val vid = vidArr.optString(i).trim()
                if (vid.isBlank()) continue
                episodes.add(DramaEpisode(index = i + 1, vid = vid, title = "第${i + 1}集", playable = true))
            }
        }
        val actors = ArrayList<String>()
        val cel = sd.optJSONArray("celebrities")
        if (cel != null) {
            for (i in 0 until cel.length()) {
                val c = cel.optJSONObject(i) ?: continue
                val name = c.optString("nickname").trim()
                if (name.isNotBlank()) actors.add(name)
            }
        }
        val social = page.optJSONObject("seriesSocialInfo")
        val score = social?.optDouble("rating", 0.0)?.takeIf { it > 0.0 }?.let {
            if (it == it.toInt().toDouble()) it.toInt().toString() else String.format(java.util.Locale.US, "%.1f", it)
        }.orEmpty()
        val heat = social?.optJSONObject("hot_score_data")?.optString("text").orEmpty()
        val episodeText = sd.optString("episode_right_text").ifBlank { if (total > 0) "全${total}集" else "" }
        val card = DramaCard(
            seriesId = seriesId,
            title = title,
            cover = sd.optString("series_cover"),
            intro = sd.optString("series_intro"),
            tags = tags,
            episodeCount = total,
            episodeText = episodeText,
            heatText = heat,
            section = "short",
        )
        val playable = sd.optInt("accessible_episode_cnt", episodes.size).coerceAtMost(episodes.size)
        return DramaDetail(
            card = card,
            episodes = episodes.take(playable.coerceAtLeast(0)),
            totalEpisodes = total.coerceAtLeast(episodes.size),
            playableEpisodes = playable,
            actors = actors,
            score = score,
        )
    }

    internal fun parseEpisodeItemId(playerHtml: String, vid: String): String? {
        val root = extractRouterData(playerHtml) ?: return null
        val loader = root.optJSONObject("loaderData") ?: return null
        for (key in loader.keys()) {
            val page = loader.optJSONObject(key) ?: continue
            val targets = page.optJSONObject("accessibleEpisodeTargets") ?: continue
            val itemId = targets.optString(vid).trim()
            if (itemId.isNotBlank()) return itemId
        }
        return null
    }

    internal fun parseFallbackUrl(json: String): String {
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return ""
        return o.optString("main_url").trim()
    }

    // ---------- 内部工具 ----------

    private fun cardFromObject(o: JSONObject, sectionKey: String, sectionName: String): DramaCard? {
        val id = o.optString("series_id").ifBlank { o.optString("seriesId") }.trim()
        if (id.isBlank() || id == "0") return null
        val title = o.optString("series_title").ifBlank {
            o.optString("series_name").ifBlank { o.optString("title") }
        }.trim()
        if (title.isBlank()) return null
        val cover = o.optString("series_cover").ifBlank {
            o.optString("cover").ifBlank { o.optString("thumb_url") }
        }
        val intro = o.optString("series_intro").ifBlank { o.optString("intro") }
        val tagSet = LinkedHashSet<String>()
        tagSet.addAll(stringList(o.optJSONArray("tags")))
        val catList = o.optJSONArray("category_list")
        if (catList != null) {
            for (i in 0 until catList.length()) {
                val n = catList.optJSONObject(i)?.optString("name").orEmpty().trim()
                if (n.isNotBlank()) tagSet.add(n)
            }
        }
        val epCount = o.optInt("episode_cnt", 0)
        val epText = o.optString("episode_right_text").ifBlank { if (epCount > 0) "全${epCount}集" else "" }
        val heat = o.optJSONObject("hot_score_data")?.optString("text").orEmpty()
            .ifBlank { o.optString("heat_text") }
        return DramaCard(
            seriesId = id,
            title = title,
            cover = cover,
            intro = intro,
            tags = tagSet.toList(),
            episodeCount = epCount,
            episodeText = epText,
            heatText = heat,
            section = sectionName.ifBlank { sectionKey },
        )
    }

    private fun stringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val out = ArrayList<String>()
        for (i in 0 until arr.length()) {
            val s = arr.optString(i).trim()
            if (s.isNotBlank()) out.add(s)
        }
        return out
    }

    /** 在 loaderData 里查找包含指定数组字段的对象（官网路由 key 随版本变化，不能写死）。 */
    private fun findAnyObjectWithArray(loader: JSONObject, arrayKey: String): JSONObject? {
        val keys = loader.keys()
        while (keys.hasNext()) {
            val v = loader.optJSONObject(keys.next()) ?: continue
            if (v.has(arrayKey)) return v
        }
        return null
    }

    internal fun extractRouterData(html: String): JSONObject? {
        val marker = "_ROUTER_DATA = "
        val start = html.indexOf(marker)
        if (start < 0) return null
        val jsonStart = html.indexOf('{', start + marker.length)
        if (jsonStart < 0) return null
        var depth = 0
        var inString = false
        var escaped = false
        for (i in jsonStart until html.length) {
            val c = html[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
            } else {
                when (c) {
                    '"' -> inString = true
                    '{', '[' -> depth++
                    '}', ']' -> {
                        depth--
                        if (depth == 0) {
                            return runCatching { JSONObject(html.substring(jsonStart, i + 1)) }.getOrNull()
                        }
                    }
                }
            }
        }
        return null
    }

    private fun get(url: String, referer: String = "$HOST/"): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Referer", referer)
            setRequestProperty("Accept", "text/html,application/json,*/*")
            setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) error("红果短剧 HTTP $code")
            return conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        } finally {
            conn.disconnect()
        }
    }

    private fun postJson(url: String, body: String, referer: String): String {
        val data = body.toByteArray(Charsets.UTF_8)
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000
            readTimeout = 20_000
            doOutput = true
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Referer", referer)
            setRequestProperty("Origin", HOST)
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json, text/plain, */*")
            setRequestProperty("Content-Length", data.size.toString())
        }
        try {
            conn.outputStream.use { it.write(data) }
            val code = conn.responseCode
            val text = if (code in 200..299) conn.inputStream else conn.errorStream
            val resp = text?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            if (code !in 200..299) error("红果短剧取流 HTTP $code")
            return resp
        } finally {
            conn.disconnect()
        }
    }
}