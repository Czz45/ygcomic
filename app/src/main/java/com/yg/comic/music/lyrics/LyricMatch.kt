package com.yg.comic.music.lyrics

import java.nio.charset.Charset

/**
 * 370 歌词数据层纯函数（无 Android 依赖，JVM 单测直接跑）。
 *
 *  - 本地 .lrc 文件名清洗 / 匹配（SAF document URI 的 lastPathSegment 是 `primary:Music/歌名.mp3`）
 *  - 歌词候选匹配打分（标题 + 歌手 + 时长）
 *  - 本地 LRC 文字编码探测（UTF-8 / UTF-16 BOM / GBK）
 */
object LyricMatch {

    // ---------- 本地文件名 ----------

    /**
     * 从 SAF document uri 的 lastPathSegment 取纯文件名。
     * `primary:Music/晴天.mp3` → `晴天.mp3`；`raw:/storage/.../x.mp3` → `x.mp3`；`content://…/document/xxx` → 原样。
     */
    fun localFileName(lastPathSegment: String?): String {
        val s = (lastPathSegment ?: "").trim()
        if (s.isEmpty()) return ""
        return s.substringAfterLast('/').substringAfterLast(':').trim()
    }

    /** 去掉扩展名：`晴天.mp3` → `晴天`。 */
    fun localBaseName(lastPathSegment: String?): String {
        val n = localFileName(lastPathSegment)
        if (n.isEmpty()) return ""
        return n.substringBeforeLast('.', n).trim()
    }

    private val BRACKET_JUNK = Regex("""[（(【\[][^）)】\]]*[）)】\]]""")

    /**
     * 宽松 base：去括号内容、压缩空白、小写。
     * 380：保留 `歌手 - 歌名` 的完整两段——此前一律截断第一个 ` - ` 之前，
     * 导致「周杰伦 - 晴天.lrc」和「周杰伦 - 发如雪.lrc」都归一化成「周杰伦」
     * 而互相命中，本地 LRC 串到别的歌。
     */
    fun looseBase(s: String): String = normalizeLrcName(s)

    /**
     * 候选 .lrc 文件名与歌曲 base 的匹配等级：
     *  2 = 精确同名（大小写不敏感，.lrc 扩展名）
     *  1 = 宽松匹配（归一化后同名，或一方包含另一方且长度相近——见 [isPlausibleLrcNameMatch]）
     *  0 = 不匹配
     *
     * 373：收紧掉原来 `lc.startsWith(lb)` 这种「只要开头沾上就算命中」的宽规则——
     * 「晴天」会被「晴天娃娃」「晴天 - 某歌手 (Live)」之类抢走、甚至把别的歌的 LRC 硬塞过来。
     */
    fun localLrcMatchLevel(base: String, candidateName: String?, artist: String = ""): Int {
        val cn = candidateName ?: return 0
        if (!cn.endsWith(".lrc", ignoreCase = true)) return 0
        val cBase = cn.substringBeforeLast('.', cn).trim()
        val b = base.trim()
        if (b.isEmpty()) return 0
        if (cBase.equals(b, ignoreCase = true)) return 2
        if (isPlausibleLrcNameMatch(b, cn, artist)) return 1
        return 0
    }

    /** 380：文件名归一化（去扩展名、去括号内标签、空白压缩、小写）——保留 ` - ` 两段，绝不截断。 */
    fun normalizeLrcName(s: String): String {
        var t = s.substringBeforeLast('.', s).trim()
        t = BRACKET_JUNK.replace(t, " ")
        return t.replace(Regex("""\s+"""), " ").trim().lowercase()
    }

    private val DASH_SPLIT = Regex("""\s*[-–—]\s+|\s+[-–—]\s*""")

    private fun dashParts(s: String): List<String> =
        normalizeLrcName(s).split(DASH_SPLIT).map { it.trim() }.filter { it.isNotEmpty() }

    /**
     * 380：收紧后的本地 .lrc 名字匹配（[LyricRepository] 的 sibling / tree 候选筛选都用它）。
     * 规则：去扩展名/去括号内歌手或画质标签/归一化空白大小写后，
     *  - 与歌曲完整文件名一致 → true；
     *  - 或完整文件名一方包含另一方，且 较短者长度 ≥ 较长者的 0.75 且长度差 ≤ 4 → true；
     *  - 或只有一方是「歌手 - 歌名」两段、另一方是单段歌名，单段恰好等于其中一段且不是歌手名 → true；
     *  - 两边都是两段时必须完整匹配，禁止只凭歌手段相同就命中（发如雪的 LRC 串给晴天）。
     */
    fun isPlausibleLrcNameMatch(trackTitle: String, lrcFileName: String, artist: String = ""): Boolean {
        val a = normalizeLrcName(trackTitle)
        val b = normalizeLrcName(lrcFileName)
        if (a.isEmpty() || b.isEmpty()) return false
        if (a == b) return true
        if (plausibleContain(a, b)) return true
        val art = normalizeLrcName(artist)
        val pa = dashParts(trackTitle)
        val pb = dashParts(lrcFileName)
        if (pa.size == 1 && pb.size > 1) {
            if (pb.any { it == pa[0] && (art.isEmpty() || it != art) }) return true
        }
        if (pb.size == 1 && pa.size > 1) {
            if (pa.any { it == pb[0] && (art.isEmpty() || it != art) }) return true
        }
        return false
    }

