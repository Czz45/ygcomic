package com.yg.comic.music.kugou

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit

class KugouException(message: String, val code: Int = 0) : Exception(message)

data class KugouQrTicket(val key: String, val imageDataUrl: String)

enum class KugouQrStatus { EXPIRED, WAITING, SCANNED, CONFIRMED, UNKNOWN }

data class KugouQrPoll(
    val status: KugouQrStatus,
    val token: String = "",
    val userId: String = "",
    val vipToken: String = "",
    val vipType: Int = 0,
    val nickname: String = "",
    val t1: String = "",
)

data class KugouSong(
    val hash: String,
    val albumAudioId: Long,
    val mixSongId: Long,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val coverUrl: String,
    val privilege: Int = 0,
    val payType: Int = 0,
) {
    val isPaid: Boolean get() = privilege > 0 || payType > 0
}

data class KugouSearchPage(val songs: List<KugouSong>, val total: Int, val page: Int)

data class KugouComment(
    val id: String,
    val userName: String,
    val avatarUrl: String,
    val content: String,
    val time: String,
    val likes: Int,
    val replyCount: Int,
)

data class KugouCommentPage(val total: Int, val items: List<KugouComment>)

data class KugouVipInfo(val active: Boolean, val expiry: String)

data class KugouResult(val status: Int, val errorCode: Int, val message: String) {
    val ok: Boolean get() = status == 1
}

/**
 * 酷狗概念版直连客户端（不走本地 Node 网关）。
 *
 * 已实现：扫码登录（概念版 appid=3116）、搜索、取播放地址（vip_token）、逐曲歌词、
 * 只读评论、VIP 到期查询、听歌领取与广告播放上报领取。
 */
