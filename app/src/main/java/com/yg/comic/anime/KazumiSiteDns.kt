package com.yg.comic.anime

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

internal fun kazumiVpnDetector(context: Context): () -> Boolean {
    val connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java)
    return {
        connectivity?.getNetworkCapabilities(connectivity.activeNetwork)
            ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    }
}

internal class NonPublicKazumiAddress : UnknownHostException("Non-public Kazumi DNS response")
internal class KazumiVpnDnsFailure : UnknownHostException("No public DNS answer for Kazumi on VPN")

internal class KazumiSiteDns(
    private val vpnActive: () -> Boolean,
    private val system: Dns = Dns.SYSTEM,
    private val fallback: Dns = KazumiBackupDns,
) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val answers = system.lookup(hostname)
        val public = filterKazumiAddresses(answers, allowVpnAlias = false)
        if (public.isNotEmpty()) return public
        if (answers.isEmpty() || answers.any { !it.isKazumiVpnAlias() } || !vpnActive() ||
            !hostname.isKazumiBackupHostname()) throw NonPublicKazumiAddress()

        val resolved = try {
            fallback.lookup(hostname)
        } catch (_: IOException) {
            throw KazumiVpnDnsFailure()
        }
        return filterKazumiAddresses(resolved, allowVpnAlias = false)
            .ifEmpty { throw KazumiVpnDnsFailure() }
    }
}

internal fun InetAddress.isKazumiVpnAlias(): Boolean = address.let {
    it.size == 4 && it[0].toInt() and 0xff == 198 && it[1].toInt() in 18..19
}

private val dnsLabel = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
private fun String.isKazumiBackupHostname(): Boolean = length <= 253 && '.' in this &&
    split('.').all(dnsLabel::matches) && substringAfterLast('.').any(Char::isLetter) &&
    substringAfterLast('.') !in setOf("localhost", "local", "internal", "lan", "home", "arpa", "onion", "test", "invalid")

private object KazumiBackupDns : Dns {
    private val endpoint = "https://cloudflare-dns.com/dns-query".toHttpUrl()
    private const val MAX_BYTES = 16 * 1024L
    private val json = Json { ignoreUnknownKeys = true }
    private val client by lazy {
        // Fixed resolver bootstrap avoids asking the same synthetic DNS; Android still routes the sockets.
        val bootstrap = listOf("1.1.1.1", "1.0.0.1", "2606:4700:4700::1111", "2606:4700:4700::1001")
            .mapNotNull(::kazumiNumericAddress)
        OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
            .dns { if (it == endpoint.host) bootstrap else throw UnknownHostException() }
            .followRedirects(false).followSslRedirects(false)
            .connectTimeout(1, TimeUnit.SECONDS).readTimeout(2, TimeUnit.SECONDS)
            .build()
    }

    override fun lookup(hostname: String): List<InetAddress> {
        val started = System.nanoTime()
        for ((name, type) in listOf("A" to 1, "AAAA" to 28)) {
            val remaining = TimeUnit.SECONDS.toNanos(3) - (System.nanoTime() - started)
            if (remaining <= 0L) break
            val request = Request.Builder().url(endpoint.newBuilder()
                .addQueryParameter("name", hostname).addQueryParameter("type", name).build())
                .header("Accept", "application/dns-json").build()
            val call = client.newCall(request)
            call.timeout().timeout(remaining, TimeUnit.NANOSECONDS)
            val answers = call.execute().use { response ->
                if (!response.isSuccessful) throw IOException("Public DNS request failed")
                val source = response.body.source()
                if (response.body.contentLength() > MAX_BYTES || source.request(MAX_BYTES + 1)) {
                    throw IOException("Public DNS response exceeded size limit")
                }
                decodeKazumiBackupDns(source.readUtf8(), type)
            }
            if (answers.isNotEmpty()) return answers
        }
        return emptyList()
    }

    @Serializable data class Record(val type: Int, val data: String)
    @Serializable data class Reply(@SerialName("Status") val status: Int,
        @SerialName("Answer") val answers: List<Record> = emptyList())

    fun decode(text: String, type: Int): List<InetAddress> {
        val reply = try { json.decodeFromString<Reply>(text) }
        catch (_: IllegalArgumentException) { throw IOException("Invalid public DNS response") }
        if (reply.status != 0) return emptyList()
        return filterKazumiAddresses(reply.answers.asSequence().filter { it.type == type }
            .mapNotNull { kazumiNumericAddress(it.data) }
            .filter { it.address.size == if (type == 1) 4 else 16 }
            .distinct().take(16).toList(), allowVpnAlias = false)
    }
}

internal fun decodeKazumiBackupDns(text: String, type: Int): List<InetAddress> = KazumiBackupDns.decode(text, type)

private fun kazumiNumericAddress(raw: String): InetAddress? {
    if (raw.length > 45) return null
    if (':' in raw) {
        if (raw.any { it !in "0123456789abcdefABCDEF:." }) return null
        return try { InetAddress.getByName(raw) } catch (_: UnknownHostException) { null }
    }
    val parts = raw.split('.')
    if (parts.size != 4 || parts.any { it.isEmpty() || it.length > 3 || it.any { c -> c !in '0'..'9' } }) return null
    val bytes = parts.map { it.toInt().takeIf { value -> value in 0..255 }?.toByte() ?: return null }
    return InetAddress.getByAddress(bytes.toByteArray())
}
