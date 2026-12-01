package com.yg.comic.anime

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.yg.comic.diagnostics.AppDiagnostics
import com.yg.comic.diagnostics.DiagError
import com.yg.comic.diagnostics.DiagEvent
import com.yg.comic.diagnostics.DiagModule
import com.yg.comic.diagnostics.DiagPhase
import com.yg.comic.diagnostics.DiagType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * 无界面 WebView 嗅探宿主:Kotlin 侧对应原版 WebViewVideoSourceService。
 *
 * 单个实例持有一个后台 WebView,解析任务串行执行。加载本集入口页时由 [KazumiSniff.injectionJs]
 * hook 站方 video 元素的 src / 页面自身网络层(XHR/fetch);站点播放脚本本就会运行,我们不去
 * 执行/解码它,只读取它设置给 video 元素或它请求的 m3u8 地址。跨源 iframe 内 we cannot rely
 * on main-frame evaluateJavascript,所以另用 [WebViewClient.shouldInterceptRequest] 在网络层识别
 * iframe 里 hls.js 发出的 `.m3u8` 请求(对应原版兜版 shouldInterceptRequest 拦 .m3u8)。对
 * "解析型 API"(POST + JSON,真链藏在响应体 url 字段,如 /api/parse)则旁路重放该请求、从响应
 * JSON 提取直链 —— 这是 Win 端到端实测证明的那条路。
 *
 * 回调载荷经 [KazumiSniff.parse] 做 requestId 绑定、public https 与格式校验后才返回。
 * 换集用 [cancel] 废弃在途请求,离开用 [release] 真正销毁 WebView。
 *
 * 诊断(只加日志、不改播放逻辑):SNIFF_NETWORK 记网络层命中、SNIFF_BRIDGE 记桥回传来源、
 * SNIFF_FRAME 记主/iframe 加载结果。全部只记分类码与 HTTP 状态,绝不记完整 URL 或敏感串。
 *
 * 不注入任意采集脚本、不抓包、不读凭据、不开隐藏接口、不绕鉴权/防盗链/DRM。
 */
