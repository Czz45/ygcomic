package com.yg.comic.diagnostics

import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.text.SimpleDateFormat
import java.time.Instant
import java.util.Date
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlinx.serialization.SerializationException

internal enum class DiagModule { APP, SOURCE, READER, ANIME, TTS }
internal enum class DiagPhase {
    START, CRASH, IMPORT, SEARCH, LOAD, NETWORK,
    // 番剧首页线路切换：主线路失败后自动改走备用线路，count = 切到第几条线路（从 2 起）。
    CATALOG_ROUTE,
    // 番剧首页接口切换：本季/热门改走 /calendar 后记录，count = 接口编号（1=calendar）。
    CATALOG_ENDPOINT,
    // 309 首页/搜索兜底：AniCh 全部域名都不可用时自动切备用源。count=1 首页走 Kazumi，2 搜索走 bgm。
    CATALOG_FALLBACK,
    SELECT_SOURCE, CHAPTER_REQUEST, CHAPTER_RESPONSE, CHAPTERS_READY, CHAPTERS_FAILED, SWITCH_ROAD_CHOICES,
    SELECT_EPISODE, RESOLVE_REQUEST, MEDIA_RESPONSE, RESOLVE_READY, RESOLVE_FAILED,
    WEB_PAGE_OFFERED, PLAYER_TARGET, PLAN_FAILED, PLAYER_PREPARE, FIRST_FRAME, PLAYER_FAILED,
    // 嗅探空窗定位(只加日志):网络层命中/JS桥回传/iframe 帧加载,真机一次导出即可分清机制没触发还是 iframe 没拉起。
    SNIFF_NETWORK, SNIFF_BRIDGE, SNIFF_FRAME,
    // 自动探测所有源都失败后短路正式重嗅:count = 候选源数,日志一眼看出"探测全失败→短路"。
    PROBE_EXHAUSTED,
    // b/301 媒体层闸口模式:count=1 放开(跟随原版,任意http(s) host/DNS/重定向),count=0 收紧(旧安全闸)。
    // 每次媒体请求(含每个重定向跳)记一次,一眼看出本次拉流走的是放开还是收紧。
    MEDIA_GATE,
}
internal enum class DiagError { NONE, UNKNOWN, DNS, CONNECT, TIMEOUT, TLS, HTTP, PARSE, EMPTY, IO, STATE, CRASH, CANCELLED }
internal enum class DiagType { UNKNOWN, HTML, JSON, MP4, HLS, AUDIO, IMAGE, BINARY, OTHER }

internal fun diagError(error: Throwable): DiagError {
    val causes = generateSequence(error) { it.cause }.take(12).toList()
    return when {
        causes.any { it is CancellationException } -> DiagError.CANCELLED
        causes.any { it is UnknownHostException } -> DiagError.DNS
        causes.any { it is SSLException } -> DiagError.TLS
        causes.any { it is SocketTimeoutException } -> DiagError.TIMEOUT
        causes.any { it is ConnectException || it is NoRouteToHostException || it is SocketException } -> DiagError.CONNECT
        causes.any { it is SerializationException } -> DiagError.PARSE
        causes.any { it is IOException } -> DiagError.IO
        causes.any { it is IllegalStateException || it is IllegalArgumentException } -> DiagError.STATE
        else -> DiagError.UNKNOWN
    }
}

