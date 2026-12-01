package com.yg.comic.anime

import java.io.IOException
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.UnknownHostException
import java.nio.charset.CharacterCodingException
import java.util.concurrent.TimeUnit
import kotlinx.serialization.SerialName
import javax.net.ssl.SSLException
import kotlinx.serialization.Serializable
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

@Serializable
internal data class KazumiDownloadPlan(val url: String, val maxBytes: Int, val allowSystemProxy: Boolean, val rule: Boolean) {
    val sizeError get() = if (rule) "kazumi_rule_too_large" else "kazumi_index_too_large"
    val formatError get() = if (rule) "kazumi_invalid_rule" else "kazumi_invalid_index"
}

@Serializable
internal data class KazumiSearchPlan(
    val id: String,
    val name: String,
    val url: String?,
    val error: String?,
    @SerialName("json") val jsonResponse: Boolean,
    val maxBytes: Int,
    val playbackProblem: String?,
    val form: String? = null,
    val body: String? = null,
    @SerialName("content_type") val contentType: String? = null,
    val headers: Map<String, String> = emptyMap(),
)

@Serializable
internal data class KazumiPagePlan(
    val url: String, @SerialName("json") val jsonResponse: Boolean, val maxBytes: Int,
    val body: String? = null,
    @SerialName("content_type") val contentType: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val acceptMedia: Boolean = false,
)

@Serializable
internal data class KazumiMedia(val request: KazumiPagePlan? = null, val episode: AnimeEpisode? = null)

@Serializable
internal data class KazumiSearchPage(val url: String, val body: String, val contentType: String? = null)

// b/301: rule-level UA/Referer are now allowed on page requests (controlled passthrough).
// Values stay bounded and printable; any other header name remains rejected.
internal fun kazumiAllowedPageHeaders(headers: Map<String, String>): Boolean {
    val allowed = setOf("accept", "accept-language", "apikey", "authorization", "user-agent", "referer")
    return headers.all { (name, value) ->
        name.lowercase() in allowed && value.isNotBlank() && value.length <= 160 && value.all { it in ' '..'~' }
    }
}

