// Ported from ShaoZhige/Mineradio-paused「流光」 (AGPL-3.0, originally based on Folia by chthollyphile)
// Direct port: original upstream files are shipped verbatim under
//   app/src/main/assets/liuguang/js/{16-folia-classic-lyrics.js,17-cjk-word-segmenter.js,
//   03-lyrics-star-river.js,host-shim.js,host-boot.js}
//   app/src/main/assets/liuguang/css/lyrics.css
//   app/src/main/assets/liuguang/vendor/{three.r128.min.js,jieba-dict.txt.gz}
// Upstream: https://github.com/ShaoZhige/Mineradio-paused (Tauri branch)
// License notes: docs/THIRD_PARTY_PORTS.md; AGPL-3.0 text: docs/licenses/AGPL-3.0.txt
//
// 376 · 流光 (LIUGUANG) 直接移植版
// 本文件只做 WebView 承载 + JS Bridge 数据投递（歌词/进度/封面调色板），
// 视觉、镜头、逐词发光、星河粒子全部由原版 JS/CSS 原样执行。

package com.yg.comic.music.lyrics

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewAssetLoader
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.roundToInt

private const val LIUGUANG_BASE_URL = "https://appassets.androidplatform.net/assets/liuguang/index.html"
private const val LIUGUANG_TAG = "LiuguangStage"

/** 把 YGComic 的 LyricLine/LyricWord 映射成原版 16-folia-classic-lyrics.js 的行数据结构（秒为单位）。 */
object LiuguangBridgePayload {
    fun lyricsJson(lines: List<LyricLine>): String = buildString {
        append('[')
        lines.forEachIndexed { i, line ->
            if (i > 0) append(',')
            append("{\"t\":").append(line.beginMs / 1000.0)
                .append(",\"duration\":").append((line.endMs - line.beginMs).coerceAtLeast(0L) / 1000.0)
                .append(",\"text\":").append(quote(line.text))
            if (!line.translation.isNullOrEmpty()) {
                append(",\"translation\":").append(quote(line.translation))
            }
            if (line.words.isNotEmpty()) {
                append(",\"words\":[")
                line.words.forEachIndexed { wi, word ->
                    if (wi > 0) append(',')
                    append("{\"t\":").append(word.startMs / 1000.0)
                        .append(",\"d\":").append(word.durMs.coerceAtLeast(0L) / 1000.0)
                        .append(",\"text\":").append(quote(word.text))
                        .append('}')
                }
                append(']')
            }
            append('}')
        }
        append(']')
    }

    fun paletteJson(palette: StagePalette): String =
        "{\"primary\":\"${palette.primary.toHex()}\",\"secondary\":\"${palette.secondary.toHex()}\"," +
            "\"highlight\":\"#ffffff\",\"glowColor\":\"${palette.glow.toHex()}\"}"

    /** 生成 JSON 字符串字面量（含引号），也作为 evaluateJavascript 的安全 JS 字符串。 */
    fun quote(value: String): String = buildString {
        append('"')
        for (ch in value) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                else -> if (ch < ' ') append("\\u%04x".format(Locale.US, ch.code)) else append(ch)
            }
        }
        append('"')
    }

    private fun androidx.compose.ui.graphics.Color.toHex(): String = String.format(
        Locale.US, "#%02x%02x%02x",
        (red * 255f).roundToInt().coerceIn(0, 255),
        (green * 255f).roundToInt().coerceIn(0, 255),
        (blue * 255f).roundToInt().coerceIn(0, 255),
    )
}

private class LiuguangNativeBridge(
    private val onReady: () -> Unit,
    private val onError: (String) -> Unit,
) {
    @JavascriptInterface
    fun onReady() = onReady.invoke()

    @JavascriptInterface
    fun onError(message: String) = onError.invoke(message)
}

private class LiuguangWebViewController {
    private var webView: WebView? = null
    private var ready = false
    private val pending = ArrayList<String>()
    /** ready 前也必须保留的最新歌词/调色板/播放状态，避免被 30Hz 进度队列挤掉导致空白。 */
    private val sticky = LinkedHashMap<String, String>()

