package com.yg.comic.sourceplugin

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import org.json.JSONArray
import java.io.FileNotFoundException

/**
 * 源插件数据出口。仅暴露两类能力：
 *  - call("manifest") 返回插件版本与资产清单（Bundle）
 *  - openFile(content://.../asset?path=xxx) 以流方式读取某个资产（避免 Binder 1MB 限制）
 *
 * 整条通道由 {@link com.yg.comic.permission.SOURCE_PLUGIN}(signature) 保护，只有与本插件
 * 同签名的本体才能调用。
 */
class SourcePluginProvider : ContentProvider() {

    companion object {
        const val AUTHORITY = "com.yg.comic.sourceplugin.provider"

        val PACK_LABELS = listOf("开源阅读 · 精品书源", "异次元 · 漫画源", "Mihon · 内置扩展")

        // 资产白名单：Provider 只允许读取这里列出的文件，任何 ../ 或未列出路径一律拒绝
        val ASSET_FILES = listOf(
            "premium_sources.json",
            "yiciyuan_sources.json",
            "mihon_extensions.json",
            "mihon_builtin/baozimhorg-v1.6.39.apk",
            "mihon_builtin/dm5-v1.6.4.apk",
            "mihon_builtin/kaobeimanhua-v1.6.1.apk",
            "mihon_builtin/manhuagui.apk",
        )
    }

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != "manifest") return null
        val ctx = context ?: return null
        val pm = ctx.packageManager
        val pi = try {
            if (Build.VERSION.SDK_INT >= 33) {
                pm.getPackageInfo(ctx.packageName, PackageManager.PackageInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(ctx.packageName, 0)
            }
        } catch (e: Exception) {
            null
        }
        return Bundle().apply {
            putLong("versionCode", pi?.longVersionCode ?: 0L)
            putString("versionName", pi?.versionName ?: "1.0")
            putStringArrayList("packs", ArrayList(PACK_LABELS))
            putStringArrayList("assets", ArrayList(ASSET_FILES))
            putInt("sourceCount", countSources(ctx))
        }
    }

    private fun countSources(ctx: android.content.Context): Int {
        var n = arrayLen(ctx, "premium_sources.json") + arrayLen(ctx, "yiciyuan_sources.json")
        n += try {
            ctx.assets.open("mihon_extensions.json").use { input ->
                val arr = JSONArray(input.readBytes().toString(Charsets.UTF_8))
                var s = 0
                for (i in 0 until arr.length()) {
                    s += arr.getJSONObject(i).optJSONArray("sources")?.length() ?: 0
                }
                s
            }
        } catch (e: Exception) {
            0
        }
        n += 4 // 4 个 mihon_builtin 扩展 APK
        return n
    }

    private fun arrayLen(ctx: android.content.Context, path: String): Int = try {
        ctx.assets.open(path).use { JSONArray(it.readBytes().toString(Charsets.UTF_8)).length() }
    } catch (e: Exception) {
        0
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val ctx = context ?: throw FileNotFoundException("no context")
        val requested = uri.getQueryParameter("path")
        val rel = requested?.takeIf { it in ASSET_FILES }
            ?: throw FileNotFoundException("asset not allowed: $requested")

        val pipe = ParcelFileDescriptor.createPipe()
        val read = pipe[0]
        val write = pipe[1]
        Thread {
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(write).use { out ->
                    ctx.assets.open(rel).use { input -> input.copyTo(out) }
                }
            } catch (t: Throwable) {
                runCatching { write.closeWithError(t.message) }
            }
        }.apply { isDaemon = true }.start()
        return read
    }

    override fun getType(uri: Uri): String = "application/octet-stream"

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
