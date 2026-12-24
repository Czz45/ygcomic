package com.yg.comic.plugin

import android.content.Context
import com.yg.comic.data.BookRepository
import com.yg.comic.ui.source.ImportOutcome
import com.yg.comic.ui.source.importInternalSourcePacks
import com.yg.comic.ui.source.internalSourcePacks
import com.yg.comic.ui.source.purgePluginManagedSources
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 发现源插件 → 从插件 APK 拉取资产到私有目录 → 幂等增量同步数据库（append/update/delete）。
 *
 * 同时负责“插件卸载/失效”的清理：插件未安装、或签名/资产/版本读取失败时按未安装处理，
 * 让由插件导入的源从 App 内消失（只清 originType=插件 的行，用户自建源保留）；重装插件后再次同步即恢复。
 * 全程在 IO 线程执行，调用方只需在后台协程里调用，不阻塞启动 / UI。
 */
internal object SourcePluginSync {
    internal data class SyncResult(
        val detected: Boolean,
        val imported: Boolean,
        val outcome: ImportOutcome?,
        /** 检测到插件但无法读取（签名不一致 / 系统限制 / 包内无资产）时的原因。 */
        val error: String? = null,
    )

    suspend fun sync(context: Context, repo: BookRepository): SyncResult = withContext(Dispatchers.IO) {
        when (val result = SourcePluginManager.inspect()) {
            // 未安装：清掉私有插件资产，回退到内置源包（有内置则重建，没有则清空全部包管理源）。
            is SourcePluginManager.DetectResult.NotInstalled ->
                reconcileWithoutPlugin(context, repo)

            // 已安装但不可用（签名不一致 / 资产缺失 / 读取失败）：等同未安装处理。
            is SourcePluginManager.DetectResult.Unreachable ->
                reconcileWithoutPlugin(context, repo).copy(error = result.reason)

            is SourcePluginManager.DetectResult.Ready -> {
                val info = result.info
                val needImport = SourcePluginManager.needsImport(info)
                // 版本变化/私有资产缺失才重新复制插件资产；否则直接用已有私有资产。
                val store = if (needImport) {
                    SourcePluginManager.copyAssetsToPrivate(info)
                    SourcePluginManager.importedStore()
                } else {
                    SourcePluginManager.importedStore()
                } ?: return@withContext SyncResult(true, false, null, "插件资产复制失败")
                // 每次 Ready 都做一次增量对账：升级后旧分组/死源会在一次同步内被清理，且幂等不重复。
                val packs = internalSourcePacks(store)
                val pluginOutcome = if (packs.isEmpty()) null else importInternalSourcePacks(context, repo, store, packs)
                // 社区精选在本体 assets 内，不随插件卸载清理；装了插件时也要从本体同步一次。
                val builtin = SourcePluginManager.builtinAssetStore()
                val community = internalSourcePacks(builtin)
                    .filterTo(mutableSetOf()) { it == com.yg.comic.ui.source.InternalSourcePack.COMMUNITY }
                val communityOutcome = if (community.isEmpty()) null else importInternalSourcePacks(context, repo, builtin, community)
                val outcome = mergeOutcomes(pluginOutcome, communityOutcome)
                if (needImport) SourcePluginManager.markImported(info.versionCode)
                SyncResult(true, needImport || communityOutcome != null, outcome)
            }
        }
    }

    /**
     * 插件不可用时的兜底：
     * - 若本体内置 assets 里仍有内置源包 → 清掉私有插件目录后，用内置源包重建（插件专用源随之清理，内置/用户源保留）；
     * - 若没有内置源包（插件专用发行包）→ 直接清理全部包管理源（插件卸载后其源全部消失，用户自建源保留）。
     */
    private suspend fun reconcileWithoutPlugin(context: Context, repo: BookRepository): SyncResult {
        SourcePluginManager.clearImported()
        // 先清插件专属包管理的源（builtin://community 不在清理范围，保留本体内置社区精选）。
        val deleted = purgePluginManagedSources(repo)
        val builtin = SourcePluginManager.builtinAssetStore()
        val packs = internalSourcePacks(builtin)
        if (packs.isEmpty()) {
            return SyncResult(detected = false, imported = deleted > 0, outcome = ImportOutcome(0, 0, 0, deleted = deleted))
        }
        val imported = importInternalSourcePacks(context, repo, builtin, packs)
        val outcome = imported.copy(deleted = imported.deleted + deleted)
        return SyncResult(detected = false, imported = true, outcome = outcome)
    }

    private fun mergeOutcomes(a: ImportOutcome?, b: ImportOutcome?): ImportOutcome? {
        if (a == null) return b
        if (b == null) return a
        return ImportOutcome(
            added = a.added + b.added,
            kept = a.kept + b.kept,
            failed = a.failed + b.failed,
            updated = a.updated + b.updated,
            deleted = a.deleted + b.deleted,
        )
    }
}
