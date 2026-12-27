package com.yg.comic.music.kugou

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.interfaces.RSAPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 酷狗概念版（appid=3116 / clientver=11440）请求签名与设备标识。
 *
 * 协议字段与签名算法对齐 MIT 许可的 MakcRe/KuGouMusicApi v1.6.3（util/helper.js、
 * util/request.js、util/util.js），并在本地用相同参数实测过搜索、歌词、评论、扫码 key。
 */
object KugouCrypto {
    const val APP_ID = "3116"
    const val CLIENT_VER = "11440"
    const val SRC_APP_ID = "2919"
    const val CONCEPT_SALT = "LnT6xpN3khm36zse0QzvmgTZ3waWdRSA"
    const val WEB_SALT = "NVPh5oo715z5DIWAeQlhMDsWXXQV4hwt"
    const val TRACKER_SALT = "185672dd44712f60bb1736df5a377e82"

    // /v5/login_by_token（刷新登录、换取 vip_token）概念版专用密钥，对齐 util/crypto.js 与 login_token.js。
    const val LOGIN_LITE_KEY = "c24f74ca2820225badc01946dba4fdf7"
    const val LOGIN_LITE_IV = "adc01946dba4fdf7"
    const val LOGIN_T2_KEY = "fd14b35e3f81af3817a20ae7adae7020"
    const val LOGIN_T2_IV = "17a20ae7adae7020"
    const val LOGIN_T1_KEY = "5e4ef500e9597fe004bd09a46d8add98"
    const val LOGIN_T1_IV = "04bd09a46d8add98"
    const val LOGIN_T3 = "MCwwLDAsMCwwLDAsMCwwLDA="
    private const val LOGIN_LITE_RSA_PUBLIC_KEY =
        "MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDECi0Np2UR87scwrvTr72L6oO01rBbbBPriSDFPxr3Z5syug0O24QyQO8bg27+0+4kBzTBTBOZ/WWU0WryL1JSXRTXLgFVxtzIY41Pe7lPOgsfTCn5kZcvKhYKJesKnnJDNr5/abvTGf+rHG3YRwsCHcQ08/q6ifSioBszvb3QiwIDAQAB"

    private val liteRsaKey: RSAPublicKey by lazy {
        val der = Base64.decode(LOGIN_LITE_RSA_PUBLIC_KEY, Base64.DEFAULT)
        KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(der)) as RSAPublicKey
    }

    fun md5(text: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /**
     * 与 KuGouMusicApi server.js 的默认设备初始化保持一致：
     * guid = md5(uuid)，mid = 十六进制 md5(guid) 转十进制大整数。
     */
    fun newGuid(): String = md5(UUID.randomUUID().toString())

    fun calculateMid(guid: String): String = BigInteger(md5(guid), 16).toString(10)

    fun randomString(
        len: Int,
        alphabet: String = "1234567890ABCDEFGHIJKLMNOPQRSTUVWXYZ",
    ): String {
        if (alphabet.isEmpty()) return ""
        val rnd = java.security.SecureRandom()
        return buildString(len) {
            repeat(len) { append(alphabet[rnd.nextInt(alphabet.length)]) }
        }
    }

    fun signatureAndroid(params: Map<String, Any?>, body: String = ""): String {
        val joined = params.toSortedMap().entries.joinToString("") { (key, value) ->
            "$key=${stringifyParam(value)}"
        }
        return md5("$CONCEPT_SALT$joined$body$CONCEPT_SALT")
    }

    fun signatureWeb(params: Map<String, Any?>, body: String = ""): String {
        val joined = params.toSortedMap().entries.joinToString("") { (key, value) ->
            "$key=${stringifyParam(value)}"
        }
        return md5("$WEB_SALT$joined$body$WEB_SALT")
    }

    /** /v6/priv_url 的 tracker_param.key；hash 必须与 resource.hash 原样一致（搜索返回大写 FileHash，不做大小写转换）。 */
    fun signKey(hash: String, mid: String, userId: String, appId: String = APP_ID): String =
        md5("$hash$TRACKER_SALT$appId$mid${userId.ifBlank { "0" }}")

    /** 概念版 WebGL 指纹：Node 环境参考实现生成随机 uint64 十进制字符串。 */
    fun randomWebGlHash(): String = BigInteger(64, java.security.SecureRandom()).toString(10)

    /** AES-128-CBC / PKCS7，输入输出均为 UTF-8 文本与十六进制文本；key/iv 按 UTF-8 原字符串取字节。 */
    fun aesEncryptHex(plain: String, key: String, iv: String): String {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(key.toByteArray(Charsets.UTF_8), "AES"),
            IvParameterSpec(iv.toByteArray(Charsets.UTF_8)),
        )
        val encrypted = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return encrypted.joinToString("") { "%02x".format(it) }
    }

    /** 与 cryptoAesDecrypt(data, tempKey) 一致：key = md5(tempKey)，iv = key 后 16 位。 */
    fun aesDecryptHex(hex: String, tempKey: String): String {
        val derived = md5(tempKey)
        val bytes = ByteArray(hex.length / 2) { i ->
            hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(derived.toByteArray(Charsets.UTF_8), "AES"),
            IvParameterSpec(derived.takeLast(16).toByteArray(Charsets.UTF_8)),
        )
        return String(cipher.doFinal(bytes), Charsets.UTF_8)
    }

    /**
     * 概念版 login_by_token 的 pk：原始 RSA（非标准填充）。
     * 明文 UTF-8 字节左对齐补 0 到模长（128 字节），做 m^e mod n，输出小写定长 hex。
     */
    fun rsaRawEncryptLite(plain: String): String {
        val bytes = plain.toByteArray(Charsets.UTF_8)
        val key = liteRsaKey
        val keyLength = (key.modulus.bitLength() + 7) / 8
        require(bytes.size <= keyLength) { "RSA plaintext too long" }
        val padded = ByteArray(keyLength)
        System.arraycopy(bytes, 0, padded, 0, bytes.size)
        val encrypted = BigInteger(1, padded).modPow(key.publicExponent, key.modulus)
        return encrypted.toString(16).padStart(keyLength * 2, '0')
    }

    private fun stringifyParam(value: Any?): String = when (value) {
        null -> ""
        is JSONObject, is JSONArray -> value.toString()
        is Boolean -> value.toString()
        is Double, is Float -> {
            val d = (value as Number).toDouble()
            if (d == Math.floor(d) && !d.isInfinite()) d.toLong().toString() else d.toString()
        }
        is Number, is String -> value.toString()
        else -> value.toString()
    }
}