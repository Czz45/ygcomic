package com.yg.comic.anime

import java.net.InetAddress
import java.net.SocketTimeoutException
import javax.net.ssl.SSLHandshakeException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KazumiRepositoryDownloadTest {
    private val pkg = "https://repo.example.org/dir/index.json"
    private val official = "https://raw.githubusercontent.com/Predidit/KazumiRules/main/index.json"
    private val index = KazumiDownloadPlan(pkg, 524288, false, false)

    @Test fun redirectKeepsHttpsOriginAndTrustedResourceScope() {
        val visited = mutableListOf<String>()
        val contents = fetchKazumiText(index) { url ->
            visited += url.encodedPath
            if (visited.size == 1) reply(url.toString(), 307, location = "/mirror/index.json")
            else reply(url.toString(), 200, "[]".encodeToByteArray())
        }
        assertEquals("[]", contents)
        assertEquals(listOf("/dir/index.json", "/mirror/index.json"), visited)
        for (location in listOf("http://repo.example.org/index.json", "https://other.example.org/index.json")) {
            assertEquals("kazumi_redirect", error { fetchKazumiText(index) { url -> reply(url.toString(), 302, location = location) } })
        }
        val scoped = index.copy(url = official, allowSystemProxy = true)
        assertEquals("kazumi_redirect", error {
            fetchKazumiText(scoped) { url -> reply(url.toString(), 302, location = "/Another/Repo/main/index.json") }
        })
    }

    @Test fun nonPublicDnsIsFilteredEvenWithVpnUnlessThisResourceIsTrusted() {
        val normal = InetAddress.getByAddress(byteArrayOf(8, 8, 4, 4))
        val local = InetAddress.getLoopbackAddress()
        val fake = InetAddress.getByAddress(byteArrayOf(198.toByte(), 19, 0, 2))
        val addresses = listOf(local, fake, normal)
        assertEquals(listOf(normal), filterKazumiAddresses(addresses, allowVpnAlias = false))
        assertEquals(listOf(fake, normal), filterKazumiAddresses(addresses, allowVpnAlias = true))
        assertTrue(filterKazumiAddresses(listOf(local), allowVpnAlias = true).isEmpty())
    }

    @Test fun httpTlsTimeoutAndInvalidBytesAreDistinguished() {
        assertEquals("kazumi_http_404", error { fetchKazumiText(index) { reply(it.toString(), 404) } })
        assertEquals("kazumi_tls_failed", error { fetchKazumiText(index) { throw SSLHandshakeException("invalid chain") } })
        assertEquals("kazumi_timeout", error { fetchKazumiText(index) { throw SocketTimeoutException() } })
        assertEquals("kazumi_invalid_index", error { fetchKazumiText(index) { reply(it.toString(), 200, byteArrayOf(0xC3.toByte(), 0x28)) } })
        assertEquals("kazumi_rule_too_large", error {
            fetchKazumiText(index.copy(maxBytes = 65536, rule = true)) { reply(it.toString(), 200, ByteArray(65537)) }
        })
    }

    @Test fun b301RuleHeadersAllowUserAgentAndRefererButStillBoundValues() {
        val ok = mapOf(
            "user-agent" to "Mozilla/5.0 (b301)",
            "referer" to "https://catalog.example.org/ep/",
            "accept-language" to "zh-CN",
        )
        assertTrue(kazumiAllowedPageHeaders(ok))
        // b/301: other arbitrary headers stay rejected
        assertFalse(kazumiAllowedPageHeaders(mapOf("x-evil" to "1")))
        // value sanity still enforced even for allowed names
        assertFalse(kazumiAllowedPageHeaders(mapOf("referer" to " ")))
        assertFalse(kazumiAllowedPageHeaders(mapOf("user-agent" to "a".repeat(161))))
    }

    @Test fun mediaResponseDoesNotDecodeVideoAsPageText() {
        val url = "https://repo.example.org/watch?id=1"
        val plan = KazumiPagePlan(url, jsonResponse = false, maxBytes = 1, acceptMedia = true)
        val bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
        val mp4 = fetchKazumiPage(plan) {
            reply(it.toString(), 200, bytes).newBuilder().header("Content-Type", "Video/MP4").build()
        }
        assertEquals(KazumiSearchPage(url, "", "video/mp4"), mp4)
        assertEquals("kazumi_page_too_large", error {
            fetchKazumiPage(plan.copy(acceptMedia = false)) {
                reply(it.toString(), 200, bytes).newBuilder().header("Content-Type", "video/mp4").build()
            }
        })
        assertEquals("kazumi_redirect", error {
            fetchKazumiPage(plan) { reply(it.toString(), 302, location = "https://other.example.org/watch") }
        })
        assertEquals("kazumi_http_403", error {
            fetchKazumiPage(plan) { reply(it.toString(), 403).newBuilder().header("Content-Type", "video/mp4").build() }
        })
    }

    private fun error(block: () -> Unit) = (runCatching(block).exceptionOrNull() as? AnimeEngineException)?.code
    private fun reply(url: String, status: Int, bytes: ByteArray = byteArrayOf(), location: String? = null) =
        Response.Builder().request(Request.Builder().url(url).build()).protocol(Protocol.HTTP_1_1)
            .code(status).message("fixture").body(bytes.toResponseBody("application/json".toMediaType()))
            .apply { if (location != null) header("Location", location) }.build()
}