    @Synchronized
    fun createWebView(context: Context): WebView {
        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context))
            .build()
        return WebView(context).apply {
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                mediaPlaybackRequiresUserGesture = false
                useWideViewPort = true
                loadWithOverviewMode = true
                cacheMode = WebSettings.LOAD_NO_CACHE
            }
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView, request: WebResourceRequest,
                ): WebResourceResponse? = loader.shouldInterceptRequest(request.url)
            }
            addJavascriptInterface(
                LiuguangNativeBridge(
                    onReady = { markReady() },
                    onError = { Log.w(LIUGUANG_TAG, it) },
                ),
                "LiuguangNative",
            )
            webView = this
            loadUrl(LIUGUANG_BASE_URL)
        }
    }

    @Synchronized
    private fun markReady() {
        ready = true
        val queued = ArrayList(pending)
        val stickyScripts = ArrayList(sticky.values)
        pending.clear()
        webView?.post {
            for (script in stickyScripts) evalNow(script)
            for (script in queued) evalNow(script)
        }
    }

    @Synchronized
    private fun eval(script: String, stickyKey: String? = null) {
        if (stickyKey != null) sticky[stickyKey] = script
        if (!ready) {
            // 进度 30Hz 更新，ready 前无需排队；歌词/调色板/播放状态由 sticky 保证重放
            if (stickyKey == null) {
                if (pending.size > 8) pending.removeAt(0)
                pending.add(script)
            }
            return
        }
        webView?.post { evalNow(script) }
    }

    private fun evalNow(script: String) {
        webView?.evaluateJavascript(script, null)
    }

    fun setLyrics(json: String) =
        eval("LiuguangBridge.setLyrics(${LiuguangBridgePayload.quote(json)})", "lyrics")

    fun setPosition(positionMs: Long) = eval("LiuguangBridge.setPosition(${positionMs / 1000.0})")
    fun setPlaying(playing: Boolean) = eval("LiuguangBridge.setPlaying($playing)", "playing")
    fun setPalette(json: String) =
        eval("LiuguangBridge.setPalette(${LiuguangBridgePayload.quote(json)})", "palette")

    fun dispose() {
        webView?.stopLoading()
        webView?.destroy()
        webView = null
        ready = false
        pending.clear()
        sticky.clear()
    }
}

/**
 * 流光 (LIUGUANG)：直接加载 Mineradio-paused 原版「流光」渲染页 + 星河粒子 WebGL 场景。
 * 数据接现有 lines / curIndex / posProvider（含 373 校时偏移）；切歌立即清空、不串上一首。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun LiuguangPortStage(
    lines: List<LyricLine>,
    curIndex: Int,
    posProvider: () -> Long,
    onSeek: (Int) -> Unit,
    cover: StageCoverArt,
    isWide: Boolean,
    modifier: Modifier = Modifier,
    playing: Boolean = true,
    durationMs: Long = 0L,
    trackTitle: String = "",
    trackArtist: String = "",
) {
    val idx = curIndex.coerceIn(0, (lines.size - 1).coerceAtLeast(0))
    val controller = remember { LiuguangWebViewController() }
    val trackKey = remember(lines, durationMs, trackTitle) {
        "${durationMs}|${trackTitle}|${lines.size}|${lines.firstOrNull()?.text.orEmpty()}"
    }
    val lyricsJson = remember(lines) { LiuguangBridgePayload.lyricsJson(lines) }
    val paletteJson = remember(cover.palette) { LiuguangBridgePayload.paletteJson(cover.palette) }

    LaunchedEffect(controller) {
        while (true) {
            controller.setPosition(posProvider())
            delay(33L)
        }
    }
    LaunchedEffect(controller, playing) { controller.setPlaying(playing) }
    LaunchedEffect(controller, trackKey, lyricsJson) { controller.setLyrics(lyricsJson) }
    LaunchedEffect(controller, paletteJson) { controller.setPalette(paletteJson) }

    Box(
        modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { onSeek(idx) } }
    ) {
        AndroidView(
            factory = { context -> controller.createWebView(context) },
            modifier = Modifier.fillMaxSize(),
            onRelease = { controller.dispose() },
        )
    }
}
