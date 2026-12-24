package com.yg.comic.music.lyrics

import java.io.ByteArrayInputStream
import java.util.Base64
import java.util.zip.InflaterInputStream

/**
 * 歌词解析纯函数（无 Android 依赖，JVM 单测直接跑）。
 *
 * 支持：
 *  1. 普通 LRC（行级）：`[mm:ss.xx]text`，多时间标签同一行、`[offset:]` 偏移；
 *  2. 网易 YRC 逐词：`[beginMs,durMs](wStart,wDur,0)词(…)词…`；
 *  3. 酷狗 KRC 逐词：base64 → 4 字节 `krc1` 头 → 16 字节循环 XOR → zlib inflate →
 *     `[beginMs,durMs]<wStart,wDur,0>词<…>词`；
 *  4. AMLL TTML：`<p begin="..." end="..."><span begin="...">词</span>…</p>`。
 */
object LyricParser {

    // ---- LRC (行级) ----

    private val LRC_TIME = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    private val LRC_OFFSET = Regex("""\[offset:\s*([+-]?\d+)]""", RegexOption.IGNORE_CASE)
    private val LRC_META = Regex("""^\[(ti|ar|al|by|re|ve|length|kana|lang):.*]$""", RegexOption.IGNORE_CASE)

    /**
     * 解析标准 LRC。返回行级歌词（words 为空）。
     * @param offsetInherit 外部指定 offset 时的叠加上限（默认用文本内 [offset:]）。
     */
    fun parseLrc(text: String): List<LyricLine> {
        val linesIn = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        var offsetMs = 0L
        for (l in linesIn) {
            val m = LRC_OFFSET.find(l.trim())
            if (m != null) offsetMs = m.groupValues[1].toLongOrNull() ?: 0L
        }
        val out = ArrayList<Pair<Long, String>>()
        for (raw in linesIn) {
            val s = raw.trim()
            if (s.isEmpty()) continue
            if (LRC_META.matches(s)) continue
            val times = ArrayList<Long>()
            var rest = s
            // 行首可能有多个时间标签：[00:01.00][00:05.00]text
            while (true) {
                val m = LRC_TIME.find(rest) ?: break
                if (m.range.first != 0) break
                times.add(lrcTimeToMs(m.groupValues[1], m.groupValues[2], m.groupValues[3]))
                rest = rest.substring(m.range.last + 1).trimStart()
            }
            if (times.isEmpty()) continue
            val content = rest.trim()
            // 纯时间标签无文本的（"空行"提示）保留为一个空内容占位，后续排序折叠
            for (t in times) out.add(t + offsetMs to content)
        }
        out.sortBy { it.first }
        // 去掉相邻完全重复的（同内容同时间）
        val dedup = ArrayList<Pair<Long, String>>()
        for (p in out) {
            if (dedup.isNotEmpty() && dedup.last().first == p.first && dedup.last().second == p.second) continue
            dedup.add(p)
        }
        if (dedup.isEmpty()) return emptyList()
        // 同一时间戳的多行（如一行原文 + 一行翻译/作词信息）合成一行展示，避免出现 0ms 的残行
        val grouped = ArrayList<Pair<Long, String>>()
        for (p in dedup) {
            if (grouped.isNotEmpty() && grouped.last().first == p.first) {
                val prev = grouped.last().second
                grouped[grouped.size - 1] = p.first to if (prev.contains(p.second)) prev else "$prev  ${p.second}"
            } else grouped.add(p)
        }
        val res = ArrayList<LyricLine>(grouped.size)
        for (i in grouped.indices) {
            val (begin, content) = grouped[i]
            val nextBegin = if (i + 1 < grouped.size) grouped[i + 1].first else begin + defaultLrcLineDur
            var end = nextBegin
            if (end <= begin) end = begin + defaultLrcLineDur
            res.add(LyricLine(beginMs = begin, endMs = end, text = content))
        }
        return res
    }

    private const val defaultLrcLineDur = 4000L

    private fun lrcTimeToMs(min: String, sec: String, frac: String?): Long {
        val m = min.toLongOrNull() ?: 0L
        val s = sec.toLongOrNull() ?: 0L
        val f = when ((frac ?: "").length) {
            0 -> 0L
            1 -> (frac!!.toLongOrNull() ?: 0L) * 100
            2 -> (frac!!.toLongOrNull() ?: 0L) * 10
            else -> (frac!!.substring(0, 3).toLongOrNull() ?: 0L)
        }
        return m * 60000 + s * 1000 + f
    }

    // ---- 网易 YRC 逐词 ----

    // [beginMs,durMs](wStart,wDur,0)词(…)词…
    private val YRC_LINE = Regex("""^\[(-?\d+),(-?\d+)](.*)$""")
    private val YRC_WORD = Regex("""\((-?\d+),(-?\d+),(-?\d+)\)([^()]*)""")