internal val animeEngineCodes = setOf(
    "kazumi_unsupported_media", "kazumi_media_no_standard_tags", "kazumi_media_candidates_filtered",
    "episode_number_unknown", "episode_season_mismatch", "episode_match_ambiguous",
    "kazumi_rule_disabled_or_missing", "kazumi_unsupported_player",
    "kazumi_unsupported_chapters", "kazumi_access_restricted", "kazumi_invalid_registry",
    "kazumi_page_too_large", "kazumi_search_response", "kazumi_dns_failed", "kazumi_vpn_dns_failed",
    "kazumi_nonpublic_address", "kazumi_tls_failed", "kazumi_connect_failed", "kazumi_timeout",
    "kazumi_redirect", "kazumi_invalid_url", "kazumi_unsupported_search_api", "no_matching_episode",
    "invalid_episode_key", "native_unavailable", "missing_saved_show", "kazumi_no_episodes",
    "kazumi_chapter_response", "kazumi_invalid_html", "kazumi_invalid_xpath", "kazumi_cross_origin_page",
    // 嗅探定位日志用的 engine 码(只做分类,不参与播放决策)。
    "kazumi_sniff_net", "kazumi_sniff_bridge", "kazumi_sniff_frame",
    "kazumi_sniff_via_xhr", "kazumi_sniff_via_fetch", "kazumi_sniff_via_response",
    "kazumi_sniff_via_video", "kazumi_sniff_via_iframe", "kazumi_sniff_via_intercept",
    "kazumi_sniff_via_parse_api", "kazumi_sniff_via_unknown",
)
internal val diagnosticHttpCode = Regex("kazumi_http_([1-5][0-9]{2})")
private val versionPattern = Regex("[0-9]{1,4}(?:\\.[0-9]{1,4}){1,3}")
private val attemptPattern = Regex("[0-9a-f]{8}-[0-9a-f]{3}")
private val sessionFilePattern = Regex("diag_[0-9]{8}_[0-9]{6}_[0-9]{3}_[0-9]{1,4}(?:\\.[0-9]{1,4}){1,3}\\.txt")

internal data class DiagEvent(
    val module: DiagModule, val phase: DiagPhase, val error: DiagError = DiagError.NONE,
    val status: Int? = null, val type: DiagType = DiagType.UNKNOWN,
    val elapsedMs: Long? = null, val count: Int? = null, val attempt: String? = null,
    val engine: String? = null, val player: Int? = null,
) {
    fun line(timeMs: Long, version: String): String = listOf(
        Instant.ofEpochMilli(timeMs.coerceIn(0L, 253402300799999L)).toString(),
        version.takeIf(versionPattern::matches) ?: "-",
        module.name, phase.name, error.name,
        status?.takeIf { it in 100..599 }?.toString() ?: "-", type.name,
        elapsedMs?.coerceIn(0L, 86_400_000L)?.toString() ?: "-",
        count?.coerceIn(0, 9999)?.toString() ?: "-", attempt?.takeIf(attemptPattern::matches) ?: "-",
        engine?.takeIf { it in animeEngineCodes || diagnosticHttpCode.matches(it) } ?: "-",
        player?.takeIf { it in 1000..4999 || it in 6000..6999 }?.toString() ?: "-",
    ).joinToString(" ")

    companion object {
        fun http(module: DiagModule, status: Int, mime: String?, elapsedMs: Long) = DiagEvent(
            module, DiagPhase.NETWORK, if (status in 200..299) DiagError.NONE else DiagError.HTTP,
            status, diagType(mime), elapsedMs,
        )
    }
}

