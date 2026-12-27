package com.yg.comic.source.fanqie

import com.yg.comic.source.BookDetail
import com.yg.comic.source.ChapterContent
import com.yg.comic.source.ParseResult
import com.yg.comic.source.SearchBook
import com.yg.comic.source.SourceChapter
import com.yg.comic.source.SourceProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Base64
import java.util.Collections
import java.util.Random
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 番茄听书（番茄畅听）独立源适配器。
 *
 * 书源 JSON 里带 `"provider":"fanqieaudio"`，由 SourceRepository.providerFor 路由到这里。
 *
 * 接口（均实测 200）：
 *  - 详情  GET  reading/bookapi/audio/toneinfo/?aid=1967&...&book_id=<bookId>
 *          → data.book_infos[]（book_type=="1" 的才是音频书）
 *  - 目录  GET  https://fanqienovel.com/api/reader/directory/detail?bookId=<audioId>
 *  - 音频  GET  https://reading.snssdk.com/reading/reader/audio/playinfo/?tone_id=0&item_ids=<itemId>&aid=1967
 *          → data[0].video_model.video_list.video_1.main_url（真 URL 在 data[0].main_url）
 *          → 音频是 CENC-AES-CTR 加密的 m4a；加密 key 由 video_list.video_1.spade_a 推导
 *  - 搜索  没有原生听书搜索接口：先走番茄小说搜索拿小说 book_id，
 *          再 toneinfo(小说 book_id).data.audio_tones[].abook_id 拿音频书 id
 *
 * bookUrl 约定（向后兼容旧书架）：
 *  - 真人听书：`fya:r:<abookId>:<novelId>`，旧格式 `fya:<audioBookId>` 同样可解析；
 *  - AI 多音色（TTS）：`fya:t:<toneId>:<novelBookId>`；
 *  - chapterUrl：`fya:c:<toneId>:<bookId>:<itemId>`（旧 `fya:<abookId>-<itemId>` 也可解析）。
 * chapter content 的 text 约定：解密后写到本地缓存的 `file://` 地址（MediaPlayer 直接可播）；
 * 若接口直接返回未加密明文 URL，同样下载落地为本地 `file://`。
 */
object FanqieAudioProvider : SourceProvider {
    override val providerId: String = "fanqieaudio"
    override val displayName: String = "番茄听书"

    private const val HOST = "https://fanqienovel.com"
    private const val API5 = "https://api5-normal-sinfonlineb.fqnovel.com"
    private const val READING = "https://reading.snssdk.com"
    private const val UA =
        "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Mobile Safari/537.36"
    private const val UA_PC =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    private const val UA_APP =
        "com.dragon.read/65132 (Linux; U; Android 13) Cronet/95.0.4638.74"

    /** 拼接音频缓存的根目录，在 YGComicApp.onCreate 里赋值（应用 cacheDir）。 */
    @Volatile
    var audioCacheDir: File? = null

    /** 外部（设备注册 / 签名预研）可注入真实注册的 deviceId / iid；未注入时用长效随机的非零值兜底。 */
    @Volatile
    private var customDeviceId: String? = null

    @Volatile
    private var customIid: String? = null

    private val fallbackDeviceId: String by lazy {
        "74" + java.util.concurrent.ThreadLocalRandom.current().nextLong(1000000000000000L, 9999999999999999L)
    }
    private val fallbackIid: String by lazy {
        "74" + java.util.concurrent.ThreadLocalRandom.current().nextLong(1000000000000000L, 9999999999999999L)
    }

    /** 设备注册打通后调用，传入注册得到的 device_id / iid 即可让 playinfo 带上真实设备身份。 */
    fun configureDevice(deviceId: String?, iid: String? = null) {
        if (!deviceId.isNullOrBlank()) customDeviceId = deviceId.trim()
        if (!iid.isNullOrBlank()) customIid = iid.trim()
    }

    private fun effectiveDeviceId(): String = customDeviceId ?: fallbackDeviceId
    private fun effectiveIid(): String = customIid ?: fallbackIid

    // ---------- 基础工具 ----------

    /** kind="r" 真人（id=abookId，novelId=小说 id）；kind="t" TTS（id=novelId，toneId=TTS 音色 id）。 */
    private data class AudioRef(val kind: String, val id: String, val novelId: String, val toneId: String)

    private data class ChapterRef(val toneId: String, val bookId: String, val itemId: String)

    private fun parseBookRef(bookUrl: String): AudioRef {
        val s = bookUrl.trim().removePrefix("fya:").trim().trim('/')
        val p = s.split(":")
        if (p.size >= 3) {
            return when (p[0]) {
                "t" -> AudioRef("t", p[2], p[2], p[1])
                else -> AudioRef("r", p[1], p[2], "0")
            }
        }
        val abook = p[0].trim()
        return AudioRef("r", abook, abook, "0")
    }

    private fun parseChapterRef(chapterUrl: String): ChapterRef {
        val s = chapterUrl.trim().removePrefix("fya:").trim()
        if (s.startsWith("c:")) {
            val p = s.split(":")
            if (p.size >= 4) return ChapterRef(p[1], p[2], p.last())
        }
        val i = s.lastIndexOf('-')
        val bookId = if (i >= 0) s.substring(0, i) else s
        val itemId = if (i >= 0) s.substring(i + 1) else s
        return ChapterRef(toneId = "0", bookId = bookId, itemId = itemId)
    }

