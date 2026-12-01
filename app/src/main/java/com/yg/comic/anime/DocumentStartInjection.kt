package com.yg.comic.anime

/**
 * C1 修复：管理嗅探脚本的 document-start 注册生命周期（纯 Kotlin，不碰 WebView，可 JVM 测）。
 *
 * 背景：[KazumiSniff.injectionJs] 把 requestId 写死成脚本字面量 `var rid = N`，而
 * `addDocumentStartJavaScript` 注册一次会作用之后所有导航。若换集不撤旧脚本，旧 rid 的脚本
 * 仍在新页面里运行、把旧 requestId 的回调送进桥 → [KazumiSniff.parse] 判 stale 丢弃。因此
 * 每次 sniff 都要「先 remove 上一个脚本句柄，再注册带当前 rid 的新脚本」。
 *
 * [install] 由调用方注入（真机里是 `WebViewCompat.addDocumentStartJavaScript`），返回
 * 撤销句柄；返回 null 代表平台不支持（如 WebViewFeature.DOCUMENT_START_SCRIPT=false），
 * 此时 [refresh] 返回 true，调用方回退到主 frame 的 evaluateJavascript 注入（保底不回归）。
 */
internal class DocumentStartInjection(
    private val install: (script: String, allowedOriginRules: Set<String>) -> (() -> Unit)?,
) {
    private var removeHandle: (() -> Unit)? = null
    private var installedRid: Long = -1L

    /**
     * 确保当前 rid 的脚本已注册为 document-start。幂等：同一 rid 重复调用不重复注册。
     * 换 rid 时先撤旧脚本再装新脚本。
     * @return true 表示注册失败、调用方需回退主 frame evaluateJavascript。
     */
    fun refresh(requestId: Long, useLegacyParser: Boolean): Boolean {
        if (installedRid == requestId && removeHandle != null) return false
        removeHandle?.invoke()
        removeHandle = null
        val script = KazumiSniff.injectionJs(requestId, useLegacyParser)
        // "*" 匹配所有 origin（含跨源 iframe），对应原版 addUserScripts 注入每个 frame。
        removeHandle = install(script, ALL_ORIGINS)
        installedRid = requestId
        return removeHandle == null
    }

    /** 释放已注册脚本（离开播放器/销毁 WebView 时调用）。 */
    fun clear() {
        removeHandle?.invoke()
        removeHandle = null
        installedRid = -1L
    }

    private companion object {
        val ALL_ORIGINS: Set<String> = setOf("*")
    }
}