/** 固定中文标注表——只做展示翻译，不含任何运行时文本，不参与落盘或脱敏校验。 */
internal object DiagZh {
    private val phase = mapOf(
        "START" to "启动", "CRASH" to "崩溃", "IMPORT" to "导入", "SEARCH" to "搜索", "LOAD" to "加载",
        "NETWORK" to "网络请求", "CATALOG_ROUTE" to "首页线路切换", "CATALOG_ENDPOINT" to "首页接口切换", "CATALOG_FALLBACK" to "自动切备用源", "SELECT_SOURCE" to "选来源", "CHAPTER_REQUEST" to "请求选集",
        "CHAPTER_RESPONSE" to "选集响应", "CHAPTERS_READY" to "选集就绪", "CHAPTERS_FAILED" to "选集失败",
        "SWITCH_ROAD_CHOICES" to "切换线路", "SELECT_EPISODE" to "选中剧集", "RESOLVE_REQUEST" to "请求解析地址",
        "MEDIA_RESPONSE" to "抓到播放页", "RESOLVE_READY" to "解析成功", "RESOLVE_FAILED" to "解析失败",
        "WEB_PAGE_OFFERED" to "提供网页", "PLAYER_TARGET" to "播放目标", "PLAN_FAILED" to "播放计划失败",
        "PLAYER_PREPARE" to "播放器准备", "FIRST_FRAME" to "首帧出画", "PLAYER_FAILED" to "播放失败",
        "SNIFF_NETWORK" to "嗅探-网络命中", "SNIFF_BRIDGE" to "嗅探-JS回传", "SNIFF_FRAME" to "嗅探-页面帧",
        "PROBE_EXHAUSTED" to "探测全失败",
        "MEDIA_GATE" to "媒体闸口(1=放开/0=收紧)",
    )
    private val error = mapOf(
        "NONE" to "正常", "UNKNOWN" to "未知错误", "DNS" to "域名解析失败", "CONNECT" to "连接失败",
        "TIMEOUT" to "超时", "TLS" to "证书错误", "HTTP" to "站点HTTP错误", "PARSE" to "内容解析失败",
        "EMPTY" to "结果为空", "IO" to "读写错误", "STATE" to "状态异常", "CRASH" to "崩溃", "CANCELLED" to "已取消",
    )
    private val type = mapOf(
        "UNKNOWN" to "未知类型", "HTML" to "网页", "JSON" to "接口数据", "MP4" to "MP4视频",
        "HLS" to "HLS视频", "AUDIO" to "音频", "IMAGE" to "图片", "BINARY" to "二进制", "OTHER" to "其他类型",
    )
    private val engine = mapOf(
        "kazumi_timeout" to "嗅探超时", "kazumi_media_no_standard_tags" to "播放页无固定视频标签，转嗅探",
        "kazumi_media_candidates_filtered" to "视频地址被安全过滤", "kazumi_search_response" to "搜索结果与规则不符",
        "kazumi_dns_failed" to "域名解析失败", "kazumi_vpn_dns_failed" to "代理下域名解析失败",
        "kazumi_nonpublic_address" to "非公网地址被拦截", "kazumi_tls_failed" to "证书错误",
        "kazumi_connect_failed" to "连接失败", "kazumi_access_restricted" to "站点反爬拦截",
        "kazumi_cross_origin_page" to "跨域跳转被拦截", "kazumi_redirect" to "重定向被拦截",
        "kazumi_invalid_url" to "网址无效", "kazumi_unsupported_search_api" to "搜索接口不支持",
        "kazumi_unsupported_player" to "播放器不支持", "kazumi_unsupported_media" to "媒体类型不支持",
        "kazumi_unsupported_chapters" to "选集规则不支持", "kazumi_invalid_registry" to "规则库无效",
        "kazumi_page_too_large" to "页面过大", "kazumi_invalid_html" to "页面结构异常",
        "kazumi_invalid_xpath" to "规则XPath无效", "kazumi_rule_disabled_or_missing" to "规则缺失或未启用",
        "kazumi_no_episodes" to "没有选集", "kazumi_chapter_response" to "选集响应异常",
        "no_matching_episode" to "匹配不到剧集", "episode_number_unknown" to "集数未知",
        "episode_season_mismatch" to "季度不匹配", "episode_match_ambiguous" to "剧集匹配有歧义",
        "invalid_episode_key" to "剧集标识无效", "native_unavailable" to "原生解析不可用",
        "missing_saved_show" to "缺少已保存作品",
        "kazumi_sniff_net" to "嗅探网络层", "kazumi_sniff_bridge" to "嗅探回传桥", "kazumi_sniff_frame" to "嗅探页面帧",
        "kazumi_sniff_via_xhr" to "来自XHR请求", "kazumi_sniff_via_fetch" to "来自fetch请求",
        "kazumi_sniff_via_response" to "来自响应体", "kazumi_sniff_via_video" to "来自video标签",
        "kazumi_sniff_via_iframe" to "来自iframe", "kazumi_sniff_via_intercept" to "来自网络拦截",
        "kazumi_sniff_via_parse_api" to "来自解析接口", "kazumi_sniff_via_unknown" to "来源未知",
    )

