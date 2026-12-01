package com.yg.comic.anime

import java.net.InetAddress
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * b/301: the user explicitly chose to follow the original Kazumi player. These tests lock in the
 * relaxed media gates: private / loopback / VPN-alias / plain-http / non-443 hosts are legal media
 * targets and origins, DNS runs through the system resolver with no filtering, redirects to any
 * http(s) host are followed. Only the http(s) scheme guard (inherent in HttpUrl) remains.
 */
class KazumiMediaRelaxTest {
    private val targets = listOf(
        "https://cdn.example.org/seg.ts",       // public https
        "http://cdn.example.org/seg.ts",        // plain http
        "https://cdn.example.org:8443/seg.ts",  // non-443
        "https://127.0.0.1/seg.ts",             // loopback
        "https://192.168.1.1/seg.ts",           // private LAN
        "https://10.0.0.1/seg.ts",              // private
        "https://198.18.0.1/seg.ts",            // VPN alias
        "https://localhost/seg.ts",             // hostname, no dot
    )

    @Test fun b301AllHttpSchemeTargetsAreAllowed() {
        assertTrue("b/301 must be enabled", KAZUMI_MEDIA_RELAX_B301)
        for (raw in targets) {
            val url = raw.toHttpUrlOrNull() ?: continue
            assertTrue("b/301 must allow $raw", isB301RelaxedMediaTarget(url))
        }
        assertFalse("non-http scheme string must not parse as HttpUrl",
            "ftp://cdn.example.org/seg.ts".toHttpUrlOrNull() != null)
    }

    @Test fun b301OriginsAcceptPlainHttpPrivateAndNon443() {
        assertNotNull(parseB301MediaOrigin("http://192.168.1.1:8080/live/index.m3u8"))
        assertNotNull(parseB301MediaOrigin("https://10.0.0.1/seg.ts"))
        assertNotNull(parseB301MediaOrigin("https://cdn.example.org:8443/index.m3u8"))
        assertEquals(null, parseB301MediaOrigin("ftp://cdn.example.org/x"))
    }

    @Test fun b301DnsKeepsSystemAnswersIncludingPrivateAndVpnAlias() {
        val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        val vpn = InetAddress.getByAddress(byteArrayOf(198.toByte(), 18, 0, 1))
        val public = InetAddress.getByAddress(byteArrayOf(8, 8, 4, 4))
        val answers = listOf(loopback, vpn, public)
        val system = Dns { answers }
        assertEquals("b/301 DNS must not filter any system answer",
            answers, kazumiMediaDnsLookupB301("any.host", system))
    }

    @Test fun b301RedirectsFollowAnyHttpSchemeHost() {
        val current = "https://origin.example.org/master.m3u8".toHttpUrl()
        for (location in listOf(
            "http://127.0.0.1/seg.ts", "https://192.168.1.1:8443/seg.ts",
            "https://198.18.0.1/seg.ts", "/relative/seg.ts",
        )) {
            assertNotNull("b/301 must follow redirect $location", learnB301RedirectTarget(current, location))
        }
        assertEquals(null, learnB301RedirectTarget(current, "ftp://cdn.example.org/seg.ts"))
    }
}
