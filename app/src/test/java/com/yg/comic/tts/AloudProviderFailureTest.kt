package com.yg.comic.tts

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AloudProviderFailureTest {
    @Test fun speechLimitKeepsStatusAndCooldownWithoutExposingResponseBody() = runBlocking {
        withFailureEndpoint(429, "2") { endpoint ->
            val provider = OpenAiSpeechTtsProvider("test", "Test", endpoint, "voice-model", TtsCapabilities(voices = emptyList(), defaultVoiceId = "default"))
            val error = runCatching { provider.synthesize("test", "test", "default", 1f) }.exceptionOrNull()
            assertTrue("Expected typed HTTP failure, got ${error?.javaClass?.simpleName}", error is TtsHttpFailure)
            error as TtsHttpFailure
            assertEquals(429, error.status)
            assertEquals(2_000L, error.retryAfterMs)
            assertFalse(aloudFailureMessage(error).contains("private-response-detail"))
        }
    }

    @Test fun chatAndStreamingPreserveAuthFailure() = runBlocking {
        withFailureEndpoint(401) { endpoint ->
            val provider = OpenAiCompatTtsProvider("test", "Test", endpoint, "voice-model", TtsCapabilities(voices = emptyList(), defaultVoiceId = "default"))
            val complete = runCatching { provider.synthesize("test", "test", "default", 1f) }.exceptionOrNull()
            val streaming = runCatching { provider.streamPcm("test", "test", "default", 1f, "") {} }.exceptionOrNull()
            assertEquals(401, (complete as? TtsHttpFailure)?.status)
            assertEquals(401, (streaming as? TtsHttpFailure)?.status)
        }
    }

    private suspend fun withFailureEndpoint(
        status: Int,
        retryAfter: String? = null,
        test: suspend (endpoint: String) -> Unit,
    ) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            exchange.use {
                it.requestBody.readBytes()
                retryAfter?.let { cooldown -> it.responseHeaders.add("Retry-After", cooldown) }
                val body = "private-response-detail".encodeToByteArray()
                it.sendResponseHeaders(status, body.size.toLong())
                it.responseBody.write(body)
            }
        }
        server.start()
        try {
            test("http://127.0.0.1:${server.address.port}/")
        } finally {
            server.stop(0)
        }
    }
}
