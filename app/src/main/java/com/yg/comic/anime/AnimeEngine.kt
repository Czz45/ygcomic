package com.yg.comic.anime

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

@Serializable
internal data class AnimeResult(
    @SerialName("available_sources") val availableSources: List<String>,
    val problems: List<AnimeSourceProblem>,
    val shows: List<AnimeShow>,
)

@Serializable
internal data class AnimeSourceProblem(
    @SerialName("source_name") val name: String,
    val code: String,
)

@Serializable
internal data class AnimeShow(
    val key: String,
    val title: String,
    val season: Int,
    @SerialName("source_names") val sourceNames: List<String>,
    val episodes: List<AnimeEpisode>,
    val playbackProblem: String? = null,
)

@Serializable
internal data class AnimeEpisode(
    val key: String,
    @SerialName("show_key") val showKey: String,
    @SerialName("show_title") val showTitle: String,
    val number: Int,
    val title: String? = null,
    val variants: List<AnimeVariant>,
    @SerialName("road_index") val roadIndex: Int? = null,
    @SerialName("use_legacy_parser") val useLegacyParser: Boolean = false,
)

@Serializable
internal data class AnimeVariant(
    @SerialName("source_id") val sourceId: String,
    @SerialName("source_name") val sourceName: String,
    @SerialName("media_url") val mediaUrl: String,
    @SerialName("page_url") val pageUrl: String? = null,
    @SerialName("media_type") val mediaType: String? = null,
    // b/301: rule-level UA/Referer carried from the engine to the media layer.
    @SerialName("user_agent") val userAgent: String? = null,
    @SerialName("referer") val referer: String? = null,
)

@Serializable
internal data class AnimeTarget(
    @SerialName("episode_key") val episodeKey: String,
    @SerialName("source_id") val sourceId: String,
    @SerialName("source_name") val sourceName: String,
    @SerialName("media_url") val mediaUrl: String,
    @SerialName("position_ms") val positionMs: Long,
    @SerialName("media_type") val mediaType: String? = null,
    @SerialName("user_agent") val userAgent: String? = null,
    @SerialName("referer") val referer: String? = null,
)

/** AniCh 第一阶段：Rust 核心解出的番剧条目（对应 anich.rs::AniChTitle）。 */
@Serializable
internal data class AniChTitle(
    val id: Int,
    val episode: Int,
    val image: String? = null,
    val title: String,
    val name: String = "",
    val airdate: Double = 0.0,
)

/** AniCh 第一阶段：Rust 核心过滤后的真线路（对应 anich.rs::AniChVodLink）。 */
@Serializable
internal data class AniChVodLink(
    val url: String,
    val caption: String = "",
)

/** AniCh 第二阶段：详情（对应 anich.rs::AniChDetail）。 */
@Serializable
internal data class AniChDetail(
    val id: Int,
    val title: String,
    val image: String? = null,
    val episode: Int = 0,
    @SerialName("episodes_total") val episodesTotal: Int = 0,
    val status: String = "",
    val overview: String = "",
)

/** AniCh 第二阶段：剧集条目（对应 anich.rs::AniChEpisode）。 */
@Serializable
internal data class AniChEpisode(
    val number: Int,
    val available: Boolean = false,
    val image: String? = null,
    val title: String = "",
    val overview: String = "",
    val airdate: Double = 0.0,
)

@Serializable
internal data class AnimePlanOptions(
    @SerialName("manual_source") val manualSource: String? = null,
    @SerialName("failed_sources") val failedSources: List<String> = emptyList(),
    @SerialName("position_ms") val positionMs: Long? = null,
)

@Serializable
internal data class AnimeResume(
    @SerialName("episode_key") val episodeKey: String,
    @SerialName("show_key") val showKey: String,
    @SerialName("show_title") val showTitle: String,
    @SerialName("episode_number") val episodeNumber: Int,
    @SerialName("source_id") val sourceId: String,
    @SerialName("position_ms") val positionMs: Long,
)

@Serializable
internal data class AnimeHistory(val entries: List<AnimeResume> = emptyList())

internal data class AnimeConfig(val payload: JsonObject, val sourceCount: Int)

internal class AnimeEngineException(val code: String) : Exception(code)

internal class AnimeEngine(private val invokeNative: (String) -> String = AnimeNative::call) {
    fun validate(raw: String): AnimeConfig {
        val text = raw.removePrefix("\uFEFF")
        val checked = request<ConfigStatus>("validate") { put("config", text) }
        return AnimeConfig(json.parseToJsonElement(text).jsonObject, checked.sourceCount)
    }

