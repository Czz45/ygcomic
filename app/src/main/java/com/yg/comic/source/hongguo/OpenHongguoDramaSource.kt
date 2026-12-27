package com.yg.comic.source.hongguo

import android.content.Context
import android.util.Log
import dev.openhongguo.ClientOptions
import dev.openhongguo.Episode
import dev.openhongguo.EpisodeOptions
import dev.openhongguo.InfoRow
import dev.openhongguo.OpenhongguoClient
import dev.openhongguo.SearchOptions
import dev.openhongguo.Series
import dev.openhongguo.SeriesSummary
import dev.openhongguo.Stream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * 红果短剧官方匿名数据源（通过 Apache-2.0 的 openhongguo SDK 获取）：
 * 详情/分集/播放地址都来自官方接口，不依赖第三方线路或内置凭据。
 *
 * 详情：并发请求 getSeries + listEpisodes(pageSize=1000)，内存缓存 10 分钟，二次进入秒开。
 * 播放：resolvePlayback 返回官方 CDN 分清晰度加密 MP4 + cenc-aes-ctr 内容密钥。
 */
internal object OpenHongguoDramaSource {
    private const val TAG = "OpenHongguo"
    private const val DETAIL_TTL_MS = 10 * 60 * 1000L

    @Volatile private var client: OpenhongguoClient? = null
    @Volatile private var initError: String? = null

    private class CachedDetail(val detail: DramaDetail, val at: Long)
    private class CachedPlay(val source: DramaPlaySource, val expireAtMs: Long)
    private class CachedSummary(val card: DramaCard, val at: Long)