    private fun get(url: String, ua: String = UA, referer: String = "$HOST/"): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 25000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", ua)
            setRequestProperty("Referer", referer)
            setRequestProperty("Accept", "application/json,text/html,*/*")
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
            if (code !in 200..299) throw RuntimeException("HTTP $code")
            return String(bytes, Charsets.UTF_8)
        } finally {
            conn.disconnect()
        }
    }

    private fun postJson(url: String, body: String = "{}"): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15000
            readTimeout = 20000
            setRequestProperty("User-Agent", UA_PC)
            setRequestProperty("Referer", "$HOST/")
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json, text/plain, */*")
        }
        try {
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
            if (code !in 200..299) throw RuntimeException("HTTP $code")
            return String(bytes, Charsets.UTF_8)
        } finally {
            conn.disconnect()
        }
    }

    // ---------- 音频解密（CENC-AES-CTR） ----------

    /**
     * 番茄 spade_a → 32 位 hex 字符串 → 16 字节 AES key。
     *
     * spade_a 是标准 base64 的 37 字节乱码；前 3 字节异或后推出原文长度 = len - (b0^b1^b2) + 0x2f，
     * 再把 [1, 1+len) 这一段逐字节做一趟「异或 + 减 popcount(i) - 0x15」的可逆混淆。
     * 混淆里 prevA/prevB 的轮换顺序必须照抄（先拿 prevA 做异或，再按 i 的奇偶更新）。
     */
    internal fun spadeKey(spadeA: String): ByteArray {
        val raw = Base64.getDecoder().decode(spadeA)
        if (raw.size < 4) throw RuntimeException("spade_a 太短")
        val outLen = raw.size - ((raw[0].toInt() and 0xFF) xor (raw[1].toInt() and 0xFF) xor (raw[2].toInt() and 0xFF)) + 0x2f
        val len = outLen.coerceAtMost(raw.size - 1)
        val decoded = ByteArray(len)
        System.arraycopy(raw, 1, decoded, 0, len)
        var prevA = 0x55
        var prevB = 0xf6
        for (i in decoded.indices) {
            val cur = decoded[i].toInt() and 0xFF
            val keep = if (i and 1 == 1) cur else prevA
            if (i and 1 == 0) { prevA = prevB; prevB = cur }
            val bc = Integer.bitCount(i)
            decoded[i] = (((prevA xor cur) - bc - 0x15) and 0xFF).toByte()
            prevA = keep
        }
        val hex = if (decoded.size >= 33) String(decoded, 1, 32, Charsets.ISO_8859_1) else ""
        return hexToBytes(hex) ?: throw RuntimeException("spade 推导失败")
    }

    private fun hexToBytes(hex: String): ByteArray? {
        val h = hex.trim()
        if (h.length != 32) return null
        return try {
            ByteArray(16) { i -> h.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        } catch (e: Exception) { null }
    }

    /** 在 mp4 的一层 box 列表里找 box；返回 (box 起点, box 大小)。 */
    private fun findBox(d: ByteArray, start: Int, end: Int, type: String): IntArray? {
        var p = start
        while (p + 8 <= end) {
            val sz = readU32(d, p)
            if (sz < 8) return null
            if (String(d, p + 4, 4, Charsets.ISO_8859_1) == type) return intArrayOf(p, sz)
            p += sz
        }
        return null
    }

    /** 深度优先找所有路径中的第 n 个目标叶子（按给定路径逐级下降：moov/trak/mdia/minf/stbl/xxx）。 */
    private fun child(d: ByteArray, box: IntArray, type: String): IntArray? {
        return findBox(d, box[0] + 8, box[0] + box[1], type)
    }

    private fun readU32(d: ByteArray, p: Int): Int =
        ((d[p].toInt() and 0xFF) shl 24) or ((d[p + 1].toInt() and 0xFF) shl 16) or
            ((d[p + 2].toInt() and 0xFF) shl 8) or (d[p + 3].toInt() and 0xFF)

    private fun readU16(d: ByteArray, p: Int): Int =
        ((d[p].toInt() and 0xFF) shl 8) or (d[p + 1].toInt() and 0xFF)

    /**
     * 解密番茄 m4a（CENC AES-CTR 加密：senc 里每样本 8 字节 IV，IV+8个0 作 16 字节 counter）。
     * 返回解密后的完整字节；失败抛异常。
     */
    internal fun decryptM4a(enc: ByteArray, key: ByteArray): ByteArray {
        val moov = findBox(enc, 0, enc.size, "moov") ?: throw RuntimeException("no moov")
        val trak = child(enc, moov, "trak") ?: throw RuntimeException("no trak")
        val mdia = child(enc, trak, "mdia") ?: throw RuntimeException("no mdia")
        val minf = child(enc, mdia, "minf") ?: throw RuntimeException("no minf")
        val stbl = child(enc, minf, "stbl") ?: throw RuntimeException("no stbl")

        val stsz = child(enc, stbl, "stsz") ?: throw RuntimeException("no stsz")
        val szSampleSize = readU32(enc, stsz[0] + 12)
        val count = readU32(enc, stsz[0] + 16)
        val sizes = IntArray(count)
        if (szSampleSize == 0) {
            for (i in 0 until count) sizes[i] = readU32(enc, stsz[0] + 20 + i * 4)
        } else {
            for (i in 0 until count) sizes[i] = szSampleSize
        }

        val stsc = child(enc, stbl, "stsc") ?: throw RuntimeException("no stsc")
        val stscN = readU32(enc, stsc[0] + 12)
        val stscEntries = ArrayList<IntArray>() // [firstChunk, samplesPerChunk, sdi]
        for (i in 0 until stscN) {
            val o = stsc[0] + 16 + i * 12
            stscEntries.add(intArrayOf(readU32(enc, o), readU32(enc, o + 4), readU32(enc, o + 8)))
        }

        val stco = child(enc, stbl, "stco")
        val stco64 = child(enc, stbl, "co64")
        val chunkOffsets: LongArray
        if (stco != null) {
            val n = readU32(enc, stco[0] + 12)
            chunkOffsets = LongArray(n) { i -> readU32(enc, stco[0] + 16 + i * 4).toLong() and 0xFFFFFFFFL }
        } else if (stco64 != null) {
            val n = readU32(enc, stco64[0] + 12)
            chunkOffsets = LongArray(n) { i ->
                val o = stco64[0] + 16 + i * 8
                ((enc[o].toLong() and 0xFF) shl 56) or ((enc[o + 1].toLong() and 0xFF) shl 48) or
                    ((enc[o + 2].toLong() and 0xFF) shl 40) or ((enc[o + 3].toLong() and 0xFF) shl 32) or
                    ((enc[o + 4].toLong() and 0xFF) shl 24) or ((enc[o + 5].toLong() and 0xFF) shl 16) or
                    ((enc[o + 6].toLong() and 0xFF) shl 8) or (enc[o + 7].toLong() and 0xFF)
            }
        } else throw RuntimeException("no stco")

        // 逐 chunk 按 stsc 的 samplesPerChunk 切出每个 sample 的起始偏移
        val posList = LongArray(count)
        var k = 0
        var ci = 0
        var ei = 0
        while (ci < chunkOffsets.size && k < count) {
            while (ei + 1 < stscEntries.size && stscEntries[ei + 1][0] <= ci + 1) ei++
            val spc = stscEntries[ei][1]
            var q = chunkOffsets[ci]
            var j = 0
            while (j < spc && k < count) {
                posList[k] = q
                q += sizes[k].toLong() and 0xFFFFFFFFL
                k++
                j++
            }
            ci++
        }
        if (k != count) throw RuntimeException("sample 数不匹配 $k/$count")

        val senc = child(enc, stbl, "senc") ?: throw RuntimeException("no senc")
        val senFlags = ((enc[senc[0] + 9].toInt() and 0xFF) shl 16) or
            ((enc[senc[0] + 10].toInt() and 0xFF) shl 8) or (enc[senc[0] + 11].toInt() and 0xFF)
        val sencCount = readU32(enc, senc[0] + 12)
        if (sencCount != count) throw RuntimeException("senc count 不符")
        val hasSubSamples = (senFlags and 0x02) != 0
        // IV 列表：无 subsample 时每样本 8 字节；有子样本时要跳过 subsample 计数数据
        val ivs = Array(count) { ByteArray(8) }
        var p = senc[0] + 16
        for (i in 0 until count) {
            System.arraycopy(enc, p, ivs[i], 0, 8)
            p += 8
            if (hasSubSamples) {
                val nsub = readU16(enc, p); p += 2 + nsub * 6
            }
        }

        val out = enc.copyOf()
        for (i in 0 until count) {
            val ctr = ByteArray(16)
            System.arraycopy(ivs[i], 0, ctr, 0, 8)
            val cipher = Cipher.getInstance("AES/CTR/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(ctr))
            val off = posList[i].toInt()
            val size = sizes[i]
            val pt = cipher.doFinal(enc, off, size)
            System.arraycopy(pt, 0, out, off, size)
        }
        stripEncryptionBoxes(out, stbl)
        return out
    }

    /**
     * 把解密后的 mp4 还原成普通明文 mp4：
     * 样本描述 `enca` 改回 `frma` 里的原始编码（mp4a/Opus），并把 `sinf`/`senc`/`saio`/`saiz`
     * 改成 `free`。不删字节、不动 stco 偏移，所以 mdat 里的样本位置仍保持原样。
     * 不改的话 MediaPlayer / ExoPlayer 仍会按加密轨处理，直接播不出声。
     */
    private fun stripEncryptionBoxes(out: ByteArray, stbl: IntArray) {
        val stsd = child(out, stbl, "stsd") ?: return
        val sampleEntry = stsd[0] + 16
        if (sampleEntry + 36 > out.size) return
        val entrySize = readU32(out, sampleEntry)
        val entryEnd = (sampleEntry + entrySize).coerceAtMost(stsd[0] + stsd[1]).coerceAtMost(out.size)
        if (entrySize < 36 || entryEnd <= sampleEntry) return
        val sinf = findBox(out, sampleEntry + 36, entryEnd, "sinf")
        if (sinf != null) {
            var original = "mp4a"
            val frma = findBox(out, sinf[0] + 8, sinf[0] + sinf[1], "frma")
            if (frma != null && frma[0] + 12 <= out.size) {
                val t = String(out, frma[0] + 8, 4, Charsets.ISO_8859_1)
                if (t.all { it.code in 0x20..0x7E }) original = t
            }
            writeFourcc(out, sampleEntry + 4, original)
            writeFourcc(out, sinf[0] + 4, "free")
        } else if (String(out, sampleEntry + 4, 4, Charsets.ISO_8859_1) == "enca") {
            writeFourcc(out, sampleEntry + 4, "mp4a")
        }
        for (name in listOf("senc", "saio", "saiz")) {
            val box = child(out, stbl, name) ?: continue
            writeFourcc(out, box[0] + 4, "free")
        }
    }

    private fun writeFourcc(d: ByteArray, offset: Int, fourcc: String) {
        if (offset < 0 || offset + 4 > d.size) return
        val b = fourcc.toByteArray(Charsets.ISO_8859_1)
        for (i in 0 until 4) d[offset + i] = b[i]
    }

    // ---------- 接口结果解析 ----------

    /** toneinfo 响应 → book_type=="1" 的音频书 book_info（真人听书目录用）。 */
    private fun pickAudioBookInfo(root: JSONObject): JSONObject? {
        val infos = root.optJSONObject("data")?.optJSONArray("book_infos") ?: return null
        var fallback: JSONObject? = null
        for (i in 0 until infos.length()) {
            val b = infos.optJSONObject(i) ?: continue
            if (b.optString("book_type") == "1") {
                if (b.optString("first_chapter_item_id").isNotBlank()) return b
                if (fallback == null) fallback = b
            }
        }
        return fallback
    }

    /** TTS 小说只有 book_type=="0" 的小说本体 book_info，优先匹配 novelId，否则取第一个非空。 */
    private fun pickNovelBookInfo(root: JSONObject, novelId: String): JSONObject? {
        val infos = root.optJSONObject("data")?.optJSONArray("book_infos") ?: return null
        var fallback: JSONObject? = null
        for (i in 0 until infos.length()) {
            val b = infos.optJSONObject(i) ?: continue
            if (fallback == null) fallback = b
            if (b.optString("book_id") == novelId) return b
        }
        return fallback
    }

    private fun toneinfoUrl(bookId: String): String =
        "$API5/reading/bookapi/audio/toneinfo/?aid=1967&app_name=novelapp&device_platform=android" +
            "&version_code=61532&book_id=${URLEncoder.encode(bookId, "UTF-8")}"

    private fun cleanAudioTitle(raw: String): String =
        raw.trim().removePrefix("主播：").removePrefix("主播:").trim()

    // ---------- Provider 实现 ----------

    override fun parse(sourceJson: String): ParseResult = try {
        val obj = JSONObject(sourceJson)
        ParseResult(
            ok = true,
            name = obj.optString("bookSourceName"),
            url = obj.optString("bookSourceUrl"),
            hasSearch = true,
            hasExplore = true,
        )
    } catch (e: Exception) {
        ParseResult(ok = false, error = e.message ?: "解析失败")
    }

    /**
     * 听书搜索：先走番茄小说搜索拿小说 book_id → toneinfo 取音色。
     * audio_tones 有真人音色就逐个列出（kind 标注主播名）；为空时回退到 tts_tones（label「AI·xxx」）。
     */
    override fun search(sourceJson: String, key: String, page: Int): Result<List<SearchBook>> = runCatching {
        val enc = URLEncoder.encode(key, "UTF-8")
        val url = "$HOST/api/author/search/search_book/v1?filter=127,127,127,127&page_count=10" +
            "&page_index=${(page - 1).coerceAtLeast(0)}&query_word=$enc"
        val root = JSONObject(postJson(url))
        val arr = root.optJSONObject("data")?.optJSONArray("search_book_data_list") ?: JSONArray()
        val out = ArrayList<SearchBook>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val novelId = o.optString("book_id").ifBlank { continue }
            val ti = runCatching { JSONObject(get(toneinfoUrl(novelId))) }.getOrNull() ?: continue
            val d = ti.optJSONObject("data") ?: continue
            val novelInfo = pickNovelBookInfo(ti, novelId)
            val name = novelInfo?.optString("book_name")?.ifBlank { null } ?: o.optString("book_name")
            val author = novelInfo?.optString("author").orEmpty().ifBlank { o.optString("author") }
            val category = o.optString("category").ifBlank { novelInfo?.optString("category").orEmpty() }
            val wordCount = novelInfo?.optString("serial_count").orEmpty()
            val lastChapter = novelInfo?.optString("last_chapter_title").orEmpty()
            val intro = novelInfo?.optString("abstract").orEmpty().ifBlank { o.optString("book_abstract") }
            val cover = novelInfo?.optString("thumb_url").orEmpty()
                .ifBlank { novelInfo?.optString("thumb_uri").orEmpty() }
                .ifBlank { o.optString("thumb_url") }

            val audioTones = d.optJSONArray("audio_tones") ?: JSONArray()
            val realList = ArrayList<SearchBook>()
            for (j in 0 until audioTones.length()) {
                val t = audioTones.optJSONObject(j) ?: continue
                val abookId = t.optString("abook_id").ifBlank { continue }
                if (abookId == "0") continue
                val speaker = cleanAudioTitle(t.optString("title"))
                realList.add(
                    SearchBook(
                        name = name,
                        author = author,
                        kind = if (speaker.isNotBlank()) "真人·$speaker" else category.ifBlank { "真人" },
                        wordCount = wordCount,
                        lastChapter = lastChapter,
                        intro = intro,
                        coverUrl = cover,
                        bookUrl = "fya:r:$abookId:$novelId",
                        sourceName = displayName,
                        sourceUrl = HOST,
                    ),
                )
            }
            if (realList.isNotEmpty()) {
                out.addAll(realList)
                continue
            }
            val ttsTones = d.optJSONArray("tts_tones") ?: continue
            for (j in 0 until ttsTones.length()) {
                val t = ttsTones.optJSONObject(j) ?: continue
                val tid = t.optString("id").trim()
                if (tid.isBlank() || tid == "0") continue
                val rawTitle = t.optString("title").ifBlank { t.optString("description") }.ifBlank { "AI音色$tid" }
                val label = if (rawTitle.startsWith("AI")) rawTitle else "AI·$rawTitle"
                out.add(
                    SearchBook(
                        name = name,
                        author = author,
                        kind = if (category.isNotBlank()) "$category · $label" else label,
                        wordCount = wordCount,
                        lastChapter = lastChapter,
                        intro = intro,
                        coverUrl = cover,
                        bookUrl = "fya:t:$tid:$novelId",
                        sourceName = displayName,
                        sourceUrl = HOST,
                    ),
                )
            }
        }
        out
    }

    override fun explore(sourceJson: String, kindUrl: String, page: Int): Result<List<SearchBook>> =
        runCatching { runBlocking { recommendBooksImpl(kindUrl.trim().ifBlank { null }, 30) } }

    /**
     * 听书封面推荐流（供首页「听书」Tab 直接拉卡片流）。
     * 每条都带封面、标题、作者和可继续 detail/toc 的 `bookUrl`（`fya:r:...` 或 `fya:t:...`），
     * 且只挑选经 toneinfo 确认含 `audio_tones` 或 `tts_tones` 的书。
     * category 传 null 表示默认推荐流；传分类名（如「玄幻」「悬疑」）则按分类搜书并筛有声版本。
     */
    suspend fun recommendBooks(
        category: String? = null,
        limit: Int = 30,
        page: Int = 0,
        excludeNovelIds: Set<String> = emptySet(),
        seed: Long = System.nanoTime(),
    ): List<SearchBook> =
        withContext(Dispatchers.IO) { recommendBooksImpl(category, limit, page.coerceAtLeast(0), excludeNovelIds, seed) }

    /** 官方 App 听书搜索（tab_type=2）的翻页游标：key = "关键词#页码" → 该页需要的 passback。 */
    private val appSearchPassback = ConcurrentHashMap<String, String>()
    private val appSearchNoMore = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    /** 「推荐」混排池：每页取 5 个词各拉一页官方听书搜索，跨页不重复。 */
    private val AUDIO_APP_KEYWORDS = listOf(
        "玄幻", "东方玄幻", "传统玄幻", "玄幻脑洞", "异世", "高武",
        "都市", "都市修真", "都市异能", "都市日常", "商战", "赘婿",
        "悬疑", "悬疑灵异", "灵异", "民间故事", "规则怪谈", "盗墓",
        "武侠", "传统武侠", "江湖", "仙侠",
        "言情", "现代言情", "古代言情", "甜宠", "豪门", "娱乐圈",
        "历史", "历史古代", "穿越", "大唐", "三国", "宋朝",
        "科幻", "科幻末世", "末日", "星际", "进化", "废土",
        "古言", "古言脑洞", "宫斗", "宅斗", "种田",
        "修仙", "修真", "洪荒", "西游", "封神",
        "现言", "校园", "青春", "职场", "神医", "逆袭", "反派", "女配", "穿书", "玄学", "御兽", "游戏", "体育", "脑洞", "系统", "重生",
    )

    /** 分类胶囊专属搜索词：点「悬疑」时只混入悬疑/灵异/民间故事等同分类关键词，不跨到别的题材。 */
    private val AUDIO_CATEGORY_KEYWORDS = mapOf(
        "玄幻" to listOf("玄幻", "东方玄幻", "传统玄幻", "玄幻脑洞", "异世", "高武"),
        "都市" to listOf("都市", "都市修真", "都市异能", "都市日常", "商战", "赘婿"),
        "悬疑" to listOf("悬疑", "悬疑灵异", "灵异", "民间故事", "规则怪谈", "盗墓"),
        "武侠" to listOf("武侠", "传统武侠", "江湖", "仙侠"),
        "言情" to listOf("言情", "现代言情", "古代言情", "甜宠", "豪门", "娱乐圈"),
        "历史" to listOf("历史", "历史古代", "穿越", "大唐", "三国", "宋朝"),
        "科幻" to listOf("科幻", "科幻末世", "末日", "星际", "进化", "废土"),
        "古言" to listOf("古言", "古代言情", "古言脑洞", "宫斗", "宅斗", "种田"),
        "修仙" to listOf("修仙", "仙侠", "修真", "洪荒", "西游", "封神"),
        "现言" to listOf("现言", "现代言情", "甜宠", "豪门", "娱乐圈", "校园"),
    )

    private data class AppSearchPage(val books: List<JSONObject>, val hasMore: Boolean, val passback: String)

    private fun fetchOfficialAudioSearchPage(keyword: String, page: Int, cursor: String): AppSearchPage? {
        val body = runCatching { FanqieAppClient.searchTab(keyword, 2, page, cursor) }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: return null
        val root = runCatching { JSONObject(body) }.getOrNull() ?: return null
        val tabs = root.optJSONArray("search_tabs") ?: return null
        var audioTab: JSONObject? = null
        for (i in 0 until tabs.length()) {
            val t = tabs.optJSONObject(i) ?: continue
            if (t.optInt("tab_type") == 2) audioTab = t
        }
        val tab = audioTab ?: return null
        val books = ArrayList<JSONObject>()
        val data = tab.optJSONArray("data")
        if (data != null) for (i in 0 until data.length()) {
            val cell = data.optJSONObject(i) ?: continue
            val bd = cell.optJSONArray("book_data")
            if (bd != null) {
                for (j in 0 until bd.length()) bd.optJSONObject(j)?.let { books += it }
            } else if (cell.optString("book_id").isNotBlank()) {
                books += cell
            }
        }
        return AppSearchPage(books, tab.optBoolean("has_more"), tab.optString("passback"))
    }

    /** 按「关键词 + 第几页」取官方听书搜索；需要翻到第 N 页时会自动从第 0 页补齐 passback 链。 */
    private fun officialAudioSearch(keyword: String, page: Int): List<JSONObject> {
        val kw = keyword.trim()
        if (kw.isBlank() || page < 0) return emptyList()
        for (p in 0 until page) {
            if ("$kw#${p + 1}" in appSearchNoMore) return emptyList()
            val cursor = appSearchPassback["$kw#$p"].orEmpty()
            val res = fetchOfficialAudioSearchPage(kw, p, cursor) ?: return emptyList()
            val next = res.passback
            if (!res.hasMore || next.isBlank()) {
                appSearchNoMore.add("$kw#${p + 1}")
                return emptyList()
            }
            appSearchPassback["$kw#${p + 1}"] = next
            Thread.sleep(200)
        }
        if ("$kw#$page" in appSearchNoMore) return emptyList()
        val cursor = appSearchPassback["$kw#$page"].orEmpty()
        val res = fetchOfficialAudioSearchPage(kw, page, cursor) ?: return emptyList()
        if (res.hasMore && res.passback.isNotBlank()) {
            appSearchPassback["$kw#${page + 1}"] = res.passback
        } else {
            appSearchNoMore.add("$kw#${page + 1}")
        }
        return res.books
    }

    private fun keywordBatchForPage(category: String, page: Int, seed: Long): List<Pair<String, Int>> {
        val isRecommend = category.isEmpty() || category == "推荐" || category == "精选"
        if (isRecommend) {
            val pool = AUDIO_APP_KEYWORDS.toMutableList().also { Collections.shuffle(it, Random(seed)) }
            val perPage = 5
            return (0 until perPage).map { i ->
                val idx = page * perPage + i
                pool[idx % pool.size] to (idx / pool.size)
            }
        }
        val pool = AUDIO_CATEGORY_KEYWORDS[category]?.takeIf { it.isNotEmpty() } ?: listOf(category)
        val perPage = 2
        return (0 until perPage).map { i ->
            val idx = page * perPage + i
            pool[idx % pool.size] to (idx / pool.size)
        }
    }

    private suspend fun recommendBooksImpl(
        category: String?,
        limit: Int,
        page: Int = 0,
        excludeNovelIds: Set<String> = emptySet(),
        seed: Long = System.nanoTime(),
    ): List<SearchBook> = coroutineScope {
        val target = limit.coerceIn(1, 60)
        val cat = category?.trim().orEmpty()
        val candidates = LinkedHashMap<String, JSONObject>()
        val topList = ArrayList<JSONObject>()
        val isRecommend = cat.isEmpty() || cat == "推荐" || cat == "精选"
        val rnd = Random(seed xor (page * 1327217887L))

        // 1) 官方 App 听书搜索：搜索结果本身就是有声书，按关键词/页码分页，不再依赖已失效的网页搜索。
        val keywordBatch = keywordBatchForPage(cat, page, seed)
        val keywordResults = keywordBatch.map { (kw, kwPage) ->
            async(Dispatchers.IO) {
                withTimeoutOrNull(16000) { runCatching { officialAudioSearch(kw, kwPage) }.getOrNull() }.orEmpty()
            }
        }.awaitAll()
        for (arr in keywordResults) {
            for (o in arr) {
                val id = o.optString("book_id")
                if (id.isNotBlank() && id != "0" && id !in excludeNovelIds) candidates.putIfAbsent(id, o)
            }
        }
        if (isRecommend && page == 0) {
            val root = runCatching { JSONObject(get("$HOST/api/rank/recommend/list?type=2&limit=30&offset=0")) }.getOrNull()
            val arr = root?.optJSONObject("data")?.optJSONArray("list")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("book_id").ifBlank { o.optString("bookId") }
                    if (id.isNotBlank() && id != "0" && id !in excludeNovelIds) candidates.putIfAbsent(id, o)
                }
            }
        }

        runCatching {
            JSONObject(get("$HOST/api/author/misc/top_book_list/v1/?limit=50&offset=0"))
                .optJSONArray("book_list")
        }.getOrNull()?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                topList.add(o)
            }
        }

        // 热榜只做补充：推荐页首页混入全部；指定分类只混入分类匹配项。
        for (o in topList) {
            val id = o.optString("book_id")
            if (id.isBlank() || id == "0" || id in excludeNovelIds || candidates.containsKey(id)) continue
            val c = o.optString("category")
            if (isRecommend && page == 0) {
                candidates.putIfAbsent(id, o)
            } else if (!isRecommend && c.contains(cat)) {
                candidates.putIfAbsent(id, o)
            }
        }

        val out = ArrayList<SearchBook>()
        val maxCheck = if (isRecommend) (target * 4).coerceAtMost(90) else (target * 4).coerceAtMost(80)
        val ordered = candidates.entries.toMutableList().also { java.util.Collections.shuffle(it, rnd) }.take(maxCheck)
        val chunkSize = 4
        for (chunk in ordered.chunked(chunkSize)) {
            if (out.size >= target) break
            val results = chunk.map { (novelId, o) ->
                async(Dispatchers.IO) {
                    withTimeoutOrNull(12000) { runCatching { buildAudioBook(novelId, o) }.getOrNull() }
                }
            }.awaitAll()
            for (item in results) {
                if (item != null && out.size < target) out.add(item)
            }
        }
        out
    }

    private fun buildAudioBook(novelId: String, o: JSONObject): SearchBook? {
        val ti = runCatching { JSONObject(get(toneinfoUrl(novelId))) }.getOrNull() ?: return null
        val d = ti.optJSONObject("data") ?: return null
        val novelInfo = pickNovelBookInfo(ti, novelId)
        val name = novelInfo?.optString("book_name")?.ifBlank { null }
            ?: o.optString("book_name").ifBlank { o.optString("bookName") }.ifBlank { o.optString("name") }
        if (name.isBlank()) return null
        val author = novelInfo?.optString("author").orEmpty()
            .ifBlank { o.optString("author") }
        val categoryName = o.optString("category").ifBlank { novelInfo?.optString("category").orEmpty() }
        val cover = novelInfo?.optString("audio_thumb_uri").orEmpty()
            .ifBlank { o.optString("audio_thumb_url_hd") }
            .ifBlank { o.optString("audio_thumb_uri") }
            .ifBlank { novelInfo?.optString("thumb_url").orEmpty() }
            .ifBlank { novelInfo?.optString("thumb_uri").orEmpty() }
            .ifBlank { o.optString("thumb_url") }
            .ifBlank { o.optString("thumbUri") }
        val wordCount = novelInfo?.optString("serial_count").orEmpty()
            .ifBlank { o.optString("sub_info").removeSuffix("章") }
        val lastChapter = novelInfo?.optString("last_chapter_title").orEmpty()
            .ifBlank { o.optString("last_chapter_title") }
        val intro = o.optString("abstract").ifBlank { novelInfo?.optString("abstract").orEmpty() }
            .ifBlank { novelInfo?.optString("book_abstract").orEmpty() }

        val audioTones = d.optJSONArray("audio_tones") ?: JSONArray()
        for (j in 0 until audioTones.length()) {
            val t = audioTones.optJSONObject(j) ?: continue
            val abookId = t.optString("abook_id")
            if (abookId.isBlank() || abookId == "0") continue
            val speaker = cleanAudioTitle(t.optString("title"))
            return SearchBook(
                name = name,
                author = author,
                kind = if (speaker.isNotBlank()) "真人·$speaker" else categoryName,
                wordCount = wordCount,
                lastChapter = lastChapter,
                intro = intro,
                coverUrl = cover,
                bookUrl = "fya:r:$abookId:$novelId",
                sourceName = displayName,
                sourceUrl = HOST,
            )
        }
        val ttsTones = d.optJSONArray("tts_tones") ?: return null
        val t = ttsTones.optJSONObject(0) ?: return null
        val tid = t.optString("id").trim()
        if (tid.isBlank() || tid == "0") return null
        val rawTitle = t.optString("title").ifBlank { "多角色朗读" }
        val label = if (rawTitle.startsWith("AI")) rawTitle else "AI·$rawTitle"
        return SearchBook(
            name = name,
            author = author,
            kind = label,
            wordCount = wordCount,
            lastChapter = lastChapter,
            intro = intro,
            coverUrl = cover,
            bookUrl = "fya:t:$tid:$novelId",
            sourceName = displayName,
            sourceUrl = HOST,
        )
    }

    override fun detail(sourceJson: String, bookUrl: String): Result<BookDetail> = runCatching {
        val ref = parseBookRef(bookUrl)
        val queryId = if (ref.kind == "t") ref.novelId else ref.id
        val root = runCatching { JSONObject(get(toneinfoUrl(queryId))) }.getOrNull()
        val b = (root?.let { pickAudioBookInfo(it) ?: pickNovelBookInfo(it, queryId) })
        var name = b?.optString("book_name").orEmpty()
        var author = b?.optString("author").orEmpty()
        var kind = b?.optString("category").orEmpty().ifBlank { b?.optString("genre").orEmpty() }
        var wordCount = b?.optString("serial_count").orEmpty()
        var lastChapter = b?.optString("last_chapter_title").orEmpty()
        var intro = b?.optString("abstract").orEmpty()
        var cover = b?.optString("thumb_url").orEmpty().ifBlank { b?.optString("thumb_uri").orEmpty() }

        if (name.isBlank()) {
            val alt = runCatching {
                JSONObject(get("$HOST/api/book/info?bookId=$queryId")).optJSONObject("data")
            }.getOrNull()
            if (alt != null) {
                name = alt.optString("bookName").ifBlank { alt.optString("book_name") }.ifBlank { alt.optString("name") }
                author = author.ifBlank { alt.optString("authorName") }
                intro = intro.ifBlank { alt.optString("abstract") }.ifBlank { alt.optString("description") }
                cover = cover.ifBlank { alt.optString("thumbUri") }
                kind = kind.ifBlank { alt.optString("category") }
                wordCount = wordCount.ifBlank { alt.optString("wordNumber") }
            }
        }
        if (name.isBlank()) throw RuntimeException("详情为空（bookId=$queryId）")
        BookDetail(
            name = name,
            author = author,
            kind = kind,
            wordCount = wordCount,
            lastChapter = lastChapter,
            intro = intro,
            coverUrl = cover,
            tocUrl = bookUrl,
        )
    }

    override fun toc(sourceJson: String, tocUrl: String): Result<List<SourceChapter>> = runCatching {
        val ref = parseBookRef(tocUrl)
        val ids = linkedSetOf(ref.id)
        if (ref.novelId.isNotBlank() && ref.novelId != ref.id) ids.add(ref.novelId)
        var lastErr = ""
        for (id in ids) {
            val root = runCatching { JSONObject(get("$HOST/api/reader/directory/detail?bookId=$id")) }.getOrElse {
                lastErr = it.message.orEmpty()
                continue
            }
            val d = root.optJSONObject("data")
            val vols = d?.optJSONArray("chapterListWithVolume") ?: continue
            val out = ArrayList<SourceChapter>()
            for (vi in 0 until vols.length()) {
                val vol = vols.optJSONArray(vi) ?: continue
                for (ci in 0 until vol.length()) {
                    val o = vol.optJSONObject(ci) ?: continue
                    val itemId = o.optString("itemId")
                    if (itemId.isBlank()) continue
                    out.add(
                        SourceChapter(
                            title = o.optString("title"),
                            url = "fya:c:${ref.toneId}:$id:$itemId",
                            isVip = o.optBoolean("isChapterLock", false) || o.optInt("needPay", 0) != 0,
                        ),
                    )
                }
            }
            if (out.isNotEmpty()) return@runCatching out
            lastErr = "目录为空（bookId=$id）"
        }
        throw RuntimeException(lastErr.ifBlank { "目录为空（bookId=${ref.id}）" })
    }

    /**
     * 取一章音频：playinfo（带完整 App 参数 + deviceId/iid）→ 若有 spade_a/CENC 则本地 AES-CTR 解密，
     * 明文流直接落盘，统一返回 `file://` 供 MediaPlayer 播放。
     * playinfo 在网关层返回 HTTP 200 + 0 字节空包时给出明确错误说明（不再抛 JSON End of input）。
     */
    override fun content(sourceJson: String, chapterUrl: String): Result<ChapterContent> = runCatching {
        val ref = parseChapterRef(chapterUrl)
        if (ref.itemId.isBlank()) throw RuntimeException("没有章节 id")
        val dir = audioCacheDir ?: throw RuntimeException("音频缓存目录未初始化")
        val baseName = "fy_audio_v2_${ref.toneId}_${ref.itemId}"
        for (ext in listOf("m4a", "mp3")) {
            val cached = File(dir, "$baseName.$ext")
            if (cached.isFile && cached.length() > 0) {
                return@runCatching ChapterContent(title = "", text = fileUri(cached), images = emptyList(), nextUrl = "")
            }
        }
        val legacyFile = File(dir, "fy_audio_${ref.itemId}.m4a")
        if (ref.toneId == "0" && legacyFile.isFile && legacyFile.length() > 0) {
            return@runCatching ChapterContent(title = "", text = fileUri(legacyFile), images = emptyList(), nextUrl = "")
        }

        // 匿名设备注册 + x-argus/x-ladon 签名后的 playinfo（空包会自动换设备重试一次）
        val body = FanqieAppClient.playInfo(ref.itemId, ref.toneId)
        val root = JSONObject(body)

        data class Track(val urls: List<String>, val spade: String, val encrypted: Boolean)
        val data = root.opt("data")
        val rows = ArrayList<JSONObject>()
        when (data) {
            is JSONArray -> for (i in 0 until data.length()) data.optJSONObject(i)?.let { rows += it }
            is JSONObject -> {
                // 有的接口版本会把 item_id 当 key 返回 map
                val ks = data.keys()
                while (ks.hasNext()) data.optJSONObject(ks.next())?.let { rows += it }
                if (rows.isEmpty() && (data.has("main_url") || data.has("play_url"))) rows += data
            }
        }
        val first = rows.firstOrNull() ?: throw RuntimeException("番茄 playinfo 没有返回音频数据（itemId=${ref.itemId}）")
        val vmObj = first.optJSONObject("video_model")
            ?: first.optString("video_model").let { s -> if (s.isNotBlank()) runCatching { JSONObject(s) }.getOrNull() else null }
        val vl = vmObj?.opt("video_list")
        val v1 = when (vl) {
            is JSONObject -> vl.optJSONObject("video_1") ?: run {
                val ks = vl.keys()
                var f: JSONObject? = null
                while (ks.hasNext() && f == null) f = vl.optJSONObject(ks.next())
                f
            }
            is JSONArray -> (0 until vl.length()).firstNotNullOfOrNull { vl.optJSONObject(it) }
            else -> null
        }
        val encInfo = v1?.optJSONObject("encrypt_info")
            ?: v1?.optString("encrypt_info")?.let { s -> if (s.startsWith("{")) runCatching { JSONObject(s) }.getOrNull() else null }
            ?: first.optJSONObject("encrypt_info")
        val urls = listOfNotNull(
            first.optString("main_url").takeIf { it.startsWith("http") },
            first.optString("backup_url").takeIf { it.startsWith("http") },
            first.optString("play_url").takeIf { it.startsWith("http") },
            v1?.optString("main_url")?.takeIf { it.startsWith("http") },
        ).distinct()
        if (urls.isEmpty()) throw RuntimeException("番茄 playinfo 未返回可播放地址（toneId=${ref.toneId} itemId=${ref.itemId}）")
        val spade = v1?.optString("spade_a").orEmpty().ifBlank { first.optString("spade_a") }
            .ifBlank { encInfo?.optString("spade_a").orEmpty() }
            .ifBlank { first.optString("encryption_key") }
        val encrypted = first.optBoolean("is_encrypt", false) || spade.isNotBlank()
        val chosen = Track(urls, spade, encrypted)

        var raw: ByteArray? = null
        var lastErr: String? = null
        for (u in chosen.urls) {
            val r = runCatching { downloadBytes(u) }
            if (r.isSuccess && r.getOrNull()?.isNotEmpty() == true) {
                raw = r.getOrNull(); break
            }
            lastErr = r.exceptionOrNull()?.message ?: "下载失败"
        }
        val audioBytes = raw ?: throw RuntimeException("番茄音频下载失败：${lastErr ?: "无可用 CDN"}")
        val plain = if (chosen.encrypted) {
            if (chosen.spade.isBlank()) throw RuntimeException("番茄音频标记为加密但缺少解密密钥")
            decryptM4a(audioBytes, spadeKey(chosen.spade))
        } else {
            audioBytes
        }
        // 明文流按实际字节特征/URL 决定扩展名，避免 mp3 被误存成 .m4a
        val isMp3 = plain.size > 3 && (String(plain, 0, 3, Charsets.US_ASCII) == "ID3" ||
            (plain[0] == 0xFF.toByte() && (plain[1].toInt() and 0xE0) == 0xE0))
        val ext = when {
            isMp3 -> "mp3"
            chosen.urls.first().substringBefore('?').endsWith(".mp3", ignoreCase = true) -> "mp3"
            else -> "m4a"
        }
        val outFile = File(dir, "$baseName.$ext")
        dir.mkdirs()
        val tmp = File(dir, "$baseName.$ext.tmp")
        tmp.writeBytes(plain)
        if (!tmp.renameTo(outFile)) { outFile.writeBytes(plain); tmp.delete() }
        ChapterContent(title = "", text = fileUri(outFile), images = emptyList(), nextUrl = "")
    }

    private fun fileUri(file: File): String = "file://" + file.absolutePath

    private fun downloadBytes(url: String): ByteArray {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 60000
            instanceFollowRedirects = true
            // 音频 CDN 带 com.dragon.read UA/Referer 会 403；裸请求或浏览器 UA 才能下
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Accept-Encoding", "identity")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw RuntimeException("下载 HTTP $code")
            return conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    /** 清理旧的音频缓存（按天数）——暂不自动调用。 */
    fun clearCache() {
        audioCacheDir?.listFiles()?.forEach { it.delete() }
    }
}
