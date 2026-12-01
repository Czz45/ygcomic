package com.yg.comic.anime

import com.yg.comic.diagnostics.*
import java.text.Normalizer
import java.util.UUID

internal enum class AnimeDiagStep {
    SELECT_SOURCE, CHAPTER_REQUEST, CHAPTER_RESPONSE, CHAPTERS_READY, CHAPTERS_FAILED, SWITCH_ROAD_CHOICES,
    SELECT_EPISODE, RESOLVE_REQUEST, MEDIA_RESPONSE, RESOLVE_READY, RESOLVE_FAILED,
    WEB_PAGE_OFFERED, PLAYER_TARGET, PLAN_FAILED, PLAYER_PREPARE, FIRST_FRAME, PLAYER_FAILED,
}

internal class AnimeDiagDetail private constructor(
    val text: String, val error: DiagError = DiagError.NONE, val status: Int? = null,
    val type: DiagType = DiagType.UNKNOWN, val engine: String? = null, val player: Int? = null, val count: Int? = null,
) {
    companion object {
        fun engine(code: String?): AnimeDiagDetail {
            val allowed = code?.takeIf { it in animeEngineCodes || diagnosticHttpCode.matches(it) }
            val http = allowed?.let { diagnosticHttpCode.matchEntire(it)?.groupValues?.get(1)?.toIntOrNull() }
            val category = when {
                http != null -> DiagError.HTTP
                allowed == "kazumi_dns_failed" || allowed == "kazumi_vpn_dns_failed" -> DiagError.DNS
                allowed == "kazumi_timeout" -> DiagError.TIMEOUT
                allowed == "kazumi_tls_failed" -> DiagError.TLS
                allowed == "kazumi_connect_failed" -> DiagError.CONNECT
                allowed in setOf("kazumi_no_episodes", "missing_saved_show", "no_matching_episode") -> DiagError.EMPTY
                allowed in setOf("kazumi_unsupported_media", "kazumi_media_no_standard_tags", "kazumi_media_candidates_filtered",
                    "kazumi_chapter_response", "kazumi_invalid_html", "kazumi_invalid_xpath", "kazumi_search_response") -> DiagError.PARSE
                allowed != null -> DiagError.STATE
                else -> DiagError.UNKNOWN
            }
            val noCandidates = allowed == "kazumi_media_no_standard_tags" || allowed == "kazumi_media_candidates_filtered"
            val text = if (noCandidates) "$allowed candidates=0" else allowed ?: "unknown"
            return AnimeDiagDetail(text, category, http, engine = allowed, count = if (noCandidates) 0 else null)
        }
        fun player(code: Int?) = code?.takeIf { it in 1000..4999 || it in 6000..6999 }.let {
            AnimeDiagDetail("media3=${it ?: "unknown"}", it?.let(::media3ErrorCategory) ?: DiagError.UNKNOWN, player = it)
        }
        fun count(value: Int) = value.coerceIn(0, 9999).let { AnimeDiagDetail("candidates=$it", count = it) }
        fun target(type: String?) = when (type) { "mp4" -> DiagType.MP4; "hls" -> DiagType.HLS; else -> DiagType.UNKNOWN }.let {
            AnimeDiagDetail("format=${it.display()}", type = it)
        }
        fun response(code: Int?, contentType: String?): AnimeDiagDetail {
            val status = code?.takeIf { it in 100..599 }
            val event = DiagEvent.http(DiagModule.ANIME, status ?: 200, contentType, 0)
            return AnimeDiagDetail("HTTP=${status ?: "unknown"} type=${event.type.display()}", event.error, status, event.type)
        }
        private fun DiagType.display() = if (this == DiagType.UNKNOWN) "unknown" else name
    }
}

