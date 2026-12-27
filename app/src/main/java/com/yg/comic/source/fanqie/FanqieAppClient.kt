package com.yg.comic.source.fanqie

import android.content.Context
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 番茄 App 网关匿名设备客户端。
 *
 * 2026-12 起 `/reading/reader/audio/playinfo/` 要求：
 *  1. 先在 `log5-applog-lq.fqnovel.com/service/2/device_register/` 匿名注册设备
 *     （请求体走 TT 加密：gzip + SHA512 校验头 + AES-CBC）；
 *  2. 请求 playinfo 时带完整 App 查询参数，并计算 x-argus / x-ladon / x-khronos
 *     三个签名头。没有签名或设备失效时网关会返回 HTTP 200 但响应体 0 字节。
 *
 * 算法移植自已验证可用的 Rust/Go 实现（SM3 + Simon-64 + Speck + AES-CBC + protobuf）。
 * 设备过期/被作废（空响应）时自动重新注册并重试一次。
 */
internal object FanqieAppClient {
    private const val REGISTER_URL = "https://log5-applog-lq.fqnovel.com/service/2/device_register/"
    private const val READING = "https://reading.snssdk.com"

    private const val V2_VERSION_NAME = "6.1.7.32"
    private const val V2_VERSION_CODE = "61732"
    private const val V2_CHANNEL = "xiaomi_1967_64"
    private const val V2_BRAND = "Xiaomi"
    private const val V2_MODEL = "23127PN0CC"
    private const val V2_UA =
        "com.dragon.read/61732 (Linux; U; Android 14; zh_CN; 23127PN0CC; Build/UKQ1.230804.001; " +
            "Cronet/TTNetVersion:8d40f833 2026-03-03 QuicVersion:21ac1950 2025-11-18)"
    private const val APP_UA = "com.dragon.read"

    private const val AID = "1967"
    private const val LICENSE_ID = "1611921764"
    private const val SDK_VERSION = "v04.04.05-ov-android"
    private const val SDK_VERSION_INT = 134744640L
    private const val CALL_TYPE = 738L

    private val SIGN_KEY = byteArrayOf(
        0xAC.toByte(), 0x1A, 0xDA.toByte(), 0xAE.toByte(), 0x95.toByte(), 0xA7.toByte(), 0xAF.toByte(), 0x94.toByte(),
        0xA5.toByte(), 0x11, 0x4A, 0xB3.toByte(), 0xB3.toByte(), 0xA9.toByte(), 0x7D, 0xD8.toByte(),
        0x00, 0x50, 0xAA.toByte(), 0x0A, 0x39, 0x31, 0x4C, 0x40,
        0x52, 0x8C.toByte(), 0xAE.toByte(), 0xC9.toByte(), 0x52, 0x56, 0xC2.toByte(), 0x8C.toByte(),
    )
    private val LOW_RAND = byteArrayOf(0xF2.toByte(), 0x81.toByte())
    private val HIGH_RAND = byteArrayOf(0x61, 0x6F)
    private val XOR_PREFIX = byteArrayOf(0xF2.toByte(), 0xF7.toByte(), 0xFC.toByte(), 0xFF.toByte(), 0xF2.toByte(), 0xF7.toByte(), 0xFC.toByte(), 0xFF.toByte())
    private val ARGUS_HEADER = byteArrayOf(0xA6.toByte(), 0x6E, 0xAD.toByte(), 0x9F.toByte(), 0x77, 0x01, 0xD0.toByte(), 0x0C, 0x18)
    private val FIXED_STRING = Base64.getDecoder().decode(
        "TdTC5rgxYgkOUrPHpnM7pByyRiuCmrWKGWs521cXdST0m69/COjWjSanLjfBqVovHwWlGJKu8pSXMrYqOKrdWA==",
    )

    private const val PREFS = "fanqie_audio_device"
    private const val KEY_DEVICE_ID = "device_id"
    private const val KEY_INSTALL_ID = "install_id"

    private data class Device(
        val deviceId: String,
        val installId: String,
        val deviceType: String = V2_MODEL,
        val deviceBrand: String = V2_BRAND,
    )

