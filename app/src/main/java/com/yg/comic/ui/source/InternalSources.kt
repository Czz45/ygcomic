package com.yg.comic.ui.source

import android.content.res.AssetManager
import com.yg.comic.data.BookSourceEntity
import com.yg.comic.data.ORIGIN_MIHON
import com.yg.comic.data.originTypeOf
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal enum class InternalSourcePack(val label: String, val assets: Set<String>) {
    PREMIUM("开源阅读 · 精品书源", setOf("premium_sources.json")),
    YICIYUAN("异次元 · 漫画源", setOf("yiciyuan_sources.json")),
    MIHON("Mihon · 内置扩展", setOf(
        "mihon_extensions.json", "mihon_builtin/baozimhorg-v1.6.39.apk",
        "mihon_builtin/dm5-v1.6.4.apk", "mihon_builtin/kaobeimanhua-v1.6.1.apk",
        "mihon_builtin/manhuagui.apk",
    )),
}

internal fun internalSourcePacks(paths: Set<String>): Set<InternalSourcePack> =
    InternalSourcePack.entries.filterTo(linkedSetOf()) { paths.containsAll(it.assets) }

internal fun internalSourcePacks(assets: AssetManager): Set<InternalSourcePack> {
    val root = assets.list("").orEmpty().toSet()
    val extensions = assets.list("mihon_builtin").orEmpty().map { "mihon_builtin/$it" }
    return internalSourcePacks(root + extensions)
}

/** Process-local gesture counter. The gesture never triggers imports or network requests. */
internal class InternalSourceTapGate {
    private var first = 0L
    private var last = 0L
    private var count = 0

    fun tap(now: Long, assetsPresent: Boolean): Boolean {
        if (!assetsPresent) { count = 0; return false }
        if (count == 0 || now < last || now - last > 850 || now - first > 4_000) {
            first = now
            count = 0
        }
        last = now
        count++
        if (count != 7) return false
        count = 0
        return true
    }
}

internal fun newInternalSources(existing: List<BookSourceEntity>, incoming: List<BookSourceEntity>): List<BookSourceEntity> {
    fun identity(entry: BookSourceEntity): Pair<String, String>? {
        val origin = entry.originType.ifBlank { originTypeOf(entry.subscribeUrl) }
        if (origin == ORIGIN_MIHON) {
            val parsed = runCatching {
                val obj = Json.parseToJsonElement(entry.json).jsonObject
                val pkg = obj["packageName"]?.jsonPrimitive?.content.orEmpty()
                val id = obj["sourceId"]?.jsonPrimitive?.content?.toLongOrNull()
                if (pkg.isNotBlank() && id != null) "$pkg/$id" else null
            }.getOrNull()
            if (parsed != null) return origin to parsed
        }
        return entry.url.trim().trimEnd('/').takeIf(String::isNotBlank)?.let { origin to it }
    }
    val known = existing.mapNotNullTo(HashSet(), ::identity)
    return incoming.filter { identity(it)?.let(known::add) == true }
}
