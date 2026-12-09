package com.yg.comic.anime

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

@Serializable
internal data class KazumiRepository(val url: String, val official: Boolean)

@Serializable
internal data class KazumiItem(
    val name: String,
    val version: String,
    val author: String = "",
    val lastUpdate: Long = 0,
    val useNativePlayer: Boolean = true,
    val antiCrawlerEnabled: Boolean = false,
) {
    val requiresUnsupportedMode get() = !useNativePlayer || antiCrawlerEnabled
}

@Serializable
internal data class KazumiPreview(val repository: KazumiRepository, val items: List<KazumiItem>)

@Serializable
internal data class KazumiInstalled(
    val id: String,
    val repository: String,
    val name: String,
    val version: String,
    val enabled: Boolean,
)

@Serializable
internal data class KazumiSummary(
    val repositories: List<KazumiRepository> = emptyList(),
    val installed: List<KazumiInstalled> = emptyList(),
) {
    val enabledCount get() = installed.count { it.enabled }
}

@Serializable
internal data class KazumiMutation(
    val registry: JsonObject,
    val summary: KazumiSummary,
    val preview: KazumiPreview? = null,
)

internal class KazumiStore(
    private val engine: AnimeEngine,
    private val read: () -> String?,
    private val write: (String) -> Unit,
) {
    fun snapshot(): JsonObject? = read()?.let {
        try {
            Json.parseToJsonElement(it).jsonObject
        } catch (_: IllegalArgumentException) {
            throw AnimeEngineException("kazumi_invalid_registry")
        }
    }

    fun summary(): KazumiSummary = engine.kazumiSummary(snapshot())
    fun preview(url: String): KazumiPreview = engine.kazumiPreview(snapshot(), url)
    fun add(url: String): KazumiMutation = save(engine.kazumiAdd(snapshot(), url))
    fun install(url: String, item: KazumiItem): KazumiSummary = save(engine.kazumiInstall(snapshot(), url, item)).summary
    fun setEnabled(id: String, enabled: Boolean): KazumiSummary = save(engine.kazumiSetEnabled(snapshot(), id, enabled)).summary
    fun remove(id: String): KazumiSummary = save(engine.kazumiRemove(snapshot(), id)).summary

    private fun save(result: KazumiMutation): KazumiMutation {
        write(result.registry.toString())
        return result
    }

    companion object {
        fun from(context: Context, engine: AnimeEngine = AnimeEngine()): KazumiStore {
            val prefs = context.getSharedPreferences("anime_engine", Context.MODE_PRIVATE)
            return KazumiStore(engine, { prefs.getString("kazumi_registry", null) }) {
                if (!prefs.edit().putString("kazumi_registry", it).commit()) {
                    throw AnimeEngineException("kazumi_storage_failed")
                }
            }
        }
    }
}
