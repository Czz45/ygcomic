package com.yg.comic.ui.source

import android.content.Context
import com.yg.comic.data.BookRepository
import com.yg.comic.data.BookSourceEntity
import com.yg.comic.data.originTypeOf
import com.yg.comic.plugin.SourceAssetStore
import com.yg.comic.source.SourceJsonUtil
import com.yg.comic.source.SourceRepository
import com.yg.comic.source.mihon.MihonExtensionManager
import kotlinx.coroutines.flow.first
import org.json.JSONObject

internal data class ImportOutcome(val added: Int, val kept: Int, val failed: Int)

/**
 * 从给定资产来源导入若干内置源包到数据库。
 *
 * 幂等：只追加 newInternalSources 判定的“新源”，绝不覆盖用户自定义源；重复调用安全。
 * 同时供 本体内置源对话框（单包）与 源插件同步（多包）共用。
 */
internal suspend fun importInternalSourcePacks(
    context: Context,
    repo: BookRepository,
    store: SourceAssetStore,
    packs: Set<InternalSourcePack>,
): ImportOutcome {
    var failed = 0
    val allIncoming = ArrayList<BookSourceEntity>()
    val mihonPackages = LinkedHashSet<String>()

    for (pack in packs) {
        if (pack !in internalSourcePacks(store)) continue
        val (subscription, name) = when (pack) {
            InternalSourcePack.PREMIUM -> "builtin://premium" to "精品"
            InternalSourcePack.YICIYUAN -> "builtin://yiciyuan" to "异次元"
            InternalSourcePack.MIHON -> "mihon://builtin" to "Mihon 内置扩展"
        }
        val extensions = if (pack == InternalSourcePack.MIHON) MihonExtensionManager.loadBuiltin(store) else null
        val rules = if (extensions != null) {
            extensions.handles.map { MihonExtensionManager.sourceJson(it) }
        } else {
            store.open(pack.assets.single()).bufferedReader().use {
                SourceJsonUtil.splitToObjects(it.readText())
            }
        }
        val incoming = rules.mapNotNull { rule ->
            val parsed = SourceRepository.parse(rule)
            if (!parsed.ok) return@mapNotNull null
            val obj = JSONObject(rule)
            BookSourceEntity(
                name = parsed.name.ifBlank { "未命名书源" },
                url = parsed.url,
                json = rule,
                createdAt = System.currentTimeMillis(),
                groupName = obj.optString("bookSourceGroup"),
                sourceType = parseSourceTypeCompat(obj),
                subscribeUrl = subscription,
                subscribeName = name,
                originType = originTypeOf(subscription),
            )
        }
        failed += rules.size - incoming.size + (extensions?.errors?.size ?: 0)
        allIncoming += incoming
        if (extensions != null) mihonPackages += extensions.handles.map { it.packageName }
    }

    val existing = repo.bookSources.first()
    val new = newInternalSources(existing, allIncoming)
    if (new.isNotEmpty()) repo.addBookSources(new)

    if (mihonPackages.isNotEmpty()) {
        val prefs = context.getSharedPreferences("mihon_extensions", Context.MODE_PRIVATE)
        val known = prefs.getStringSet("loaded_packages", emptySet()).orEmpty()
        prefs.edit().putStringSet("loaded_packages", known + mihonPackages).apply()
    }

    return ImportOutcome(added = new.size, kept = allIncoming.size - new.size, failed = failed)
}

/** 与 BookSourceViewModel.parseSourceType 相同的兼容逻辑（数字或中文名）。 */
private fun parseSourceTypeCompat(jo: JSONObject): Int = when (val v = jo.opt("bookSourceType")) {
    is Number -> v.toInt()
    is String -> when (v.trim()) {
        "漫画", "comic" -> 2
        "小说", "文字", "novel", "text" -> 0
        "音频", "audio" -> 1
        "下载", "download" -> 3
        "视频", "video" -> 4
        else -> v.trim().toIntOrNull() ?: 0
    }
    else -> 0
}