    private fun plausibleContain(a: String, b: String): Boolean {
        val shorter = minOf(a.length, b.length)
        val longer = maxOf(a.length, b.length)
        if (longer - shorter > 4) return false
        if (shorter * 4 < longer * 3) return false   // shorter < 0.75 * longer
        return a.contains(b) || b.contains(a)
    }

    // ---------- 匹配打分 ----------

    private val TITLE_FLAGS = listOf(
        "live", "remix", "cover", "dj", "伴奏", "现场", "翻唱", "inst", "karaoke",
        "纯音乐", "伴唱", "版", "dj版", "concert",
    )

    private fun hasFlag(s: String): Boolean {
        val l = s.lowercase()
        return TITLE_FLAGS.any { l.contains(it) }
    }

    fun cleanTitle(s: String): String {
        var t = s
        t = t.replace(Regex("""[（(【\[]([^）)\]】]*)[）)\]】]""")) { m ->
            val inner = m.groupValues[1].lowercase()
            if (TITLE_FLAGS.any { inner.contains(it) }) " " else m.value
        }
        return t.replace(Regex("""\s+"""), " ").trim().lowercase()
    }

    /**
     * 打分（370 重写）：
     *  - 标题完全相同 +60；包含 +30；不沾边 -40
     *  - 歌手一致 +45；部分一致 +20；不一致 -60（370：歌手冲突重扣，不能靠时长分补回来）
     *  - 时长：|差| <= 3s +30；<= 12s +5；> 12s **-100（直接淘汰）**
     *  - 结果 title 带 Live/翻唱/伴奏/纯音乐 等标记但查询没有 → -35
     *  - 返回 -1，由调用方决定阈值（见 [isAcceptable]）
     */
    fun scoreMatch(qTitle: String, qArtist: String, rName: String, rArtist: String, rDurMs: Long, qDurMs: Long): Int {
        val qt = cleanTitle(qTitle)
        val rt = cleanTitle(rName)
        var s = 0
        if (qt.isNotEmpty() && qt == rt) s += 60
        else if (qt.isNotEmpty() && (rt.contains(qt) || qt.contains(rt))) s += 30
        else s -= 40

        val qa = qArtist.lowercase().trim()
        val ra = rArtist.lowercase().trim()
        if (qa.isNotEmpty() && ra.isNotEmpty()) {
            if (ra.contains(qa) || qa.contains(ra)) s += 45
            else {
                val toks = qa.split(' ', '/', ',', '、', '&').filter { it.isNotBlank() }
                if (toks.any { ra.contains(it) }) s += 20 else s -= 60
            }
        }

        if (qDurMs > 0 && rDurMs > 0) {
            val d = kotlin.math.abs(qDurMs - rDurMs)
            s += when {
                d <= 3_000 -> 30
                d <= 12_000 -> 5
                else -> -100
            }
        }

        // 查询本身没带这些词、结果标题却有 → 大概是 Live/翻唱/伴奏之类，扣分
        if (hasFlag(rName) && !hasFlag(qTitle)) s -= 35

        return s
    }

    /** 是否接受这个候选：分 ≥ 55，并且不能是「时长差超 12s」的淘汰项。 */
    fun isAcceptable(score: Int): Boolean = score >= 55

    // ---------- 本地 LRC 编码 ----------

    /**
     * 把本地读到的原始字节解码成文本。优先级：BOM → 严格 UTF-8 → GBK。
     * 返回 decode 结果；都失败返回 null。
     */
    fun decodeLocalLrc(bytes: ByteArray): String? {
        if (bytes.isEmpty()) return null
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }
        // 严格 UTF-8 试探（非法字节会抛）
        val utf8 = runCatching {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(bytes))
                .toString()
        }.getOrNull()
        if (utf8 != null) return utf8
        // GBK 兜底
        val gbk = runCatching { String(bytes, Charset.forName("GBK")) }.getOrNull()
        if (gbk != null) return gbk
        return runCatching { String(bytes, Charsets.UTF_8) }.getOrNull()
    }

    /** 字节 → UTF-8 字符串长度（备用工具，测用）。 */
    internal fun utf8Length(bytes: ByteArray): Int = String(bytes, Charsets.UTF_8).length
}