internal class KazumiRepositoryDownloader(private val vpnActive: () -> Boolean) {
    private val siteDns = KazumiSiteDns(vpnActive)
    private val base = OkHttpClient.Builder()
        .addInterceptor(com.yg.comic.diagnostics.AppDiagnostics.network(com.yg.comic.diagnostics.DiagModule.ANIME))
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(6, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .build()

    fun load(plan: KazumiDownloadPlan): String {
        val client = client(plan.url, plan.allowSystemProxy)
        return fetchKazumiText(plan) { url ->
            client.newCall(Request.Builder().url(url).header("Accept", "application/json").build()).execute()
        }
    }

    fun loadSearch(plan: KazumiSearchPlan): KazumiSearchPage {
        val initial = plan.url ?: throw AnimeEngineException(plan.error ?: "kazumi_unsupported_rule")
        return loadPage(KazumiPagePlan(initial, plan.jsonResponse, plan.maxBytes,
            plan.body ?: plan.form, plan.contentType ?: plan.form?.let { "application/x-www-form-urlencoded" }, plan.headers))
    }

    fun loadPage(plan: KazumiPagePlan, observe: ((AnimeDiagDetail) -> Unit)? = null): KazumiSearchPage {
        val body = plan.body
        val mime = plan.contentType
        if ((body == null) != (mime == null) || body != null &&
            (body.encodeToByteArray().size > 16 * 1024 || mime !in setOf("application/json", "application/x-www-form-urlencoded")) ||
            !kazumiAllowedPageHeaders(plan.headers)) {
            throw AnimeEngineException("kazumi_unsupported_search_api")
        }
        val client = client(plan.url, allowSystemProxy = false, useSiteDns = true)
        val accept = when {
            plan.jsonResponse -> "application/json"
            plan.acceptMedia -> "text/html, application/xhtml+xml, video/mp4, application/vnd.apple.mpegurl, application/x-mpegurl, audio/mpegurl, audio/x-mpegurl"
            else -> "text/html, application/xhtml+xml"
        }
        val started = System.nanoTime()
        return fetchKazumiPage(plan, observe) { url ->
            val remaining = TimeUnit.SECONDS.toNanos(12) - (System.nanoTime() - started)
            if (remaining <= 0L) throw AnimeEngineException("kazumi_timeout")
            val request = Request.Builder().url(url).header("Accept", accept)
            for ((name, value) in plan.headers) request.header(name, value)
            if (body != null) request.post(body.toRequestBody(requireNotNull(mime).toMediaType()))
            val call = client.newCall(request.build())
            call.timeout().timeout(remaining, TimeUnit.NANOSECONDS)
            call.execute()
        }
    }

    private fun client(url: String, allowSystemProxy: Boolean, useSiteDns: Boolean = false): OkHttpClient {
        val initialHost = url.toHttpUrlOrNull()?.host ?: throw AnimeEngineException("kazumi_invalid_url")
        return base.newBuilder().apply {
            // A local system proxy resolves CONNECT destinations itself. Only fixed, TLS-verified
            // repository paths can delegate resolution; custom destinations must use our DNS filter.
            val systemProxy = if (allowSystemProxy) ProxySelector.getDefault() else null
            if (systemProxy == null) proxy(Proxy.NO_PROXY) else proxySelector(systemProxy)
            if (useSiteDns) dns(siteDns) else dns { host ->
                val answers = Dns.SYSTEM.lookup(host)
                if (allowSystemProxy && host != initialHost) answers // OS-configured proxy endpoint
                else filterKazumiAddresses(answers, allowVpnAlias = allowSystemProxy && vpnActive())
                    .ifEmpty { throw NonPublicKazumiAddress() }
            }
            retryOnConnectionFailure(allowSystemProxy)
        }.build()
    }
}

internal fun fetchKazumiText(plan: KazumiDownloadPlan, execute: (HttpUrl) -> Response): String =
    fetchKazumiResource(plan.url, plan.allowSystemProxy, plan.maxBytes, plan.sizeError, plan.formatError, false, execute = execute).body

internal fun fetchKazumiPage(plan: KazumiPagePlan, observe: ((AnimeDiagDetail) -> Unit)? = null,
    execute: (HttpUrl) -> Response,
): KazumiSearchPage =
    fetchKazumiResource(plan.url, false, plan.maxBytes, "kazumi_page_too_large", "kazumi_search_response",
        search = true, follow = plan.body == null, acceptMedia = plan.acceptMedia && !plan.jsonResponse && plan.body == null,
        observe = observe, execute = execute)

private val kazumiMediaResponseTypes = setOf(
    "video/mp4", "application/vnd.apple.mpegurl", "application/x-mpegurl", "audio/mpegurl", "audio/x-mpegurl",
)

private fun fetchKazumiResource(
    rawUrl: String, allowSystemProxy: Boolean, maxBytes: Int, sizeError: String,
    formatError: String, search: Boolean, follow: Boolean = true,
    acceptMedia: Boolean = false, observe: ((AnimeDiagDetail) -> Unit)? = null, execute: (HttpUrl) -> Response,
): KazumiSearchPage {
    fun valid(url: HttpUrl) = if (search) url.isSafePublicPage() else url.isSafeRepositoryResource()
    val initial = rawUrl.toHttpUrlOrNull()?.takeIf(::valid)
        ?: throw AnimeEngineException("kazumi_invalid_url")
    var target = initial
    try {
        repeat(3) {
            target = execute(target).use { response ->
                observe?.invoke(AnimeDiagDetail.response(response.code, response.headers.values("Content-Type").singleOrNull()))
                if (response.code in setOf(301, 302, 303, 307, 308)) {
                    if (!follow) throw AnimeEngineException("kazumi_redirect")
                    val next = response.header("Location")?.let(target::resolve)
                        ?.takeIf { valid(it) && it.host == initial.host }
                        ?.takeIf { !allowSystemProxy || it == initial }
                        ?: throw AnimeEngineException("kazumi_redirect")
                    return@use next
                }
                if (!response.isSuccessful) throw AnimeEngineException("kazumi_http_${response.code}")
                if (acceptMedia && response.code in setOf(200, 206)) {
                    val mime = response.headers.values("Content-Type").singleOrNull()
                        ?.substringBefore(';')?.trim()?.lowercase()
                    if (mime != null && mime in kazumiMediaResponseTypes) {
                        // Media3 will stream and validate the body through its restricted data source.
                        return KazumiSearchPage(target.toString(), "", mime)
                    }
                }
                val body = response.body
                val bound = maxBytes.toLong()
                val source = body.source()
                if (body.contentLength() > bound || source.request(bound + 1)) throw AnimeEngineException(sizeError)
                return KazumiSearchPage(target.toString(), source.readByteArray().decodeToString(throwOnInvalidSequence = true))
            }
        }
        throw AnimeEngineException("kazumi_redirect")
    } catch (_: KazumiVpnDnsFailure) {
        throw AnimeEngineException("kazumi_vpn_dns_failed")
    } catch (_: NonPublicKazumiAddress) {
        throw AnimeEngineException("kazumi_nonpublic_address")
    } catch (_: UnknownHostException) {
        throw AnimeEngineException("kazumi_dns_failed")
    } catch (_: SSLException) {
        throw AnimeEngineException("kazumi_tls_failed")
    } catch (_: InterruptedIOException) {
        throw AnimeEngineException("kazumi_timeout")
    } catch (_: CharacterCodingException) {
        throw AnimeEngineException(formatError)
    } catch (_: IOException) {
        throw AnimeEngineException("kazumi_connect_failed")
    }
}

internal fun HttpUrl.isSafePublicPage(): Boolean = toString().length <= 2048 && isHttps && port == 443 &&
    host.contains('.') && !host.endsWith('.') && host.substringAfterLast('.') !in setOf("localhost", "local", "internal") &&
    host.any { !it.isDigit() && it != '.' } && username.isEmpty() && password.isEmpty() && fragment == null

private fun HttpUrl.isSafeRepositoryResource(): Boolean = isSafePublicPage() && query == null &&
    encodedPathSegments.all { it.isNotEmpty() && it.all { c -> c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c in "._-" } } &&
    encodedPath.endsWith(".json")

internal fun filterKazumiAddresses(addresses: List<InetAddress>, allowVpnAlias: Boolean): List<InetAddress> =
    addresses.filter { address ->
        val bytes = address.address
        val a = bytes[0].toInt() and 0xff
        val b = bytes[1].toInt() and 0xff
        val c = bytes[2].toInt() and 0xff
        if (bytes.size == 4) {
            val vpnAlias = a == 198 && b in 18..19
            (vpnAlias && allowVpnAlias) || !(a == 0 || a == 10 || a == 127 || a >= 224 ||
                a == 100 && b in 64..127 || a == 169 && b == 254 || a == 172 && b in 16..31 ||
                a == 192 && (b == 0 || b == 168 || b == 88 && c == 99) ||
                a == 198 && (vpnAlias || b == 51 && c == 100) || a == 203 && b == 0 && c == 113)
        } else {
            val d = bytes[3].toInt() and 0xff
            a and 0xe0 == 0x20 && !(a == 0x20 && (b == 2 || b == 1 && (c < 2 || c == 0x0d && d == 0xb8))) &&
                !(a == 0x3f && b == 0xff && c < 0x10)
        }
    }
