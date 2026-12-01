@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.yg.comic.anime

import android.net.Uri
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.hls.playlist.DefaultHlsPlaylistParserFactory
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParserFactory
import androidx.media3.exoplayer.upstream.ParsingLoadable
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import okhttp3.Authenticator
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer

private const val MAX_MANIFEST_BYTES = 1024 * 1024

/**
 * b/301: the user explicitly chose to follow the original Kazumi player — media requests no longer
 * require a safe-public host / trust-set / DNS gate, and follow plain-http / non-443 / private hosts.
 * Flip this single flag to false to roll back to the hardened path (all legacy checks stay in place).
 */
internal const val KAZUMI_MEDIA_RELAX_B301 = true

/** Hosts we allow a media client to resolve. Seeded with the origin host; grows from URLs found inside trusted manifests. */
internal typealias KazumiMediaTrust = MutableSet<String>

private val absoluteUrlInManifest = Regex("""https?://[^\s"'<>\]]+""")

internal fun newKazumiMediaTrust(origin: HttpUrl): KazumiMediaTrust =
    ConcurrentHashMap.newKeySet<String>().apply { add(origin.host) }

/** Extract absolute, safe-public http(s) hosts referenced by a playlist body. Relative URLs resolve to the current host and need no entry. */
internal fun extractKazumiMediaHosts(manifest: String): Set<String> =
    absoluteUrlInManifest.findAll(manifest)
        .mapNotNull { it.value.toHttpUrlOrNull()?.takeIf { url -> url.isSafePublicPage() }?.host }
        .toSet()

internal fun learnKazumiMediaHosts(trust: KazumiMediaTrust, manifest: String) {
    trust.addAll(extractKazumiMediaHosts(manifest))
}

/** A media target is allowed only when it is a safe public https page AND its host is in our trust set. */
internal fun isTrustedKazumiMediaTarget(trust: KazumiMediaTrust, target: HttpUrl): Boolean =
    target.isSafePublicPage() && target.host in trust

// ---- b/301 relaxed media policy (user opted in to follow the original Kazumi player) ----
// HttpUrl only parses http/https, so the scheme guard is inherently kept; every host, port,
// plain-http URL and private/loopback/VPN-alias address is now a legal media target.

/** b/301: any http(s) URL is a legal media target (no safe-public / trust-set requirement). */
internal fun isB301RelaxedMediaTarget(target: HttpUrl): Boolean =
    target.scheme == "http" || target.scheme == "https"

/** b/301: parse any http(s) URL as a media origin (no safe-public requirement). */
internal fun parseB301MediaOrigin(raw: String): HttpUrl? = raw.toHttpUrlOrNull()

/** b/301: resolve through the system DNS with no trust gate and no private/loopback/VPN filtering. */
internal fun kazumiMediaDnsLookupB301(host: String, system: Dns): List<InetAddress> {
    val answers = system.lookup(host)
    if (answers.isEmpty()) throw UnknownHostException("No routable Kazumi media address")
    return answers
}

/** b/301: follow any http(s) redirect Location; other schemes are still refused. */
internal fun learnB301RedirectTarget(current: HttpUrl, location: String): HttpUrl? =
    current.resolve(location)?.takeIf { it.scheme == "http" || it.scheme == "https" }

/**
 * A redirect Location from an already-trusted target may widen the trust set, but only to a
 * safe public https host — private/loopback/VPN-alias/plain-http/non-443 hosts are refused.
 * This mirrors the original player's "follow the URL the rule gave us" behaviour without
 * dropping the SSRF guardrail. Returns the resolved URL on success, null when unsafe.
 */
internal fun learnKazumiRedirectTarget(trust: KazumiMediaTrust, current: HttpUrl, location: String): HttpUrl? {
    val resolved = current.resolve(location)?.takeIf { it.isSafePublicPage() } ?: return null
    trust.add(resolved.host)
    return resolved
}

/**
 * Media-layer DNS: the host must already be in the trust set, then system resolution is used
 * (the player follows the system/VPN route, matching the original player). VPN aliases such as
 * 198.18/19.x are intentionally allowed because the TUN VPN maps them to real destinations, but
 * genuine private/link-local ranges stay blocked — the host-level trust set remains the SSRF gate.
 */