    @Volatile
    private var appContext: Context? = null
    @Volatile
    private var memDevice: Device? = null
    private val random = SecureRandom()
    private val json = Json { ignoreUnknownKeys = true }

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    /** 获取 playinfo 响应 JSON 字符串；设备失效/空包时自动重新注册并重试一次。 */
    fun playInfo(itemId: String, toneId: String): String {
        var lastError: String? = null
        var forceNewDevice = false
        repeat(2) { attempt ->
            val device = ensureDevice(forceNewDevice)
            val url = "$READING/reading/reader/audio/playinfo/?" + buildAudioQuery(device, itemId, toneId)
            val body = try {
                signedGet(url)
            } catch (e: Exception) {
                lastError = e.message ?: "请求失败"
                ""
            }
            if (body.isNotBlank()) {
                val parsed = runCatching {
                    json.parseToJsonElement(body).jsonObject
                }.getOrNull()
                val code = parsed?.get("code")?.jsonPrimitive?.contentOrNull
                val data = parsed?.get("data")
                val hasTracks = when (data) {
                    is kotlinx.serialization.json.JsonArray -> data.isNotEmpty()
                    is JsonObject -> data.isNotEmpty()
                    else -> false
                }
                if ((code == null || code == "0") && hasTracks) return body
                val msg = parsed?.get("message")?.jsonPrimitive?.contentOrNull
                lastError = "playinfo 返回 code=${code ?: "?"} ${msg.orEmpty()}".trim()
                // 设备失效通常表现为空包；有响应但无播放地址时也换新设备试一次
                forceNewDevice = true
                if (attempt == 0) return@repeat
                throw RuntimeException(lastError ?: "番茄音频接口无可用播放地址")
            }
            lastError = "playinfo 返回空响应（设备鉴权失效）"
            forceNewDevice = true
        }
        throw RuntimeException("番茄音频接口失败：${lastError ?: "未知错误"}")
    }

    /** 番茄官方搜索 tab 接口（2=听书）；空包视为设备鉴权失效，重注册一次。 */
    fun searchTab(query: String, tabType: Int, page: Int = 0, passback: String = ""): String {
        var lastError: String? = null
        var forceNewDevice = false
        repeat(2) { attempt ->
            val device = ensureDevice(forceNewDevice)
            val url = "https://reading.snssdk.com/reading/bookapi/search/tab/v?" +
                buildSearchQuery(device, query, tabType, page, passback)
            val body = try {
                signedGet(url)
            } catch (e: Exception) {
                lastError = e.message ?: "请求失败"
                ""
            }
            if (body.isNotBlank()) return body
            lastError = "搜索接口返回空响应（设备鉴权失效）"
            forceNewDevice = true
            if (attempt == 0) return@repeat
        }
        throw RuntimeException("番茄搜索接口失败：${lastError ?: "未知错误"}")
    }

    private fun buildSearchQuery(
        device: Device,
        query: String,
        tabType: Int,
        page: Int,
        passback: String,
    ): String {
        val pairs = ArrayList<Pair<String, String>>(24)
        pairs += "iid" to device.installId
        pairs += "device_id" to device.deviceId
        pairs += "ac" to "wifi"
        pairs += "channel" to "43536163a"
        pairs += "aid" to "1967"
        pairs += "app_name" to "novelapp"
        pairs += "version_code" to "70132"
        pairs += "version_name" to "7.0.1.32"
        pairs += "device_platform" to "android"
        pairs += "os" to "android"
        pairs += "ssmix" to "a"
        pairs += "os_version" to "10"
        pairs += "device_type" to device.deviceType.ifBlank { "P30" }
        pairs += "device_brand" to device.deviceBrand.ifBlank { "realme" }
        pairs += "update_version_code" to "70132"
        pairs += "manifest_version_code" to "70132"
        pairs += "pv_player" to "70132"
        pairs += "query" to query
        pairs += "passback" to passback.ifBlank { page.toString() }
        pairs += "selected_items" to ""
        pairs += "tab_type" to tabType.toString()
        return pairs.joinToString("&") { (k, v) ->
            val ek = URLEncoder.encode(k, "UTF-8")
            val ev = URLEncoder.encode(v, "UTF-8")
            "$ek=$ev"
        }
    }

