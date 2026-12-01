package com.yg.comic.tts

import android.util.Base64
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.util.concurrent.TimeUnit

// Cancel the underlying HTTP call, including a blocking SSE body read, when the caller stops.
private suspend fun <T> Call.readResponse(read: suspend (Response) -> T): T = coroutineScope {
    val cancellation = launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            this@readResponse.cancel()
        }
    }
    try {
        execute().use { read(it) }
    } finally {
        cancellation.cancel()
    }
}

/**
 * 网络 TTS 通用接口：任何引擎（小米 / 其他云厂商 / 将来的本地服务）实现它即可接入朗读。
 * 朗读代码只依赖这个接口，不认识具体厂商，换引擎不用改 ViewModel。
 */
interface NetworkTtsProvider {
    val id: String
    val displayName: String
    val capabilities: TtsCapabilities

    /**
     * 把一段文本合成为音频。失败直接抛异常，由调用方统一回退系统 TTS。
     * @param voiceId 音色 id，取自 capabilities.voices
     * @param rate 语速，>1 更快、<1 更慢
     * @param styleId 朗读风格/情绪 id，取自 capabilities.styles
     * @param format 音频格式，取自 capabilities.formats
     */
    suspend fun synthesize(
        text: String,
        apiKey: String,
        voiceId: String,
        rate: Float,
        styleId: String = "",
        format: String = "wav",
    ): TtsAudio
}

/**
 * OpenAI /v1/chat/completions 兼容协议的通用实现：负责组请求、带认证头、解析返回的 base64 音频。
 * 小米 MiMo-V2.5-TTS 只是这套协议的一个配置实例；以后换别家或接本地，在
 * [NetworkTtsRegistry] 里加一条配置即可，不用改朗读代码。
 */
