package com.yg.comic.plugin

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

/**
 * 源插件的发现 / 验签 / 资产拉取 / 私有目录缓存。
 *
 * 插件是独立 APK（com.yg.comic.sourceplugin），把书源资产打在自身 APK 的 assets/ 里。
 * 本体校验其签名与自身一致后，直接从插件 APK 文件里读 assets 目录，复制到 filesDir/source_plugin，
 * 再用 SourceAssetStore 统一导入。
 *
 * 关键点：不再通过 ContentProvider 拉资产——因为 MIUI 的“自启动/后台限制”会拦截本体对插件 provider 的
 * 冷启动调用（日志 `WakePathChecker: MIUILOG-AutoStart ... Reject` / `security reject start`），
 * 导致插件明明已装却探测失败。直接读插件 APK 的 assets 不依赖插件进程启动，绕开该限制。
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
        val apkPath: String,
    )

    /** 探测结果：区分“没装”“装了但读不了（含 MIUI 自启动/系统限制）”“可用”。 */
    sealed interface DetectResult {
        data object NotInstalled : DetectResult
        data class Unreachable(val reason: String) : DetectResult
        data class Ready(val info: PluginInfo) : DetectResult
    }

    fun pluginDir(): File = File(ctx().filesDir, "source_plugin")

    private fun getPluginPackageInfo(pm: PackageManager): PackageInfo? = try {
        if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageInfo(PLUGIN_PACKAGE, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(PLUGIN_PACKAGE, PackageManager.GET_SIGNING_CERTIFICATES)
        }
    } catch (e: PackageManager.NameNotFoundException) {
        null
    }

    /**
     * 探测插件并读出资产清单（只读插件 APK 的 assets/，不启动插件进程）。
     */
    fun inspect(): DetectResult {
        val context = ctx()
        val pm = context.packageManager
        val pkgInfo = getPluginPackageInfo(pm) ?: return DetectResult.NotInstalled
        if (!sameSignature(context, pkgInfo)) {
            return DetectResult.Unreachable("插件签名与本体不一致，请安装与本体同签名的插件")
        }
        val apkPath = pkgInfo.applicationInfo?.sourceDir
            ?: return DetectResult.Unreachable("无法定位插件安装包路径")
        val apkFile = File(apkPath)
        if (!apkFile.isFile || !apkFile.canRead()) {
            return DetectResult.Unreachable("无法读取插件安装包（系统限制）")
        }
        val assets = runCatching {
            ZipFile(apkFile).use { zf ->
                zf.entries().asSequence()
                    .map { it.name }
                    .filter { it.startsWith("assets/") }
                    .map { it.removePrefix("assets/") }
                    .filter { isSafeSourceAssetPath(it) }
                    .toList()
            }
        }.getOrElse { e ->
            return DetectResult.Unreachable("读取插件安装包失败：${e.message ?: "未知错误"}")
        }
        if (assets.isEmpty()) {
            return DetectResult.Unreachable("插件包内未找到书源资产，请重装插件")
        }
        val info = PluginInfo(
            versionName = pkgInfo.versionName ?: "1.0",
            versionCode = pkgInfo.longVersionCode,
            sourceCount = 0,
            packs = emptyList(),
            assets = assets,
            apkPath = apkPath,
        )
        return DetectResult.Ready(info)
    }

    /** 兼容旧调用：仅在 Ready 时返回 info。 */
    fun detect(): PluginInfo? = (inspect() as? DetectResult.Ready)?.info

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

    /** 直接从插件 APK 的 assets/ 读取白名单资产，复制到私有目录（幂等覆盖）。返回成功复制数量。 */
    fun copyAssetsToPrivate(info: PluginInfo): Int {
        val dir = pluginDir().apply { mkdirs() }
        var count = 0
        val apkFile = File(info.apkPath)
        val zip = runCatching { ZipFile(apkFile) }.getOrNull() ?: return 0
        zip.use { zf ->
            for (rel in info.assets) {
                if (!isSafeSourceAssetPath(rel)) continue
                val entry = zf.getEntry("assets/$rel") ?: continue
                val dest = File(dir, rel)
                dest.parentFile?.mkdirs()
                try {
                    zf.getInputStream(entry).use { input ->
                        dest.outputStream().use { out -> input.copyTo(out) }
                    }
                    count++
                } catch (e: Exception) {
                    // 单个资产失败不影响其它资产
                }
            }
        }
        return count
    }

    fun markImported(versionCode: Long) {
        ctx().getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY_VERSION, versionCode).apply()
    }

    /** 清理已导入的插件资产与版本标记（插件卸载/失效时调用，让插件源从私有目录彻底消失）。 */
    fun clearImported() {
        pluginDir().deleteRecursively()
        ctx().getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_VERSION).apply()
    }

    fun importedVersionCode(): Long =
        ctx().getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_VERSION, 0L)

    /** 是否需要（重新）导入：版本号变化或私有目录缺失。 */
    fun needsImport(info: PluginInfo): Boolean =
        importedVersionCode() != info.versionCode || importedStore() == null
}