    // ---------- 设备注册 / 缓存 ----------

    private fun ensureDevice(forceNew: Boolean): Device {
        if (forceNew) clearDevice()
        loadDevice()?.let { return it }
        synchronized(this) {
            loadDevice()?.let { return it }
            val d = registerDevice()
            saveDevice(d)
            return d
        }
    }

    private fun loadDevice(): Device? {
        val prefs = appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val id = prefs?.getString(KEY_DEVICE_ID, null)
        val iid = prefs?.getString(KEY_INSTALL_ID, null)
        if (!id.isNullOrBlank() && !iid.isNullOrBlank()) {
            return Device(id, iid)
        }
        return memDevice
    }

    private fun saveDevice(d: Device) {
        memDevice = d
        appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()
            ?.putString(KEY_DEVICE_ID, d.deviceId)
            ?.putString(KEY_INSTALL_ID, d.installId)
            ?.apply()
    }

    private fun clearDevice() {
        memDevice = null
        appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.clear()?.apply()
    }

    private fun registerDevice(): Device {
        val cdid = UUID.randomUUID().toString()
        val openudid = randomHex(8)
        val reqId = UUID.randomUUID().toString()
        val oaid = UUID.randomUUID().toString()
        val genTime = System.currentTimeMillis()
        val body = buildRegisterBody(cdid, openudid, reqId, oaid, genTime)
        val encrypted = ttEncrypt(body.toByteArray(Charsets.UTF_8))
        val stub = md5Hex(encrypted).uppercase()
        val url = "$REGISTER_URL?req_id=$reqId&tt_data=a"
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15000
            readTimeout = 30000
            setRequestProperty("User-Agent", V2_UA)
            setRequestProperty("Content-Type", "application/octet-stream;tt-data=a")
            setRequestProperty("log-encode-type", "gzip")
            setRequestProperty("sdk-version", "2")
            setRequestProperty("passport-sdk-version", "5051452")
            setRequestProperty("x-vc-bdturing-sdk-version", "4.0.3.cn")
            setRequestProperty("x-ss-dp", AID)
            setRequestProperty("X-SS-STUB", stub)
        }
        try {
            conn.outputStream.use { it.write(encrypted) }
            val code = conn.responseCode
            val bytes = (if (code in 200..299) conn.inputStream else conn.errorStream)?.use { it.readBytes() } ?: ByteArray(0)
            if (code !in 200..299) throw RuntimeException("番茄设备注册 HTTP $code")
            val text = String(bytes, Charsets.UTF_8)
            val root = runCatching { json.parseToJsonElement(text).jsonObject }
                .getOrElse { throw RuntimeException("番茄设备注册响应解析失败: ${text.take(200)}") }
            val deviceId = root["device_id_str"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val installId = root["install_id_str"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (deviceId.isBlank() || installId.isBlank()) {
                throw RuntimeException("番茄设备注册未返回 device_id/install_id: ${text.take(300)}")
            }
            return Device(deviceId = deviceId, installId = installId)
        } finally {
            conn.disconnect()
        }
    }

    internal fun buildRegisterBody(cdid: String, openudid: String, reqId: String, oaid: String, genTime: Long): String {
        val root = buildJsonObject {
            put("magic_tag", "ss_app_log")
            put("header", buildJsonObject {
                put("display_name", "番茄免费小说")
                put("update_version_code", V2_VERSION_CODE.toInt())
                put("manifest_version_code", V2_VERSION_CODE.toInt())
                put("app_version_minor", V2_VERSION_NAME)
                put("aid", AID.toInt())
                put("channel", V2_CHANNEL)
                put("package", "com.dragon.read")
                put("app_version", V2_VERSION_NAME)
                put("version_code", V2_VERSION_CODE.toInt())
                put("os", "Android")
                put("os_version", "14")
                put("os_api", 34)
                put("device_model", V2_MODEL)
                put("device_brand", V2_BRAND)
                put("device_manufacturer", V2_BRAND)
                put("cpu_abi", "arm64-v8a")
                put("language", "zh")
                put("timezone", 8)
                put("access", "wifi")
                put("region", "CN")
                put("tz_name", "Asia/Shanghai")
                put("tz_offset", 28800)
                put("cdid", cdid)
                put("openudid", openudid)
                put("clientudid", UUID.randomUUID().toString())
                put("ipv6_list", buildJsonArray { })
                put("sim_serial_number", buildJsonArray { })
                put("oaid", buildJsonObject {
                    put("req_id", oaid)
                    put("hw_id_version_code", "0")
                    put("take_ms", "6")
                    put("is_track_limited", "false")
                    put("query_times", "1")
                    put("id", oaid)
                    put("time", (genTime - 200).toString())
                })
                put("oaid_may_support", true)
                put("req_id", reqId)
                put("device_platform", "android")
                put("guest_mode", 0)
                put("is_system_app", 0)
                put("sdk_flavor", "china")
                put("device_id", "0")
                put("install_id", "0")
            })
            put("_gen_time", genTime)
        }
        return root.toString()
    }

    // ---------- 已签名 GET ----------

    private fun buildAudioQuery(device: Device, itemId: String, toneId: String): String {
        val pairs = ArrayList<Pair<String, String>>(24)
        pairs += "iid" to device.installId
        pairs += "device_id" to device.deviceId
        pairs += "ac" to "wifi"
        pairs += "channel" to "43536163a"
        pairs += "aid" to AID
        pairs += "app_name" to "novelapp"
        pairs += "version_code" to "70132"
        pairs += "version_name" to "7.0.1.32"
        pairs += "device_platform" to "android"
        pairs += "os" to "android"
        pairs += "ssmix" to "a"
        pairs += "os_version" to "10"
        pairs += "device_type" to (device.deviceType.ifBlank { "P30" })
        pairs += "device_brand" to (device.deviceBrand.ifBlank { "realme" })
        pairs += "update_version_code" to "70132"
        pairs += "manifest_version_code" to "70132"
        pairs += "pv_player" to "70132"
        pairs += "item_ids" to itemId
        pairs += "tone_id" to toneId
        pairs += "pv_player" to "-1"
        return pairs.joinToString("&") { (k, v) ->
            val ek = URLEncoder.encode(k, "UTF-8")
            val ev = URLEncoder.encode(v, "UTF-8")
            "$ek=$ev"
        }
    }

    private fun signedGet(url: String): String {
        val query = url.substringAfter('?', "")
        val ts = System.currentTimeMillis() / 1000
        val nowMs = System.currentTimeMillis()
        val randInt = random.nextInt(0x7FFFFFFF)
        val rand4 = ByteArray(4).also { random.nextBytes(it) }
        val argus = buildArgus(query, "", ts, randInt)
        val ladon = buildLadon(ts, rand4)
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15000
            readTimeout = 25000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", APP_UA)
            setRequestProperty("Accept", "*/*")
            setRequestProperty("x-argus", argus)
            setRequestProperty("x-ladon", ladon)
            setRequestProperty("x-khronos", ts.toString())
            setRequestProperty("x-ss-req-ticket", nowMs.toString())
        }
        try {
            val code = conn.responseCode
            val bytes = (if (code in 200..299) conn.inputStream else conn.errorStream)?.use { it.readBytes() } ?: ByteArray(0)
            if (code !in 200..299) throw RuntimeException("playinfo HTTP $code")
            return String(bytes, Charsets.UTF_8)
        } finally {
            conn.disconnect()
        }
    }