    private val detailCache = object : LinkedHashMap<String, CachedDetail>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedDetail>?): Boolean = size > 24
    }
    private val summaryCache = object : LinkedHashMap<String, CachedSummary>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedSummary>?): Boolean = size > 160
    }
    private val playCache = ConcurrentHashMap<String, CachedPlay>()

    fun attach(context: Context) {
        if (client != null) return
        synchronized(this) {
            if (client == null) {
                runCatching {
                    OpenhongguoClient.create(
                        context.applicationContext,
                        ClientOptions(retryAttempts = 3, deviceResets = 2),
                    )
                }.onSuccess {
                    client = it
                    initError = null
                }.onFailure {
                    initError = it.message ?: "短剧 SDK 初始化失败"
                    Log.w(TAG, "init failed: ${it.message}")
                }
            }
        }
    }

    fun cachedDetail(seriesId: String): DramaDetail? {
        synchronized(detailCache) {
            val c = detailCache[seriesId] ?: return null
            if (System.currentTimeMillis() - c.at <= DETAIL_TTL_MS) return c.detail
            detailCache.remove(seriesId)
            return null
        }
    }

    fun isReady(): Boolean = client != null

    suspend fun loadDetail(seriesId: String): DramaDetail {
        cachedDetail(seriesId)?.let { return it }
        val c = client ?: error(initError ?: "短剧服务尚未初始化")
        return coroutineScope {
            val seriesDeferred = async(Dispatchers.IO) { c.getSeries(seriesId) }
            val episodesDeferred = async(Dispatchers.IO) { listAllEpisodes(c, seriesId) }
            val series = seriesDeferred.await()
            val allEpisodes = episodesDeferred.await()
            val detail = buildDetail(seriesId, series, allEpisodes)
            synchronized(detailCache) { detailCache[seriesId] = CachedDetail(detail, System.currentTimeMillis()) }
            detail
        }
    }

    /** 一页可取 1000 集；如仍有下一页（超长剧）再按游标补齐。 */
    private suspend fun listAllEpisodes(c: OpenhongguoClient, seriesId: String): List<Episode> {
        val out = ArrayList<Episode>()
        var cursor: String? = null
        var pages = 0
        do {
            val page = c.listEpisodes(seriesId, EpisodeOptions(cursor = cursor, pageSize = 1000))
            out.addAll(page.items)
            cursor = if (page.hasMore && page.cursor.isNotBlank()) page.cursor else null
            pages++
        } while (cursor != null && pages < 30)
        return out
    }

    private fun buildDetail(seriesId: String, series: Series, rawEpisodes: List<Episode>): DramaDetail {
        val episodes = rawEpisodes
            .filter { it.id.isNotBlank() }
            .mapIndexed { idx, e ->
                DramaEpisode(
                    index = if (e.number > 0) e.number else idx + 1,
                    vid = e.id,
                    title = e.title.ifBlank { "第${if (e.number > 0) e.number else idx + 1}集" },
                    playable = e.playable,
                )
            }
            .distinctBy { it.vid }
            .sortedBy { it.index }
        val playable = episodes.filter { it.playable }
        val total = maxOf(series.episodeCount, episodes.size)
        val rows = series.rows
        val tags = tagsOf(rows)
        val score = rows.firstOrNull { it.kind.value == 4 }?.text?.trim().orEmpty()
            .removeSuffix("分")
            .trim()
        val actors = ArrayList<String>()
        for (r in rows) {
            if (r.kind.value == 33 || r.kind.value == 48) {
                var body = r.text.trim()
                for (prefix in listOf("角色", "演员")) {
                    if (body.startsWith(prefix)) {
                        body = body.removePrefix(prefix)
                        break
                    }
                }
                body = body.trimStart { !it.isLetter() }
                body = body.substringAfter(":", body).trim()
                for (name in body.split(' ', '　', '、', ',')) {
                    val n = name.trim()
                    if (n.isNotBlank() && n !in actors) actors.add(n)
                }
            }
        }
        val heat = when {
            series.subtitles.any { it.contains("热度") } ->
                series.subtitles.first { it.contains("热度") }.trim()
            series.heat > 0 -> "热度 ${formatHeat(series.heat)}"
            else -> ""
        }
        val episodeText = series.rightText.ifBlank { if (total > 0) "全${total}集" else "" }
        val card = DramaCard(
            seriesId = series.id.ifBlank { seriesId },
            title = series.title.ifBlank { "短剧 $seriesId" },
            cover = series.coverUrl,
            intro = series.description.trim(),
            tags = tags.toList(),
            episodeCount = total,
            episodeText = episodeText,
            heatText = heat,
            section = "short",
        )
        Log.d(TAG, "detail ready eps=${episodes.size} tags=${tags.size} actors=${actors.size}")
        return DramaDetail(
            card = card,
            episodes = playable,
            totalEpisodes = total,
            playableEpisodes = playable.size,
            actors = actors,
            score = score,
        )
    }

    private fun tagsOf(rows: List<InfoRow>): LinkedHashSet<String> {
        val tags = LinkedHashSet<String>()
        for (r in rows) {
            when (r.kind.value) {
                3, 9, 40 -> {
                    val t = r.text.trim().removePrefix("标签·").trim()
                    if (t.isNotBlank()) tags.add(t)
                }
            }
        }
        return tags
    }

    private fun cachedSummary(seriesId: String): DramaCard? {
        synchronized(summaryCache) {
            val c = summaryCache[seriesId] ?: return null
            if (System.currentTimeMillis() - c.at <= DETAIL_TTL_MS) return c.card
            summaryCache.remove(seriesId)
            return null
        }
    }

    private fun rememberSummary(card: DramaCard) {
        if (card.seriesId.isBlank()) return
        val normalized = if (card.section == "短剧") card else card.copy(section = "短剧")
        synchronized(summaryCache) { summaryCache[card.seriesId] = CachedSummary(normalized, System.currentTimeMillis()) }
    }

    private fun seriesToCard(s: Series, fallback: DramaCard? = null): DramaCard {
        val tags = tagsOf(s.rows)
        val heatList = s.subtitles.filter { it.contains("热度") }
        val heat = when {
            heatList.isNotEmpty() -> heatList.first().trim()
            s.heat > 0 -> "红果热度值${formatHeat(s.heat)}"
            else -> fallback?.heatText.orEmpty()
        }
        val total = maxOf(s.episodeCount, fallback?.episodeCount ?: 0)
        val episodeText = s.rightText.trim().ifBlank {
            s.subtitles.firstOrNull { it.contains("集") && !it.contains("热度") }
                ?: if (total > 0) "全${total}集" else ""
        }
        return DramaCard(
            seriesId = s.id.ifBlank { fallback?.seriesId.orEmpty() },
            title = s.title.trim().ifBlank { fallback?.title.orEmpty() },
            cover = s.coverUrl.ifBlank { fallback?.cover.orEmpty() },
            intro = s.description.trim().ifBlank { fallback?.intro.orEmpty() },
            tags = tags.toList().ifEmpty { fallback?.tags.orEmpty() },
            episodeCount = total,
            episodeText = episodeText,
            heatText = heat,
            section = "短剧",
        )
    }

    private fun summaryToCard(s: SeriesSummary): DramaCard? {
        if (s.id.isBlank() || s.title.isBlank() || s.episodeCount <= 0) return null
        val cached = cachedSummary(s.id)
        return DramaCard(
            seriesId = s.id,
            title = s.title.trim(),
            cover = s.coverUrl.ifBlank { cached?.cover.orEmpty() },
            intro = s.description.trim(),
            tags = cached?.tags.orEmpty(),
            episodeCount = s.episodeCount,
            episodeText = cached?.episodeText.orEmpty().ifBlank { "全${s.episodeCount}集" },
            heatText = cached?.heatText.orEmpty(),
            section = "短剧",
        )
    }

    /** 搜索短剧：只保留有分集数据的真正剧集，推广专题卡（无 episode_count）会被过滤。 */
    suspend fun search(keyword: String, cursor: String?): DramaSearchPage {
        if (keyword.isBlank()) return DramaSearchPage()
        val c = client ?: error(initError ?: "短剧服务尚未初始化")
        val page = c.search(
            keyword,
            SearchOptions(cursor = cursor?.takeIf { it.isNotBlank() }, pageSize = 20),
        )
        val cards = page.items.mapNotNull { summaryToCard(it) }
        return DramaSearchPage(
            items = cards,
            nextCursor = page.cursor,
            hasMore = page.hasMore && page.cursor.isNotBlank(),
        )
    }

    /** 搜索接口偶尔不返回封面/热度，按剧集 ID 轻量补全并缓存 10 分钟。 */
    suspend fun enrichCard(seriesId: String): DramaCard? {
        cachedSummary(seriesId)?.let { return it }
        val cachedDetail = cachedDetail(seriesId)
        if (cachedDetail != null) {
            rememberSummary(cachedDetail.card)
            return cachedSummary(seriesId)
        }
        val c = client ?: return null
        val series = c.getSeries(seriesId)
        val card = seriesToCard(series, fallback = DramaCard(seriesId = seriesId, title = "", cover = ""))
        if (card.title.isBlank()) return null
        rememberSummary(card)
        return cachedSummary(seriesId)
    }

    private fun formatHeat(heat: Long): String {
        if (heat >= 100_000_000L) {
            val s = String.format(Locale.US, "%.1f", heat / 100_000_000.0).removeSuffix(".0")
            return "${s}亿"
        }
        if (heat >= 10_000L) {
            val s = String.format(Locale.US, "%.1f", heat / 10_000.0).removeSuffix(".0")
            return "${s}万"
        }
        return heat.toString()
    }

    suspend fun resolvePlay(vid: String): DramaPlaySource {
        val now = System.currentTimeMillis()
        playCache[vid]?.let { c ->
            if (now < c.expireAtMs - 30_000L) return c.source
            playCache.remove(vid, c)
        }
        val c = client ?: error(initError ?: "短剧服务尚未初始化")
        val result = c.resolvePlayback(vid)
        val pb = result.playback
        if (pb.protected && pb.streams.any { it.hls || it.dash }) {
            // 官方短剧目前都是单文件 MP4；若未来出现 HLS/DASH 会明确报错而不是黑屏。
            val single = pb.streams.filter { !it.hls && !it.dash && it.url.isNotBlank() }
            if (single.isEmpty()) error("当前分集仅提供分段流，暂不支持")
        }
        val chosen = pickStream(pb.streams) ?: error("未获取到可播放的清晰度")
        val streamKey = result.contentKey?.key.orEmpty().trim()
        if ((pb.protected || chosen.protected) && streamKey.isBlank()) {
            error("获取内容密钥失败：${result.contentKeyError?.message ?: "服务端未返回密钥"}")
        }
        val encryption = chosen.encryption.trim().lowercase(Locale.US)
        if ((pb.protected || chosen.protected) && encryption.isNotBlank() && encryption != "cenc-aes-ctr") {
            error("暂不支持 ${chosen.encryption} 加密方式")
        }
        val source = DramaPlaySource(
            url = chosen.url,
            backupUrl = chosen.backupUrl,
            keyHex = streamKey,
            size = chosen.size,
        )
        val expireAt = if (pb.expiresAt > 0L) pb.expiresAt * 1000L else now + 5 * 60_000L
        playCache[vid] = CachedPlay(source, expireAt)
        return source
    }

    /** 优先 720p（清晰度够用且起播/缓存最快），其次 1080p、540p、480p、360p，最后兜底任意单文件流。 */
    private fun pickStream(streams: List<Stream>): Stream? {
        val usable = streams.filter { !it.hls && !it.dash && it.url.isNotBlank() }
        if (usable.isEmpty()) return null
        val order = listOf("720p", "1080p", "540p", "480p", "360p")
        for (tag in order) {
            usable.firstOrNull { it.definition.equals(tag, ignoreCase = true) }?.let { return it }
        }
        for (tag in order) {
            usable.firstOrNull { "${it.height}p" == tag }?.let { return it }
        }
        return usable.first()
    }
}