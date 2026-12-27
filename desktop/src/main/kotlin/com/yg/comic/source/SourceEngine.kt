package com.yg.comic.source

import java.io.File

/**
 * 桌面端对 Rust `source-engine` 的 JNI 绑定。
 *
 * 包名/类名/函数签名与 Android 端保持一致，因此 Rust 侧现有导出的
 * `Java_com_yg_comic_source_SourceEngine_*` 符号可以直接沿用，只需加载 Windows DLL。
 */
object SourceEngine {
    /** 返回当前实际加载的 DLL 路径，设置页展示用。 */
    var loadedFrom: String = ""
        private set

    init {
        loadNative()
    }

    /** 引擎版本 */
    external fun nativeVersion(): String

    /** 校验并规范化一条书源 JSON */
    external fun nativeParseSource(json: String): String

    /** 搜索：返回 SearchBook[] JSON 或 {"error":...} */
    external fun nativeSearch(sourceJson: String, key: String, page: Int): String

    /** 发现：返回 SearchBook[] JSON 或 {"error":...} */
    external fun nativeExplore(sourceJson: String, kindUrl: String, page: Int): String

    /** 详情：返回 BookDetail JSON 或 {"error":...} */
    external fun nativeDetail(sourceJson: String, bookUrl: String): String

    /** 目录：返回 Chapter[] JSON 或 {"error":...} */
    external fun nativeToc(sourceJson: String, tocUrl: String): String

    /** 正文：返回 Content JSON 或 {"error":...} */
    external fun nativeContent(sourceJson: String, chapterUrl: String): String

    val version: String get() = runCatching { nativeVersion() }.getOrDefault("unavailable")

    private fun loadNative() {
        val explicit = System.getProperty("yg.native.dll")
            ?: System.getenv("YGCOMIC_SOURCE_ENGINE_DLL")
        if (!explicit.isNullOrBlank()) {
            val f = File(explicit)
            if (f.isFile) {
                System.load(f.absolutePath)
                loadedFrom = f.absolutePath
                return
            }
        }

        // 开发时直接从仓库 target 目录加载，省去每次拷贝。
        listOf(
            File("rust/source-engine/target/release/source_engine.dll"),
            File("../rust/source-engine/target/release/source_engine.dll"),
            File("../../rust/source-engine/target/release/source_engine.dll"),
        ).firstOrNull { it.isFile }?.let {
            System.load(it.absolutePath)
            loadedFrom = it.absolutePath
            return
        }

        // 打包后的应用从 classpath 资源解压到用户目录再加载。
        val resource = SourceEngine::class.java.getResourceAsStream("/native/source_engine.dll")
            ?: error("找不到 Rust 引擎 source_engine.dll，请先运行 cargo build --release 或重新构建桌面端")
        val targetDir = File(System.getProperty("user.home"), ".ygcomic-desktop/native").apply { mkdirs() }
        val target = File(targetDir, "source_engine.dll")
        resource.use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
        System.load(target.absolutePath)
        loadedFrom = target.absolutePath
    }
}