    /** 解析网易 YRC 原文（返回逐词行）。元信息行（无括号）会归成行级单行。 */
    fun parseYrc(text: String): List<LyricLine> {
        val out = ArrayList<LyricLine>()
        for (raw in text.replace("\r\n", "\n").split('\n')) {
            val s = raw.trim()
            if (s.isEmpty()) continue
            val m = YRC_LINE.matchEntire(s) ?: continue
            val begin = m.groupValues[1].toLongOrNull() ?: continue
            val dur = m.groupValues[2].toLongOrNull() ?: 0L
            val body = m.groupValues[3]
            val words = ArrayList<LyricWord>()
            // 逐词片段：可能以括号开头
            var pos = 0
            var hasAny = false
            for (wm in YRC_WORD.findAll(body)) {
                if (wm.range.first == pos || body.substring(pos, wm.range.first).isBlank()) {
                    hasAny = true
                    val ws = wm.groupValues[1].toLongOrNull() ?: 0L
                    val wd = wm.groupValues[2].toLongOrNull() ?: 0L
                    val wt = wm.groupValues[4]
                    // 370 修复：网易 YRC 的 wStart 是相对该行 begin 的偏移（KRC 分支早就 begin+ws 了）。
                    if (wt.isNotEmpty()) words.add(LyricWord(begin + ws, wd, wt))
                }
                pos = wm.range.last + 1
            }
            if (!hasAny) {
                // 完全没有 (t,d,0) 括号 → 该行是元信息（如 "作词 : 方文山"），归成行级单行
                val plain = body.replace(Regex("""\(\d+,\d+,\d+\)"""), "").trim()
                if (plain.isNotEmpty()) out.add(LyricLine(begin, begin + dur.coerceAtLeast(1000), plain))
                continue
            }
            if (words.isEmpty()) continue
            // 保序
            words.sortBy { it.startMs }
            val lineText = words.joinToString("") { it.text }.trim()
            if (lineText.isEmpty()) continue
            out.add(LyricLine(begin, begin + dur, lineText, words))
        }
        out.sortBy { it.beginMs }
        return out
    }

    // ---- 酷狗 KRC 逐词 ----

    /** 酷狗 KRC 的 16 字节循环 XOR key（公开格式，社区通用）。 */
    private val KRC_KEY = byteArrayOf(
        0x40, 0x47, 0x61, 0x77, 0x5e, 0x32, 0x74,
        0x47, 0x51, 0x36, 0x31, 0x2d, 0xce.toByte(), 0xd2.toByte(), 0x6e, 0x69,
    )

    /** 解密 KRC 密文（base64 → 4B 头 → XOR → zlib）。返回解压后的明文，失败返 null。 */
    fun decryptKrc(base64Content: String): String? {
        return try {
            val raw = Base64.getMimeDecoder().decode(base64Content.trim())
            decryptKrcBytes(raw)
        } catch (t: Throwable) {
            null
        }
    }

    /** 同 decryptKrc，但输入是已 base64 解码后的原始字节。 */
    fun decryptKrcBytes(raw: ByteArray): String? {
        if (raw.size <= 4) return null
        val body = raw.copyOfRange(4, raw.size)
        for (i in body.indices) {
            body[i] = (body[i].toInt() xor KRC_KEY[i % 16].toInt()).toByte()
        }
        return try {
            InflaterInputStream(ByteArrayInputStream(body)).use { it.readBytes() }
                .toString(Charsets.UTF_8)
        } catch (t: Throwable) {
            null
        }
    }

    private val KRC_LINE = Regex("""^\[(-?\d+),(-?\d+)](.*)$""")
    // <wStart,wDur,0>词   （wStart 可能为负/相对行起始）
    private val KRC_WORD = Regex("""<(-?\d+),(-?\d+),(-?\d+)>([^<]*)""")

    /** 解析 KRC 明文（含 [ti:] 等元信息行）。 */
    fun parseKrc(plain: String): List<LyricLine> {
        val out = ArrayList<LyricLine>()
        for (raw in plain.replace("\r\n", "\n").split('\n')) {
            val s = raw.trim()
            if (s.isEmpty()) continue
            if (s.startsWith("[") && !KRC_LINE.containsMatchIn(s)) continue // 元信息行
            val m = KRC_LINE.matchEntire(s) ?: continue
            val begin = m.groupValues[1].toLongOrNull() ?: continue
            val dur = m.groupValues[2].toLongOrNull() ?: 0L
            val body = m.groupValues[3]
            val words = ArrayList<LyricWord>()
            for (wm in KRC_WORD.findAll(body)) {
                val ws = wm.groupValues[1].toLongOrNull() ?: 0L
                val wd = wm.groupValues[2].toLongOrNull() ?: 0L
                val wt = wm.groupValues[4]
                if (wt.isEmpty()) continue
                // KRC 的逐词时间是相对行 start 的偏移
                words.add(LyricWord(begin + ws, wd, wt))
            }
            if (words.isEmpty()) continue
            words.sortBy { it.startMs }
            val lineText = words.joinToString("") { it.text }.trim()
            if (lineText.isEmpty()) continue
            out.add(LyricLine(begin, begin + dur, lineText, words))
        }
        out.sortBy { it.beginMs }
        return out
    }

