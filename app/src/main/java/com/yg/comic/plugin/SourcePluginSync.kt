package com.yg.comic.plugin

import android.content.Context
import com.yg.comic.data.BookRepository
import com.yg.comic.ui.source.ImportOutcome
import com.yg.comic.ui.source.importInternalSourcePacks
import com.yg.comic.ui.source.internalSourcePacks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 发现源插件 → 从插件 APK 拉取资产到私有目录 → 幂等导入数据库。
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
            is SourcePluginManager.DetectResult.NotInstalled ->
                SyncResult(false, false, null)

            is SourcePluginManager.DetectResult.Unreachable ->
                SyncResult(true, false, null, result.reason)

            is SourcePluginManager.DetectResult.Ready -> {
                val info = result.info
                if (!SourcePluginManager.needsImport(info)) {
                    SyncResult(true, false, null)
                } else {
                    SourcePluginManager.copyAssetsToPrivate(info)
                    val store = SourcePluginManager.importedStore()
                        ?: return@withContext SyncResult(true, false, null, "插件资产复制失败")
                    val packs = internalSourcePacks(store)
                    val outcome = if (packs.isEmpty()) null else importInternalSourcePacks(context, repo, store, packs)
                    SourcePluginManager.markImported(info.versionCode)
                    SyncResult(true, true, outcome)
                }
            }
        }
    }
}
