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

internal data class ImportOutcome(
    val added: Int,
    val kept: Int,
    val failed: Int,
    val updated: Int = 0,
    val deleted: Int = 0,
)

/**
 * 从给定资产来源导入若干内置源包到数据库。
 *
 * 幂等：按身份做增量同步（新增/更新/删除本次包管理的源），绝不覆盖或删除用户自定义源；重复调用安全。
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
    val coveredSubscriptions = LinkedHashSet<String>()

    for (pack in packs) {
        if (pack !in internalSourcePacks(store)) continue
        val (subscription, name) = when (pack) {
            InternalSourcePack.PREMIUM -> "builtin://premium" to "精品"
            InternalSourcePack.YICIYUAN -> "builtin://yiciyuan" to "异次元"
            InternalSourcePack.MIHON -> "mihon://builtin" to "Mihon 内置扩展"
            InternalSourcePack.FANQIE -> "builtin://fanqie" to "番茄"
            InternalSourcePack.FANQIE_AUDIO -> "builtin://fanqieaudio" to "番茄听书"
            InternalSourcePack.QIMAO -> "builtin://qimao" to "七猫"
            InternalSourcePack.COMMUNITY -> "builtin://community" to "社区精选"
        }
        coveredSubscriptions += subscription
        val extensions = if (pack == InternalSourcePack.MIHON) MihonExtensionManager.loadBuiltin(store) else null
        val rules = (if (extensions != null) {
            extensions.handles.map { MihonExtensionManager.sourceJson(it) }
        } else {
            store.open(pack.assets.single()).bufferedReader().use {
                SourceJsonUtil.splitToObjects(it.readText())
            }
        }).filterNot { shouldSkipPackRule(pack, it) }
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
    val plan = planInternalSync(existing, allIncoming, coveredSubscriptions)
    if (plan.inserts.isNotEmpty() || plan.updates.isNotEmpty() || plan.deleteIds.isNotEmpty()) {
        repo.syncBookSourcesManaged(plan.inserts, plan.updates, plan.deleteIds)
    }

    if (mihonPackages.isNotEmpty()) {
        val prefs = context.getSharedPreferences("mihon_extensions", Context.MODE_PRIVATE)
        val known = prefs.getStringSet("loaded_packages", emptySet()).orEmpty()
        prefs.edit().putStringSet("loaded_packages", known + mihonPackages).apply()
    }

    return ImportOutcome(
        added = plan.inserts.size,
        kept = allIncoming.size - plan.inserts.size,
        failed = failed,
        updated = plan.updates.size,
        deleted = plan.deleteIds.size,
    )
}

/**
 * 插件卸载/失效时清理：删除「插件包管理源」（插件/内置 builtin 行），
 * 保留本体自有的社区精选/番茄/番茄听书/七猫以及用户自有源。
 * 返回被删除的行数。用于 SourcePluginSync 检测到未安装/失效时让插件源从 App 内消失。
 */
internal suspend fun purgePluginManagedSources(repo: BookRepository): Int {
    val ids = bundleManagedSourceIds(repo.bookSources.first())
    if (ids.isEmpty()) return 0
    repo.syncBookSourcesManaged(inserts = emptyList(), updates = emptyList(), deleteIds = ids)
    return ids.size
}

/**
 * 内置包中与宿主原生 Provider 重复、且在当前引擎里解析异常的旧规则源直接跳过。
 * 典型：premium_sources.json 里也有一条同名「番茄小说」（Legado JS 规则源，无 provider），
 * 与本体 fanqie_sources.json 的 provider:"fanqie" 源同 URL；旧规则在 Rust/JS 引擎里解析失败后
 * 会把整段搜索响应 JSON 当成一本书返回，所以导入内置包时不再收它，并借 planInternalSync 清掉旧行。
 * 只跳过内置包规则，用户自己导入的规则源不受影响。
 */
internal fun shouldSkipPackRule(pack: InternalSourcePack, rule: String): Boolean {
    if (pack != InternalSourcePack.PREMIUM) return false
    if (Regex("\"provider\"\\s*:\\s*\"[^\"]+\"").containsMatchIn(rule)) return false
    val url = Regex("\"bookSourceUrl\"\\s*:\\s*\"([^\"]*)\"").find(rule)?.groupValues?.getOrNull(1).orEmpty()
    return url.contains("fanqienovel.com", ignoreCase = true)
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