internal fun kazumiMediaDnsLookup(host: String, trust: KazumiMediaTrust, system: Dns): List<InetAddress> {
    if (host !in trust) throw UnknownHostException("Unexpected Kazumi media origin")
    val answers = filterKazumiAddresses(system.lookup(host), allowVpnAlias = true)
    if (answers.isEmpty()) throw UnknownHostException("No routable Kazumi media address")
    return answers
}

/** A normal browser User-Agent; rules cannot carry one through the engine, so we always send this. */
private const val KAZUMI_MEDIA_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Mobile Safari/537.36"

/**
 * Build a media request that carries UA + encoding while preserving the player's Range header.
 * b/301: when the installed rule carries a non-blank user_agent/referer, they override the
 * built-in browser UA / add a Referer so anti-leech sites serve the media (controlled passthrough).
 */
internal fun kazumiMediaRequest(
    input: Request,
    target: HttpUrl,
    ruleUserAgent: String? = null,
    ruleReferer: String? = null,
): Request {
    val ua = ruleUserAgent?.takeIf { it.isNotBlank() } ?: KAZUMI_MEDIA_USER_AGENT
    return Request.Builder().url(target)
        .header("User-Agent", ua)
        .header("Accept-Encoding", "identity")
        .apply {
            if (!ruleReferer.isNullOrBlank()) header("Referer", ruleReferer)
            input.header("Range")?.let { header("Range", it) }
        }
        .build()
}

/** Only m3u8 manifest responses teach new hosts; plain media segments never widen the trust set. */
private fun isKazumiManifestResponse(target: HttpUrl, response: Response): Boolean {
    val mime = response.body.contentType()?.toString().orEmpty()
    return mime.contains("mpegurl", ignoreCase = true) || target.encodedPath.endsWith(".m3u8", ignoreCase = true)
}

internal fun isKazumiMediaDestination(origin: HttpUrl, target: HttpUrl): Boolean =
    origin.isSafePublicPage() && target.isSafePublicPage() && origin.host == target.host

internal fun kazumiMediaFactory(
    raw: String,
    hls: Boolean,
    vpnActive: () -> Boolean,
    ruleUserAgent: String? = null,
    ruleReferer: String? = null,
): OkHttpDataSource.Factory {
    // vpnActive is intentionally unused now: the media client follows the system DNS/proxy route
    // (matching the original player) instead of overriding it with a custom resolver.
    return OkHttpDataSource.Factory(kazumiMediaClient(raw, hls, ruleUserAgent, ruleReferer))
}

internal fun kazumiMediaClient(
    raw: String,
    hls: Boolean,
    ruleUserAgent: String? = null,
    ruleReferer: String? = null,
): OkHttpClient {
    val origin = (if (KAZUMI_MEDIA_RELAX_B301) parseB301MediaOrigin(raw)
        else raw.toHttpUrlOrNull()?.takeIf { it.isSafePublicPage() })
        ?: throw IllegalArgumentException("Invalid Kazumi media origin")
    // Trust starts at the origin host and only grows from URLs found inside trusted manifests
    // and from safe-public redirect Locations. In b/301 relaxed mode the trust set is still built
    // (for diagnostics) but is no longer a gate — any http(s) target/DNS answer/redirect is allowed.
    val trust = newKazumiMediaTrust(origin)
    val limit = if (hls) 64L * 1024 * 1024 else 512L * 1024 * 1024
    return OkHttpClient.Builder()
        .addInterceptor(com.yg.comic.diagnostics.AppDiagnostics.network(com.yg.comic.diagnostics.DiagModule.ANIME))
        // No explicit Proxy.NO_PROXY: follow the system proxy/VPN route like the original player.
        .dns { host ->
            if (KAZUMI_MEDIA_RELAX_B301) kazumiMediaDnsLookupB301(host, Dns.SYSTEM)
            else kazumiMediaDnsLookup(host, trust, Dns.SYSTEM)
        }
        .cookieJar(CookieJar.NO_COOKIES)
        .authenticator(Authenticator.NONE)
        .proxyAuthenticator(Authenticator.NONE)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(if (hls) 25 else 180, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val input = chain.request()
            if (input.method != "GET") throw IOException("Unexpected Kazumi media method")
            var target = input.url
            var response: Response? = null
            for (hop in 0..2) {
                val allowed = if (KAZUMI_MEDIA_RELAX_B301) isB301RelaxedMediaTarget(target)
                    else isTrustedKazumiMediaTarget(trust, target)
                // b/301: record the effective gate so diagnostics can tell hardened vs relaxed mode apart.
                com.yg.comic.diagnostics.AppDiagnostics.record(
                    com.yg.comic.diagnostics.DiagEvent(
                        com.yg.comic.diagnostics.DiagModule.ANIME,
                        com.yg.comic.diagnostics.DiagPhase.MEDIA_GATE,
                        count = if (KAZUMI_MEDIA_RELAX_B301) 1 else 0,
                    )
                )
                if (!allowed) throw IOException("Blocked Kazumi media destination")
                val request = kazumiMediaRequest(input, target, ruleUserAgent, ruleReferer)
                val candidate = chain.proceed(request)
                if (candidate.code !in setOf(301, 302, 303, 307, 308)) {
                    // A manifest fetched from a trusted host may point its media segments at another CDN host.
                    // Learn those hosts from the manifest body so follow-up segment requests pass the same checks.
                    if (hls && candidate.isSuccessful && isKazumiManifestResponse(target, candidate)) {
                        candidate.peekBody(MAX_MANIFEST_BYTES.toLong()).use { peek ->
                            val text = peek.string().trimStart()
                            if (text.startsWith("#EXTM3U", ignoreCase = true)) learnKazumiMediaHosts(trust, text)
                        }
                    }
                    response = candidate
                    break
                }
                // Follow the redirect like the original player, but only into a safe-public
                // https host: that host is learned into the trust set so the next hop passes.
                target = candidate.use { it.header("Location")?.let { loc ->
                    if (KAZUMI_MEDIA_RELAX_B301) learnB301RedirectTarget(target, loc)
                    else learnKazumiRedirectTarget(trust, target, loc)
                } }
                    ?: throw IOException("Invalid Kazumi media redirect")
            }
            val final = response ?: throw IOException("Too many Kazumi media redirects")
            if (!final.isSuccessful) {
                // Media3 reads the entire error body; it needs only the status and headers.
                final.close()
                final.newBuilder().body(ByteArray(0).toResponseBody()).build()
            } else if (final.body.contentLength() > limit) {
                final.close()
                throw IOException("Kazumi media response is too large")
            } else final.newBuilder().body(BoundedMediaBody(final.body, limit)).build()
        }.build()
}

