package com.yg.comic.plugin

import android.content.res.AssetManager
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.InputStream

/**
 * 统一的“源资产来源”抽象。内置源可以从 内置 assets 读，也可以从 插件导入到私有目录的文件读，
 * 上层（InternalSources / MihonExtensionManager）只认这个接口，从而让“公开无资产主包 + 源插件”
 * 与“内置带源包”共用一套导入逻辑。
 */
interface SourceAssetStore {
    /** 列出相对路径（含展开后的子目录文件）。prefix 为空则列全部。 */
    fun list(prefix: String = ""): List<String>
    fun has(path: String): Boolean
    fun open(path: String): InputStream
}

/** 从本次 APK 的内置 assets 读取。 */
class AppAssetsStore(private val assets: AssetManager) : SourceAssetStore {
    override fun list(prefix: String): List<String> {
        val root = assets.list("").orEmpty().toList()
        val mihon = assets.list("mihon_builtin").orEmpty().map { "mihon_builtin/$it" }
        val all = root + mihon
        return if (prefix.isBlank()) all else all.filter { it.startsWith(prefix) }
    }

    override fun has(path: String): Boolean = list().contains(path)

    override fun open(path: String): InputStream = assets.open(path)
}

/** 从插件资产被本体复制到 filesDir/source_plugin 后的私有目录读取。 */
class PluginDirStore(private val dir: File) : SourceAssetStore {
    override fun list(prefix: String): List<String> {
        if (!dir.isDirectory) return emptyList()
        val base = dir.toPath()
        val all = dir.walkTopDown()
            .filter { it.isFile }
            .map { base.relativize(it.toPath()).toString().replace(File.separatorChar, '/') }
            .toList()
        return if (prefix.isBlank()) all else all.filter { it.startsWith(prefix) }
    }

    override fun has(path: String): Boolean {
        if (path.contains("..")) return false
        val f = File(dir, path)
        return f.isFile && f.canonicalPath.startsWith(dir.canonicalPath + File.separator)
    }

    override fun open(path: String): InputStream {
        if (path.contains("..")) throw FileNotFoundException(path)
        return FileInputStream(File(dir, path))
    }
}

/** 没有任何源资产（公开包且插件未装）。 */
object EmptyAssetStore : SourceAssetStore {
    override fun list(prefix: String): List<String> = emptyList()
    override fun has(path: String): Boolean = false
    override fun open(path: String): InputStream = throw FileNotFoundException(path)
}
