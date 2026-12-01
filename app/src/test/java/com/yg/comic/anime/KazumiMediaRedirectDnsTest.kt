package com.yg.comic.anime

import com.yg.comic.diagnostics.DiagError
import java.net.InetAddress
import java.net.UnknownHostException
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class KazumiMediaRedirectDnsTest {
    private val origin = "https://play.example.org/master.m3u8".toHttpUrl()

    @Test fun redirectFromTrustedHostLearnsSafePublicHttpsHostOnly() {
        val trust = newKazumiMediaTrust(origin)
        val cdn = "https://cdn.example.net/seg/0.ts".toHttpUrl()
        assertFalse(isTrustedKazumiMediaTarget(trust, cdn))

        val learned = learnKazumiRedirectTarget(trust, origin, "https://cdn.example.net/seg/0.ts")
        assertEquals(cdn, learned)
        assertTrue("redirect to a safe public https host must be trusted", isTrustedKazumiMediaTarget(trust, cdn))

        for (bad in listOf(
            "http://plain.example.net/seg.ts",
            "https://plain.example.net:8443/seg.ts",
            "https://127.0.0.1/seg.ts",
            "https://192.168.1.1/seg.ts",
            "https://10.0.0.5/seg.ts",
            "https://cdn.example.net/seg.ts#frag",
        )) {
            val result = learnKazumiRedirectTarget(trust, origin, bad)
            assertEquals("unsafe redirect target must not be learned: $bad", null, result)
        }
    }

    @Test fun redirectResolvesRelativeLocationAgainstCurrentHost() {
        val trust = newKazumiMediaTrust(origin)
        val result = learnKazumiRedirectTarget(trust, origin, "../cdn/seg/1.ts")
        assertEquals("https://play.example.org/cdn/seg/1.ts".toHttpUrl(), result)
        assertTrue(isTrustedKazumiMediaTarget(trust, result!!))
    }

    @Test fun mediaDnsAllowsVpnAliasButBlocksRealPrivateAddresses() {
        val trust = newKazumiMediaTrust(origin)
        val host = "play.example.org"
        val answers = listOf(
            InetAddress.getByName("198.18.0.9"),
            InetAddress.getByName("10.0.0.5"),
            InetAddress.getByName("127.0.0.1"),
            InetAddress.getByName("192.168.1.1"),
        )
        val system = Dns { answers }
        val resolved = kazumiMediaDnsLookup(host, trust, system)
        assertEquals("only the VPN alias should survive", listOf("198.18.0.9"), resolved.map { it.hostAddress })
    }

    @Test fun mediaDnsKeepsPublicAddressesAndRejectsUntrustedHost() {
        val trust = newKazumiMediaTrust(origin)
        val system = Dns { listOf(InetAddress.getByName("1.1.1.1")) }
        assertEquals(listOf("1.1.1.1"), kazumiMediaDnsLookup("play.example.org", trust, system).map { it.hostAddress })

        try {
            kazumiMediaDnsLookup("unrelated.example.net", trust, system)
            fail("DNS lookup for a host outside the trust set must be rejected")
        } catch (_: UnknownHostException) { }
    }

    @Test fun mediaDnsRejectsWhenOnlyPrivateAnswersRemain() {
        val trust = newKazumiMediaTrust(origin)
        val system = Dns { listOf(InetAddress.getByName("10.0.0.5")) }
        try {
            kazumiMediaDnsLookup("play.example.org", trust, system)
            fail("a DNS answer with only real private addresses must be rejected")
        } catch (_: UnknownHostException) { }
    }

    @Test fun mediaRequestCarriesUserAgentEncodingAndRange() {
        val input = Request.Builder().url(origin).header("Range", "bytes=42-").build()
        val request = kazumiMediaRequest(input, origin)
        assertNotNull("a normal User-Agent must be sent", request.header("User-Agent"))
        assertTrue("User-Agent must not be blank", request.header("User-Agent")!!.isNotBlank())
        assertEquals("identity", request.header("Accept-Encoding"))
        assertEquals("bytes=42-", request.header("Range"))
    }

    @Test fun media3ErrorCodeMapsToRealCategory() {
        assertEquals(DiagError.IO, media3ErrorCategory(2001))
        assertEquals(DiagError.TIMEOUT, media3ErrorCategory(2002))
        assertEquals(DiagError.HTTP, media3ErrorCategory(2004))
        assertEquals(DiagError.PARSE, media3ErrorCategory(3001))
        assertEquals(DiagError.STATE, media3ErrorCategory(4001))
        assertEquals(DiagError.UNKNOWN, media3ErrorCategory(1000))
        assertEquals(DiagError.UNKNOWN, media3ErrorCategory(-1))
    }
}