/** Map a Media3 PlaybackException error code to a diagnostic category instead of labelling everything UNKNOWN. */
internal fun media3ErrorCategory(code: Int): DiagError = when (code) {
    in 2000..2099 -> when (code) {
        2002 -> DiagError.TIMEOUT          // ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
        2004 -> DiagError.HTTP             // ERROR_CODE_IO_BAD_HTTP_STATUS
        else -> DiagError.IO               // connection failed / invalid content type / no permission / etc.
    }
    in 3000..3999 -> DiagError.PARSE
    in 4000..4999, in 6000..6999 -> DiagError.STATE
    else -> DiagError.UNKNOWN
}

internal class AnimeDiagnostic(
    private val version: String,
    private val nowMs: () -> Long,
    private val persist: (String) -> Unit = {},
) {
    private data class Attempt(val id: String, val source: String, val title: String, val start: Long) {
        var episode: Int? = null
        val steps = ArrayDeque<String>()
    }
    private var current: Attempt? = null

    @Synchronized fun begin(source: String?, title: String?, episode: Int? = null): String {
        val active = Attempt(UUID.randomUUID().toString().take(12), label(source), label(title), nowMs())
        active.episode = episode?.takeIf { it in 0..99999 }
        current = active
        return active.id
    }

    @Synchronized fun record(id: String?, step: AnimeDiagStep, detail: AnimeDiagDetail? = null, episode: Int? = null) {
        val active = current?.takeIf { it.id == id } ?: return
        if (episode != null) active.episode = episode.takeIf { it in 0..99999 }
        if (active.steps.size == 18) active.steps.removeFirst()
        val elapsed = (nowMs() - active.start).coerceAtLeast(0)
        active.steps.addLast(buildString {
            append('+').append(elapsed).append("ms ").append(step.name)
            detail?.let { append(' ').append(it.text) }
        })
        AppDiagnostics.record(DiagEvent(DiagModule.ANIME, DiagPhase.valueOf(step.name),
            detail?.error ?: DiagError.NONE, detail?.status, detail?.type ?: DiagType.UNKNOWN,
            elapsed, detail?.count, active.id, detail?.engine, detail?.player))
        persist(render(active))
    }

    @Synchronized fun report(id: String?): String? = current?.takeIf { it.id == id }?.let(::render)

    @Synchronized fun discardUnless(keepId: String?) {
        if (current?.id != keepId) current = null
    }

    private fun render(active: Attempt): String = buildString {
        appendLine("YGComic ${version.takeIf { VERSION.matches(it) } ?: "unknown"} 番剧播放诊断")
        appendLine("尝试：${active.id}")
        appendLine("来源：${active.source}")
        appendLine("作品：${active.title}")
        appendLine("集数：${active.episode ?: "未记录"}")
        active.steps.forEach { appendLine(it) }
    }

    private fun label(raw: String?): String {
        if (raw.isNullOrBlank() || raw.length > 4096 || raw.any { Character.isISOControl(it) || it in '\u2028'..'\u202E' }) return "未记录"
        val text = Normalizer.normalize(raw, Normalizer.Form.NFKC).trim()
        if (!LABEL.matches(text) || PRIVATE.containsMatchIn(text) || IP.containsMatchIn(text)) return "未记录"
        return text.take(64).trimEnd().ifEmpty { "未记录" }
    }

    private companion object {
        val IP = Regex("\\b[0-9]{1,3}(?:\\.[0-9]{1,3}){3}\\b")
        val VERSION = Regex("[0-9]{1,4}(?:\\.[0-9]{1,4}){1,3}")
        val LABEL = Regex("[\\p{L}\\p{N}\\p{M} ._·・—()!！《》「」『』-]+")
        val PRIVATE = Regex("(?i)\\b(?:authorization|bearer|cookie|token|password|passwd|secret|https?|www|gh[pousr]_[a-z0-9_]+|github_pat_[a-z0-9_]+)\\b|[a-z0-9-]+(?:\\.[a-z0-9-]+)*\\.[a-z]{2,}(?:\\b|$)|\\b[0-9a-f]{24,}\\b|\\b[a-z0-9_-]{32,}\\b|令牌|密码|密钥")
    }
}