class OpenAiCompatTtsProvider(
    override val id: String,
    override val displayName: String,
    private val endpoint: String,
    private val model: String,
    override val capabilities: TtsCapabilities,
    /** 认证头名字。小米是 api-key，标准 OpenAI 兼容服务是 Authorization。 */
    private val authHeader: String = "Authorization",
    /** 认证值前缀。小米直接传 key（空前缀），标准服务是 "Bearer "。 */
    private val authPrefix: String = "Bearer ",
) : NetworkTtsProvider {

    private val client = OkHttpClient.Builder()
        .addInterceptor(com.yg.comic.diagnostics.AppDiagnostics.network(com.yg.comic.diagnostics.DiagModule.TTS))
        .callTimeout(30, TimeUnit.SECONDS)
        .connectTimeout(10, TimeUnit.SECONDS)
        .build()
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun synthesize(
        text: String,
        apiKey: String,
        voiceId: String,
        rate: Float,
        styleId: String,
        format: String,
    ): TtsAudio = withContext(Dispatchers.IO) {
            require(apiKey.isNotBlank()) { "未配置网络 TTS 的 API Key" }
            // 风格指令（情绪 + 语速近似）合并放 user role，不朗读；正文放 assistant role 才会被合成。
            val styleParts = buildList {
                styleLabel(styleId)?.let { add(it) }
                if (!capabilities.supportsNativeRate) rateToStyle(rate).takeIf { it.isNotBlank() }?.let { add(it) }
            }
            val style = styleParts.joinToString(" ")
            val payload = buildJsonObject {
                put("model", model)
                putJsonArray("messages") {
                    if (style.isNotBlank()) {
                        addJsonObject {
                            put("role", "user")
                            put("content", style)
                        }
                    }
                    addJsonObject {
                        put("role", "assistant")
                        put("content", text)
                    }
                }
                putJsonObject("audio") {
                    put("format", if (format in capabilities.formats) format else capabilities.defaultFormat)
                    put("voice", voiceId)
                }
            }
            val request = Request.Builder()
                .url(endpoint)
                .header(authHeader, authPrefix + apiKey)
                .header("Content-Type", "application/json")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()
            val bodyText = client.newCall(request).readResponse { resp ->
                if (!resp.isSuccessful) throw IllegalStateException(httpErrorMessage(resp.code, resp.body?.string()))
                resp.body?.string() ?: throw IllegalStateException("网络 TTS 返回为空")
            }
            val root = runCatching { json.parseToJsonElement(bodyText) }.getOrNull()?.objOrNull()
                ?: throw IllegalStateException("网络 TTS 响应不是合法 JSON：${bodyText.take(160)}")
            // 兼容两种返回结构：小米 {completion:{choices:[...]}} 与标准 {choices:[...]}
            // 注意：服务端会把用不到的字段写成字面 null（completion/audio 可能是 JsonNull），
            // 一律用安全取值，不能用 jsonObject 强取，否则抛 "JsonNull is not a JsonObject"。
            val choices = (root["completion"].objOrNull() ?: root)["choices"] as? JsonArray
                ?: throw IllegalStateException("网络 TTS 响应缺少 choices")
            val audioData = (choices.firstOrNull() as? JsonObject)
                ?.get("message").objOrNull()
                ?.get("audio").objOrNull()
                ?.get("data").primOrNull()?.contentOrNull
                ?: throw IllegalStateException("网络 TTS 响应缺少音频数据")
            val bytes = Base64.decode(audioData, Base64.NO_WRAP)
            if (bytes.isEmpty()) throw IllegalStateException("网络 TTS 音频为空")
            TtsAudio(bytes)
        }

    /**
     * 低延迟流式合成：`stream=true` + `format=pcm16`，服务端边推理边吐 24kHz PCM16LE 单声道音频，
     * 每个 SSE 分片解出来交给 [onPcm] 立刻写进 AudioTrack 播放，不用等整段合成完。
     * 返回是否真的拿到过音频数据。
     */
    suspend fun streamPcm(
        text: String,
        apiKey: String,
        voiceId: String,
        rate: Float,
        styleId: String,
        onPcm: suspend (ByteArray) -> Unit,
    ): Boolean = withContext(Dispatchers.IO) {
        require(apiKey.isNotBlank()) { "未配置网络 TTS 的 API Key" }
        val styleParts = buildList {
            styleLabel(styleId)?.let { add(it) }
            rateToStyle(rate).takeIf { it.isNotBlank() }?.let { add(it) }
        }
        val payload = buildJsonObject {
            put("model", model)
            put("stream", true)
            putJsonArray("messages") {
                if (styleParts.isNotEmpty()) {
                    addJsonObject {
                        put("role", "user")
                        put("content", styleParts.joinToString(" "))
                    }
                }
                addJsonObject {
                    put("role", "assistant")
                    put("content", text)
                }
            }
            putJsonObject("audio") {
                put("format", "pcm16")
                put("voice", voiceId)
            }
        }
        val request = Request.Builder()
            .url(endpoint)
            .header(authHeader, authPrefix + apiKey)
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()
        var gotAudio = false
        client.newCall(request).readResponse { resp ->
            if (!resp.isSuccessful) throw IllegalStateException(httpErrorMessage(resp.code, resp.body?.string()))
            val source = resp.body?.source() ?: throw IllegalStateException("网络 TTS 返回为空")
            while (!source.exhausted()) {
                val line = source.readUtf8Line() ?: break
                if (!line.startsWith("data:")) continue
                val data = line.removePrefix("data:").trim()
                if (data == "[DONE]") break
                if (data.isEmpty()) continue
                val chunkJson = runCatching { json.parseToJsonElement(data) }.getOrNull()?.objOrNull()
                    ?: continue
                // SSE 分片里未使用的字段常是字面 null（"completion":null、"audio":null），
                // 必须安全取值；之前用 jsonObject 强取，第一片就抛 JsonNull 异常导致真机报错。
                chunkJson["error"].objOrNull()?.let { err ->
                    val msg = err["message"].primOrNull()?.content
                    throw IllegalStateException("网络 TTS ${msg ?: "流式返回错误"}")
                }
                val payload = chunkJson["completion"].objOrNull() ?: chunkJson
                val b64 = ((payload["choices"] as? JsonArray)?.firstOrNull() as? JsonObject)
                    ?.get("delta").objOrNull()
                    ?.get("audio").objOrNull()
                    ?.get("data").primOrNull()?.contentOrNull
                    ?: continue
                if (b64.isBlank()) continue
                val pcm = Base64.decode(b64, Base64.NO_WRAP)
                if (pcm.isNotEmpty()) {
                    gotAudio = true
                    onPcm(pcm)
                }
            }
        }
        gotAudio
    }

    private fun rateToStyle(rate: Float): String = when {
        rate < 0.8f -> "请用稍慢、清楚一点的语速朗读。"
        rate < 0.95f -> "请用比平常略慢的语速朗读。"
        rate > 1.6f -> "请用明显较快的语速朗读。"
        rate > 1.15f -> "请用稍快一点的语速朗读。"
        else -> ""
    }

    /** 把风格 id 转成中文风格指令；未选/未知则不加。 */
    private fun styleLabel(styleId: String): String? {
        if (styleId.isBlank()) return null
        return when (styleId) {
            "calm" -> "用平静、沉稳的语气朗读。"
            "excited" -> "用激昂、有感染力的语气朗读。"
            "gentle" -> "用温柔、舒缓的语气朗读。"
            "sad" -> "用低沉、略带悲伤的语气朗读。"
            "happy" -> "用轻快、愉悦的语气朗读。"
            else -> capabilities.styles.firstOrNull { it.id == styleId }?.label
        }
    }
}

