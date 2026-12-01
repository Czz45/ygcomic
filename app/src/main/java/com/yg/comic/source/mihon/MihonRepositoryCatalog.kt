package com.yg.comic.source.mihon

import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal enum class MihonRepoProblem { Address, Fetch, Format, Empty, Save }
internal enum class MihonRepoAdd { Added, AlreadyAdded }
internal class MihonRepoException(val problem: MihonRepoProblem) : IOException()

internal class MihonRepositoryCatalog(
    readUrls: () -> Set<String>,
    private val saveUrls: (Set<String>) -> Unit,
    private val load: suspend (String) -> List<MihonStoreItem>,
) {
    private val lock = Mutex()
    private var urls = readUrls().mapNotNull { runCatching { mihonIndexUrl(it) }.getOrNull() }.toSortedSet()
    private val byUrl = linkedMapOf<String, List<MihonStoreItem>>()
    private val _store = MutableStateFlow<List<MihonStoreItem>>(emptyList())
    val store = _store.asStateFlow()
    val items get() = store.value

    suspend fun add(input: String): MihonRepoAdd = lock.withLock {
        val url = mihonIndexUrl(input)
        if (url in urls) return@withLock MihonRepoAdd.AlreadyAdded
        val entries = preview(url)
        val updated = (urls + url).toSortedSet()
        saveUrls(updated.toSet())
        urls = updated
        byUrl[url] = entries
        publish()
        MihonRepoAdd.Added
    }

    suspend fun preview(input: String): List<MihonStoreItem> {
        val url = mihonIndexUrl(input)
        val entries = try {
            load(url)
        } catch (e: MihonRepoException) {
            throw e
        } catch (_: IOException) {
            throw MihonRepoException(MihonRepoProblem.Fetch)
        }
        return entries.distinctBy { it.packageName }.takeIf { it.isNotEmpty() }
            ?: throw MihonRepoException(MihonRepoProblem.Empty)
    }

    suspend fun loadSaved(): List<MihonRepoProblem> = lock.withLock {
        val problems = mutableListOf<MihonRepoProblem>()
        for (url in urls) {
            try {
                byUrl[url] = preview(url)
                publish()
            } catch (e: MihonRepoException) {
                problems += e.problem
            }
        }
        problems
    }

    private fun publish() {
        _store.value = urls.flatMap { byUrl[it].orEmpty() }.distinctBy { it.packageName }
    }
}

internal fun mihonIndexUrl(input: String): String {
    val url = input.trim().toHttpUrlOrNull()?.takeIf { it.username.isEmpty() && it.password.isEmpty() }
        ?: throw MihonRepoException(MihonRepoProblem.Address)
    val last = url.pathSegments.last()
    return url.newBuilder().fragment(null).apply {
        if (last.endsWith(".pb", ignoreCase = true)) setPathSegment(url.pathSegments.lastIndex, last.dropLast(3) + ".json")
    }.build().toString()
}

private val extensionPackage = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")

internal fun parseMihonRepoIndex(raw: String, indexUrl: String): List<MihonStoreItem> {
    fun JsonObject.text(vararg names: String): String = names.firstNotNullOfOrNull { name ->
        (get(name) as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
    }.orEmpty()
    val root = try { Json.parseToJsonElement(raw.trim().removePrefix("\uFEFF")) }
    catch (_: SerializationException) { throw MihonRepoException(MihonRepoProblem.Format) }
    val rows = when (root) {
        is JsonArray -> root
        is JsonObject -> (root["extensionList"] as? JsonObject)?.get("extensions") as? JsonArray
            ?: root["extensions"] as? JsonArray
        else -> null
    } ?: throw MihonRepoException(MihonRepoProblem.Format)
    val base = indexUrl.toHttpUrlOrNull() ?: throw MihonRepoException(MihonRepoProblem.Address)
    fun resource(value: String, subfolder: String): String? {
        if (value.isBlank()) return null
        val path = if (value.all { it.isLetterOrDigit() || it in "-._%" } && value != "." && value != "..") "$subfolder/$value" else value
        return base.resolve(path)?.takeIf { it.username.isEmpty() && it.password.isEmpty() }?.toString()
    }
    val items = rows.mapNotNull { row ->
        val obj = row as? JsonObject ?: return@mapNotNull null
        val resources = obj["resources"] as? JsonObject
        val pkg = obj.text("packageName", "pkg").takeIf { extensionPackage.matches(it) } ?: return@mapNotNull null
        val apk = resource(obj.text("apkUrl", "apk").ifBlank { resources?.text("apkUrl", "apk").orEmpty() }, "apk") ?: return@mapNotNull null
        val icon = obj.text("iconUrl", "icon").ifBlank { resources?.text("iconUrl", "icon").orEmpty() }
        val lang = obj.text("lang", "language")
        val warning = obj.text("contentWarning")
        val nsfw = obj.text("nsfw") in setOf("1", "true") || warning.contains("NSFW", true) || warning.contains("MIXED", true)
        MihonStoreItem(
            name = obj.text("name").ifBlank { pkg }, packageName = pkg, apkUrl = apk,
            iconUrl = resource(icon.ifBlank { "$pkg.png" }, "icon").orEmpty(),
            versionName = obj.text("versionName", "version"), versionCode = obj.text("versionCode", "code"),
            extensionLib = obj.text("extensionLib"), contentWarning = if (nsfw) "NSFW" else "",
            sources = (obj["sources"] as? JsonArray).orEmpty().mapNotNull { source ->
                val s = source as? JsonObject ?: return@mapNotNull null
                MihonStoreSource(s.text("id"), s.text("name"), s.text("language", "lang").ifBlank { lang }, s.text("homeUrl", "baseUrl"))
            }.ifEmpty { if (lang.isBlank()) emptyList() else listOf(MihonStoreSource("", "", lang, "")) },
        )
    }.distinctBy { it.packageName }
    if (rows.isNotEmpty() && items.isEmpty()) throw MihonRepoException(MihonRepoProblem.Format)
    return items
}

internal fun mihonStoreLanguages(items: List<MihonStoreItem>): List<String> = items.asSequence()
    .flatMap { it.sources.asSequence().map(MihonStoreSource::language) }.filter(String::isNotBlank).distinct().sorted().toList()

internal fun filterMihonStoreLanguage(items: List<MihonStoreItem>, language: String): List<MihonStoreItem> =
    if (language.isEmpty()) items else items.filter { it.sources.any { source -> source.language == language } }
