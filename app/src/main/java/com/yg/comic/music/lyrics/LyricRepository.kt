package com.yg.comic.music.lyrics

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import com.yg.comic.music.kugou.KugouConceptClient
import com.yg.comic.music.kugou.KugouSong
import com.yg.comic.music.kugou.KugouTrackCodec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Response
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * 370 歌词仓库：按优先级取歌词。
 *
 *  本地同名 .lrc（SAF，同目录优先 → 子目录递归） → 网络缓存 → AMLL → 网易云 YRC → 酷狗 KRC
 *
 * **本地优先铁律（370）**：每次 load 先找本地 .lrc；本地命中直接返回，不看网络缓存、不发网络请求。
 * 只有本地确实找不到，才读磁盘/内存里的网络缓存，再走 AMLL → 网易 → 酷狗。
 *
 * 内存 LRU + 磁盘缓存（filesDir/lyrics_cache/<hash>.json，只有网络来源才落盘）。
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

    /**
     * 取歌词。key 用 trackUri 的 hash。
     * 370：先把「本地 .lrc」当作第一优先；本地未命中才看网络缓存/走网络。
     */
    suspend fun load(
        title: String,
        artist: String,
        durationMs: Long,
        trackUri: String,
        folderUri: String?,
    ): Result = withContext(Dispatchers.IO) {
        // 380：缓存 key 改为 trackUri 的 SHA-256，并写入 trackUri/标题/歌手校验；
        // 不再沿用 379 及之前的 hashCode 文件（旧缓存可能因本地 LRC 串歌被污染）。
        val key = cacheKey(trackUri)
        val tried = ArrayList<String>()
        // 听书章节不参与音乐歌词匹配：章节名/书名容易被歌词库误配成同名歌曲，
        // 听书队列即使被误开进歌词页也绝不联网搜歌、不显示别的歌的歌词。
        if (folderUri?.startsWith("audiobook:") == true) {
            return@withContext Result(null, listOf("audiobook_skip"))
        }

        // 0) 本地 .lrc 永远优先（不读网络缓存、不发网络请求）
        val local = try {
            findLocalLrc(trackUri, folderUri, artist)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            LocalLookupResult(null, "local_err:${e.javaClass.simpleName}")
        }
        local.text?.let { text ->
            val lines = LyricParser.fixLastLineEnd(parseLocal(text), durationMs)
            if (lines.isNotEmpty()) {
                val doc = LyricDocument(lines, LyricSourceKind.LOCAL_LRC, sourceTag = "local:${local.how}")
                synchronized(mem) { mem[key] = doc }
                return@withContext Result(doc, tried + "local")
            }
            tried.add("local_empty")
        } ?: tried.add(local.how)

        // 1) 网络缓存（只对网络来源生效；本地命中不走到这；旧格式/曲目身份不符直接丢弃）
        synchronized(mem) { mem[key] }?.let { d ->
            return@withContext Result(d, tried + "mem")
        }
        diskGet(key, trackUri)?.let { d ->
            synchronized(mem) { mem[key] = d }
            return@withContext Result(d, tried + "disk")
        }

        // 1.5) 酷狗概念版在线曲目：直接用精确 hash + album_audio_id 取官方歌词，避免同名误配
        if (KugouTrackCodec.isKugouUri(trackUri)) {
            val ref = KugouTrackCodec.decode(trackUri)
            if (ref != null) {
                val exact = netTry {
                    val song = KugouSong(
                        hash = ref.hash,
                        albumAudioId = ref.albumAudioId,
                        mixSongId = ref.mixSongId,
                        title = title,
                        artist = artist,
                        album = "",
                        durationMs = if (durationMs > 0L) durationMs else ref.durationMs,
                        coverUrl = ref.coverUrl,
                    )
                    KugouConceptClient.get(context).lyricText(song)
                }
                if (!exact.isNullOrBlank()) {
                    val kLines = LyricParser.fixLastLineEnd(LyricParser.parseLrc(exact), durationMs)
                    if (kLines.isNotEmpty()) {
                        val doc = LyricDocument(kLines, LyricSourceKind.KUGOU_LRC, sourceTag = "kugou_exact")
                        save(key, doc, trackUri, title, artist)
                        return@withContext Result(doc, tried + "kugou_exact")
                    }
                }
            }
            tried.add("kugou_exact")
        }

        // 2) AMLL
        netTry { fetchAmll(title, artist, durationMs) }?.let { ttml ->
            val lines = LyricParser.fixLastLineEnd(LyricParser.parseTtml(ttml), durationMs)
            if (lines.isNotEmpty()) {
                val doc = LyricDocument(lines, LyricSourceKind.AMLL)
                save(key, doc, trackUri, title, artist)
                return@withContext Result(doc, tried + "amll")
            }
        }
        tried.add("amll")

        // 3) 网易
        netTry { fetchNetease(title, artist, durationMs) }?.let { (yrc, lrc) ->
            val yLines = if (yrc.isNullOrBlank()) emptyList() else LyricParser.fixLastLineEnd(LyricParser.parseYrc(yrc), durationMs)
            if (yLines.isNotEmpty()) {
                val doc = LyricDocument(yLines, LyricSourceKind.NETEASE_YRC)
                save(key, doc, trackUri, title, artist)
                return@withContext Result(doc, tried + "netease_yrc")
            }
            val lLines = if (lrc.isNullOrBlank()) emptyList() else LyricParser.fixLastLineEnd(LyricParser.parseLrc(lrc), durationMs)
            if (lLines.isNotEmpty()) {
                val doc = LyricDocument(lLines, LyricSourceKind.NETEASE_LRC)
                save(key, doc, trackUri, title, artist)
                return@withContext Result(doc, tried + "netease_lrc")
            }
        }
        tried.add("netease")

        // 4) 酷狗 KRC，失败走 lrc
        netTry { fetchKugou(title, artist, durationMs) }?.let { (krcPlain, lrcText) ->
            if (!krcPlain.isNullOrBlank()) {
                val kLines = LyricParser.fixLastLineEnd(LyricParser.parseKrc(krcPlain), durationMs)
                if (kLines.isNotEmpty()) {
                    val doc = LyricDocument(kLines, LyricSourceKind.KUGOU_KRC)
                    save(key, doc, trackUri, title, artist)
                    return@withContext Result(doc, tried + "kugou_krc")
                }
            }
            if (!lrcText.isNullOrBlank()) {
                val lLines = LyricParser.fixLastLineEnd(LyricParser.parseLrc(lrcText), durationMs)
                if (lLines.isNotEmpty()) {
                    val doc = LyricDocument(lLines, LyricSourceKind.KUGOU_LRC)
                    save(key, doc, trackUri, title, artist)
                    return@withContext Result(doc, tried + "kugou_lrc")
                }
            }
        }
        tried.add("kugou")

        Result(null, tried)
    }

    /** 380：吞异常但不吞协程取消，避免快速切歌时旧请求继续跑完覆盖新歌。 */
    private suspend fun <T> netTry(block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    }

    private fun cacheKey(trackUri: String): String = runCatching {
        MessageDigest.getInstance("SHA-256")
            .digest(trackUri.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }.getOrElse { trackUri.hashCode().toString() }

    private fun parseLocal(text: String): List<LyricLine> {
        return if (text.contains("<tt")) LyricParser.parseTtml(text)
        else if (Regex("""^\[\d+,\d+]""").containsMatchIn(text.trim())) LyricParser.parseAuto(text)
        else LyricParser.parseLrc(text)
    }

    // ---------- 本地 .lrc ----------

    data class LocalLookupResult(val text: String?, val how: String)

    /**
     * 本地 .lrc 查找（370 重写）。
     *
     * 1. 先推「歌曲同目录」：document uri → 父目录（DocumentsContract.buildChildDocumentsUriUsingTree）
     *    在它 listFiles 里按 [LyricMatch.localLrcMatchLevel] 匹配（2 精确同名 → 1 宽松）。
     * 2. 再在 folderUri（scan 时记的是 treeUri 字符串）里 BFS 递归找（限深 4，限查 2000 条目），
     *    优先同层精确同名，最后任一目录里匹配。
     * 3. 读到的字节用 [LyricMatch.decodeLocalLrc]（UTF-8 / UTF-16 BOM / GBK）。
     */
    private fun findLocalLrc(trackUri: String, folderUri: String?, artist: String = ""): LocalLookupResult {
        val u = Uri.parse(trackUri)
        if (u.scheme == "kugou") return LocalLookupResult(null, "local_online_skip")
        val seg = u.lastPathSegment
        val base = LyricMatch.localBaseName(seg)
        if (base.isEmpty()) return LocalLookupResult(null, "local_nofile")

        // (0) 应用私有目录的下载曲目：file:// 同目录 <hash>.lrc 直接读，不走 SAF。
        if (u.scheme == "file") {
            val audio = u.path?.takeIf { it.isNotBlank() }?.let(::File)
            val dir = audio?.parentFile
            if (audio != null && dir != null && dir.isDirectory) {
                val candidates = dir.listFiles { f -> f.isFile && f.name.endsWith(".lrc", ignoreCase = true) }
                    ?.toList().orEmpty()
                val best = candidates.firstOrNull { it.name.equals("$base.lrc", ignoreCase = true) }
                    ?: candidates.maxByOrNull { LyricMatch.localLrcMatchLevel(base, it.name, artist) }
                        ?.takeIf { LyricMatch.localLrcMatchLevel(base, it.name, artist) > 0 }
                val text = best?.let { f ->
                    runCatching { LyricMatch.decodeLocalLrc(f.readBytes()) }.getOrNull()
                }?.takeIf { it.isNotBlank() }
                if (text != null) return LocalLookupResult(text, "file_sibling")
            }
        }

        // (a) 同目录优先（document uri 的父目录）
        val siblings = runCatching { listSiblingDocs(u) }.getOrNull() ?: emptyList()
        val direct = pickBest(siblings, base, artist)
        if (direct != null) {
            val text = readLrcText(direct)
            if (text != null) return LocalLookupResult(text, "sibling")
        }

        // (b) treeUri 递归 BFS（有深度 / 条目保护）
        val treeUri = folderUri?.let { runCatching { Uri.parse(it) }.getOrNull() }
        if (treeUri != null) {
            val root = runCatching { DocumentFile.fromTreeUri(context, treeUri) }.getOrNull()
            if (root != null) {
                val hit = bfsFindLrc(root, base, artist)
                if (hit != null) {
                    val text = readLrcText(hit)
                    if (text != null) return LocalLookupResult(text, "tree")
                }
            }
        }
        return LocalLookupResult(null, "local_notfound")
    }

    /** document uri → 兄弟目录 uri（看 document id 是不是 "tree/…/doc/…" 形式，取同一 tree 的父目录）。 */
    private fun parentDirUri(trackUri: Uri): Uri? {
        // DocumentFile 在 SAF 下：children 文档 id 形如 "primary:Music/sub/歌.mp3"
        val docId = runCatching { DocumentsContract.getDocumentId(trackUri) }.getOrNull() ?: return null
        val slash = docId.lastIndexOf('/')
        if (slash <= 0) return null
        val parentDocId = docId.substring(0, slash)
        return runCatching {
            DocumentsContract.buildDocumentUriUsingTree(trackUri, parentDocId)
        }.getOrNull()
    }

    /** 把「父目录 document uri」转成 DocumentFile；DocumentFile.fromTreeUri 只认 tree uri，这里用 buildDocumentUriUsingTree 的副本尝试。 */
    private fun listSiblingDocs(trackUri: Uri): List<DocumentFile> {
        val parentUri = parentDirUri(trackUri) ?: return emptyList()
        // SAF 的 children 需要 tree uri；从 trackUri 里取 tree 部分
        val treeId = runCatching { DocumentsContract.getTreeDocumentId(trackUri) }.getOrNull()
        return runCatching {
            if (treeId != null) {
                val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(trackUri, parentUri.lastPathSegment!!)
                val cur = context.contentResolver.query(childrenUri, null, null, null, null)
                val out = ArrayList<DocumentFile>()
                cur?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getString(0)
                        val nm = c.getString(1)
                        val uri = DocumentsContract.buildDocumentUriUsingTree(trackUri, id)
                        // 只收 .lrc 候选（省内存 / 省 IO）
                        if (nm != null && nm.endsWith(".lrc", ignoreCase = true)) {
                            out.add(DocumentFile.fromSingleUri(context, uri) ?: continue)
                        }
                    }
                }
                out
            } else emptyList()
        }.getOrNull() ?: emptyList()
    }

    /**
     * 373：同分时按 artist 匹配优先。
     * 候选文件名（去扩展名）包含 artist（忽略大小写）→ 返回 true。
     */
    private fun artistMatches(candidateName: String?, artist: String): Boolean {
        val a = artist.trim().lowercase()
        if (a.isEmpty()) return false
        val n = (candidateName ?: "").lowercase()
        return n.contains(a)
    }

    private fun pickBest(files: List<DocumentFile>, base: String, artist: String = ""): DocumentFile? {
        var best: DocumentFile? = null
        var bestLevel = 0
        var bestArtist = false
        for (f in files) {
            if (!f.isFile) continue
            val lvl = LyricMatch.localLrcMatchLevel(base, f.name, artist)
            val am = artistMatches(f.name, artist)
            // level 高者优先；同级时 artist 命中者优先
            if (lvl > bestLevel || (lvl == bestLevel && lvl > 0 && am && !bestArtist)) {
                bestLevel = lvl
                best = f
                bestArtist = am
                if (lvl == 2 && am) break
            }
        }
        return best
    }

    /** BFS 递归（限深 4，限查 2000 条目），找 .lrc。 */
    private fun bfsFindLrc(root: DocumentFile, base: String, artist: String = ""): DocumentFile? {
        var visited = 0
        val queue = ArrayDeque<Pair<DocumentFile, Int>>()
        queue.add(root to 0)
        var fallback: DocumentFile? = null
        var fallbackArtist = false
        while (queue.isNotEmpty()) {
            val (dir, depth) = queue.removeFirst()
            val children = runCatching { dir.listFiles() }.getOrNull() ?: continue
            for (f in children) {
                visited++
                if (visited > 2000) return fallback
                if (f.isDirectory) {
                    if (depth + 1 < 4) queue.add(f to depth + 1)
                } else if (f.isFile) {
                    val lvl = LyricMatch.localLrcMatchLevel(base, f.name, artist)
                    if (lvl == 2) return f
                    if (lvl == 1) {
                        val am = artistMatches(f.name, artist)
                        if (fallback == null || (am && !fallbackArtist)) {
                            fallback = f
                            fallbackArtist = am
                        }
                    }
                }
            }
        }
        return fallback
    }

    private fun readLrcText(f: DocumentFile): String? {
        val bytes = runCatching {
            context.contentResolver.openInputStream(f.uri)?.use { it.readBytes() }
        }.getOrNull() ?: return null
        val text = LyricMatch.decodeLocalLrc(bytes) ?: return null
        return text.takeIf { it.isNotBlank() }
    }

    // ---------- 网络（可取消） ----------

    private suspend fun getText(url: String, referer: String? = null): String? = suspendCancellableCoroutine { cont ->
        val rb = Request.Builder().url(url).get().header("User-Agent", UA)
        if (referer != null) rb.header("Referer", referer)
        val call = client.newCall(rb.build())
        cont.invokeOnCancellation { runCatching { call.cancel() } }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: java.io.IOException) {
                if (cont.isActive) cont.resume(null)
            }

            override fun onResponse(call: Call, response: Response) {
                val text = runCatching {
                    response.use { r -> if (r.isSuccessful) r.body?.string() else null }
                }.getOrNull()
                if (cont.isActive) cont.resume(text)
            }
        })
    }

    private suspend fun postJson(url: String, form: String, referer: String): String? = suspendCancellableCoroutine { cont ->
        val body = form.toRequestBody("application/x-www-form-urlencoded".toMediaType())
        val rb = Request.Builder().url(url).post(body)
            .header("User-Agent", UA)
            .header("Referer", referer)
            .header("Cookie", "appver=2.0.2; os=pc;")
        val call = client.newCall(rb.build())
        cont.invokeOnCancellation { runCatching { call.cancel() } }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: java.io.IOException) {
                if (cont.isActive) cont.resume(null)
            }

            override fun onResponse(call: Call, response: Response) {
                val text = runCatching {
                    response.use { r -> if (r.isSuccessful) r.body?.string() else null }
                }.getOrNull()
                if (cont.isActive) cont.resume(text)
            }
        })
    }

    private suspend fun fetchAmll(title: String, artist: String, durationMs: Long): String? {
        val q = if (artist.isBlank()) title else "$title $artist"
        val url = "https://api.amll.dev/v1/lyrics/search?q=" + java.net.URLEncoder.encode(q, "UTF-8")
        val body = getText(url) ?: return null
        val root = json.parseToJsonElement(body).jsonObject
        val items = (root["data"]?.jsonObject?.get("items") as? JsonArray) ?: return null
        var bestId: String? = null
        var bestScore = Int.MIN_VALUE
        for (it in items) {
            val o = it.jsonObject
            val names = (o["musicNames"] as? JsonArray)?.mapNotNull { x -> (x as? JsonPrimitive)?.contentOrNull } ?: emptyList()
            val artists2 = (o["artistNames"] as? JsonArray)?.mapNotNull { x -> (x as? JsonPrimitive)?.contentOrNull } ?: emptyList()
            // AMLL 的 duration 字段（毫秒）；没有就 0
            val rd = ((o["duration"] ?: o["durationMs"]) as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L
            val rdMs = if (rd > 0 && rd < 10000) rd * 1000 else rd   // 秒 → 毫秒兜底
            val s = LyricMatch.scoreMatch(title, artist, names.joinToString("/"), artists2.joinToString("/"), rdMs, durationMs)
            val id = (o["id"] as? JsonPrimitive)?.contentOrNull
            if (id != null && s > bestScore) {
                bestScore = s
                bestId = id
            }
        }
        val id = bestId ?: return null
        if (!LyricMatch.isAcceptable(bestScore)) return null
        val get = getText("https://api.amll.dev/v1/lyrics/get?id=$id") ?: return null
        val g = json.parseToJsonElement(get).jsonObject
        val data = g["data"]?.jsonObject ?: return null
        return (data["lyrics"] as? JsonPrimitive)?.contentOrNull
    }

    private suspend fun fetchNetease(title: String, artist: String, durationMs: Long): Pair<String?, String?>? {
        val kw = if (artist.isBlank()) title else "$title $artist"
        val form = "s=${java.net.URLEncoder.encode(kw, "UTF-8")}&type=1&offset=0&limit=10"
        val sb = postJson("https://music.163.com/api/cloudsearch/pc", form, "https://music.163.com") ?: return null
        val root = json.parseToJsonElement(sb).jsonObject
        val songs = root["result"]?.jsonObject?.get("songs") as? JsonArray ?: return null
        var bestId: Long? = null
        var bestScore = Int.MIN_VALUE
        for (s in songs) {
            val o = s.jsonObject
            val nm = (o["name"] as? JsonPrimitive)?.contentOrNull ?: continue
            val ar = (o["ar"] as? JsonArray)?.joinToString("/") { (it.jsonObject["name"] as? JsonPrimitive)?.contentOrNull ?: "" } ?: ""
            val dt = (o["dt"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L
            val id = (o["id"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: continue
            val sc = LyricMatch.scoreMatch(title, artist, nm, ar, dt, durationMs)
            if (sc > bestScore) { bestScore = sc; bestId = id }
        }
        val id = bestId ?: return null
        if (!LyricMatch.isAcceptable(bestScore)) return null
        val lyricJson = getText(
            "https://music.163.com/api/song/lyric?id=$id&lv=-1&tv=-1&yv=-1",
            referer = "https://music.163.com",
        ) ?: return null
        val lr = json.parseToJsonElement(lyricJson).jsonObject
        val lrc = (lr["lrc"]?.jsonObject?.get("lyric") as? JsonPrimitive)?.contentOrNull
        val yrc = (lr["yrc"]?.jsonObject?.get("lyric") as? JsonPrimitive)?.contentOrNull
        return yrc to lrc
    }

    private suspend fun fetchKugou(title: String, artist: String, durMs: Long): Pair<String?, String?>? {
        val kw = if (artist.isBlank()) title else "$title $artist"
        val su = "https://songsearch.kugou.com/song_search_v2?keyword=" +
            java.net.URLEncoder.encode(kw, "UTF-8") + "&platform=WebFilter&page=1&pagesize=5"
        val sbody = getText(su) ?: return null
        val lists = json.parseToJsonElement(sbody).jsonObject["data"]?.jsonObject?.get("lists") as? JsonArray ?: return null
        var hash: String? = null
        var best = Int.MIN_VALUE
        for (l in lists) {
            val o = l.jsonObject
            val fn = (o["FileName"] as? JsonPrimitive)?.contentOrNull ?: ""
            val sn = (o["SingerName"] as? JsonPrimitive)?.contentOrNull ?: ""
            val h = (o["FileHash"] as? JsonPrimitive)?.contentOrNull ?: continue
            // Kugou duration 字段是「Duration」秒
            val dsec = (o["Duration"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L
            val sc = LyricMatch.scoreMatch(title, artist, fn, sn, dsec * 1000, durMs)
            if (sc > best) { best = sc; hash = h }
        }
        val h = hash ?: return null
        if (!LyricMatch.isAcceptable(best)) return null
        val cbody = getText("https://lyrics.kugou.com/search?ver=1&man=yes&client=pc&hash=$h") ?: return null
        val cands = json.parseToJsonElement(cbody).jsonObject["candidates"] as? JsonArray ?: return null
        val c = cands.firstOrNull()?.jsonObject ?: return null
        val id = (c["id"] as? JsonPrimitive)?.contentOrNull ?: return null
        val ak = (c["accesskey"] as? JsonPrimitive)?.contentOrNull ?: return null

        val kjson = getText(
            "https://lyrics.kugou.com/download?ver=1&client=pc&id=$id&accesskey=$ak&fmt=krc&charset=utf8",
            referer = "https://www.kugou.com/",
        )
        var krcPlain: String? = null
        if (kjson != null) {
            val content = runCatching { json.parseToJsonElement(kjson).jsonObject["content"]?.jsonPrimitive?.contentOrNull }.getOrNull()
            if (content != null) krcPlain = LyricParser.decryptKrc(content)
        }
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

    // ---------- 磁盘缓存 ----------

    private fun cacheFile(key: String): File {
        val dir = File(context.filesDir, "lyrics_cache").apply { mkdirs() }
        return File(dir, "$key.json")
    }

    private fun diskGet(key: String, trackUri: String): LyricDocument? {
        val f = cacheFile(key)
        if (!f.exists()) return null
        return runCatching {
            val o = json.parseToJsonElement(f.readText()).jsonObject
            // 380：缓存必须带同一条 trackUri，旧文件（无此字段）或撞 key 的其它曲目都丢弃。
            val cachedUri = o["trackUri"]?.jsonPrimitive?.contentOrNull ?: return null
            if (cachedUri != trackUri) return null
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

    private fun save(key: String, doc: LyricDocument, trackUri: String, title: String, artist: String) {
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
            cacheFile(key).writeText(
                "{\"trackUri\":${JsonPrimitive(trackUri)},\"title\":${JsonPrimitive(title)}," +
                    "\"artist\":${JsonPrimitive(artist)},\"source\":\"${doc.source.name}\",\"lines\":$linesJson}"
            )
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