class KugouConceptClient private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val store = KugouAuthStore.get(appContext)
    private val http = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(18, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .build()

    private val defaultUa = "Android15-1070-11083-46-0-DiscoveryDRADProtocol-wifi"
    private val downloadAudioExts = setOf("mp3", "flac", "m4a", "aac", "ogg", "opus", "wav")
    private val mediaJson = "application/json; charset=utf-8".toMediaType()
    private val mediaEmpty = "application/json".toMediaType()

    /** 服务端下发的临时 Cookie（t1/auth 等）。账号凭证始终以 KugouAuthStore 为准。 */
    private val cookieJar = LinkedHashMap<String, String>()
    private val cookieLock = Any()

    private data class KugouHttp(val json: JSONObject, val cookies: Map<String, String>)

    private fun mergeResponseCookies(cookies: Map<String, String>) {
        if (cookies.isEmpty()) return
        synchronized(cookieLock) {
            cookies.forEach { (k, v) -> if (v.isNotBlank()) cookieJar[k] = v }
        }
    }

    /** 退出或切换账号时清掉服务端临时 Cookie（t1/auth），账号凭证由 KugouAuthStore 管理。 */
    fun clearSessionCache() {
        synchronized(cookieLock) { cookieJar.clear() }
    }

    /** 串行化刷新登录，避免页面自动刷新与播放取流同时打 /v5/login_by_token 触发风控。 */
    private val refreshMutex = Mutex()

    @Volatile
    private var lastRefreshAttemptAt = 0L

    // ---------------------------------------------------------------- QR login

    suspend fun createQr(): KugouQrTicket = withContext(Dispatchers.IO) {
        val device = store.ensureDevice()
        val params = defaultParams(
            extra = linkedMapOf(
                "appid" to "1001",
                "type" to 1,
                "plat" to 4,
                "qrcode_txt" to "https://h5.kugou.com/apps/loginQRCode/html/index.html?appid=${KugouCrypto.APP_ID}&",
                "srcappid" to KugouCrypto.SRC_APP_ID,
            ),
            includeAuth = false,
        )
        val json = getJson("https://login-user.kugou.com", "/v2/qrcode", params, webSign = true)
        val data = json.optJSONObject("data") ?: json
        val key = data.optString("qrcode")
        if (key.isBlank()) throw KugouException(jsonErrorMessage(json, "获取登录二维码失败"))
        val dataUrl = data.optString("qrcode_img").takeIf { it.startsWith("data:image/") }
            ?: encodeQrDataUrl("https://h5.kugou.com/apps/loginQRCode/html/index.html?qrcode=$key")
        KugouQrTicket(key = key, imageDataUrl = dataUrl)
    }

    /** 兜底：与 KuGouMusicApi /login/qr/create 的扫码 URL 一致，用 ZXing 本地出 PNG。 */
    private fun encodeQrDataUrl(content: String): String {
        val matrix = com.google.zxing.qrcode.QRCodeWriter().encode(
            content,
            com.google.zxing.BarcodeFormat.QR_CODE,
            560,
            560,
        )
        val bitmap = android.graphics.Bitmap.createBitmap(matrix.width, matrix.height, android.graphics.Bitmap.Config.ARGB_8888)
        val pixels = IntArray(matrix.width * matrix.height)
        for (y in 0 until matrix.height) {
            val offset = y * matrix.width
            for (x in 0 until matrix.width) {
                pixels[offset + x] = if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
            }
        }
        bitmap.setPixels(pixels, 0, matrix.width, 0, 0, matrix.width, matrix.height)
        val out = ByteArrayOutputStream()
        bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
        val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        return "data:image/png;base64,$b64"
    }

    suspend fun pollQr(key: String): KugouQrPoll = withContext(Dispatchers.IO) {
        val device = store.ensureDevice()
        val params = defaultParams(
            extra = linkedMapOf(
                "plat" to 4,
                "appid" to KugouCrypto.APP_ID,
                "srcappid" to KugouCrypto.SRC_APP_ID,
                "qrcode" to key,
                "dev" to device.dev,
            ),
            includeAuth = false,
        )
        val res = performGet("https://login-user.kugou.com", "/v2/get_userinfo_qrcode", params, webSign = true)
        val json = res.json
        val data = json.optJSONObject("data") ?: JSONObject()
        val status = when (data.optInt("status", -1)) {
            0 -> KugouQrStatus.EXPIRED
            1 -> KugouQrStatus.WAITING
            2 -> KugouQrStatus.SCANNED
            4 -> KugouQrStatus.CONFIRMED
            else -> KugouQrStatus.UNKNOWN
        }
        if (status != KugouQrStatus.CONFIRMED) return@withContext KugouQrPoll(status)
        fun pick(name: String): String = data.optString(name).ifBlank { json.optString(name) }
        val vipType = data.optInt("vip_type", json.optInt("vip_type", res.cookies["vip_type"]?.toIntOrNull() ?: 0))
        KugouQrPoll(
            status = status,
            token = pick("token").ifBlank { res.cookies["token"].orEmpty() },
            userId = pick("userid").ifBlank { res.cookies["userid"].orEmpty() },
            vipToken = pick("vip_token").ifBlank { res.cookies["vip_token"].orEmpty() },
            vipType = vipType,
            nickname = pick("nickname").ifBlank { pick("user_name") },
            t1 = pick("t1").ifBlank { res.cookies["t1"].orEmpty() },
        )
    }

    // ---------------------------------------------------------------- search

    suspend fun search(keyword: String, page: Int = 1, pageSize: Int = 30): KugouSearchPage =
        withContext(Dispatchers.IO) {
            val q = keyword.trim()
            if (q.isEmpty()) return@withContext KugouSearchPage(emptyList(), 0, page)
            val params = defaultParams(
                extra = linkedMapOf(
                    "keyword" to q,
                    "page" to page,
                    "pagesize" to pageSize,
                    "platform" to "AndroidFilter",
                    "iscorrection" to 1,
                    "privilegefilter" to 0,
                    "area_code" to 1,
                    "dopicfull" to 1,
                    "clientver" to 201,
                ),
            )
            val json = getJson(
                "https://gateway.kugou.com",
                "/v2/search/song",
                params,
                headers = mapOf("x-router" to "complexsearch.kugou.com"),
            )
            val data = json.optJSONObject("data")
            val arr = data?.optJSONArray("lists") ?: JSONArray()
            val songs = ArrayList<KugouSong>(arr.length())
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { songFromJson(it) }?.let { songs.add(it) }
            }
            KugouSearchPage(songs, data?.optInt("total", 0) ?: 0, page)
        }

    private fun songFromJson(o: JSONObject): KugouSong? {
        val hash = o.optString("FileHash").ifBlank { o.optString("HQFileHash") }
        if (hash.isBlank()) return null
        val mix = o.optLong("MixSongID", 0L).takeIf { it > 0L }
            ?: o.optLong("ID", 0L).takeIf { it > 0L }
            ?: o.optLong("Audioid", 0L)
        var cover = o.optString("Image").ifBlank { o.optString("AlbumImage") }
        if (cover.isBlank()) {
            cover = runCatching {
                o.optJSONObject("trans_param")?.optString("union_cover").orEmpty()
            }.getOrDefault("")
        }
        if (cover.isNotBlank()) {
            cover = cover.replace("{size}", "400").replace("http://", "https://")
        }
        return KugouSong(
            hash = hash,
            albumAudioId = mix,
            mixSongId = mix,
            title = o.optString("SongName").ifBlank { o.optString("FileName") },
            artist = o.optString("SingerName").ifBlank { "未知歌手" },
            album = o.optString("AlbumName"),
            durationMs = o.optLong("Duration", 0L) * 1000L,
            coverUrl = cover,
            privilege = o.optInt("Privilege", 0),
            payType = o.optInt("PayType", 0),
        )
    }

    // ---------------------------------------------------------------- playback url

    /**
     * 按可用性依次尝试三条取流路径（与 KuGouMusicApi concept/lite 模式一致）：
     * 1. 概念版新版「免费听」授权链：/v1/user_verify → /v1/authorization → /tracker/v5/url；
     *    登录即可拿到完整 128K，不依赖 vip_token。
     * 2. 会员协议 /v6/priv_url：需要 vip_token（缺凭证时先刷新一次 /v5/login_by_token）。
     * 3. 经典 /v5/url 兜底（trackercdn）。
     */
    suspend fun songUrl(song: KugouSong, quality: String = "128"): String = withContext(Dispatchers.IO) {
        val account = store.account.value
        if (!account.isLoggedIn) {
            throw KugouException("请先扫码登录酷狗概念版，再播放歌曲", 401)
        }
        val errors = ArrayList<String>()
        runCatching { conceptAuthUrl(song, quality) }
            .onSuccess { url -> if (url.isNotBlank()) return@withContext url }
            .onFailure { errors.add("免费听：${it.message ?: "未知错误"}") }

        var latest = store.account.value
        if (latest.vipToken.isBlank()) {
            runCatching { refreshLogin() }
            latest = store.account.value
        }
        if (latest.hasVipToken) {
            runCatching { vipPrivUrl(song, quality) }
                .onSuccess { url -> if (url.isNotBlank()) return@withContext url }
                .onFailure { errors.add("会员取流：${it.message ?: "未知错误"}") }
        }
        runCatching { legacyV5Url(song, quality) }
            .onSuccess { url -> if (url.isNotBlank()) return@withContext url }
            .onFailure { errors.add("v5 兜底：${it.message ?: "未知错误"}") }

        throw KugouException("获取播放地址失败（${errors.joinToString("；")}）")
    }

    /** 下载一首在线歌曲到本地文件（默认 128K）；按 URL/响应类型保留正确扩展名，先写 .part，完整写完再落地。 */
    suspend fun downloadSongToFile(
        song: KugouSong,
        destDir: File,
        baseName: String,
        onProgress: (Int) -> Unit = {},
    ): File = withContext(Dispatchers.IO) {
        val url = songUrl(song, "128")
        if (!destDir.exists() && !destDir.mkdirs()) throw KugouException("无法创建下载目录")
        val part = File(destDir, "$baseName.part")
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", defaultUa)
            .get()
            .build()
        try {
            http.newCall(request).execute().use { resp ->
                if (resp.code !in 200..299) throw KugouException("下载失败（HTTP ${resp.code}）")
                val body = resp.body ?: throw KugouException("下载内容为空")
                val ext = guessAudioExt(url, resp.header("Content-Type"))
                val dest = File(destDir, "$baseName.$ext")
                val total = body.contentLength()
                var written = 0L
                var lastPct = -1
                body.byteStream().use { input ->
                    part.outputStream().use { output ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            output.write(buf, 0, n)
                            written += n
                            if (total > 0L) {
                                val pct = ((written * 100L) / total).toInt().coerceIn(0, 100)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    onProgress(pct)
                                }
                            }
                        }
                        output.flush()
                    }
                }
                if (written <= 0L) throw KugouException("下载内容为空")
                if (dest.exists()) dest.delete()
                if (!part.renameTo(dest)) {
                    part.copyTo(dest, overwrite = true)
                    part.delete()
                }
                destDir.listFiles()?.forEach { f ->
                    if (f.name.startsWith("$baseName.") && f.absolutePath != dest.absolutePath) {
                        runCatching { f.delete() }
                    }
                }
                onProgress(100)
                dest
            }
        } catch (e: Throwable) {
            runCatching { part.delete() }
            throw e
        }
    }

    /** 下载歌曲封面到同目录 `<baseName>.jpg|png|webp`，失败返回 null（不挡音频下载）。 */
    suspend fun downloadCoverToFile(song: KugouSong, destDir: File, baseName: String): File? =
        withContext(Dispatchers.IO) {
            val url = song.coverUrl.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                ?: return@withContext null
            if (!destDir.exists() && !destDir.mkdirs()) return@withContext null
            try {
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", defaultUa)
                    .get()
                    .build()
                http.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) return@withContext null
                    val body = resp.body ?: return@withContext null
                    val bytes = body.bytes()
                    if (bytes.isEmpty()) return@withContext null
                    val ct = resp.header("Content-Type").orEmpty().lowercase()
                    val ext = when {
                        ct.contains("png") -> "png"
                        ct.contains("webp") -> "webp"
                        else -> "jpg"
                    }
                    destDir.listFiles()?.forEach { f ->
                        if (f.name.startsWith("$baseName.") &&
                            f.extension.lowercase() in setOf("jpg", "jpeg", "png", "webp")
                        ) {
                            runCatching { f.delete() }
                        }
                    }
                    val dest = File(destDir, "$baseName.$ext")
                    dest.writeBytes(bytes)
                    dest.takeIf { it.length() > 0L }
                }
            } catch (e: Throwable) {
                null
            }
        }

    private fun guessAudioExt(url: String, contentType: String?): String {
        val clean = url.substringBefore('?').substringBefore('#')
        val lastSeg = clean.substringAfterLast('/')
        val urlExt = lastSeg.substringAfterLast('.', "").lowercase()
        if (urlExt in downloadAudioExts) return urlExt
        val ct = contentType.orEmpty().lowercase()
        return when {
            ct.contains("mpeg") || ct.contains("mp3") -> "mp3"
            ct.contains("mp4") || ct.contains("m4a") || ct.contains("aac") -> "m4a"
            ct.contains("flac") -> "flac"
            ct.contains("ogg") -> "ogg"
            ct.contains("wav") -> "wav"
            ct.contains("opus") -> "opus"
            else -> "mp3"
        }
    }

    /** 概念版「免费听」取流链（新版概念版部分请求已切到这套）。 */
    private fun conceptAuthUrl(song: KugouSong, quality: String): String {
        val hash = song.hash.lowercase()
        val device = store.ensureDevice()
        val account = store.account.value

        val verifyJson = getJson(
            "https://gateway.kugou.com",
            "/v1/user_verify",
            defaultParams(extra = linkedMapOf("module_id" to 51)),
            headers = mapOf("x-router" to "trackercdngz.kugou.com"),
        )
        val authorization = verifyJson.optJSONObject("data")?.optString("auth").orEmpty()
        if (authorization.isBlank()) {
            throw KugouException(playErrorMessage(verifyJson, "获取听歌授权失败"), errorCodeOf(verifyJson))
        }

        val authJson = getJson(
            "https://gateway.kugou.com",
            "/v1/authorization",
            defaultParams(
                extra = linkedMapOf(
                    "authorization" to authorization,
                    "module_id" to 51,
                    "album_audio_id" to song.albumAudioId,
                    "clientver" to 11561,
                    "hash" to hash,
                ),
            ),
            headers = mapOf("x-router" to "trackercdngz.kugou.com"),
        )
        val authData = authJson.optJSONObject("data") ?: JSONObject()
        val auth = authData.optString("auth")
        val openTime = if (authData.isNull("open_time")) "" else authData.opt("open_time")?.toString().orEmpty()
        if (auth.isBlank() || openTime.isBlank() || openTime == "0") {
            throw KugouException(playErrorMessage(authJson, "获取音乐授权失败"), errorCodeOf(authJson))
        }

        val q = quality.takeIf { it in PLAY_QUALITIES } ?: "128"
        val params = defaultParams(
            extra = linkedMapOf(
                "album_id" to 0,
                "area_code" to 1,
                "module" to "",
                "hash" to hash,
                "need_m" to 0,
                "ssa_flag" to "is_fromtrack",
                "version" to 11430,
                "open_time" to openTime,
                "ptype" to 0,
                "need_ogg" to 1,
                "page_id" to 967177915,
                "auth" to auth,
                "mtype" to 0,
                "quality" to q,
                "album_audio_id" to song.albumAudioId,
                "behavior" to "play",
                "pid" to 411,
                "module_id" to 51,
                "cmd" to 26,
                "ppage_id" to "356753938,823673182,967485191",
                "clientver" to 11561,
                "pidversion" to 3001,
                "cdnBackup" to 1,
                "key" to KugouCrypto.signKey(hash, device.mid, account.userId, KugouCrypto.APP_ID),
            ),
        )
        val json = getJson("https://gateway.kugou.com", "/tracker/v5/url", params)
        return extractPlayUrl(json, q)
            ?: throw KugouException(playErrorMessage(json, "未取得播放地址"), errorCodeOf(json))
    }

    /** 会员协议取流：/v6/priv_url（body.vip 取账号 vip_type，viptoken 取 cookie 的 vip_token）。 */
    private fun vipPrivUrl(song: KugouSong, quality: String): String {
        val account = store.account.value
        val device = store.ensureDevice()
        val now = System.currentTimeMillis()
        val resource = JSONObject()
            .put("album_audio_id", song.albumAudioId)
            .put("collect_list_id", "3")
            .put("collect_time", now)
            .put("hash", song.hash)
            .put("id", 0)
            .put("page_id", 1)
            .put("type", "audio")
        val tracker = JSONObject()
            .put("all_m", 1)
            .put("auth", "")
            .put("is_free_part", 0)
            .put("key", KugouCrypto.signKey(song.hash, device.mid, account.userId, KugouCrypto.APP_ID))
            .put("module_id", 0)
            .put("need_climax", 1)
            .put("need_xcdn", 1)
            .put("open_time", "")
            .put("pid", "411")
            .put("pidversion", "3001")
            .put("priv_vip_type", "6")
            .put("viptoken", account.vipToken)
        val body = JSONObject()
            .put("area_code", "1")
            .put("behavior", "play")
            .put("qualities", JSONArray(PLAY_QUALITIES.toList()))
            .put("resource", resource)
            .put("token", account.token)
            .put("tracker_param", tracker)
            .put("userid", account.userId)
            .put("vip", account.vipType)
        val params = defaultParams()
        val json = postJson(
            "https://gateway.kugou.com",
            "/v6/priv_url",
            params,
            body,
            headers = mapOf("x-router" to "tracker.kugou.com"),
        )
        return extractPlayUrl(json, quality)
            ?: throw KugouException(playErrorMessage(json, "未取得播放地址"), errorCodeOf(json))
    }

    /** 经典 /v5/url（与 KuGouMusicApi song_url.js lite 参数一致，hash 小写、key 用 appid=3116）。 */
    private fun legacyV5Url(song: KugouSong, quality: String): String {
        val hash = song.hash.lowercase()
        val device = store.ensureDevice()
        val account = store.account.value
        val q = quality.takeIf { it in PLAY_QUALITIES } ?: "128"
        val params = defaultParams(
            extra = linkedMapOf(
                "album_id" to 0,
                "area_code" to 1,
                "hash" to hash,
                "ssa_flag" to "is_fromtrack",
                "version" to 11430,
                "page_id" to 967177915,
                "quality" to q,
                "album_audio_id" to song.albumAudioId,
                "behavior" to "play",
                "pid" to 411,
                "cmd" to 26,
                "pidversion" to 3001,
                "IsFreePart" to 0,
                "ppage_id" to "356753938,823673182,967485191",
                "cdnBackup" to 1,
                "module" to "",
                "clientver" to 11430,
                "key" to KugouCrypto.signKey(hash, device.mid, account.userId, KugouCrypto.APP_ID),
            ),
        )
        val json = getJson(
            "https://gateway.kugou.com",
            "/v5/url",
            params,
            headers = mapOf("x-router" to "trackercdn.kugou.com"),
        )
        return extractPlayUrl(json, q)
            ?: throw KugouException(playErrorMessage(json, "未取得播放地址"), errorCodeOf(json))
    }

    private fun extractPlayUrl(root: JSONObject, quality: String): String? {
        val candidates = ArrayList<String>()
        fun addUrls(obj: JSONObject?) {
            if (obj == null) return
            for (key in listOf("url", "play_url", "backup_url")) {
                val v = obj.opt(key) ?: continue
                if (v is JSONArray) {
                    for (i in 0 until v.length()) {
                        val s = v.optString(i)
                        if (s.isNotBlank() && s != "null") candidates.add(s)
                    }
                } else if (v is String && v.isNotBlank() && v != "null") {
                    candidates.add(v)
                }
            }
        }
        when (val data = root.opt("data")) {
            is JSONArray -> for (i in 0 until data.length()) addUrls(data.optJSONObject(i))
            is JSONObject -> {
                addUrls(data)
                addUrls(data.optJSONObject("info"))
            }
        }
        if (candidates.isEmpty()) addUrls(root)
        if (candidates.isEmpty()) return null
        val desired = PLAY_QUALITIES.indexOf(quality).coerceAtLeast(0)
        val idx = if (candidates.size > 1) {
            var i = desired.coerceAtMost(candidates.lastIndex)
            while (i > 0 && candidates[i].isBlank()) i--
            i
        } else 0
        return candidates.getOrNull(idx)?.takeIf { it.isNotBlank() }
            ?: candidates.firstOrNull { it.isNotBlank() }
    }

    private fun errorCodeOf(json: JSONObject): Int =
        json.optInt("error_code", json.optInt("errcode", 0))

    private fun playErrorMessage(json: JSONObject, fallback: String): String {
        val code = errorCodeOf(json)
        return when (code) {
            20028 -> "酷狗要求安全验证（20028），请稍后重试，或在酷狗概念版完成一次验证后再播"
            20010 -> "播放参数校验失败（20010）"
            20017, 20018, 20019, 20020, 35005 -> "登录状态已失效（$code），请重新扫码登录"
            35002 -> "听歌授权参数不完整（35002）"
            else -> jsonErrorMessage(json, if (code != 0) "$fallback（$code）" else fallback)
        }
    }

    // ---------------------------------------------------------------- refresh login

    /**
     * 刷新登录态（对齐 KuGouMusicApi /login/token → POST /v5/login_by_token）。
     * 响应里带 vip_token/vip_type/t1（明文或 secu_params 加密）时写回 KugouAuthStore。
     * p3 优先按 KuGouMusicApi 传 hex 字符串；失败时再兼容 md3Music 的 {str: hex} 对象重试一次。
     */
    suspend fun refreshLogin(force: Boolean = false): Boolean = withContext(Dispatchers.IO) {
        refreshMutex.withLock {
            val account = store.account.value
            if (!account.isLoggedIn) return@withLock false
            val nowMs = System.currentTimeMillis()
            if (!force && nowMs - lastRefreshAttemptAt < REFRESH_COOLDOWN_MS) return@withLock false
            lastRefreshAttemptAt = nowMs
            val device = store.ensureDevice()
            val dateNow = nowMs
            for (p3AsObject in listOf(false, true)) {
                val attempt = buildRefreshBody(account, device, dateNow, p3AsObject)
                val res = runCatching {
                    performPost(
                        "https://login.user.kugou.com",
                        "/v5/login_by_token",
                        defaultParams(),
                        attempt.first,
                    )
                }.getOrNull() ?: continue
                val json = res.json
                if (json.optInt("status", 0) != 1) {
                    val code = errorCodeOf(json)
                    // 仅当错误码像参数/加密格式问题时，才用 md3Music 的 {str: hex} 形态重试一次。
                    if (!p3AsObject && code in setOf(0, 20010, 20018, 35002)) continue
                    return@withLock false
                }
                val data = json.optJSONObject("data") ?: JSONObject()
                var token = data.optString("token")
                var vipToken = data.optString("vip_token").ifBlank { res.cookies["vip_token"].orEmpty() }
                var vipType = data.optInt("vip_type", res.cookies["vip_type"]?.toIntOrNull() ?: 0)
                var t1 = data.optString("t1").ifBlank { res.cookies["t1"].orEmpty() }
                val secu = data.optString("secu_params")
                if (secu.isNotBlank()) {
                    val decoded = runCatching { KugouCrypto.aesDecryptHex(secu, attempt.second) }.getOrNull()
                    if (!decoded.isNullOrBlank()) {
                        val trimmed = decoded.trim()
                        if (trimmed.startsWith("{")) {
                            val extra = runCatching { JSONObject(trimmed) }.getOrNull()
                            if (extra != null) {
                                token = extra.optString("token").ifBlank { token }
                                vipToken = extra.optString("vip_token").ifBlank { vipToken }
                                val secuVipType = extra.optInt("vip_type", 0)
                                if (secuVipType != 0) vipType = secuVipType
                                t1 = extra.optString("t1").ifBlank { t1 }
                            }
                        } else {
                            token = trimmed
                        }
                    }
                }
                store.updateLoginSession(token = token, t1 = t1, vipToken = vipToken, vipType = vipType)
                return@withLock true
            }
            false
        }
    }

    /** 构造 /v5/login_by_token 的 body；返回 (body, tempKey) 供 secu_params 解密。 */
    private fun buildRefreshBody(
        account: KugouAccount,
        device: KugouDevice,
        dateNow: Long,
        p3AsObject: Boolean,
    ): Pair<JSONObject, String> {
        val p3Plain = JSONObject()
            .put("clienttime", dateNow / 1000L)
            .put("token", account.token)
            .toString()
        val p3Hex = KugouCrypto.aesEncryptHex(p3Plain, KugouCrypto.LOGIN_LITE_KEY, KugouCrypto.LOGIN_LITE_IV)
        val tempKey = KugouCrypto.randomString(16).lowercase(java.util.Locale.ROOT)
        val derivedKey = KugouCrypto.md5(tempKey)
        val encParams = KugouCrypto.aesEncryptHex("{}", derivedKey, derivedKey.takeLast(16))
        val pkPlain = JSONObject()
            .put("clienttime_ms", dateNow)
            .put("key", tempKey)
            .toString()
        val pk = KugouCrypto.rsaRawEncryptLite(pkPlain)
        val devUpper = device.dev.uppercase(java.util.Locale.ROOT)
        val t2Plain = "${device.guid}|0f607264fc6318a92b9e13c65db7cd3c|02:00:00:00:00:00|$devUpper|$dateNow"
        val t2 = KugouCrypto.aesEncryptHex(t2Plain, KugouCrypto.LOGIN_T2_KEY, KugouCrypto.LOGIN_T2_IV)
        val t1 = KugouCrypto.aesEncryptHex(
            "${account.t1}|$dateNow",
            KugouCrypto.LOGIN_T1_KEY,
            KugouCrypto.LOGIN_T1_IV,
        )
        val body = JSONObject()
            .put("dfid", device.dfid)
            .put("p3", if (p3AsObject) JSONObject().put("str", p3Hex) else p3Hex)
            .put("plat", 1)
            .put("t1", t1)
            .put("t2", t2)
            .put("t3", KugouCrypto.LOGIN_T3)
            .put("pk", pk)
            .put("params", encParams)
            .put("userid", account.userId)
            .put("clienttime_ms", dateNow)
            .put("dev", devUpper)
        return body to tempKey
    }

    // ---------------------------------------------------------------- lyric

    suspend fun lyricText(song: KugouSong): String? = withContext(Dispatchers.IO) {
        val searchParams = linkedMapOf<String, Any?>(
            "album_audio_id" to song.albumAudioId,
            "appid" to KugouCrypto.APP_ID,
            "clientver" to KugouCrypto.CLIENT_VER,
            "duration" to (song.durationMs / 1000L),
            "hash" to song.hash,
            "keyword" to song.title,
            "lrctxt" to 1,
            "man" to "yes",
        )
        val search = getJson(
            "https://lyrics.kugou.com",
            "/v1/search",
            searchParams,
            noSign = true,
        )
        val candidates = search.optJSONArray("candidates") ?: return@withContext null
        if (candidates.length() == 0) return@withContext null
        val first = candidates.optJSONObject(0) ?: return@withContext null
        val id = first.optString("id")
        val accessKey = first.optString("accesskey")
        if (id.isBlank() || accessKey.isBlank()) return@withContext null
        val params = defaultParams(
            extra = linkedMapOf(
                "ver" to 1,
                "client" to "android",
                "id" to id,
                "accesskey" to accessKey,
                "fmt" to "lrc",
                "charset" to "utf8",
            ),
        )
        val dl = getJson("https://lyrics.kugou.com", "/download", params)
        val content = dl.optString("content")
        if (content.isBlank()) return@withContext dl.optString("decodeContent").takeIf { it.isNotBlank() }
        if (content.trimStart().startsWith("[ti:") || content.contains("[00:")) return@withContext content
        runCatching {
            String(Base64.decode(content, Base64.DEFAULT), Charsets.UTF_8)
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    // ---------------------------------------------------------------- comments

    suspend fun comments(mixSongId: Long, page: Int = 1, pageSize: Int = 20): KugouCommentPage =
        withContext(Dispatchers.IO) {
            val params = defaultParams(
                extra = linkedMapOf(
                    "ver" to 6,
                    "mixsongid" to mixSongId,
                    "need_show_image" to 1,
                    "p" to page,
                    "pagesize" to pageSize,
                    "show_classify" to 1,
                    "show_hotword_list" to 1,
                    "extdata" to "0",
                    "code" to "fc4be23b4e972707f36b8a828a93ba8a",
                ),
            )
            val json = postJson(
                "https://gateway.kugou.com",
                "/mcomment/v1/cmtlist",
                params,
                body = null,
            )
            val total = json.optInt("count", json.optInt("combine_count", 0))
            val arr = json.optJSONArray("list") ?: json.optJSONArray("hot_list") ?: JSONArray()
            val items = ArrayList<KugouComment>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                var content = o.optString("content")
                // 酷狗部分评论会把表情编码成 |_:1| 之类标记，保留文字即可。
                content = content.replace(Regex("\\|_[^|]*\\|"), "").trim()
                items.add(
                    KugouComment(
                        id = o.optString("id"),
                        userName = o.optString("user_name").ifBlank { "酷狗用户" },
                        avatarUrl = o.optString("user_pic").replace("http://", "https://"),
                        content = content,
                        time = o.optString("addtime"),
                        likes = o.optInt("like_count", o.optInt("praise_num", 0)),
                        replyCount = o.optInt("reply_num", 0),
                    ),
                )
            }
            KugouCommentPage(total = total, items = items)
        }

    // ---------------------------------------------------------------- vip / check-in

    suspend fun vipDetail(): KugouVipInfo? = withContext(Dispatchers.IO) {
        val params = defaultParams(extra = linkedMapOf("busi_type" to "concept"))
        val json = getJson("https://kugouvip.kugou.com", "/v1/get_union_vip", params)
        if (json.optInt("status", 0) != 1) {
            throw KugouException(jsonErrorMessage(json, "查询 VIP 信息失败"), json.optInt("error_code", 0))
        }
        val data = json.optJSONObject("data") ?: return@withContext KugouVipInfo(true, "")
        val list = data.optJSONArray("busi_vip")
        val first = list?.optJSONObject(0)
        val expiry = first?.optString("vip_end_time").orEmpty()
            .ifBlank { data.optString("vip_end_time") }
        val active = expiry.isNotBlank() || first?.optInt("vip_type", 0).let { (it ?: 0) > 0 }
        KugouVipInfo(active = active, expiry = expiry)
    }

    suspend fun reportListen(): KugouResult = withContext(Dispatchers.IO) {
        val body = JSONObject().put("mixsongid", 666075191L)
        val params = defaultParams(extra = linkedMapOf("clientver" to 10566))
        val json = postJson(
            "https://gateway.kugou.com",
            "/youth/v2/report/listen_song",
            params,
            body,
            userAgent = "Android13-1070-10566-201-0-ReportPlaySongToServerProtocol-wifi",
        )
        parseResult(json)
    }

    suspend fun claimAdVip(): KugouResult = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val body = JSONObject()
            .put("ad_id", 12307537187L)
            .put("play_end", now)
            .put("play_start", now - 30_000L)
        val json = postJson(
            "https://gateway.kugou.com",
            "/youth/v1/ad/play_report",
            defaultParams(),
            body,
        )
        parseResult(json)
    }

    private fun parseResult(json: JSONObject): KugouResult = KugouResult(
        status = json.optInt("status", 0),
        errorCode = json.optInt("error_code", 0),
        message = jsonErrorMessage(json, ""),
    )

    // ---------------------------------------------------------------- HTTP core

    private fun defaultParams(
        extra: Map<String, Any?>? = null,
        includeAuth: Boolean = true,
    ): LinkedHashMap<String, Any?> {
        val device = store.ensureDevice()
        val account = store.account.value
        val p = linkedMapOf<String, Any?>(
            "dfid" to device.dfid,
            "mid" to device.mid,
            "uuid" to "-",
            "appid" to KugouCrypto.APP_ID,
            "clientver" to KugouCrypto.CLIENT_VER,
            "clienttime" to (System.currentTimeMillis() / 1000L),
        )
        if (includeAuth && account.isLoggedIn) {
            p["token"] = account.token
            p["userid"] = account.userId
        }
        extra?.forEach { (k, v) -> p[k] = v }
        return p
    }

    private fun valueToString(v: Any?): String = when (v) {
        null -> ""
        is JSONObject, is JSONArray -> v.toString()
        is Boolean -> v.toString()
        is Double -> if (v == Math.floor(v) && !v.isInfinite()) v.toLong().toString() else v.toString()
        else -> v.toString()
    }

    /**
     * 与 KuGouMusicApi server.js 的平台标识 Cookie 对齐（lite/概念版）：
     * KUGOU_API_PLATFORM/MID/GUID/DEV/MAC/WEBGL + dfid + 登录后的 token/userid/vip_type/vip_token/t1。
     */
    private fun buildCookieHeader(): String {
        val device = store.ensureDevice()
        val account = store.account.value
        val cookies = linkedMapOf(
            "dfid" to device.dfid,
            "KUGOU_API_PLATFORM" to "lite",
            "KUGOU_API_MID" to device.mid,
            "KUGOU_API_GUID" to device.guid,
            "KUGOU_API_DEV" to device.dev.uppercase(java.util.Locale.ROOT),
            "KUGOU_API_MAC" to "02:00:00:00:00:00",
            "KUGOU_API_WEBGL" to device.webgl,
        )
        if (account.isLoggedIn) {
            cookies["token"] = account.token
            cookies["userid"] = account.userId
            if (account.vipType != 0) cookies["vip_type"] = account.vipType.toString()
            if (account.vipToken.isNotBlank()) cookies["vip_token"] = account.vipToken
            if (account.t1.isNotBlank()) cookies["t1"] = account.t1
        }
        val sessionKeys = setOf("token", "userid", "vip_type", "vip_token", "t1", "dfid")
        synchronized(cookieLock) {
            cookieJar.forEach { (k, v) -> if (k !in sessionKeys && v.isNotBlank()) cookies[k] = v }
        }
        return cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun applyStandardHeaders(
        rb: Request.Builder,
        signed: Map<String, Any?>,
        headers: Map<String, String>,
        userAgent: String?,
        includeDeviceHeaders: Boolean,
    ) {
        val device = store.ensureDevice()
        rb.header("User-Agent", userAgent ?: defaultUa)
        rb.header("dfid", device.dfid)
        rb.header("mid", device.mid)
        val clienttime = signed["clienttime"]?.let { valueToString(it) }
            ?.takeIf { it.isNotBlank() }
            ?: (System.currentTimeMillis() / 1000L).toString()
        rb.header("clienttime", clienttime)
        if (includeDeviceHeaders) {
            rb.header("kg-rc", "1")
            rb.header("kg-thash", "5d816a0")
            rb.header("kg-rec", "1")
            rb.header("kg-rf", "B9EDA08A64250DEFFBCADDEE00F8F25F")
            rb.header("Cookie", buildCookieHeader())
        }
        headers.forEach { (k, v) -> rb.header(k, v) }
    }

    private fun parseResponseCookies(resp: okhttp3.Response): Map<String, String> {
        val out = linkedMapOf<String, String>()
        for (raw in resp.headers("Set-Cookie")) {
            val head = raw.substringBefore(';')
            val idx = head.indexOf('=')
            if (idx <= 0) continue
            val key = head.substring(0, idx).trim()
            val value = head.substring(idx + 1).trim()
            if (key.isNotEmpty() && value.isNotEmpty()) out[key] = value
        }
        return out
    }

    private fun performGet(
        baseUrl: String,
        path: String,
        params: Map<String, Any?>,
        webSign: Boolean = false,
        noSign: Boolean = false,
        includeAuthHeaders: Boolean = true,
        headers: Map<String, String> = emptyMap(),
        userAgent: String? = null,
    ): KugouHttp {
        val signed = LinkedHashMap(params)
        if (!noSign) {
            signed["signature"] = if (webSign) KugouCrypto.signatureWeb(signed) else KugouCrypto.signatureAndroid(signed)
        }
        val ub = (baseUrl + path).toOkHttpUrl().newBuilder()
        signed.forEach { (k, v) -> ub.addQueryParameter(k, valueToString(v)) }
        val rb = Request.Builder().url(ub.build()).get()
        applyStandardHeaders(rb, signed, headers, userAgent, includeAuthHeaders)
        http.newCall(rb.build()).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            val cookies = parseResponseCookies(resp)
            mergeResponseCookies(cookies)
            return KugouHttp(parseJsonObject(text, resp.code, path), cookies)
        }
    }

    private fun performPost(
        baseUrl: String,
        path: String,
        params: Map<String, Any?>,
        body: JSONObject?,
        headers: Map<String, String> = emptyMap(),
        userAgent: String? = null,
    ): KugouHttp {
        val bodyText = body?.toString().orEmpty()
        val signed = LinkedHashMap(params)
        signed["signature"] = KugouCrypto.signatureAndroid(signed, bodyText)
        val ub = (baseUrl + path).toOkHttpUrl().newBuilder()
        signed.forEach { (k, v) -> ub.addQueryParameter(k, valueToString(v)) }
        val requestBody = if (body != null) {
            bodyText.toRequestBody(mediaJson)
        } else {
            ByteArray(0).toRequestBody(mediaEmpty)
        }
        val rb = Request.Builder().url(ub.build()).post(requestBody)
        applyStandardHeaders(rb, signed, headers, userAgent, includeDeviceHeaders = true)
        http.newCall(rb.build()).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            val cookies = parseResponseCookies(resp)
            mergeResponseCookies(cookies)
            return KugouHttp(parseJsonObject(text, resp.code, path), cookies)
        }
    }

    private fun getJson(
        baseUrl: String,
        path: String,
        params: Map<String, Any?>,
        webSign: Boolean = false,
        noSign: Boolean = false,
        includeAuthHeaders: Boolean = true,
        headers: Map<String, String> = emptyMap(),
        userAgent: String? = null,
    ): JSONObject = performGet(baseUrl, path, params, webSign, noSign, includeAuthHeaders, headers, userAgent).json

    private fun postJson(
        baseUrl: String,
        path: String,
        params: Map<String, Any?>,
        body: JSONObject?,
        headers: Map<String, String> = emptyMap(),
        userAgent: String? = null,
    ): JSONObject = performPost(baseUrl, path, params, body, headers, userAgent).json

    private fun parseJsonObject(text: String, httpCode: Int, path: String): JSONObject {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) throw KugouException("酷狗接口无响应（HTTP $httpCode）", httpCode)
        return runCatching { JSONObject(trimmed) }.getOrElse {
            throw KugouException("酷狗接口返回异常（HTTP $httpCode）", httpCode)
        }
    }

    private fun jsonErrorMessage(json: JSONObject, fallback: String): String {
        listOf("error_msg", "message", "error", "errmsg", "msg", "info").forEach { key ->
            val v = json.optString(key)
            if (v.isNotBlank()) return v
        }
        return fallback
    }

    private fun String.toOkHttpUrl(): okhttp3.HttpUrl =
        toHttpUrlOrNull() ?: throw IllegalArgumentException("bad url: $this")

    companion object {
        private const val REFRESH_COOLDOWN_MS = 45_000L
        private val PLAY_QUALITIES = listOf(
            "128", "320", "flac", "high", "multitrack",
            "viper_atmos", "viper_tape", "viper_clear", "super",
        )

        @Volatile
        private var INSTANCE: KugouConceptClient? = null

        fun get(context: Context): KugouConceptClient =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: KugouConceptClient(context.applicationContext).also { INSTANCE = it }
            }
    }
}