/**
 * 安全取值：JSON 里字段可能是对象、字面 null 或不存在。
 * 直接用 `.jsonObject` 会在 JsonNull 上抛 "Element class ... JsonNull is not a JsonObject"，
 * 网络 TTS 的返回（尤其流式分片）大量使用 null 占位，所以统一走这两个扩展。
 */
private fun JsonElement?.objOrNull(): JsonObject? = this as? JsonObject

private fun JsonElement?.primOrNull(): JsonPrimitive? = this as? JsonPrimitive

/**
 * 把服务端错误翻成人话，避免界面上只显示一个 "HTTP 402" 让人以为是网络问题。
 * 401=Key 无效；402=Key 有效但账号没钱/没额度；403=没开通；404=地址错。
 */
fun httpErrorMessage(code: Int, raw: String?): String {
    val detail = runCatching {
        Json { ignoreUnknownKeys = true }
            .parseToJsonElement(raw.orEmpty())
            .objOrNull()
            ?.get("error").objOrNull()
            ?.get("message").primOrNull()?.content
    }.getOrNull() ?: raw?.take(200)
    val clean = detail?.replace('\n', ' ')?.replace('\r', ' ')?.trim().orEmpty()
    val reason = when (code) {
        401 -> "鉴权失败：Token 无效或过期"
        402 -> "账户余额不足（Key 有效，但账号没有可用额度）"
        403 -> "无权限：这个 Key 没开通该接口或模型"
        404 -> "地址不对：检查 Base URL 与接口协议"
        429 -> "请求太频繁被限流，稍后再试"
        in 500..599 -> "服务端错误（$code）"
        else -> "请求失败（$code）"
    }
    return if (clean.isBlank()) "网络 TTS $reason" else "网络 TTS $reason · $clean"
}

/**
 * OpenAI /v1/audio/speech 标准协议：POST 一段 JSON，直接返回二进制音频。
 * 这是目前最通用的网络 TTS 形态，OpenAI 官方、硅基流动、各类中转站都按这套来，
 * 所以「自定义」里只要给地址 + 模型 + 音色 id + Token 就能接。
 */
