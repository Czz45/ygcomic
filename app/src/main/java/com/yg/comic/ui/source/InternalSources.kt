package com.yg.comic.ui.source

import com.yg.comic.data.BookSourceEntity
import com.yg.comic.data.ORIGIN_MIHON
import com.yg.comic.data.isBundleManagedSubscription
import com.yg.comic.data.originTypeOf
import com.yg.comic.plugin.SourceAssetStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal enum class InternalSourcePack(val label: String, val assets: Set<String>) {
    PREMIUM("开源阅读 · 精品书源", setOf("premium_sources.json")),
    YICIYUAN("异次元 · 漫画源", setOf("yiciyuan_sources.json")),
    FANQIE("番茄小说 · 独立源", setOf("fanqie_sources.json")),
    FANQIE_AUDIO("番茄听书 · 独立源", setOf("fanqie_audio_sources.json")),
    QIMAO("七猫小说 · 独立源", setOf("qimao_sources.json")),
    COMMUNITY("社区精选 · 实测书源", setOf("community_verified_sources.json")),
    MIHON("Mihon · 内置扩展", setOf(
        "mihon_extensions.json", "mihon_builtin/baozimhorg-v1.6.39.apk",
        "mihon_builtin/dm5-v1.6.4.apk", "mihon_builtin/kaobeimanhua-v1.6.1.apk",
        "mihon_builtin/manhuagui.apk",
    )),
}

internal fun internalSourcePacks(paths: Set<String>): Set<InternalSourcePack> =
    InternalSourcePack.entries.filterTo(linkedSetOf()) { paths.containsAll(it.assets) }

internal fun internalSourcePacks(store: SourceAssetStore): Set<InternalSourcePack> =
    internalSourcePacks(store.list().toSet())

/**
 * 由 App 自己实现 Provider、且只随本体 assets 分发的源包：社区精选、番茄小说、番茄听书、七猫小说。
 * 这些包不依赖源插件 APK，装没装插件都必须从本体内置资产同步；插件卸载清理时也不能删掉。
 */
internal val HOST_OWNED_SOURCE_PACKS: Set<InternalSourcePack> = setOf(
    InternalSourcePack.COMMUNITY,
    InternalSourcePack.FANQIE,
    InternalSourcePack.FANQIE_AUDIO,
    InternalSourcePack.QIMAO,
)

internal fun hostOwnedSourcePacks(available: Set<InternalSourcePack>): Set<InternalSourcePack> =
    available.filterTo(linkedSetOf()) { it in HOST_OWNED_SOURCE_PACKS }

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

/** 一条源在同步中的稳定身份：mihon 用「包名/源id」，其余用规范化 URL（去首尾空白与末尾斜杠）。 */
internal fun sourceIdentity(entry: BookSourceEntity): Pair<String, String>? {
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

internal data class InternalSyncPlan(
    val inserts: List<BookSourceEntity>,
    val updates: List<BookSourceEntity>,
    val deleteIds: List<Long>,
)

/**
 * 计算「包管理源」的增量同步计划：existing 为全表，incoming 为本次包提供的源，
 * managedSubscriptions 为本次同步覆盖的订阅链接集合（如 {"builtin://premium"} / {"mihon://builtin"}）。
 * 只对 subscribeUrl ∈ managedSubscriptions 的行做覆盖/清理，其它包或用户源一律不碰：
 * - 同身份已有包管理行 → 更新元数据，保留 id、启用状态、运行态（useCount/hitCount）与 createdAt；
 * - 同身份只存在用户自建源 → 保留用户源，不重复插入；
 * - 新身份 → 追加；
 * - 该订阅下已不在本次清单的包管理行（含同身份多余重复行）→ 删除。
 * 幂等：重复调用不会产生重复源。
 */
internal fun planInternalSync(
    existing: List<BookSourceEntity>,
    incoming: List<BookSourceEntity>,
    managedSubscriptions: Set<String>,
): InternalSyncPlan {
    val managedByIdentity = HashMap<Pair<String, String>, MutableList<BookSourceEntity>>()
    val anyByIdentity = HashMap<Pair<String, String>, MutableList<BookSourceEntity>>()
    for (e in existing) {
        val k = sourceIdentity(e) ?: continue
        anyByIdentity.getOrPut(k) { mutableListOf() }.add(e)
        if (e.subscribeUrl in managedSubscriptions) managedByIdentity.getOrPut(k) { mutableListOf() }.add(e)
    }
    val inserts = ArrayList<BookSourceEntity>()
    val updates = ArrayList<BookSourceEntity>()
    val chosenIds = HashSet<Long>()
    val seen = HashSet<Pair<String, String>>()
    for (inc in incoming) {
        val k = sourceIdentity(inc) ?: continue
        if (!seen.add(k)) continue
        val managed = managedByIdentity[k]?.firstOrNull()
        if (managed != null) {
            val merged = inc.copy(
                id = managed.id,
                enabled = managed.enabled,
                useCount = managed.useCount,
                hitCount = managed.hitCount,
                createdAt = managed.createdAt,
            )
            chosenIds.add(managed.id)
            // 仅当元数据确有变化才写库，避免每次启动无谓刷新。
            if (merged.name != managed.name || merged.url != managed.url || merged.json != managed.json ||
                merged.groupName != managed.groupName || merged.sourceType != managed.sourceType ||
                merged.subscribeName != managed.subscribeName || merged.originType != managed.originType
            ) {
                updates.add(merged)
            }
        } else if (anyByIdentity[k]?.isNotEmpty() == true) {
            // 用户已自建同 URL 源：保留用户源，不插入重复的包源
        } else {
            inserts.add(inc)
        }
    }
    val deleteIds = ArrayList<Long>()
    for (e in existing) {
        if (e.subscribeUrl !in managedSubscriptions) continue
        if (sourceIdentity(e) == null) continue
        if (e.id !in chosenIds) deleteIds.add(e.id)
    }
    return InternalSyncPlan(inserts, updates, deleteIds)
}

/**
 * 收集所有「插件包管理源」的 id（插件卸载/失效时用于清理；本体自有的社区精选/番茄/番茄听书/七猫
 * 与用户自有源不在其列）。
 */
internal fun bundleManagedSourceIds(existing: List<BookSourceEntity>): List<Long> =
    existing.filter {
        isBundleManagedSubscription(it.subscribeUrl) &&
            it.subscribeUrl !in com.yg.comic.data.HOST_OWNED_SUBSCRIPTIONS
    }.map { it.id }