    // ---------- x-argus / x-ladon ----------

    internal fun buildArgus(
        query: String,
        xssStub: String,
        timestamp: Long,
        randInt: Int,
    ): String {
        var deviceId = ""
        var versionName = ""
        if (query.isNotEmpty()) {
            for (p in query.split('&')) {
                val i = p.indexOf('=')
                if (i <= 0) continue
                val k = p.substring(0, i)
                val v = p.substring(i + 1)
                if (k == "device_id") deviceId = urlDecode(v)
                if (k == "version_name") versionName = urlDecode(v)
            }
        }
        val bodyHash = if (xssStub.isBlank()) sm3(ByteArray(16)).copyOfRange(0, 6)
        else sm3(hexToBytes(xssStub.take(32))).copyOfRange(0, 6)
        val queryHash = if (query.isEmpty()) sm3(ByteArray(16)).copyOfRange(0, 6)
        else sm3(query.toByteArray(Charsets.UTF_8)).copyOfRange(0, 6)

        val pb = PbWriter()
        pb.varint(1, 0x20200929L * 2)
        pb.varint(2, 2)
        pb.varint(3, randInt.toLong() and 0x7FFFFFFFL)
        pb.string(4, AID)
        pb.string(5, deviceId)
        pb.string(6, LICENSE_ID)
        pb.string(7, versionName)
        pb.string(8, SDK_VERSION)
        pb.varint(9, SDK_VERSION_INT)
        pb.bytes(10, ByteArray(8))
        pb.varint(11, 0)
        pb.varint(12, timestamp * 2)
        pb.bytes(13, bodyHash)
        pb.bytes(14, queryHash)
        pb.message(15) { sub ->
            sub.varint(1, 1)
            sub.varint(2, 1)
            sub.varint(3, 1)
            sub.varint(7, 3348294860L)
        }
        pb.string(16, "")
        pb.string(20, "none")
        pb.varint(21, CALL_TYPE)
        pb.message(23) { sub ->
            sub.string(1, "NX551J")
            sub.varint(2, 8196)
            sub.varint(4, 2162219008L)
        }
        pb.varint(25, 2)

        val protobuf = pkcs7Pad(pb.toBytes(), 16)
        val seed = SIGN_KEY + LOW_RAND + HIGH_RAND + SIGN_KEY
        val sm3Out = sm3(seed)
        val simonKey = LongArray(4) { i -> readU64Le(sm3Out, i * 8) }
        val data = ByteArrayOutputStream(XOR_PREFIX.size + protobuf.size)
        data.write(XOR_PREFIX)
        var off = 0
        val blockOut = ByteArray(16)
        while (off < protobuf.size) {
            val lo = readU64Le(protobuf, off)
            val hi = readU64Le(protobuf, off + 8)
            val enc = simonEncrypt(lo, hi, simonKey)
            writeU64Le(blockOut, 0, enc[0])
            writeU64Le(blockOut, 8, enc[1])
            data.write(blockOut)
            off += 16
        }
        val raw = data.toByteArray()
        for (i in XOR_PREFIX.size until raw.size) {
            raw[i] = (raw[i].toInt() xor raw[i % 8].toInt()).toByte()
        }
        raw.reverse()
        val plaintext = ARGUS_HEADER + raw + HIGH_RAND
        val aesKey = md5(SIGN_KEY.copyOfRange(0, 16))
        val iv = md5(SIGN_KEY.copyOfRange(16, 32))
        val cipher = aesCbcEncrypt(aesKey, iv, pkcs7Pad(plaintext, 16))
        return b64(LOW_RAND + cipher)
    }