class OpenAiSpeechTtsProvider(
    override val id: String,
    override val displayName: String,
    private val endpoint: String,
    private val model: String,
    override val capabilities: TtsCapabilities,
    /** 认证头：默认 Authorization: Bearer；有的中转站要 api-key / x-api-key。 */
    private val authHeader: String = "Authorization",
    private val authPrefix: String = "Bearer ",
) : NetworkTtsProvider {

    private val client = OkHttpClient.Builder()
        .addInterceptor(com.yg.comic.diagnostics.AppDiagnostics.network(com.yg.comic.diagnostics.DiagModule.TTS))
        .callTimeout(40, TimeUnit.SECONDS)
        .connectTimeout(10, TimeUnit.SECONDS)
        .build()

    override suspend fun synthesize(
        text: String,
        apiKey: String,
        voiceId: String,
        rate: Float,
        styleId: String,
        format: String,
    ): TtsAudio = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("model", model)
            put("input", text)
            if (voiceId.isNotBlank()) put("voice", voiceId)
            put("response_format", if (format in capabilities.formats) format else capabilities.defaultFormat)
            if (capabilities.supportsNativeRate) {
                put("speed", rate.coerceIn(0.5f, 2.0f))
            } else {
                // 不支持原生语速：用 speed 字段尽力而为（多数服务会忽略而不是报错）
                put("speed", rate.coerceIn(0.6f, 1.8f))
            }
        }
        val builder = Request.Builder()
            .url(endpoint)
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
        if (apiKey.isNotBlank() && authHeader != "none") {
            builder.header(authHeader, authPrefix + apiKey)
        }
        client.newCall(builder.build()).readResponse { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException(httpErrorMessage(resp.code, runCatching { resp.body?.string() }.getOrNull()))
            }
            val bytes = resp.body?.bytes() ?: throw IllegalStateException("网络 TTS 返回为空")
            if (bytes.isEmpty()) throw IllegalStateException("网络 TTS 音频为空")
            // 有的服务出错时也返回 200 + JSON，避免把 JSON 当音频播出去
            val head = String(bytes, 0, minOf(bytes.size, 24)).trim()
            if (head.startsWith("{")) throw IllegalStateException("网络 TTS 返回异常：${head.take(160)}")
            TtsAudio(bytes)
        }
    }
}

/**
 * 网络 TTS 预设：一条配置把「地址 + 协议 + 模型 + 认证 + 音色表」打包成常用组合，
 * 用户点一下就能用；「自定义」用来接任意 OpenAI 兼容服务。
 */
data class TtsPreset(
    val id: String,
    val displayName: String,
    val protocol: String,
    val baseUrl: String,
    val model: String,
    val authMode: String = "bearer",
    val voices: List<TtsVoiceOption> = emptyList(),
    val styles: List<TtsVoiceOption> = emptyList(),
    val formats: List<String> = listOf("mp3", "wav"),
    val defaultFormat: String = "mp3",
    val defaultVoice: String = "",
    /** 是否支持 stream=true 的低延迟流式合成（目前只有 chat 协议的 MiMo TTS 支持）。 */
    val supportsStreaming: Boolean = false,
    val hint: String = "",
) {
    fun capabilities(): TtsCapabilities = TtsCapabilities(
        voices = voices,
        defaultVoiceId = defaultVoice.ifBlank { voices.firstOrNull()?.id ?: "" },
        supportsNativeRate = true,
        supportsWordHighlight = false,
        requiresApiKey = authMode != "none",
        styles = styles,
        defaultStyleId = "",
        formats = formats,
        defaultFormat = defaultFormat,
        supportsVolume = true,
    )
}

object NetworkTtsRegistry {

