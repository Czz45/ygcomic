package com.yg.desktop.data

import com.yg.desktop.model.BookSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** 读取仓库里共用的内置 Legado 书源（Android 端 assets/community_verified_sources.json）。 */
object SourceRepository {
    fun loadBundled(): List<BookSource> {
        val stream = SourceRepository::class.java.getResourceAsStream("/sources/books.json") ?: return emptyList()
        val text = stream.use { it.readBytes().decodeToString() }
        val array = runCatching { Json.parseToJsonElement(text).jsonArray }.getOrElse { return emptyList() }
        return array.mapNotNull { element ->
            val obj = runCatching { element.jsonObject }.getOrNull() ?: return@mapNotNull null
            val name = obj["bookSourceName"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val url = obj["bookSourceUrl"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val group = obj["bookSourceGroup"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val enabled = obj["enabled"]?.jsonPrimitive?.booleanOrNull ?: true
            if (!enabled || url.isBlank()) null else BookSource(name, url, group, element.toString())
        }
    }
}