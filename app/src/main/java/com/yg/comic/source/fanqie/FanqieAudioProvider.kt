package com.yg.comic.source.fanqie

import com.yg.comic.source.BookDetail
import com.yg.comic.source.ChapterContent
import com.yg.comic.source.ParseResult
import com.yg.comic.source.SearchBook
import com.yg.comic.source.SourceChapter
import com.yg.comic.source.SourceProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Base64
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
 * bookUrl 约定：`fya:<audioBookId>`；chapterUrl 约定：`fya:<audioBookId>-<itemId>`。
 * chapter content 的 text 约定：解密后写到本地缓存的 `file://` 地址（MediaPlayer 直接可播）。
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

    /** 拼接音频缓存的根目录，在 YGComicApp.onCreate 里赋值（应用 cacheDir）。 */
    @Volatile
    var audioCacheDir: File? = null

    // ---------- 基础工具 ----------

    /** `fya:<audioBookId>` → audioBookId */
    private fun audioBookIdOf(url: String): String =
        url.trim().removePrefix("fya:").trim().trim('/')

    /** `fya:<audioBookId>-<itemId>` → itemId（itemId 里不会出现 '-'） */
    private fun itemIdOf(chapterUrl: String): String {
        val s = chapterUrl.trim().removePrefix("fya:").trim()
        val i = s.lastIndexOf('-')
        return if (i >= 0) s.substring(i + 1) else s
    }

    private fun get(url: String, ua: String = UA): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 25000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", ua)
            setRequestProperty("Referer", "$HOST/")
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
        return out
    }

    // ---------- 接口结果解析 ----------

    /** toneinfo 响应 → 该 box 里 book_type=="1" 且 first_chapter_item_id 非空的 book_info。 */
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

    private fun toneinfoUrl(bookId: String): String =
        "$API5/reading/bookapi/audio/toneinfo/?aid=1967&app_name=novelapp&device_platform=android" +
            "&version_code=61532&book_id=${URLEncoder.encode(bookId, "UTF-8")}"

    // ---------- Provider 实现 ----------

    override fun parse(sourceJson: String): ParseResult = try {
        val obj = JSONObject(sourceJson)
        ParseResult(
            ok = true,
            name = obj.optString("bookSourceName"),
            url = obj.optString("bookSourceUrl"),
            hasSearch = true,
            hasExplore = obj.optString("exploreUrl", "").isNotBlank(),
        )
    } catch (e: Exception) {
        ParseResult(ok = false, error = e.message ?: "解析失败")
    }

    /**
     * 听书搜索：没有原生音频搜索接口 → 用番茄小说搜索拿小说 book_id →
     * 逐本 toneinfo(小说 book_id) 取其 audio_tones[].abook_id（音频书 id）。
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
            val tones = ti.optJSONObject("data")?.optJSONArray("audio_tones") ?: continue
            val bookInfo = pickAudioBookInfo(ti)
            for (j in 0 until tones.length()) {
                val t = tones.optJSONObject(j) ?: continue
                val abookId = t.optString("abook_id").ifBlank { continue }
                out.add(
                    SearchBook(
                        name = bookInfo?.optString("book_name")?.ifBlank { null } ?: o.optString("book_name"),
                        author = bookInfo?.optString("author").orEmpty().ifBlank { o.optString("author") },
                        kind = o.optString("category"),
                        wordCount = bookInfo?.optString("serial_count").orEmpty(),
                        lastChapter = bookInfo?.optString("last_chapter_title").orEmpty(),
                        intro = bookInfo?.optString("abstract").orEmpty().ifBlank { o.optString("book_abstract") },
                        coverUrl = bookInfo?.optString("thumb_url").orEmpty().ifBlank { o.optString("thumb_url") },
                        bookUrl = "fya:$abookId",
                        sourceName = displayName,
                        sourceUrl = HOST,
                    ),
                )
            }
        }
        out
    }

    override fun explore(sourceJson: String, kindUrl: String, page: Int): Result<List<SearchBook>> =
        Result.success(emptyList())

    override fun detail(sourceJson: String, bookUrl: String): Result<BookDetail> = runCatching {
        val id = audioBookIdOf(bookUrl)
        val root = JSONObject(get(toneinfoUrl(id)))
        val b = pickAudioBookInfo(root) ?: throw RuntimeException("详情为空")
        val name = b.optString("book_name")
        if (name.isBlank()) throw RuntimeException("详情为空")
        BookDetail(
            name = name,
            author = b.optString("author"),
            kind = b.optString("genre"),
            wordCount = b.optString("serial_count"),
            lastChapter = b.optString("last_chapter_title"),
            intro = b.optString("abstract"),
            coverUrl = b.optString("thumb_url").ifBlank { b.optString("thumb_uri") },
            tocUrl = "fya:$id",
        )
    }

    override fun toc(sourceJson: String, tocUrl: String): Result<List<SourceChapter>> = runCatching {
        val id = audioBookIdOf(tocUrl)
        val root = JSONObject(get("$HOST/api/reader/directory/detail?bookId=$id"))
        val d = root.optJSONObject("data") ?: throw RuntimeException("目录为空")
        val vols = d.optJSONArray("chapterListWithVolume") ?: JSONArray()
        val out = ArrayList<SourceChapter>()
        for (vi in 0 until vols.length()) {
            val vol = vols.optJSONArray(vi) ?: continue
            for (ci in 0 until vol.length()) {
                val o = vol.optJSONObject(ci) ?: continue
                val itemId = o.optString("itemId")
                out.add(
                    SourceChapter(
                        title = o.optString("title"),
                        url = "fya:$id-$itemId",
                        isVip = o.optBoolean("isChapterLock", false) || o.optInt("needPay", 0) != 0,
                    ),
                )
            }
        }
        out
    }

    /**
     * 取一章的音频地址：playinfo → 下载加密 m4a → CENC-CTR 解密 → 写到 cacheDir → 返回 file:// URL。
     * 已解密的文件存在直接复用（同一章不重复下载）。
     */
    override fun content(sourceJson: String, chapterUrl: String): Result<ChapterContent> = runCatching {
        val itemId = itemIdOf(chapterUrl)
        if (itemId.isBlank()) throw RuntimeException("没有章节 id")
        val dir = audioCacheDir ?: throw RuntimeException("音频缓存目录未初始化")
        val outFile = File(dir, "fy_audio_$itemId.m4a")
        if (outFile.isFile && outFile.length() > 0) {
            return@runCatching ChapterContent(title = "", text = outFile.toURI().toString(), images = emptyList(), nextUrl = "")
        }
        val playUrl = "$READING/reading/reader/audio/playinfo/?tone_id=0&item_ids=$itemId&aid=1967"
        val root = JSONObject(get(playUrl))
        val d = root.optJSONArray("data")?.optJSONObject(0) ?: throw RuntimeException("playinfo 空")
        val url0 = d.optString("main_url")
        if (url0.isBlank()) throw RuntimeException("没有音频地址")
        val vm = d.optString("video_model")
        val v1 = if (vm.isNotBlank()) {
            runCatching {
                JSONObject(vm).optJSONObject("video_list")?.optJSONObject("video_1")
            }.getOrNull()
        } else null
        val spade = v1?.optString("spade_a").orEmpty().ifBlank { d.optString("encryption_key") }
        val enc = v1?.optString("encrypt", "false") == "true" || d.optBoolean("is_encrypt", false)
        val raw = downloadBytes(url0)
        val plain = if (enc && spade.isNotBlank()) decryptM4a(raw, spadeKey(spade)) else raw
        dir.mkdirs()
        val tmp = File(dir, "fy_audio_$itemId.m4a.tmp")
        tmp.writeBytes(plain)
        if (!tmp.renameTo(outFile)) { outFile.writeBytes(plain); tmp.delete() }
        ChapterContent(title = "", text = outFile.toURI().toString(), images = emptyList(), nextUrl = "")
    }

    private fun downloadBytes(url: String): ByteArray {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 60000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", UA)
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
