package com.yg.comic.anime

import java.io.IOException
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KazumiMediaPolicyTest {
    @Test fun httpErrorClosesTheBodyAndPreservesRangeStatus() {
        val url = "https://media.example.org/clip.mp4"
        val client = kazumiMediaClient(url, false)
        var closed = false
        val errorText = okio.Buffer().writeUtf8("range unavailable")
        val upstream = object : okhttp3.ResponseBody() {
            private val stream = object : okio.ForwardingSource(errorText) {
                override fun close() { closed = true; super.close() }
            }.let { it.buffer() }
            override fun contentType() = null
            override fun contentLength() = errorText.size
            override fun source() = stream
        }
        val offline = client.newBuilder().addInterceptor { chain ->
            assertEquals("bytes=42-", chain.request().header("Range"))
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(416).message("Range Not Satisfiable").header("Content-Range", "bytes */42")
                .body(upstream).build()
        }.build()
        offline.newCall(okhttp3.Request.Builder().url(url).header("Range", "bytes=42-").build()).execute().use { response ->
            assertEquals(416, response.code)
            assertEquals("bytes */42", response.header("Content-Range"))
            assertTrue("original body was still open when the player got the response", closed)
            assertEquals("", response.body.string())
        }
    }

    @Test fun restrictsAllMediaRequestsToOnePublicHttpsOrigin() {
        val start = "https://media.example.org/master.m3u8".toHttpUrl()
        assertTrue(isKazumiMediaDestination(start, start.resolve("segments/0.ts")!!))
        for (raw in listOf("https://other.example.org/0.ts", "https://127.0.0.1/0.ts",
            "http://media.example.org/0.ts", "https://media.example.org:8443/0.ts",
            "https://user@media.example.org/0.ts", "https://media.example.org/0.ts#part")) {
            assertFalse(raw, isKazumiMediaDestination(start, raw.toHttpUrl()))
        }
    }

    @Test fun acceptsClearManifestAndRejectsProtectedKeysOrOversize() {
        val clear = "#EXTM3U\n#EXT-X-KEY:METHOD=NONE\n#EXTINF:4,\npart.ts\n"
        assertEquals(clear, readClearKazumiManifest(clear.byteInputStream()).decodeToString())
        for (tag in listOf("#EXT-X-KEY:METHOD=AES-128,URI=\"key\"", "#EXT-X-SESSION-KEY:METHOD=SAMPLE-AES", "")) {
            val body = if (tag.isEmpty()) "#EXTM3U\n" + "x".repeat(1024 * 1024) else "#EXTM3U\n$tag\n"
            try {
                readClearKazumiManifest(body.byteInputStream())
                throw AssertionError("accepted disallowed manifest")
            } catch (_: IOException) { }
        }
    }
}
