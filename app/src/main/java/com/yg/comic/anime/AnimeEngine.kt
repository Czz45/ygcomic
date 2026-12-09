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
)

@Serializable
internal data class AnimeEpisode(
    val key: String,
    @SerialName("show_key") val showKey: String,
    @SerialName("show_title") val showTitle: String,
    val number: Int,
    val title: String? = null,
    val variants: List<AnimeVariant>,
)

@Serializable
internal data class AnimeVariant(
    @SerialName("source_id") val sourceId: String,
    @SerialName("source_name") val sourceName: String,
    @SerialName("media_url") val mediaUrl: String,
    @SerialName("page_url") val pageUrl: String? = null,
)

@Serializable
internal data class AnimeTarget(
    @SerialName("episode_key") val episodeKey: String,
    @SerialName("source_id") val sourceId: String,
    @SerialName("source_name") val sourceName: String,
    @SerialName("media_url") val mediaUrl: String,
    @SerialName("position_ms") val positionMs: Long,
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

    fun kazumiSummary(registry: JsonObject?): KazumiSummary = request("kazumi_summary") {
        registry?.let { put("registry", it) }
    }

    fun kazumiPreview(registry: JsonObject?, url: String): KazumiPreview = request("kazumi_preview") {
        registry?.let { put("registry", it) }
        put("url", url)
    }

    fun kazumiAdd(registry: JsonObject?, url: String): KazumiMutation = request("kazumi_add_repository") {
        registry?.let { put("registry", it) }
        put("url", url)
    }

    fun kazumiInstall(registry: JsonObject?, url: String, item: KazumiItem): KazumiMutation = request("kazumi_install") {
        registry?.let { put("registry", it) }
        put("url", url)
        put("item", json.encodeToJsonElement(item))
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
        val reply: JsonObject = json.parseToJsonElement(invokeNative(payload.toString())).jsonObject
        reply["error"]?.let { throw AnimeEngineException(it.jsonPrimitive.content) }
        val data: JsonElement = reply["data"] ?: throw AnimeEngineException("native_failure")
        return json.decodeFromJsonElement(data)
    }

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
            nativeCall(input) ?: throw AnimeEngineException("native_failure")
        } catch (_: LinkageError) {
            throw AnimeEngineException("native_unavailable")
        }
    }
}