    fun importSources(current: AnimeConfig?, raw: String): AnimeConfig {
        val merged = request<ImportedConfig>("import_sources") {
            current?.let { put("current", it.payload) }
            put("config", raw)
        }
        return AnimeConfig(merged.config, merged.sourceCount)
    }

    fun kazumiImportRule(registry: JsonObject?, body: String): KazumiMutation = request("kazumi_import_rule") {
        registry?.let { put("registry", it) }
        put("body", body)
    }

    fun locateShow(config: AnimeConfig?, showKey: String, registry: JsonObject? = null): AnimeResult = request("locate_show") {
        config?.let { put("config", it.payload) }
        registry?.let { put("registry", it) }
        put("show_key", showKey)
    }

    fun search(config: AnimeConfig?, query: String, registry: JsonObject? = null): AnimeResult = request("search") {
        config?.let { put("config", it.payload) }
        registry?.let { put("registry", it) }
        put("query", query)
    }

    fun locate(config: AnimeConfig?, episodeKey: String, registry: JsonObject? = null): AnimeResult = request("locate") {
        config?.let { put("config", it.payload) }
        registry?.let { put("registry", it) }
        put("episode_key", episodeKey)
    }

    fun resolveKazumi(registry: JsonObject?, episode: AnimeEpisode): AnimeEpisode = request("resolve_kazumi_episode") {
        registry?.let { put("registry", it) }
        put("episode", json.encodeToJsonElement(episode))
    }

    private inline fun <reified T> kazumiChapters(
        registry: JsonObject, key: String, episodeKey: String?, page: KazumiSearchPage?,
    ): T = request("kazumi_chapters") {
        put("registry", registry)
        put("show_key", key)
        episodeKey?.let { put("episode_key", it) }
        page?.let { put("page", json.encodeToJsonElement(it)) }
    }

    fun kazumiChapterPlan(registry: JsonObject, key: String): KazumiPagePlan = kazumiChapters(registry, key, null, null)

    fun kazumiConsumeChapters(registry: JsonObject, key: String, episodeKey: String?, page: KazumiSearchPage): AnimeResult =
        kazumiChapters(registry, key, episodeKey, page)

    fun kazumiMedia(registry: JsonObject, episode: AnimeEpisode, page: KazumiSearchPage? = null): KazumiMedia = request("kazumi_media") {
        put("registry", registry)
        put("episode", json.encodeToJsonElement(episode))
        page?.let { put("page", json.encodeToJsonElement(it)) }
    }

    fun kazumiSearchPlans(registry: JsonObject, query: String): List<KazumiSearchPlan> = request("kazumi_search_plans") {
        put("registry", registry)
        put("query", query)
    }

    fun kazumiConsumeSearch(registry: JsonObject, query: String, id: String, page: KazumiSearchPage): AnimeResult =
        request("kazumi_consume_search") {
            put("registry", registry)
            put("query", query)
            put("id", id)
            put("page_url", page.url)
            put("body", page.body)
        }

    fun kazumiSummary(registry: JsonObject?): KazumiSummary = request("kazumi_summary") {
        registry?.let { put("registry", it) }
    }

    fun kazumiDownloadPlan(registry: JsonObject?, fetch: KazumiFetch): KazumiDownloadPlan = request("kazumi_download_plan") {
        registry?.let { put("registry", it) }
        put("fetch", json.encodeToJsonElement(fetch))
    }

    fun kazumiConsumePreview(
        registry: JsonObject?, fetch: KazumiFetch, plan: KazumiDownloadPlan, body: String,
    ): KazumiPreview = consumeKazumiDownload(registry, fetch, plan, body)

    fun kazumiConsumeMutation(
        registry: JsonObject?, fetch: KazumiFetch, plan: KazumiDownloadPlan, body: String,
    ): KazumiMutation = consumeKazumiDownload(registry, fetch, plan, body)

    private inline fun <reified T> consumeKazumiDownload(
        registry: JsonObject?, fetch: KazumiFetch, plan: KazumiDownloadPlan, body: String,
    ): T = request("kazumi_consume_download") {
        registry?.let { put("registry", it) }
        put("fetch", json.encodeToJsonElement(fetch))
        put("downloaded_url", plan.url)
        put("body", body)
    }

    fun kazumiSetEnabled(registry: JsonObject?, id: String, enabled: Boolean): KazumiMutation = request("kazumi_set_enabled") {
        registry?.let { put("registry", it) }
        put("id", id)
        put("enabled", enabled)
    }

    fun kazumiRemove(registry: JsonObject?, id: String): KazumiMutation = request("kazumi_remove") {
        registry?.let { put("registry", it) }
        put("id", id)
    }