    // ---- AMLL TTML ----

    private val TTML_P = Regex("""<p\b([^>]*)>(.*?)</p>""", RegexOption.DOT_MATCHES_ALL)
    private val TTML_SPAN = Regex("""<span\b([^>]*)>(.*?)</span>""", RegexOption.DOT_MATCHES_ALL)
    private val TTML_BEGIN = Regex("""begin\s*=\s*"([^"]*)"""")
    private val TTML_END = Regex("""end\s*=\s*"([^"]*)"""")
    private val TAG = Regex("""<[^>]+>""")

    /** 解析 AMLL TTML。`begin`/`end` 可能 `HH:MM:SS.mmm`、`MM:SS.mmm`、纯秒。 */
    fun parseTtml(ttml: String): List<LyricLine> {
        val out = ArrayList<LyricLine>()
        for (pm in TTML_P.findAll(ttml)) {
            val attrs = pm.groupValues[1]
            val inner = pm.groupValues[2]
            val pb = parseTtmlTime(attrs) ?: continue
            val pe = parseTtmlEnd(attrs) ?: (pb + 3000)
            val words = ArrayList<LyricWord>()
            val spans = TTML_SPAN.findAll(inner).toList()
            if (spans.isNotEmpty()) {
                for (sp in spans) {
                    val sa = sp.groupValues[1]
                    val sb = parseTtmlTime(sa) ?: pb
                    val se = parseTtmlEnd(sa) ?: (sb + 200)
                    val text = TAG.replace(sp.groupValues[2], "").trim()
                    if (text.isEmpty()) continue
                    // 跳过 <ttm:role x-bg> 背景和声？保留文本但标记跳过——这里直接拼（少见）。
                    words.add(LyricWord(sb, (se - sb).coerceAtLeast(1), text))
                }
            }
            val plain = TAG.replace(inner, "").trim()
            if (plain.isEmpty()) continue
            if (words.isNotEmpty()) {
                words.sortBy { it.startMs }
                out.add(LyricLine(pb, pe, plain, words))
            } else {
                out.add(LyricLine(pb, pe, plain))
            }
        }
        out.sortBy { it.beginMs }
        return out
    }

    private fun parseTtmlTime(attrs: String): Long? {
        val m = TTML_BEGIN.find(attrs) ?: return null
        return ttTimeToMs(m.groupValues[1])
    }

    private fun parseTtmlEnd(attrs: String): Long? {
        val m = TTML_END.find(attrs) ?: return null
        return ttTimeToMs(m.groupValues[1])
    }

    private fun ttTimeToMs(s: String): Long? {
        val t = s.trim()
        if (t.isEmpty()) return null
        if (t.endsWith("ms")) return t.dropLast(2).trim().toDoubleOrNull()?.toLong()
        if (t.endsWith("s")) return (t.dropLast(1).trim().toDoubleOrNull() ?: return null).times(1000).toLong()
        val parts = t.split(':')
        return when (parts.size) {
            3 -> {
                val h = parts[0].toDoubleOrNull() ?: return null
                val m = parts[1].toDoubleOrNull() ?: return null
                val sec = parts[2].toDoubleOrNull() ?: return null
                (h * 3600 + m * 60 + sec).times(1000).toLong()
            }
            2 -> {
                val m = parts[0].toDoubleOrNull() ?: return null
                val sec = parts[1].toDoubleOrNull() ?: return null
                (m * 60 + sec).times(1000).toLong()
            }
            1 -> (parts[0].toDoubleOrNull() ?: return null).times(1000).toLong()
            else -> null
        }
    }

    /**
     * 370：把「最后一句结束时间」补到歌曲总时长（缺失/兜底时 endMs 只有 +4s，太短会让最后一句提前结束）。
     * 只影响最后一行；durationMs <= 0 时不动。
     */
    fun fixLastLineEnd(lines: List<LyricLine>, durationMs: Long): List<LyricLine> {
        if (lines.isEmpty() || durationMs <= 0) return lines
        val last = lines.last()
        if (last.endMs >= durationMs) return lines
        val fixed = last.copy(endMs = durationMs)
        return if (lines.size == 1) listOf(fixed) else lines.dropLast(1) + fixed
    }

    // ---- 统一入口 ----

    /** 自动判定歌词原文类型并解析。 */
    fun parseAuto(text: String, hint: String? = null): List<LyricLine> {
        val t = text.trim()
        if (t.isEmpty()) return emptyList()
        return when {
            t.startsWith("<") && t.contains("<tt") -> parseTtml(t)
            t.startsWith("[") && Regex("""^\[\d+,\d+]""").containsMatchIn(t) -> {
                // 网易 YRC 逐词用圆括号 (…)，酷狗 KRC 逐词用尖括号 <…>
                if (t.contains("(")) parseYrc(t) else parseKrc(t)
            }
            else -> parseLrc(t)
        }
    }
}