    /** 给一行 12 字段机器日志追加固定中文标注，英文枚举原样保留。 */
    fun annotate(raw: String): String {
        val p = raw.split(' ')
        if (p.size != 12) return raw
        fun zh(map: Map<String, String>, code: String) = map[code]?.let { "($it)" }.orEmpty()
        val engineZh = diagnosticHttpCode.matchEntire(p[10])?.let { "(HTTP ${it.groupValues[1]})" }
            ?: zh(engine, p[10])
        return buildString {
            append(p[0]).append(' ').append(p[1]).append(' ').append(p[2]).append(' ')
            append(p[3]).append(zh(phase, p[3])).append(' ')
            append(p[4]).append(zh(error, p[4])).append(' ')
            append(p[5]).append(' ').append(p[6]).append(zh(type, p[6])).append(' ')
            append(p[7]).append(' ').append(p[8]).append(' ').append(p[9]).append(' ')
            append(p[10]).append(engineZh).append(' ').append(p[11])
        }
    }
}

private fun diagType(mime: String?): DiagType = when (mime?.substringBefore(';')?.trim()?.lowercase(java.util.Locale.ROOT)) {
    null, "" -> DiagType.UNKNOWN
    "text/html", "application/xhtml+xml" -> DiagType.HTML
    "application/json" -> DiagType.JSON
    "video/mp4" -> DiagType.MP4
    "application/vnd.apple.mpegurl", "application/x-mpegurl", "audio/mpegurl", "audio/x-mpegurl" -> DiagType.HLS
    "audio/mpeg", "audio/wav", "audio/ogg", "audio/x-wav", "audio/pcm" -> DiagType.AUDIO
    "image/jpeg", "image/png", "image/webp", "image/gif", "image/avif" -> DiagType.IMAGE
    "application/octet-stream" -> DiagType.BINARY
    else -> DiagType.OTHER
}

internal fun elapsedDiag(startNanos: Long) = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos).coerceAtLeast(0)

/** 一次 App 进程 = 一个会话文件；进程内所有行只进自己的文件，查看/导出实时读选中的文件。 */
internal data class DiagSession(
    val sessionId: String, val fileName: String, val label: String,
    val version: String, val hasAnime: Boolean, val hasSniff: Boolean,
)