    internal fun buildLadon(timestamp: Long, rand4: ByteArray): String {
        val plaintext = "$timestamp-$LICENSE_ID-$AID".toByteArray(Charsets.UTF_8)
        val key = md5(rand4 + AID.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
            .toByteArray(Charsets.UTF_8)
        val encrypted = speckEncrypt(key, plaintext)
        return b64(rand4 + encrypted)
    }

    // ---------- crypto primitives ----------

    internal fun sm3(input: ByteArray): ByteArray {
        val bitLen = input.size.toLong() * 8
        val paddedLen = ((input.size + 9 + 63) / 64) * 64
        val msg = ByteArray(paddedLen)
        System.arraycopy(input, 0, msg, 0, input.size)
        msg[input.size] = 0x80.toByte()
        for (i in 0 until 8) {
            msg[paddedLen - 1 - i] = ((bitLen ushr (i * 8)) and 0xFF).toByte()
        }
        val state = intArrayOf(
            0x7380166F, 0x4914B2B9, 0x172442D7, 0xDA8A0600.toInt(),
            0xA96F30BC.toInt(), 0x163138AA, 0xE38DEE4D.toInt(), 0xB0FB0E4E.toInt(),
        )
        val w = IntArray(68)
        val wp = IntArray(64)
        var block = 0
        while (block < msg.size) {
            val start = block
            for (i in 0 until 16) {
                w[i] = ((msg[start + i * 4].toInt() and 0xFF) shl 24) or
                    ((msg[start + i * 4 + 1].toInt() and 0xFF) shl 16) or
                    ((msg[start + i * 4 + 2].toInt() and 0xFF) shl 8) or
                    (msg[start + i * 4 + 3].toInt() and 0xFF)
            }
            for (i in 16 until 68) {
                val p1 = w[i - 16] xor w[i - 9] xor rotl32(w[i - 3], 15)
                w[i] = (p1 xor rotl32(p1, 15) xor rotl32(p1, 23)) xor
                    rotl32(w[i - 13], 7) xor w[i - 6]
            }
            for (i in 0 until 64) wp[i] = w[i] xor w[i + 4]
            var a = state[0]; var b = state[1]; var c = state[2]; var d = state[3]
            var e = state[4]; var f = state[5]; var g = state[6]; var h = state[7]
            for (i in 0 until 64) {
                val t = if (i <= 15) 0x79CC4519 else 0x7A879D8A
                val ss1 = rotl32(rotl32(a, 12) + e + rotl32(t, i), 7)
                val ss2 = ss1 xor rotl32(a, 12)
                val ff = if (i <= 15) a xor b xor c else (a and b) or (a and c) or (b and c)
                val gg = if (i <= 15) e xor f xor g else (e and f) or (e.inv() and g)
                val tt1 = ff + d + ss2 + wp[i]
                val tt2 = gg + h + ss1 + w[i]
                d = c
                c = rotl32(b, 9)
                b = a
                a = tt1
                h = g
                g = rotl32(f, 19)
                f = e
                e = tt2 xor rotl32(tt2, 9) xor rotl32(tt2, 17)
            }
            state[0] = state[0] xor a
            state[1] = state[1] xor b
            state[2] = state[2] xor c
            state[3] = state[3] xor d
            state[4] = state[4] xor e
            state[5] = state[5] xor f
            state[6] = state[6] xor g
            state[7] = state[7] xor h
            block += 64
        }
        val out = ByteArray(32)
        for (i in 0 until 8) {
            val v = state[i]
            out[i * 4] = (v ushr 24).toByte()
            out[i * 4 + 1] = (v ushr 16).toByte()
            out[i * 4 + 2] = (v ushr 8).toByte()
            out[i * 4 + 3] = v.toByte()
        }
        return out
    }

    private fun simonEncrypt(lo: Long, hi: Long, key: LongArray): LongArray {
        val z4 = 0x3DC94C3A046D678BL
        val k = LongArray(72)
        for (i in 0 until 4) k[i] = key[i]
        for (i in 4 until 72) {
            var tmp = rotr64(k[i - 1], 3)
            tmp = tmp xor k[i - 3]
            tmp = tmp xor rotr64(tmp, 1)
            val bit = (z4 ushr ((i - 4) % 62)) and 1L
            k[i] = k[i - 4].inv() xor tmp xor bit xor 3L
        }
        var x = lo
        var y = hi
        for (i in 0 until 72) {
            val t = y
            val f = rotl64(y, 1) and rotl64(y, 8)
            y = x xor f xor rotl64(y, 2) xor k[i]
            x = t
        }
        return longArrayOf(x, y)
    }

    private fun speckEncrypt(key: ByteArray, plaintext: ByteArray): ByteArray {
        require(key.size == 32)
        val padded = pkcs7Pad(plaintext, 16)
        val ks = LongArray(34)
        val ls = LongArray(36)
        ks[0] = readU64Le(key, 0)
        for (i in 1 until 4) ls[i - 1] = readU64Le(key, i * 8)
        for (x in 0 until 33) {
            val rsX = rotr64(ls[x], 8)
            val newX = x.toLong() xor (rsX + ks[x])
            val lsY = rotl64(ks[x], 3)
            ls[3 + x] = newX
            ks[x + 1] = newX xor lsY
        }
        val out = ByteArray(padded.size)
        var off = 0
        while (off < padded.size) {
            var y = readU64Le(padded, off)
            var x = readU64Le(padded, off + 8)
            for (i in 0 until 34) {
                x = ks[i] xor (rotr64(x, 8) + y)
                y = x xor rotl64(y, 3)
            }
            writeU64Le(out, off, y)
            writeU64Le(out, off + 8, x)
            off += 16
        }
        return out
    }

    internal fun ttEncrypt(data: ByteArray): ByteArray {
        val rnd = ByteArray(32).also { random.nextBytes(it) }
        val seed = sha512(rnd) + FIXED_STRING
        val h = sha512(seed)
        val key = h.copyOfRange(0, 16)
        val iv = h.copyOfRange(16, 32)
        val gz = gzip(data)
        val plain = sha512(gz) + gz
        val enc = aesCbcEncrypt(key, iv, pkcs7Pad(plain, 16))
        return byteArrayOf(116, 99, 5, 16, 0, 0) + rnd + enc
    }

    private fun aesCbcEncrypt(key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/CBC/NoPadding") // 调用方已手动 pkcs7Pad，不能再让 JCE 二次填充
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(data)
    }

    private fun gzip(data: ByteArray): ByteArray {
        val bos = ByteArrayOutputStream(data.size)
        GZIPOutputStream(bos).use { it.write(data) }
        return bos.toByteArray()
    }

    private fun pkcs7Pad(data: ByteArray, block: Int): ByteArray {
        val pad = block - (data.size % block)
        val out = ByteArray(data.size + pad)
        System.arraycopy(data, 0, out, 0, data.size)
        for (i in data.size until out.size) out[i] = pad.toByte()
        return out
    }

    private fun md5(data: ByteArray): ByteArray = MessageDigest.getInstance("MD5").digest(data)
    private fun sha512(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-512").digest(data)
    private fun md5Hex(data: ByteArray): String = md5(data).joinToString("") { "%02x".format(it) }

    private fun rotl32(x: Int, n: Int): Int {
        val s = n and 31
        return if (s == 0) x else (x shl s) or (x ushr (32 - s))
    }

    private fun rotl64(v: Long, n: Int): Long = if (n == 0) v else (v shl n) or (v ushr (64 - n))
    private fun rotr64(v: Long, n: Int): Long = if (n == 0) v else (v ushr n) or (v shl (64 - n))

    private fun readU64Le(d: ByteArray, off: Int): Long {
        var v = 0L
        for (i in 0 until 8) v = v or ((d[off + i].toLong() and 0xFF) shl (i * 8))
        return v
    }

    private fun writeU64Le(out: ByteArray, off: Int, v: Long) {
        for (i in 0 until 8) out[off + i] = ((v ushr (i * 8)) and 0xFF).toByte()
    }

    private fun hexToBytes(hex: String): ByteArray {
        val n = hex.length / 2
        val out = ByteArray(n)
        for (i in 0 until n) {
            out[i] = ((hex[i * 2].digitToInt(16) shl 4) or hex[i * 2 + 1].digitToInt(16)).toByte()
        }
        return out
    }

    private fun urlDecode(s: String): String = java.net.URLDecoder.decode(s, "UTF-8")

    private fun b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    private fun randomHex(n: Int): String {
        val b = ByteArray(n).also { random.nextBytes(it) }
        return b.joinToString("") { "%02x".format(it) }
    }

    private class PbWriter {
        private val out = ByteArrayOutputStream()
        private fun rawVarint(v0: Long) {
            var v = v0
            while (v >= 0x80) {
                out.write(((v and 0x7F) or 0x80).toInt())
                v = v ushr 7
            }
            out.write((v and 0x7F).toInt())
        }
        fun varint(field: Int, v: Long) {
            rawVarint((field * 8).toLong())
            rawVarint(v)
        }
        fun bytes(field: Int, data: ByteArray) {
            rawVarint((field * 8 + 2).toLong())
            rawVarint(data.size.toLong())
            out.write(data)
        }
        fun string(field: Int, s: String) = bytes(field, s.toByteArray(Charsets.UTF_8))
        fun message(field: Int, build: (PbWriter) -> Unit) {
            val sub = PbWriter()
            build(sub)
            bytes(field, sub.toBytes())
        }
        fun toBytes(): ByteArray = out.toByteArray()
    }
}