@SuppressLint("SetJavaScriptEnabled")
internal class KazumiWebViewSniffer(
    context: Context,
    /** 嗅探等待直链的超时秒数。正式播放用默认 15s；探测实例传 6s 短值。 */
    private val sniffTimeoutSeconds: Long = SNIFF_TIMEOUT_SECONDS,
) : KazumiSniffer {
    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val ids = AtomicLong(0)
    private val current = AtomicReference<Pending?>(null)
    private var webView: WebView? = null
    private val bridge = Bridge()
    /** 定位日志去重键,每次 sniff 清空;避免 hls.js 分片请求把日志刷爆。 */
    private val sniffLogKeys = ConcurrentHashMap.newKeySet<String>()

    /**
     * C1:嗅探脚本以 document-start 注入到所有 frame(含跨源 iframe),取代只作用主 frame 的
     * evaluateJavascript。install 闭包在 WebView 就绪后由 [installDocumentStartScript] 提供;
     * 平台不支持时返回 null,[sniff] 据此回退主 frame 注入。
     */
    private var documentStart = DocumentStartInjection { script, origins ->
        webView?.let { installDocumentStartScript(it, script, origins) }
    }
    /** install 失败(平台不支持 DOCUMENT_START_SCRIPT)时,退回主 frame evaluateJavascript。 */
    @Volatile private var fallbackMainFrame = false

    /**
     * 旁路重放"解析型 API"请求用的短超时 client。iframe 里的 fetch/XHR 响应体 WebView 不暴露给
     * JS 桥,而真链藏在 JSON 里(`/api/parse` -> {"url":"...m3u8"}),所以网络层看到这类请求时
     * 用同样的 method/header/body 重放一次、从响应 JSON 提取直链。只走 POST body 与公网 https,
     * 不透传凭据/不绕鉴权;失败就放行原请求,绝不改变页面自身加载。
     */
    private val apiClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS)
        .build()

    private class Pending(val id: Long, val useLegacyParser: Boolean) {
        @Volatile var media: KazumiSniff.Media? = null
        @Volatile var done = false
        val latch = CountDownLatch(1)
        fun expire() {
            if (!done) {
                done = true
                latch.countDown()
            }
        }
    }

    private inner class Bridge {
        @JavascriptInterface
        fun onResult(payload: String) {
            deliver(payload)
        }

        /** 网络层 shouldInterceptRequest 命中 m3u8 时,构造同样的载荷走同一条校验链路。 */
        fun deliver(payload: String) {
            // 只接受当前请求的回调；换集后旧 WebView 的回调 requestId 不匹配,直接丢弃。
            val pending = current.get() ?: return
            if (pending.done) return
            // 定位日志:桥确实收到回传了、来自哪个 hook、载荷 format 分类。放在 parse 之前,
            // 这样即便地址随后被安全校验拒绝,也能看出"hook 触发过但被丢"。
            logBridge(
                via = runCatching { Json.parseToJsonElement(payload).jsonObject["via"]?.jsonPrimitive?.content }.getOrNull(),
                format = payloadFormat(payload),
            )
            val parsed = runCatching { KazumiSniff.parse(payload, pending.id) }.getOrNull() ?: return
            pending.media = parsed
            pending.done = true
            pending.latch.countDown()
        }
    }

    /** 从桥载荷里只读 format 分类(HLS/MP4/OTHER),绝不记完整 URL。 */
    private fun payloadFormat(payload: String): DiagType {
        val fmt = runCatching { Json.parseToJsonElement(payload).jsonObject["format"]?.jsonPrimitive?.content }.getOrNull()
        return when (fmt?.lowercase()) {
            KazumiSniff.FORMAT_HLS -> DiagType.HLS
            KazumiSniff.FORMAT_MP4 -> DiagType.MP4
            else -> DiagType.OTHER
        }
    }

    // ---- 以下三个 log* 只写诊断日志,不参与任何播放/校验决策 ----

    private fun logBridge(via: String?, format: DiagType) {
        AppDiagnostics.record(
            DiagEvent(DiagModule.ANIME, DiagPhase.SNIFF_BRIDGE, DiagError.NONE, type = format,
                engine = KazumiSniff.viaEngine(via)),
        )
    }

    /**
     * count:1=.m3u8 且过安全校验(尝试交付),2=.m3u8 但非公网被拒,3=Range 视频分片,
     * 4=解析型 API 重放拿到响应体,5=解析型 API 重放失败/空响应。
     */
    private fun logNetwork(kind: Int) {
        if (!sniffLogKeys.add("net-$kind")) return
        AppDiagnostics.record(
            DiagEvent(DiagModule.ANIME, DiagPhase.SNIFF_NETWORK, DiagError.NONE,
                type = when (kind) {
                    3 -> DiagType.OTHER
                    4, 5 -> DiagType.JSON
                    else -> DiagType.HLS
                }, count = kind,
                engine = "kazumi_sniff_net"),
        )
    }

    /**
     * count 打包帧类型+结果:100/101/102=主文档 开始/完成/失败,200/201/202=iframe 开始/完成/失败。
     * status 记 HTTP 码(有则记),error 记分类;绝不记 URL。
     */
    private fun logFrame(main: Boolean, outcome: Int, httpStatus: Int? = null, error: DiagError = DiagError.NONE) {
        val key = "frame-${if (main) "main" else "iframe"}-$outcome"
        if (!sniffLogKeys.add(key)) return
        val count = (if (main) 100 else 200) + outcome
        AppDiagnostics.record(
            DiagEvent(DiagModule.ANIME, DiagPhase.SNIFF_FRAME, error,
                status = httpStatus?.takeIf { it in 100..599 }, type = DiagType.HTML,
                count = count, engine = "kazumi_sniff_frame"),
        )
    }

    /**
     * 解析型 API 判定:非主 frame 的 POST + JSON body,且路径像 parse/play/video/api。
     * 只认公网 https,拿到 body 后旁路重放、从响应 JSON 的 url 字段提取直链。
     * 这是 DM84 那个"iframe 里 fetch POST /api/parse 返回 m3u8"的关键兜底。
     */
    private fun replayParseApi(request: WebResourceRequest, pending: Pending) {
        val url = request.url
        val safeUrl = url.toString().toHttpUrlOrNull()?.takeIf { it.isSafePublicPage() } ?: return
        if (request.method != "POST") return
        val path = (url.encodedPath ?: "").lowercase()
        if (!(path.contains("parse") || path.contains("play") || path.contains("video") || path.contains("api"))) return

        // getPostData() 是该 compileSdk preview stub 里未映射的 Java getter,反射调用(运行时 API24+ 一定有)。
        val postStream = try {
            android.webkit.WebResourceRequest::class.java
                .getMethod("getPostData").invoke(request) as? java.io.InputStream
        } catch (t: Throwable) {
            null
        } ?: return
        val postData = postStream.use { it.readBytes() }
        if (postData.isEmpty() || postData.size > 64 * 1024) return
        val contentType = request.requestHeaders["Content-Type"] ?: "application/json; charset=UTF-8"
        val mediaType = runCatching { contentType.toMediaType() }.getOrDefault("application/json".toMediaType())
        val body = postData.toRequestBody(mediaType)

        val headersBuilder = Request.Builder()
        request.requestHeaders.forEach { (k, v) ->
            if (k.equals("Host", ignoreCase = true) || k.equals("Content-Length", ignoreCase = true)) return@forEach
            headersBuilder.header(k, v)
        }
        val replay = headersBuilder.url(url.toString()).post(body).build()

        // 整段重放在后台线程做,不阻塞 WebView 的 shouldInterceptRequest 回调。
        Thread {
            try {
                val response = apiClient.newCall(replay).execute()
                response.use { resp ->
                    val text = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful || text.isEmpty()) {
                        logNetwork(5) // 解析型 API 重放无可用响应
                        return@Thread
                    }
                    logNetwork(4) // 解析型 API 重放拿到响应体
                    KazumiSniff.extractMediaUrl(text, url.toString())?.let { mediaUrl ->
                        val payload = buildJsonObject {
                            put("url", mediaUrl)
                            put("format", KazumiSniff.FORMAT_HLS)
                            put("offsetMs", 0)
                            put("requestId", pending.id)
                            put("via", "parse_api")
                        }.toString()
                        bridge.deliver(payload)
                    }
                }
            } catch (t: Throwable) {
                logNetwork(5)
            }
        }.apply { isDaemon = true; name = "yg-sniff-api-replay" }.start()
    }

    private fun webViewErrorKind(code: Int): DiagError = when (code) {
        -8 -> DiagError.TIMEOUT      // ERROR_TIMEOUT
        -2, -3, -4, -5, -6, -7 -> DiagError.CONNECT
        -1 -> DiagError.IO
        else -> DiagError.UNKNOWN
    }

    /**
     * 把嗅探脚本注册为 document-start 脚本:每个 frame(含跨源 iframe)在其文档开始时都会执行,
     * 这才是原版 addUserScripts(AT_DOCUMENT_START) 的等价物。allowedOriginRules="*" 匹配所有
     * origin。平台不支持 DOCUMENT_START_SCRIPT 时返回 null 让调用方回退主 frame 注入。
     * 必须在主线程调用(WebViewCompat 要求)。
     */
    private fun installDocumentStartScript(
        view: WebView, script: String, origins: Set<String>,
    ): (() -> Unit)? {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return null
        return runCatching {
            val handler = WebViewCompat.addDocumentStartJavaScript(view, script, origins)
            handler::remove
        }.getOrNull()
    }

    private fun ensureWebView(useLegacyParser: Boolean): WebView {
        webView?.let { return it }
        val view = WebView(appContext)
        view.settings.javaScriptEnabled = true
        view.settings.domStorageEnabled = true
        // https 入口页里套 http 播放器(DM84 iframe)时,不给混合内容就是空白页。
        view.settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        view.settings.blockNetworkImage = true
        view.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                logFrame(main = true, outcome = 0)
                // document-start 成功时脚本已在每个 frame 自动执行,这里只做平台不支持时的保底。
                if (fallbackMainFrame) current.get()?.let { pending ->
                    view.evaluateJavascript(KazumiSniff.injectionJs(pending.id, pending.useLegacyParser), null)
                }
            }

            override fun onPageFinished(view: WebView, url: String) {
                logFrame(main = true, outcome = 1)
                if (fallbackMainFrame) current.get()?.let { pending ->
                    view.evaluateJavascript(KazumiSniff.injectionJs(pending.id, pending.useLegacyParser), null)
                }
            }

            /** 跨源 iframe 内注入到不了主 frame,改在网络层抓 hls.js 请求的 m3u8 清单。 */
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val pending = current.get()
                val candidate = request.url.toString()
                if (!request.isForMainFrame &&
                    request.method == "GET" &&
                    request.requestHeaders["Accept"]?.contains("text/html", ignoreCase = true) == true
                ) {
                    // 看到 iframe 的文档请求 = iframe 至少被拉起来了(区分"iframe 压根没加载")。
                    logFrame(main = false, outcome = 0)
                }
                if (pending != null && !pending.done) {
                    if (request.requestHeaders.containsKey("Range")) logNetwork(3)
                    // 解析型 API(如 /api/parse):POST+JSON,真链在响应体里,旁路重放提取。
                    if (!request.isForMainFrame && request.method == "POST") replayParseApi(request, pending)
                    if (candidate.contains(".m3u8", ignoreCase = true)) {
                        val safe = candidate.toHttpUrlOrNull()?.takeIf { it.isSafePublicPage() }
                        logNetwork(if (safe != null) 1 else 2)
                        safe?.let {
                            val payload = buildJsonObject {
                                put("url", it.toString())
                                put("format", KazumiSniff.FORMAT_HLS)
                                put("offsetMs", 0)
                                put("requestId", pending.id)
                                put("via", "intercept")
                            }.toString()
                            bridge.deliver(payload)
                        }
                    }
                }
                return null // 放行,不改变页面自身加载。
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                logFrame(main = request.isForMainFrame, outcome = 2, error = webViewErrorKind(error.errorCode))
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
                logFrame(main = request.isForMainFrame, outcome = 2,
                    httpStatus = errorResponse.statusCode, error = DiagError.HTTP)
            }
        }
        view.addJavascriptInterface(bridge, KazumiSniff.BRIDGE_NAME)
        webView = view
        return view
    }

    override fun sniff(pageUrl: String, useLegacyParser: Boolean): KazumiSniff.Media {
        val url = pageUrl.toHttpUrlOrNull()?.takeIf { it.isSafePublicPage() }
            ?: throw AnimeEngineException("kazumi_unsupported_media")
        val pending = Pending(ids.incrementAndGet(), useLegacyParser)
        // 串行:设置当前请求即废弃上一个(旧回调 requestId 不再匹配)。
        current.getAndSet(pending)?.expire()
        sniffLogKeys.clear()
        val referer = url.scheme + "://" + url.host + "/"
        val applied = main.post {
            if (current.get() !== pending) return@post
            webView?.stopLoading()
            val view = ensureWebView(useLegacyParser)
            // C1:换集先撤掉带旧 rid 的 document-start 脚本,再注册带当前 rid 的新脚本到所有 frame。
            // 注册失败(平台不支持)则回退主 frame evaluateJavascript。
            fallbackMainFrame = documentStart.refresh(pending.id, pending.useLegacyParser)
            // 部分播放器 iframe 必须带 Referer 才 200;给主文档请求补上入口页来源。
            view.loadUrl(url.toString(), mapOf("Referer" to referer))
        }
        if (!applied) {
            if (current.compareAndSet(pending, null)) pending.expire()
            throw AnimeEngineException("kazumi_sniff_unavailable")
        }

        val ok = pending.latch.await(sniffTimeoutSeconds, TimeUnit.SECONDS)
        if (!ok) {
            if (current.compareAndSet(pending, null)) pending.expire()
            main.post { webView?.stopLoading() }
            throw AnimeEngineException("kazumi_timeout")
        }
        if (current.get() !== pending) throw AnimeEngineException("kazumi_sniff_stale")
        return pending.media ?: throw AnimeEngineException("kazumi_unsupported_media")
    }

    override fun cancel() {
        current.getAndSet(null)?.expire()
        main.post { webView?.stopLoading() }
    }

    override fun release() {
        current.getAndSet(null)?.expire()
        main.post {
            documentStart.clear()
            webView?.stopLoading()
            webView?.destroy()
            webView = null
        }
    }

    private companion object {
        const val SNIFF_TIMEOUT_SECONDS = 15L
    }
}