internal class DiagnosticJournal(
    private val dir: File,
    private val version: String,
    private val sessionId: String = defaultSessionId(),
    private val limit: Int = 32_768,
    private val keep: Int = 30,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    private val fileName = "diag_${sessionId}_${version}.txt"
    private val current = dir.resolve(fileName)

    @Synchronized fun append(event: DiagEvent) {
        val row = event.line(nowMs(), version) + "\n"
        require(row.length <= limit)
        dir.mkdirs()
        if (current.length() + row.length > limit) return
        current.appendText(row, Charsets.US_ASCII)
    }

    fun crash(error: Throwable) {
        val kind = diagError(error).takeUnless { it == DiagError.UNKNOWN } ?: DiagError.CRASH
        val row = DiagEvent(DiagModule.APP, DiagPhase.CRASH, kind).line(nowMs(), version) + "\n"
        dir.mkdirs()
        // 崩溃线程不等日志 worker 的锁；进程将退出，单行 append 一般完整落盘。
        current.appendText(row, Charsets.US_ASCII)
    }

    init { prune() }

    /** 保留最近 keep 个会话文件，多余的删最旧；绝不删当前会话。 */
    private fun prune() {
        val all = dir.listFiles { f -> f.isFile && sessionFilePattern.matches(f.name) }
            ?.sortedBy { it.name } ?: return
        // 当前会话文件可能还没写第一行，但仍占一个名额，要算进总数才能正确淘汰最旧的。
        val total = all.size + if (all.any { it.name == fileName }) 0 else 1
        if (total <= keep) return
        all.filter { it.name != fileName }.take(total - keep).forEach { runCatching { it.delete() } }
    }

    /** 列出所有会话文件，最新在前；标注是否含 ANIME/SNIFF 行。 */
    @Synchronized fun sessions(): List<DiagSession> = dir.listFiles { f -> f.isFile && sessionFilePattern.matches(f.name) }
        .orEmpty().sortedByDescending { it.name }.map { file ->
            val raw = runCatching { file.readText(Charsets.US_ASCII) }.getOrDefault("")
            val parts = file.name.removePrefix("diag_").removeSuffix(".txt").split('_')
            // sessionId = 日期_时间_毫秒(前三段)，version = 最后一段；中间无论几段版本数字都归到 sid 之外。
            val sid = parts.take(3).joinToString("_")
            val ver = parts.drop(3).joinToString("_")
            DiagSession(
                sessionId = sid,
                fileName = file.name,
                label = labelOf(sid),
                version = ver,
                hasAnime = raw.lineSequence().any { it.contains(" ANIME ") },
                hasSniff = raw.lineSequence().any { it.contains("SNIFF_") },
            )
        }

    /** 实时读取指定会话文件（带中文标注），不缓存快照。非法文件名一律拒绝。 */
    @Synchronized fun read(requestedFile: String): String {
        if (!sessionFilePattern.matches(requestedFile)) return ""
        val file = dir.resolve(requestedFile)
        // crash 行不受 append 的 limit 约束,允许文件比 limit 略大;坏行会被 validRow 过滤掉。
        if (!file.isFile || file.length() !in 1..(limit.toLong() + 1024)) return ""
        return runCatching {
            file.readLines(Charsets.US_ASCII).asSequence().filter(::validRow)
                .map(DiagZh::annotate).joinToString("\n")
        }.getOrDefault("")
    }

    /** 兼容旧调用：读当前会话（带中文标注）。 */
    fun snapshot(): String = read(fileName)

    private fun validRow(row: String): Boolean {
        if (row.length !in 24..256) return false
        val p = row.split(' ')
        if (p.size != 12) return false
        val at = runCatching { Instant.parse(p[0]).toEpochMilli() }.getOrNull() ?: return false
        val module = DiagModule.entries.firstOrNull { it.name == p[2] } ?: return false
        val phase = DiagPhase.entries.firstOrNull { it.name == p[3] } ?: return false
        val error = DiagError.entries.firstOrNull { it.name == p[4] } ?: return false
        val type = DiagType.entries.firstOrNull { it.name == p[6] } ?: return false
        return DiagEvent(module, phase, error, p[5].toIntOrNull(), type, p[7].toLongOrNull(), p[8].toIntOrNull(),
            p[9], p[10], p[11].toIntOrNull()).line(at, p[1]) == row
    }

    companion object {
        fun defaultSessionId(): String =
            SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())

        private fun labelOf(sid: String): String {
            if (sid.length < 14) return sid
            return "${sid.substring(0, 4)}-${sid.substring(4, 6)}-${sid.substring(6, 8)} " +
                "${sid.substring(9, 11)}:${sid.substring(11, 13)}:${sid.substring(13, 15)}"
        }
    }
}

internal fun diagnosticCrashHandler(
    record: (Throwable) -> Unit, next: Thread.UncaughtExceptionHandler,
): Thread.UncaughtExceptionHandler = Thread.UncaughtExceptionHandler { thread, error ->
    try { record(error) } catch (_: Throwable) {
        // Diagnostics must not prevent the platform crash handler from running.
    } finally { next.uncaughtException(thread, error) }
}