    fun plan(episode: AnimeEpisode, history: AnimeHistory, options: AnimePlanOptions): AnimeTarget = request("plan") {
        put("episode", json.encodeToJsonElement(episode))
        put("history", json.encodeToJsonElement(history))
        put("options", json.encodeToJsonElement(options))
    }

    fun record(episode: AnimeEpisode, history: AnimeHistory, checkpoint: AnimeCheckpoint): AnimeHistory = request("record") {
        put("episode", json.encodeToJsonElement(episode))
        put("history", json.encodeToJsonElement(history))
        put("source_id", checkpoint.sourceId)
        put("position_ms", checkpoint.positionMs)
    }

    private inline fun <reified T> request(
        operation: String,
        fields: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit,
    ): T {
        val payload = buildJsonObject {
            put("op", operation)
            fields()
        }
        val raw = invokeNative(payload.toString())
        val reply = try {
            json.parseToJsonElement(raw).jsonObject
        } catch (_: IllegalArgumentException) {
            throw AnimeEngineException("native_protocol")
        }
        reply["error"]?.let {
            val code = (it as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { value -> value.isString }?.content
                ?: throw AnimeEngineException("native_protocol")
            throw AnimeEngineException(if (code == "native_failure") "native_execution" else code)
        }
        val data: JsonElement = reply["data"] ?: throw AnimeEngineException("native_protocol")
        return try {
            json.decodeFromJsonElement(data)
        } catch (_: IllegalArgumentException) {
            throw AnimeEngineException("native_protocol")
        }
    }

    /** AniCh 第一阶段：把 /bangumi/latest 的字节数组 JSON 交给 Rust 核心解码。 */
    fun anichDecodeLatest(body: String): List<AniChTitle> =
        request<AniChLatestReply>("anich_decode_latest") { put("body", body) }.items

    /** AniCh 第一阶段：把 /vod 的字节数组 JSON 交给 Rust 核心解码并过滤噪音。 */
    fun anichDecodeVod(body: String): List<AniChVodLink> =
        request<AniChVodReply>("anich_decode_vod") { put("body", body) }.links

    /** AniCh 第一阶段：把 api.json 文本交给 Rust 合并域名（内置在前、动态追加去重）。 */
    fun anichResolveApis(body: String): List<String> =
        request<AniChEndpointsReply>("anich_resolve_apis") { put("body", body) }.endpoints

    /** AniCh 第二阶段：把 /bangumi/detail 的 JSON 文本交给 Rust 核心解码。 */
    fun anichDecodeDetail(body: String): AniChDetail =
        request<AniChDetailReply>("anich_decode_detail") { put("body", body) }.detail

    /** AniCh 第二阶段：把 /bangumi/episodes 的字节数组 JSON 交给 Rust 核心解码。 */
    fun anichDecodeEpisodes(body: String): List<AniChEpisode> =
        request<AniChEpisodesReply>("anich_decode_episodes") { put("body", body) }.items

    /** AniCh 第二阶段：把 /bangumi/list?type=tv 的字节数组 JSON 交给 Rust 核心解码（热门档）。 */
    fun anichDecodeList(body: String): List<AniChTitle> =
        request<AniChLatestReply>("anich_decode_list") { put("body", body) }.items

    @Serializable
    private data class AniChLatestReply(val items: List<AniChTitle>)
    @Serializable
    private data class AniChVodReply(val links: List<AniChVodLink>)
    @Serializable
    private data class AniChEndpointsReply(val endpoints: List<String>)
    @Serializable
    private data class AniChDetailReply(val detail: AniChDetail)
    @Serializable
    private data class AniChEpisodesReply(val items: List<AniChEpisode>)

    @Serializable
    private data class ConfigStatus(@SerialName("source_count") val sourceCount: Int)

    @Serializable
    private data class ImportedConfig(val config: JsonObject, @SerialName("source_count") val sourceCount: Int)

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        fun loadHistory(raw: String?): AnimeHistory =
            raw?.let { runCatching { json.decodeFromString<AnimeHistory>(it) }.getOrNull() } ?: AnimeHistory()
        fun serializeHistory(history: AnimeHistory): String = json.encodeToString(history)
    }
}

internal object AnimeNative {
    private val loaded by lazy {
        try {
            System.loadLibrary("yg_anime_engine")
            true
        } catch (_: LinkageError) {
            false
        }
    }

    private external fun nativeCall(input: String): String?

    fun call(input: String): String {
        if (!loaded) throw AnimeEngineException("native_unavailable")
        return try {
            nativeCall(input) ?: throw AnimeEngineException("native_protocol")
        } catch (_: LinkageError) {
            throw AnimeEngineException("native_entry_missing")
        }
    }
}
