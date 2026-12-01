package com.yg.comic.anime

import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException
import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class KazumiSiteDnsTest {
    private val host = "anime.example.org"
    private val public = ip(8, 8, 4, 4)
    private val alias = ip(198, 19, 3, 7)
    private val private = ip(192, 168, 0, 7)
    private val loopback = ip(127, 0, 0, 1)

    @Test fun vpnAliasesUseOnlyPublicFallbackAnswers() {
        val dns = fixture(true, listOf(alias, ip(198, 18, 2, 2))) { name ->
            assertEquals(host, name)
            listOf(private, public, loopback, alias)
        }
        assertEquals(listOf(public), dns.lookup(host))
    }

    @Test fun systemPublicAnswersNeverUseFallback() {
        val dns = fixture(true, listOf(alias, private, public)) { error("Unexpected DNS fallback") }
        assertEquals(listOf(public), dns.lookup(host))
    }

    @Test fun vpnOffOrAnyRealPrivateAnswerNeverUsesFallback() {
        val cases = listOf(false to listOf(alias), true to listOf(private), true to listOf(loopback, alias))
        for ((vpn, system) in cases) {
            val dns = fixture(vpn, system) { error("Unexpected DNS fallback") }
            assertThrows(UnknownHostException::class.java) { dns.lookup(host) }
        }
    }

    @Test fun emptySystemAnswersDoNotTriggerFallback() {
        val dns = fixture(true, emptyList()) { error("Unexpected DNS fallback") }
        assertThrows(UnknownHostException::class.java) { dns.lookup(host) }
    }

    @Test fun fallbackTimeoutAndNonPublicAnswersCannotOpenAConnection() {
        val lookups: List<(String) -> List<InetAddress>> = listOf(
            { listOf(loopback, private, alias) }, { emptyList() }, { throw IOException("offline") },
        )
        for (fallback in lookups) {
            val dns = fixture(true, listOf(alias), fallback)
            assertThrows(UnknownHostException::class.java) { dns.lookup(host) }
        }
    }

    private fun fixture(vpn: Boolean, system: List<InetAddress>, fallback: (String) -> List<InetAddress>): Dns =
        KazumiSiteDns({ vpn }, Dns { system }, Dns(fallback))

    private fun ip(vararg octets: Int): InetAddress = InetAddress.getByAddress(octets.map(Int::toByte).toByteArray())
}
