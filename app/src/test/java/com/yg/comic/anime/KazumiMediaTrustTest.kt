package com.yg.comic.anime

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KazumiMediaTrustTest {
    private val origin = "https://play.dyttzyv.com/20261122/index.m3u8".toHttpUrl()

    @Test fun originIsTrustedWithoutLearningAndUnlistedHostIsRejected() {
        val trusted = newKazumiMediaTrust(origin)
        assertTrue(isTrustedKazumiMediaTarget(trusted, origin.resolve("seg/0.ts")!!))
        assertFalse(isTrustedKazumiMediaTarget(trusted, "https://unrelated.example.net/0.ts".toHttpUrl()))
    }

    @Test fun segmentOnDifferentCdnHostIsAllowedOnceListedInManifest() {
        val trusted = newKazumiMediaTrust(origin)
        val cdn = "https://cdn.other.org/720p/seg/1.ts".toHttpUrl()
        assertFalse("host must not be trusted before the manifest teaches it", isTrustedKazumiMediaTarget(trusted, cdn))
        val manifest = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=1000000
            https://cdn.other.org/720p/index.m3u8
        """.trimIndent()
        learnKazumiMediaHosts(trusted, manifest)
        assertTrue("cross-CDN segment listed in a trusted manifest must pass", isTrustedKazumiMediaTarget(trusted, cdn))
    }

    @Test fun privateLoopbackVpnAliasAndUnsafeUrlsAreNeverLearned() {
        val trusted = newKazumiMediaTrust(origin)
        val manifest = listOf(
            "https://127.0.0.1/seg.ts",
            "https://192.168.1.1/seg.ts",
            "https://198.18.0.1/seg.ts",
            "https://10.0.0.1/seg.ts",
            "https://localhost/seg.ts",
            "http://cdn.other.org/seg.ts",
            "https://cdn.other.org:8443/seg.ts",
            "https://user@cdn.other.org/seg.ts",
            "https://cdn.other.org/seg.ts#frag",
        ).joinToString("\n")
        learnKazumiMediaHosts(trusted, "#EXTM3U\n$manifest")
        for (bad in listOf(
            "https://127.0.0.1/seg.ts", "https://192.168.1.1/seg.ts",
            "https://198.18.0.1/seg.ts", "https://10.0.0.1/seg.ts",
            "http://cdn.other.org/seg.ts", "https://cdn.other.org:8443/seg.ts",
        )) {
            assertFalse(bad, isTrustedKazumiMediaTarget(trusted, bad.toHttpUrl()))
        }
    }

    @Test fun extractionOnlyTakesAbsoluteHttpsPublicUrls() {
        val hosts = extractKazumiMediaHosts(
            "#EXTM3U\nhttps://a.example.org/x.m3u8\nhttps://b.example.org/x.ts\n" +
                "http://c.example.org/x.ts\nrelative/seg.ts\n",
        )
        assertEquals(setOf("a.example.org", "b.example.org"), hosts)
    }

    @Test fun trustedHostCheckAlwaysRequiresSafePublicPage() {
        val trusted = newKazumiMediaTrust(origin)
        trusted.add("cdn.other.org")
        assertTrue(isTrustedKazumiMediaTarget(trusted, "https://cdn.other.org/seg.ts".toHttpUrl()))
        assertFalse("a trusted host still cannot be used over plain http",
            isTrustedKazumiMediaTarget(trusted, "http://cdn.other.org/seg.ts".toHttpUrl()))
        assertFalse("a trusted host still cannot use a non-443 port",
            isTrustedKazumiMediaTarget(trusted, "https://cdn.other.org:8443/seg.ts".toHttpUrl()))
    }
}