    /** 内置预设（常用 + 一个自定义入口）。 */
    val presets: List<TtsPreset> = listOf(
        TtsPreset(
            id = "mimo",
            displayName = "小米 MiMo",
            protocol = "chat",
            baseUrl = "https://api.xiaomimimo.com/v1/chat/completions",
            model = "mimo-v2.5-tts",
            // 官方 SDK 走 OpenAI 协议：Authorization: Bearer + base_url .../v1，这里对齐官方写法
            authMode = "bearer",
            // 官方文档「预置音色列表」原样照抄：9 个，标注语言与性别
            voices = listOf(
                TtsVoiceOption("mimo_default", "MiMo 默认 · 跟随集群"),
                TtsVoiceOption("冰糖", "冰糖 · 中文女声"),
                TtsVoiceOption("茉莉", "茉莉 · 中文女声"),
                TtsVoiceOption("苏打", "苏打 · 中文男声"),
                TtsVoiceOption("白桦", "白桦 · 中文男声"),
                TtsVoiceOption("Mia", "Mia · 英文女声"),
                TtsVoiceOption("Chloe", "Chloe · 英文女声"),
                TtsVoiceOption("Milo", "Milo · 英文男声"),
                TtsVoiceOption("Dean", "Dean · 英文男声"),
            ),
            styles = listOf(
                TtsVoiceOption("", "默认（不指定）"),
                TtsVoiceOption("calm", "平静沉稳"),
                TtsVoiceOption("excited", "激昂有力"),
                TtsVoiceOption("gentle", "温柔舒缓"),
                TtsVoiceOption("sad", "低沉悲伤"),
                TtsVoiceOption("happy", "轻快愉悦"),
            ),
            formats = listOf("wav", "mp3"),
            defaultFormat = "wav",
            defaultVoice = "mimo_default",
            supportsStreaming = true,
            hint = "TTS 限时免费但不消耗额度，账号欠费/余额为 0 仍会返回 402 Insufficient account balance；充值任意金额即可恢复。",
        ),
        TtsPreset(
            id = "openai",
            displayName = "OpenAI",
            protocol = "speech",
            baseUrl = "https://api.openai.com/v1/audio/speech",
            model = "gpt-4o-mini-tts",
            authMode = "bearer",
            voices = listOf(
                TtsVoiceOption("alloy", "alloy"),
                TtsVoiceOption("echo", "echo"),
                TtsVoiceOption("fable", "fable"),
                TtsVoiceOption("onyx", "onyx"),
                TtsVoiceOption("nova", "nova"),
                TtsVoiceOption("shimmer", "shimmer"),
            ),
            formats = listOf("mp3", "wav", "opus"),
            defaultFormat = "mp3",
            defaultVoice = "nova",
            hint = "官方 /v1/audio/speech，填 OpenAI 的 sk- 开头的 Key。",
        ),
        TtsPreset(
            id = "siliconflow",
            displayName = "硅基流动",
            protocol = "speech",
            baseUrl = "https://api.siliconflow.cn/v1/audio/speech",
            model = "FunAudioLLM/CosyVoice2-0.5B",
            authMode = "bearer",
            voices = listOf(
                TtsVoiceOption("alex", "alex"),
                TtsVoiceOption("benjamin", "benjamin"),
                TtsVoiceOption("charles", "charles"),
                TtsVoiceOption("david", "david"),
                TtsVoiceOption("anna", "anna"),
                TtsVoiceOption("bella", "bella"),
                TtsVoiceOption("claire", "claire"),
                TtsVoiceOption("diana", "diana"),
            ),
            formats = listOf("mp3", "wav", "opus"),
            defaultFormat = "mp3",
            defaultVoice = "alex",
            hint = "国内可访问，OpenAI 兼容 /v1/audio/speech，模型 CosyVoice2。",
        ),
        TtsPreset(
            id = "custom",
            displayName = "自定义",
            protocol = "speech",
            baseUrl = "",
            model = "",
            authMode = "bearer",
            voices = emptyList(),
            formats = listOf("mp3", "wav"),
            defaultFormat = "mp3",
            defaultVoice = "",
            hint = "任意 OpenAI 兼容服务（含自建/中转）：填完整地址、模型名、音色 id、Token 即可。",
        ),
    )

    fun preset(id: String): TtsPreset = presets.firstOrNull { it.id == id } ?: presets.last()
    val defaultId: String get() = presets.first().id

    /** 预设 + 用户覆盖项 → 实际请求用的 provider。地址为空时回落到预设内置地址。 */
    fun providerFor(profile: TtsProfile): NetworkTtsProvider {
        val p = preset(profile.providerId)
        val endpoint = profile.baseUrl.ifBlank { p.baseUrl }.trim() .let { fixEndpoint(it, p.protocol) }
        val model = profile.model.ifBlank { p.model }
        val protocol = profile.protocol.ifBlank { p.protocol }
        val caps = p.capabilities()
        val (header, prefix) = when (profile.authMode.ifBlank { p.authMode }) {
            "api-key" -> "api-key" to ""
            "x-api-key" -> "x-api-key" to ""
            "none" -> "none" to ""
            else -> "Authorization" to "Bearer "
        }
        val display = if (p.id == "custom") "自定义 TTS" else p.displayName
        return if (protocol == "chat") {
            OpenAiCompatTtsProvider(
                id = p.id, displayName = display, endpoint = endpoint, model = model,
                authHeader = header, authPrefix = prefix, capabilities = caps,
            )
        } else {
            OpenAiSpeechTtsProvider(
                id = p.id, displayName = display, endpoint = endpoint, model = model,
                authHeader = header, authPrefix = prefix, capabilities = caps,
            )
        }
    }

