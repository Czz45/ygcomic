package com.yg.comic.ui.home

import com.yg.comic.data.BookSourceEntity
import com.yg.comic.data.ORIGIN_FANQIE_AUDIO
import com.yg.comic.data.originTypeOf
import com.yg.comic.source.SearchBook
import com.yg.comic.source.fanqie.FanqieAudioProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.coroutineContext

/**
 * 368 首页「听书 / 漫画」封面推荐流的轻量数据装配（纯数据、无 Compose 依赖）。
 * 与书源工程师的 FanqieAudioProvider 增强解耦：合并时只需替换 [loadFanqieAudioRecommend] 一处。
 */
object HomeFeedHelper {

    /** 番茄听书分类胶囊（直接作为真实搜索关键词查询有声书，再过滤出有音频的书） */
    val AUDIO_CATEGORIES = listOf("玄幻", "都市", "悬疑", "武侠", "言情", "历史", "科幻", "古言", "修仙", "现言")

    /** 漫画源没有 exploreUrl 时的热门搜索兜底词（真实调该源 search 接口，不放假数据） */
    val COMIC_FALLBACK_KEYWORDS = listOf("热血", "玄幻", "恋爱", "古风", "悬疑", "冒险", "奇幻", "校园")

    /** 番茄听书内置源 JSON（与 assets/fanqie_audio_sources.json 一致，provider=fanqieaudio） */
    const val FANQIE_AUDIO_JSON: String =
        """{"bookSourceName":"番茄听书","bookSourceUrl":"https://fanqienovel.com","bookSourceGroup":"番茄","bookSourceType":1,"provider":"fanqieaudio","enabled":true}"""

    /** 判断一个源实体是不是番茄听书（provider=fanqieaudio 或 originType=fanqieaudio） */
    fun isFanqieAudioSource(src: BookSourceEntity?): Boolean {
        if (src == null) return false
        if (src.sourceType != 1) return false
        if (src.originType.ifBlank { originTypeOf(src.subscribeUrl) } == ORIGIN_FANQIE_AUDIO) return true
        return src.json.replace(Regex("\\s"), "").contains("\"provider\":\"fanqieaudio\"")
    }

    /** 找库里的「番茄听书」实体；未启用/未导入时回退内置常量实体，保证首页胶囊始终可用。 */
    fun fanqieAudioEntity(sources: List<BookSourceEntity>): BookSourceEntity =
        sources.firstOrNull { isFanqieAudioSource(it) } ?: BookSourceEntity(
            name = "番茄听书",
            url = "https://fanqienovel.com",
            json = FANQIE_AUDIO_JSON,
            sourceType = 1,
            subscribeUrl = "builtin://fanqieaudio",
            originType = ORIGIN_FANQIE_AUDIO,
        )

    /**
     * 【合并替换点 — 番茄听书推荐流唯一入口】
     * 书源工程师在 `FanqieAudioProvider.kt` 落地 `recommendBooks(category: String? = null, limit: Int = 30)` 后，
     * 合并时把本函数体替换为调用该方法即可（注意按其返回模型映射为 `SearchBook`）。
     *
     * 当前实现：走 `FanqieAudioProvider.search`（内部已用 toneinfo 的 audio_tones[].abook_id 过滤，只有带真人音色音频的书才返回），
     * 再按书名去重（同一本书多个音色只留一张卡）、最多补抓第 2 页凑满 limit。
     */
    suspend fun loadFanqieAudioRecommend(category: String?, limit: Int = 30): List<SearchBook> =
        withContext(Dispatchers.IO) {
            val kw = category?.trim().takeUnless { it.isNullOrEmpty() || it == "精选" } ?: "玄幻"
            val page1 = FanqieAudioProvider.search(FANQIE_AUDIO_JSON, kw, 1).getOrThrow()
            val merged = LinkedHashMap<String, SearchBook>()
            fun addAll(list: List<SearchBook>) {
                for (b in list) {
                    // 双保险：只保留 fya: 音频书地址，且书名非空
                    if (!b.bookUrl.startsWith("fya:") || b.name.isBlank()) continue
                    val key = b.name.trim().lowercase()
                    if (!merged.containsKey(key)) merged[key] = b
                    if (merged.size >= limit) return
                }
            }
            addAll(page1)
            if (merged.size < limit) {
                coroutineContext.ensureActive()
                val page2 = runCatching { FanqieAudioProvider.search(FANQIE_AUDIO_JSON, kw, 2).getOrThrow() }.getOrDefault(emptyList())
                addAll(page2)
            }
            merged.values.take(limit)
        }

    /** 解析 Legado exploreUrl 分类（与 HomeViewModel 同规则），供胶囊分类栏使用。 */
    fun parseExploreCategories(json: String): List<ExploreCategory> = try {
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
}
