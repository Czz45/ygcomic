package com.yg.comic.music.lyrics

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 369 歌词仓库：按优先级取歌词。
 *
 *  本地同名 .lrc（SAF，同目录同曲名） → AMLL → 网易云 YRC（无逐词则 LRC） → 酷狗 KRC（失败则 lrc）
 *
 * 内存 LRU + 磁盘缓存（filesDir/lyrics_cache/<hash>.json），同一首歌不重复联网。
 * 也负责封面缩略图（64×64 模糊位图）与主色板的一览缓存。
 */
class LyricRepository(private val context: Context) {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(14, TimeUnit.SECONDS)
        .build()

    private val mem = object : LinkedHashMap<String, LyricDocument>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LyricDocument>?): Boolean = size > 24
    }

    data class Result(
        val doc: LyricDocument?,
        val tried: List<String> = emptyList(),
    )

    /** 取歌词。key 用 trackUri 的 hash。 */
    suspend fun load(
        title: String,
        artist: String,
        durationMs: Long,
        trackUri: String,
        folderUri: String?,
    ): Result = withContext(Dispatchers.IO) {
        val key = trackUri.hashCode().toString()
        synchronized(mem) { mem[key] }?.let { return@withContext Result(it, listOf("mem")) }

        // 磁盘缓存
        diskGet(key)?.let { d ->
            synchronized(mem) { mem[key] = d }
            return@withContext Result(d, listOf("disk"))
        }

        val tried = ArrayList<String>()

        // 1) 本地同目录同名 .lrc
        runCatching { findLocalLrc(trackUri, folderUri) }.getOrNull()?.let { text ->
            val lines = parseLocal(text)
            if (lines.isNotEmpty()) {
                val doc = LyricDocument(lines, LyricSourceKind.LOCAL_LRC)
                save(key, doc)
                return@withContext Result(doc, tried + "local")
            }
        }
        tried.add("local")

        // 2) AMLL
        runCatching { fetchAmll(title, artist) }.getOrNull()?.let { ttml ->
            val lines = LyricParser.parseTtml(ttml)
            if (lines.isNotEmpty()) {
                val doc = LyricDocument(lines, LyricSourceKind.AMLL)
                save(key, doc)
                return@withContext Result(doc, tried + "amll")
            }
        }
        tried.add("amll")

        // 3) 网易
        runCatching { fetchNetease(title, artist) }.getOrNull()?.let { (yrc, lrc) ->
            val yLines = if (yrc.isNullOrBlank()) emptyList() else LyricParser.parseYrc(yrc)
            if (yLines.isNotEmpty()) {
                val doc = LyricDocument(yLines, LyricSourceKind.NETEASE_YRC)
                save(key, doc)
                return@withContext Result(doc, tried + "netease_yrc")
            }
            val lLines = if (lrc.isNullOrBlank()) emptyList() else LyricParser.parseLrc(lrc)
            if (lLines.isNotEmpty()) {
                val doc = LyricDocument(lLines, LyricSourceKind.NETEASE_LRC)
                save(key, doc)
                return@withContext Result(doc, tried + "netease_lrc")
            }
        }
        tried.add("netease")

        // 4) 酷狗 KRC，失败走 lrc
        runCatching { fetchKugou(title, artist, durationMs) }.getOrNull()?.let { (krcPlain, lrcText) ->
            if (!krcPlain.isNullOrBlank()) {
                val kLines = LyricParser.parseKrc(krcPlain)
                if (kLines.isNotEmpty()) {
                    val doc = LyricDocument(kLines, LyricSourceKind.KUGOU_KRC)
                    save(key, doc)
                    return@withContext Result(doc, tried + "kugou_krc")
                }
            }
            if (!lrcText.isNullOrBlank()) {
                val lLines = LyricParser.parseLrc(lrcText)
                if (lLines.isNotEmpty()) {
                    val doc = LyricDocument(lLines, LyricSourceKind.KUGOU_LRC)
                    save(key, doc)
                    return@withContext Result(doc, tried + "kugou_lrc")
                }
            }
        }
        tried.add("kugou")

        Result(null, tried)
    }

    private fun parseLocal(text: String): List<LyricLine> {
        return if (text.contains("<tt")) LyricParser.parseTtml(text)
        else if (Regex("""^\[\d+,\d+]""").containsMatchIn(text.trim())) LyricParser.parseAuto(text)
        else LyricParser.parseLrc(text)
    }

    // ---------- 本地 .lrc ----------

    private fun findLocalLrc(trackUri: String, folderUri: String?): String? {
        val u = Uri.parse(trackUri)
        val name = u.lastPathSegment ?: return null
        val base = name.substringBeforeLast('.', name)
        val dirUri = folderUri?.let { Uri.parse(it) }
        // 同目录 DocumentFile 找 .lrc
        if (dirUri != null) {
            val dir = DocumentFile.fromTreeUri(context, dirUri)
            if (dir != null) {
                val hit = dir.listFiles().firstOrNull { f ->
                    f.isFile && (f.name ?: "").let { it.equals("$base.lrc", true) || it.equals("$base.LRC", true) }
                }
                if (hit != null) return runCatching {
                    context.contentResolver.openInputStream(hit.uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                }.getOrNull()
            }
        }
        return null
    }

    // ---------- AMLL ----------

    private fun getText(url: String, referer: String? = null): String? {
        val rb = Request.Builder().url(url).get().header("User-Agent", UA)
        if (referer != null) rb.header("Referer", referer)
        client.newCall(rb.build()).execute().use { r ->
            if (!r.isSuccessful) return null
            return r.body?.string()
        }
    }

    private fun fetchAmll(title: String, artist: String): String? {
        val q = if (artist.isBlank()) title else "$title $artist"
        val url = "https://api.amll.dev/v1/lyrics/search?" + "q=" + java.net.URLEncoder.encode(q, "UTF-8")
        val body = getText(url) ?: return null
        val root = json.parseToJsonElement(body).jsonObject
        val items = (root["data"]?.jsonObject?.get("items") as? JsonArray) ?: return null
        // 在候选里选最匹配标题的
        var bestId: String? = null
        var bestScore = -1
        for (it in items) {
            val o = it.jsonObject
            val names = (o["musicNames"] as? JsonArray)?.mapNotNull { x -> (x as? JsonPrimitive)?.contentOrNull } ?: emptyList()
            val artists2 = (o["artistNames"] as? JsonArray)?.mapNotNull { x -> (x as? JsonPrimitive)?.contentOrNull } ?: emptyList()
            val s = scoreMatch(title, artist, names.joinToString("/"), artists2.joinToString("/"), 0)
            val id = (o["id"] as? JsonPrimitive)?.contentOrNull
            if (id != null && s > bestScore) {
                bestScore = s
                bestId = id
            }
        }
        val id = bestId ?: return null
        if (bestScore < 30) return null
        val get = getText("https://api.amll.dev/v1/lyrics/get?id=$id") ?: return null
        val g = json.parseToJsonElement(get).jsonObject
        val data = g["data"]?.jsonObject ?: return null
        return (data["lyrics"] as? JsonPrimitive)?.contentOrNull
    }

    // ---------- 网易 ----------

    private fun postJson(url: String, form: String, referer: String): String? {
        val body = form.toRequestBody("application/x-www-form-urlencoded".toMediaType())
        val rb = Request.Builder().url(url).post(body)
            .header("User-Agent", UA)
            .header("Referer", referer)
            .header("Cookie", "appver=2.0.2; os=pc;")
        client.newCall(rb.build()).execute().use { r ->
            if (!r.isSuccessful) return null
            return r.body?.string()
        }
    }

    private fun fetchNetease(title: String, artist: String): Pair<String?, String?>? {
        val kw = if (artist.isBlank()) title else "$title $artist"
        val form = "s=${java.net.URLEncoder.encode(kw, "UTF-8")}&type=1&offset=0&limit=10"
        val sb = postJson("https://music.163.com/api/cloudsearch/pc", form, "https://music.163.com") ?: return null
        val root = json.parseToJsonElement(sb).jsonObject
        val songs = root["result"]?.jsonObject?.get("songs") as? JsonArray ?: return null
        var bestId: Long? = null
        var bestScore = -1000
        for (s in songs) {
            val o = s.jsonObject
            val nm = (o["name"] as? JsonPrimitive)?.contentOrNull ?: continue
            val ar = (o["ar"] as? JsonArray)?.joinToString("/") { (it.jsonObject["name"] as? JsonPrimitive)?.contentOrNull ?: "" } ?: ""
            val dt = (o["dt"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L
            val id = (o["id"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: continue
            val sc = scoreMatch(title, artist, nm, ar, dt)
            if (sc > bestScore) { bestScore = sc; bestId = id }
        }
        val id = bestId ?: return null
        if (bestScore < 20) return null
        val lyricJson = getText(
            "https://music.163.com/api/song/lyric?id=$id&lv=-1&tv=-1&yv=-1",
            referer = "https://music.163.com",
        ) ?: return null
        val lr = json.parseToJsonElement(lyricJson).jsonObject
        val lrc = (lr["lrc"]?.jsonObject?.get("lyric") as? JsonPrimitive)?.contentOrNull
        val yrc = (lr["yrc"]?.jsonObject?.get("lyric") as? JsonPrimitive)?.contentOrNull
        return yrc to lrc
    }

    // ---------- 酷狗 ----------

    private fun fetchKugou(title: String, artist: String, durMs: Long): Pair<String?, String?>? {
        val kw = if (artist.isBlank()) title else "$title $artist"
        val su = "https://songsearch.kugou.com/song_search_v2?keyword=" +
            java.net.URLEncoder.encode(kw, "UTF-8") + "&platform=WebFilter&page=1&pagesize=5"
        val sbody = getText(su) ?: return null
        val lists = json.parseToJsonElement(sbody).jsonObject["data"]?.jsonObject?.get("lists") as? JsonArray ?: return null
        var hash: String? = null
        var best = -1000
        for (l in lists) {
            val o = l.jsonObject
            val fn = (o["FileName"] as? JsonPrimitive)?.contentOrNull ?: ""
            val sn = (o["SingerName"] as? JsonPrimitive)?.contentOrNull ?: ""
            val h = (o["FileHash"] as? JsonPrimitive)?.contentOrNull ?: continue
            val sc = scoreMatch(title, artist, fn, sn, 0)
            if (sc > best) { best = sc; hash = h }
        }
        val h = hash ?: return null
        if (best < 20) return null
        val cbody = getText("https://lyrics.kugou.com/search?ver=1&man=yes&client=pc&hash=$h") ?: return null
        val cands = json.parseToJsonElement(cbody).jsonObject["candidates"] as? JsonArray ?: return null
        val c = cands.firstOrNull()?.jsonObject ?: return null
        val id = (c["id"] as? JsonPrimitive)?.contentOrNull ?: return null
        val ak = (c["accesskey"] as? JsonPrimitive)?.contentOrNull ?: return null

        // KRC
        val kjson = getText(
            "https://lyrics.kugou.com/download?ver=1&client=pc&id=$id&accesskey=$ak&fmt=krc&charset=utf8",
            referer = "https://www.kugou.com/",
        )
        var krcPlain: String? = null
        if (kjson != null) {
            val content = runCatching { json.parseToJsonElement(kjson).jsonObject["content"]?.jsonPrimitive?.contentOrNull }.getOrNull()
            if (content != null) krcPlain = LyricParser.decryptKrc(content)
        }
        // LRC 兜底
        val ljson = getText(
            "https://lyrics.kugou.com/download?ver=1&client=pc&id=$id&accesskey=$ak&fmt=lrc&charset=utf8",
            referer = "https://www.kugou.com/",
        )
        var lrcText: String? = null
        if (ljson != null) {
            val content = runCatching { json.parseToJsonElement(ljson).jsonObject["content"]?.jsonPrimitive?.contentOrNull }.getOrNull()
            if (content != null) {
                lrcText = runCatching { java.util.Base64.getDecoder().decode(content).toString(Charsets.UTF_8) }.getOrNull()
            }
        }
        return krcPlain to lrcText
    }

    // ---------- 打分 ----------

    private fun cleanTitle(s: String): String {
        var t = s.replace(Regex("""[（(【\[]([^）)\]】]*)[）)\]】]""")) { m ->
            val inner = m.groupValues[1].lowercase()
            if (listOf("live", "remix", "cover", "dj", "伴奏", "现场", "翻唱", "inst", "karaoke").any { inner.contains(it) }) " " else m.value
        }
        return t.replace(Regex("""\s+"""), " ").trim().lowercase()
    }

    private fun scoreMatch(qTitle: String, qArtist: String, rName: String, rArtist: String, rDur: Long): Int {
        val qt = cleanTitle(qTitle)
        val rt = cleanTitle(rName)
        var s = 0
        if (qt == rt) s += 50
        else if (rt.contains(qt) || qt.contains(rt)) s += 30
        else s -= 40
        val qa = qArtist.lowercase().trim()
        val ra = rArtist.lowercase().trim()
        if (qa.isNotEmpty() && ra.isNotEmpty()) {
            if (ra.contains(qa) || qa.contains(ra)) s += 40
            else {
                val toks = qa.split(' ', '/', ',', '、')
                if (toks.any { it.isNotBlank() && ra.contains(it) }) s += 20 else s -= 20
            }
        }
        return s
    }

    // ---------- 磁盘缓存 ----------

    private fun cacheFile(key: String): File {
        val dir = File(context.filesDir, "lyrics_cache").apply { mkdirs() }
        return File(dir, "$key.json")
    }

    private fun diskGet(key: String): LyricDocument? {
        val f = cacheFile(key)
        if (!f.exists()) return null
        return runCatching {
            val o = json.parseToJsonElement(f.readText()).jsonObject
            val src = LyricSourceKind.entries.firstOrNull { it.name == o["source"]?.jsonPrimitive?.contentOrNull } ?: return null
            val lines = ArrayList<LyricLine>()
            for (e in (o["lines"] as? JsonArray) ?: return null) {
                val lo = e.jsonObject
                val words = (lo["words"] as? JsonArray)?.map { w ->
                    val wo = w.jsonObject
                    LyricWord(
                        wo["s"]!!.jsonPrimitive.contentOrNull?.toLongOrNull() ?: 0L,
                        wo["d"]!!.jsonPrimitive.contentOrNull?.toLongOrNull() ?: 0L,
                        wo["t"]?.jsonPrimitive?.contentOrNull ?: "",
                    )
                } ?: emptyList()
                lines.add(LyricLine(
                    lo["b"]!!.jsonPrimitive.contentOrNull?.toLongOrNull() ?: 0L,
                    lo["e"]!!.jsonPrimitive.contentOrNull?.toLongOrNull() ?: 0L,
                    lo["t"]?.jsonPrimitive?.contentOrNull ?: "",
                    words,
                ))
            }
            LyricDocument(lines, src)
        }.getOrNull()
    }

    private fun save(key: String, doc: LyricDocument) {
        synchronized(mem) { mem[key] = doc }
        runCatching {
            val linesJson = buildString {
                append("[")
                doc.lines.forEachIndexed { i, l ->
                    if (i > 0) append(',')
                    append("{\"b\":").append(l.beginMs).append(",\"e\":").append(l.endMs)
                        .append(",\"t\":").append(JsonPrimitive(l.text).toString())
                    if (l.words.isNotEmpty()) {
                        append(",\"words\":[")
                        l.words.forEachIndexed { j, w ->
                            if (j > 0) append(',')
                            append("{\"s\":").append(w.startMs).append(",\"d\":").append(w.durMs)
                                .append(",\"t\":").append(JsonPrimitive(w.text).toString()).append("}")
                        }
                        append("]")
                    }
                    append("}")
                }
                append("]")
            }
            cacheFile(key).writeText("{\"source\":\"${doc.source.name}\",\"lines\":$linesJson}")
        }
    }

    // ---------- 封面缩略图 ----------

    /** 读音频内嵌封面的小缩略图（64×64）；失败返回 null。 */
    suspend fun loadCoverThumb(trackUri: String): android.graphics.Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(context, Uri.parse(trackUri))
                val bytes = r.embeddedPicture ?: return@runCatching null
                val bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    ?: return@runCatching null
                android.graphics.Bitmap.createScaledBitmap(bmp, 64, 64, true)
            } finally {
                runCatching { r.release() }
            }
        }.getOrNull()
    }

    companion object {
        const val UA = "Mozilla/5.0 (Linux; Android 16) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36"
    }
}
