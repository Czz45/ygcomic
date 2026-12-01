package com.yg.comic.anime

/**
 * AniCh 第一阶段：Kotlin 侧仅保留常量（非核心逻辑）。
 * 核心逻辑（protobuf/VOD 解码、域名合并、噪音过滤）按用户要求全在 Rust anime-engine/anich.rs，
 * 一套核心手机编 so、PC 复用；Kotlin 只做网络接线与 UI 分流。
 *
 * 参考：C:\Users\Administrator\.dsh\im\anich_probe\ANICH_TECH_ASSESSMENT.md
 */
internal object AniChProtocol {
    /** 官方客户端实测 UA（config.dart init() 拼 `${packageName} $platform ${version}`）。 */
    const val USER_AGENT = "xs Windows 1.0.0"

    /**
     * 内置活域名（与 Rust anich.rs::BUILTIN_ENDPOINTS 一致），作为 Kotlin 首次网络请求前的 endpoints 初值。
     * 动态 api.json 合并由 Rust anich_resolve_apis op 完成，内置优先规则只在 Rust 一处定义。
     */
    val BUILTIN_ENDPOINTS = listOf(
        "https://anich.sends.eu.org",
        "https://eo.api.anich.sends.eu.org.cdn.cloudflare.net",
    )
}
