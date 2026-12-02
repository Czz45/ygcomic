package com.yg.comic.plugin

/** 允许从插件拉取的资产文件白名单（根目录）。 */
internal val ALLOWED_SOURCE_ASSET_FILES: Set<String> = setOf(
    "premium_sources.json",
    "yiciyuan_sources.json",
    "mihon_extensions.json",
)

internal const val ALLOWED_SOURCE_ASSET_DIR = "mihon_builtin/"

/**
 * 相对路径安全校验：非空、非绝对路径、无 反斜杠、无 ..（目录穿越），
 * 且必须落在白名单文件或 mihon_builtin 目录下的 apk 文件。
 */
internal fun isSafeSourceAssetPath(rel: String): Boolean {
    if (rel.isBlank()) return false
    if (rel.length > 200) return false
    if (rel.startsWith("/") || rel.startsWith("\\")) return false
    if (rel.contains("..")) return false
    if (rel.contains('\\')) return false
    if (rel in ALLOWED_SOURCE_ASSET_FILES) return true
    if (rel.startsWith(ALLOWED_SOURCE_ASSET_DIR)) {
        val name = rel.removePrefix(ALLOWED_SOURCE_ASSET_DIR)
        return name.isNotBlank() && !name.contains('/') && !name.contains("..") && name.endsWith(".apk")
    }
    return false
}