private class BoundedMediaBody(private val body: ResponseBody, limit: Long) : ResponseBody() {
    private val bounded = object : ForwardingSource(body.source()) {
        var remaining = limit
        override fun read(sink: Buffer, byteCount: Long): Long {
            val n = super.read(sink, minOf(remaining + 1, byteCount))
            if (n > remaining) throw IOException("Kazumi media response is too large")
            if (n > 0) remaining -= n
            return n
        }
    }.buffer()
    override fun contentType() = body.contentType()
    override fun contentLength() = body.contentLength()
    override fun source(): BufferedSource = bounded
}

internal fun readClearKazumiManifest(input: InputStream): ByteArray {
    val buffer = java.io.ByteArrayOutputStream()
    val chunk = ByteArray(8192)
    while (true) {
        val count = input.read(chunk)
        if (count < 0) break
        if (buffer.size() + count > MAX_MANIFEST_BYTES) throw IOException("Kazumi manifest is too large")
        buffer.write(chunk, 0, count)
    }
    val bytes = buffer.toByteArray()
    for (line in bytes.decodeToString().lineSequence()) {
        val tag = line.trim()
        if (tag.startsWith("#EXT-X-SESSION-KEY:") ||
            tag.startsWith("#EXT-X-KEY:") && tag != "#EXT-X-KEY:METHOD=NONE") {
            throw IOException("Encrypted Kazumi HLS is unsupported")
        }
    }
    return bytes
}

internal class ClearKazumiHlsParserFactory : HlsPlaylistParserFactory {
    private val parserFactory = DefaultHlsPlaylistParserFactory()
    override fun createPlaylistParser(): ParsingLoadable.Parser<HlsPlaylist> = wrap(parserFactory.createPlaylistParser())
    override fun createPlaylistParser(
        multivariantPlaylist: HlsMultivariantPlaylist,
        previousMediaPlaylist: HlsMediaPlaylist?,
    ): ParsingLoadable.Parser<HlsPlaylist> = wrap(parserFactory.createPlaylistParser(multivariantPlaylist, previousMediaPlaylist))

    private fun wrap(parser: ParsingLoadable.Parser<HlsPlaylist>) = ParsingLoadable.Parser<HlsPlaylist> { uri: Uri, input: InputStream ->
        parser.parse(uri, readClearKazumiManifest(input).inputStream())
    }
}
