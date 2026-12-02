package com.yg.comic.plugin

import android.content.Context
import com.yg.comic.data.BookRepository
import com.yg.comic.ui.source.ImportOutcome
import com.yg.comic.ui.source.importInternalSourcePacks
import com.yg.comic.ui.source.internalSourcePacks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 发现源插件 → 拉取资产到私有目录 → 幂等导入数据库。
 * 全程在 IO 线程执行，调用方只需在后台协程里调用，不阻塞启动 / UI。
 */
internal object SourcePluginSync {
    internal data class SyncResult(
        val detected: Boolean,
        val imported: Boolean,
        val outcome: ImportOutcome?,
    )

    suspend fun sync(context: Context, repo: BookRepository): SyncResult = withContext(Dispatchers.IO) {
        val info = SourcePluginManager.detect() ?: return@withContext SyncResult(false, false, null)
        if (!SourcePluginManager.needsImport(info)) return@withContext SyncResult(true, false, null)

        SourcePluginManager.copyAssetsToPrivate(info)
        val store = SourcePluginManager.importedStore() ?: return@withContext SyncResult(true, false, null)
        val packs = internalSourcePacks(store)
        val outcome = if (packs.isEmpty()) null else importInternalSourcePacks(context, repo, store, packs)
        SourcePluginManager.markImported(info.versionCode)
        SyncResult(true, true, outcome)
    }
}