    /** 用户常把「服务根地址」贴进来（https://api.xxx.com 或 .../v1），这里按协议补全后缀。 */
    private fun fixEndpoint(raw: String, protocol: String): String {
        if (raw.isBlank()) return raw
        if (raw.contains("/chat/completions") || raw.contains("/audio/speech")) return raw
        val base = raw.trimEnd('/')
        return if (protocol == "chat") {
            if (base.endsWith("/v1")) "$base/chat/completions" else "$base/v1/chat/completions"
        } else {
            if (base.endsWith("/v1")) "$base/audio/speech" else "$base/v1/audio/speech"
        }
    }
}

/**
 * 尝试从服务端拉取音色列表。OpenAI 与小米都没有官方的 voices 列表接口（实测 404），
 * 但自建/中转站常会实现 /audio/voices 或 /voices，所以这里按常见路径逐个探测，失败返回空。
 */
suspend fun fetchRemoteVoices(
    profile: TtsProfile,
): List<TtsVoiceOption> = withContext(Dispatchers.IO) {
    val p = NetworkTtsRegistry.preset(profile.providerId)
    val endpoint = profile.baseUrl.ifBlank { p.baseUrl }
    if (endpoint.isBlank()) return@withContext emptyList()
    val root = endpoint.trimEnd('/')
        .removeSuffix("/chat/completions")
        .removeSuffix("/audio/speech")
        .trimEnd('/')
    val (header, prefix) = when (profile.authMode.ifBlank { p.authMode }) {
        "api-key" -> "api-key" to ""
        "x-api-key" -> "x-api-key" to ""
        "none" -> "none" to ""
        else -> "Authorization" to "Bearer "
    }
    if (profile.apiKey.isBlank()) return@withContext emptyList()
    val client = OkHttpClient.Builder()
        .addInterceptor(com.yg.comic.diagnostics.AppDiagnostics.network(com.yg.comic.diagnostics.DiagModule.TTS))
        .connectTimeout(6, TimeUnit.SECONDS).callTimeout(8, TimeUnit.SECONDS).build()
    val json = Json { ignoreUnknownKeys = true }
    val candidates = listOf("/audio/voices", "/voices", "/v1/audio/voices")
    for (url in candidates) {
        val req = Request.Builder().url(url).get().apply {
            if (header != "none") header(header, prefix + profile.apiKey)
        }.build()
        val body = runCatching {
            client.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
        }.getOrNull() ?: continue
        val list = parseVoiceList(body, json)
        if (list.isNotEmpty()) return@withContext list
    }
    emptyList()
}

/** 兼容几种常见返回：纯字符串数组、{data:[{id,name}]}、[{voice_id,name}]、{voices:[...]}。 */
private fun parseVoiceList(body: String, json: Json): List<TtsVoiceOption> {
    val root = runCatching { json.parseToJsonElement(body) }.getOrNull() ?: return emptyList()
    val arr = when (root) {
        is JsonArray -> root
        is JsonObject -> (root["data"] as? JsonArray)
            ?: (root["voices"] as? JsonArray)
            ?: (root["items"] as? JsonArray)
            ?: return emptyList()
        else -> return emptyList()
    }
    val out = ArrayList<TtsVoiceOption>()
    arr.forEach { el ->
        when (el) {
            is JsonPrimitive -> el.content.takeIf { it.isNotBlank() }?.let { out.add(TtsVoiceOption(it, it)) }
            is JsonObject -> {
                val id = listOf("id", "voice", "voice_id", "name")
                    .mapNotNull { key -> (el[key] as? JsonPrimitive)?.content }
                    .firstOrNull { it.isNotBlank() } ?: return@forEach
                val label = (el["display_name"] as? JsonPrimitive)?.content
                    ?: (el["name"] as? JsonPrimitive)?.content
                    ?: id
                out.add(TtsVoiceOption(id, if (label == id) id else " · 远端"))
            }
            else -> {}
        }
    }
    return out
}
