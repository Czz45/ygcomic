package com.yg.comic.plugin

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.Build
import java.io.File
import java.security.MessageDigest

/**
 * 源插件的发现 / 验签 / 资产拉取 / 私有目录缓存。
 *
 * 插件是一个独立 APK（com.yg.comic.sourceplugin），通过一个 signature 权限保护的 ContentProvider
 * 暴露 versionCode/versionName/资产清单 与资产流。本体校验其签名与自身一致后，把资产复制到
 * filesDir/source_plugin，再用 SourceAssetStore 统一导入。
 */
object SourcePluginManager {
    const val PLUGIN_PACKAGE = "com.yg.comic.sourceplugin"
    const val PLUGIN_AUTHORITY = "com.yg.comic.sourceplugin.provider"
    private const val PREFS = "source_plugin"
    private const val KEY_VERSION = "imported_version_code"

    @Volatile
    private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    private fun ctx(): Context = appContext ?: error("SourcePluginManager.init not called")

    data class PluginInfo(
        val versionName: String,
        val versionCode: Long,
        val sourceCount: Int,
        val packs: List<String>,
        val assets: List<String>,
    )

    fun pluginDir(): File = File(ctx().filesDir, "source_plugin")

    /** 发现已安装且签名一致的插件并读取 manifest；未装 / 验签失败 / 读取失败返回 null。 */
    fun detect(): PluginInfo? {
        val context = ctx()
        val pm = context.packageManager
        val pkgInfo: PackageInfo = try {
            if (Build.VERSION.SDK_INT >= 33) {
                pm.getPackageInfo(PLUGIN_PACKAGE, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(PLUGIN_PACKAGE, PackageManager.GET_SIGNING_CERTIFICATES)
            }
        } catch (e: PackageManager.NameNotFoundException) {
            return null
        }
        if (!sameSignature(context, pkgInfo)) return null

        val bundle = runCatching {
            context.contentResolver.call(Uri.parse("content://$PLUGIN_AUTHORITY"), "manifest", null, null)
        }.getOrNull() ?: return null

        val versionCode = bundle.getLong("versionCode").takeIf { it > 0 } ?: pkgInfo.longVersionCode
        val versionName = bundle.getString("versionName") ?: pkgInfo.versionName ?: "1.0"
        return PluginInfo(
            versionName = versionName,
            versionCode = versionCode,
            sourceCount = bundle.getInt("sourceCount"),
            packs = bundle.getStringArrayList("packs").orEmpty().toList(),
            assets = bundle.getStringArrayList("assets").orEmpty().toList(),
        )
    }

    private fun sameSignature(context: Context, pluginInfo: PackageInfo): Boolean {
        val self = try {
            if (Build.VERSION.SDK_INT >= 33) {
                context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            }
        } catch (e: Exception) {
            return false
        }
        val a = signingDigests(pluginInfo)
        val b = signingDigests(self)
        return a.isNotEmpty() && b.isNotEmpty() && a.any { x -> b.any { it.contentEquals(x) } }
    }

    private fun signingDigests(pi: PackageInfo): List<ByteArray> {
        val si = pi.signingInfo ?: return emptyList()
        val sigs: Array<Signature> = si.apkContentsSigners
        return sigs.map { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()) }
    }

    /** 已复制到私有目录的插件资产读取器；目录为空返回 null。 */
    fun importedStore(): SourceAssetStore? {
        val dir = pluginDir()
        if (!dir.isDirectory) return null
        if (dir.walkTopDown().none { it.isFile }) return null
        return PluginDirStore(dir)
    }

    /** 当前应使用的源资产来源：优先插件私有目录，否则回退内置 assets（公开包时通常为空）。 */
    fun activeAssetStore(): SourceAssetStore = importedStore() ?: AppAssetsStore(ctx().assets)

    fun builtinAssetStore(): SourceAssetStore = AppAssetsStore(ctx().assets)

    /** 把插件资产复制到私有目录（只写白名单路径，幂等覆盖）。返回成功复制数量。 */
    fun copyAssetsToPrivate(info: PluginInfo): Int {
        val context = ctx()
        val dir = pluginDir().apply { mkdirs() }
        var count = 0
        for (rel in info.assets) {
            if (!isSafeSourceAssetPath(rel)) continue
            val dest = File(dir, rel)
            dest.parentFile?.mkdirs()
            val uri = Uri.parse("content://$PLUGIN_AUTHORITY/asset")
                .buildUpon().appendQueryParameter("path", rel).build()
            try {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    dest.outputStream().use { out -> input.copyTo(out) }
                }
                count++
            } catch (e: Exception) {
                // 单个资产失败不影响其它资产
            }
        }
        return count
    }

    fun markImported(versionCode: Long) {
        ctx().getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY_VERSION, versionCode).apply()
    }

    fun importedVersionCode(): Long =
        ctx().getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_VERSION, 0L)

    /** 是否需要（重新）导入：版本号变化或私有目录缺失。 */
    fun needsImport(info: PluginInfo): Boolean =
        importedVersionCode() != info.versionCode || importedStore() == null
}
