package com.yg.desktop.data

import com.yg.comic.source.SourceEngine
import com.yg.desktop.model.BookDetail
import com.yg.desktop.model.BookSource
import com.yg.desktop.model.Chapter
import com.yg.desktop.model.ChapterContent
import com.yg.desktop.model.SearchResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class EngineException(message: String) : Exception(message)

/** 通过 Java 方法名与 Rust JNI 导出对接：网络请求都阻塞，统一放到 IO 线程。 */
object NovelRepository {
    suspend fun search(source: BookSource, query: String, page: Int = 1): List<SearchResult> =
        withContext(Dispatchers.IO) {
            val element = parseOrThrow(SourceEngine.nativeSearch(source.rawJson, query, page))
            val array = element as? JsonArray ?: throw EngineException("搜索返回格式错误")
            array.mapNotNull { item ->
                val obj = item as? JsonObject ?: return@mapNotNull null
                val bookUrl = obj.str("book_url")
                if (bookUrl.isBlank()) return@mapNotNull null
                SearchResult(
                    name = obj.str("name").ifBlank { "未命名" },
                    author = obj.str("author"),
                    kind = obj.str("kind"),
                    wordCount = obj.str("word_count"),
                    lastChapter = obj.str("last_chapter"),
                    intro = obj.str("intro"),
                    coverUrl = obj.str("cover_url"),
                    bookUrl = bookUrl,
                    sourceName = obj.str("source_name").ifBlank { source.name },
                    sourceUrl = obj.str("source_url").ifBlank { source.url },
                )
            }
        }

    suspend fun detail(source: BookSource, bookUrl: String): BookDetail = withContext(Dispatchers.IO) {
        val obj = parseOrThrow(SourceEngine.nativeDetail(source.rawJson, bookUrl)) as? JsonObject
            ?: throw EngineException("详情返回格式错误")
        BookDetail(
            name = obj.str("name"),
            author = obj.str("author"),
            kind = obj.str("kind"),
            wordCount = obj.str("word_count"),
            lastChapter = obj.str("last_chapter"),
            intro = obj.str("intro"),
            coverUrl = obj.str("cover_url"),
            tocUrl = obj.str("toc_url"),
        )
    }

    suspend fun toc(source: BookSource, tocUrl: String): List<Chapter> = withContext(Dispatchers.IO) {
        val element = parseOrThrow(SourceEngine.nativeToc(source.rawJson, tocUrl))
        val array = element as? JsonArray ?: throw EngineException("目录返回格式错误")
        array.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val url = obj.str("url")
            if (url.isBlank()) return@mapNotNull null
            Chapter(
                title = obj.str("title").ifBlank { "未命名章节" },
                url = url,
                isVip = obj.bool("is_vip"),
                isVolume = obj.bool("is_volume"),
            )
        }.filter { !it.isVolume }
    }

    suspend fun content(source: BookSource, chapterUrl: String): ChapterContent = withContext(Dispatchers.IO) {
        val obj = parseOrThrow(SourceEngine.nativeContent(source.rawJson, chapterUrl)) as? JsonObject
            ?: throw EngineException("正文返回格式错误")
        val images = (obj["images"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: emptyList()
        ChapterContent(
            title = obj.str("title"),
            text = obj.str("text"),
            images = images,
            nextUrl = obj.str("next_url"),
        )
    }

    private fun parseOrThrow(raw: String): JsonElement {
        if (raw.isBlank()) throw EngineException("引擎返回为空")
        val element = runCatching { Json.parseToJsonElement(raw) }
            .getOrElse { throw EngineException("引擎返回无法解析：${it.message}") }
        if (element is JsonObject) {
            val error = element["error"]
            if (error != null && error !is JsonNull) {
                throw EngineException(error.jsonPrimitive.contentOrNull ?: error.toString())
            }
        }
        return element
    }

    private fun JsonObject.str(key: String): String {
        val value = this[key] ?: return ""
        if (value is JsonNull) return ""
        return runCatching { value.jsonPrimitive.contentOrNull }.getOrNull() ?: ""
    }

    private fun JsonObject.bool(key: String): Boolean {
        val value = this[key] ?: return false
        if (value is JsonNull) return false
        return runCatching { value.jsonPrimitive.booleanOrNull }.getOrNull() ?: false
    }
}