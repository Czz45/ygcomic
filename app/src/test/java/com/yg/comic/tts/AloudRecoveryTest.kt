package com.yg.comic.tts

import java.io.InterruptedIOException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AloudRecoveryTest {
    @Test fun temporaryFailuresRetryAndReturnTheOriginalRequestResult() = runBlocking {
        val waits = mutableListOf<Long>()
        var calls = 0
        val audio = retryAloudRequest(wait = { waits += it }) {
            when (++calls) {
                1 -> throw InterruptedIOException("timeout")
                2 -> throw TtsHttpFailure(503, retryAfterMs = 2_000)
                else -> "audio"
            }
        }
        assertEquals("audio", audio)
        assertEquals(3, calls)
        assertEquals(listOf(500L, 2_000L), waits)
    }

    @Test fun exhaustedRetriesStopAfterThreeAttempts() = runBlocking {
        var calls = 0
        val failure = TtsHttpFailure(429)
        val result = runCatching {
            retryAloudRequest(wait = {}) { calls++; throw failure }
        }
        assertSame(failure, result.exceptionOrNull())
        assertEquals(3, calls)
    }

    @Test fun authQuotaAndLongServerCooldownDoNotSendAnotherRequest() = runBlocking {
        val failures = listOf(TtsHttpFailure(401), TtsHttpFailure(402), TtsHttpFailure(403),
            TtsHttpFailure(429, retryAfterMs = 60_000), SSLHandshakeException("bad certificate"))
        for (failure in failures) {
            var calls = 0
            val result = runCatching {
                retryAloudRequest(wait = { error("must not wait") }) { calls++; throw failure }
            }
            assertSame(failure, result.exceptionOrNull())
            assertEquals(1, calls)
        }
    }

    @Test fun interruptedStreamingIsNotReplayedOverPartiallyHeardAudio() = runBlocking {
        var heard = false
        var calls = 0
        val failure = InterruptedIOException("stream interrupted")
        val result = runCatching {
            retryAloudRequest(canRetry = { !heard }, wait = { error("already started") }) {
                calls++
                heard = true
                throw failure
            }
        }
        assertSame(failure, result.exceptionOrNull())
        assertEquals(1, calls)
    }

    @Test fun cancellingWhileWaitingDoesNotSendAnotherRequest() = runBlocking {
        var calls = 0
        val stopped = CancellationException("paused")
        val result = runCatching {
            retryAloudRequest(wait = { throw stopped }) { calls++; throw TtsHttpFailure(503) }
        }
        assertSame(stopped, result.exceptionOrNull())
        assertEquals(1, calls)
    }

    @Test fun failureKeepsNetworkSelectedUntilExplicitlyChoosingSystem() {
        val failed = AloudVoiceSelection().failed("网络朗读失败")
        assertEquals("网络朗读失败", failed.problem)
        assertFalse(failed.useSystemThisSession)
        assertNull(failed.retry().problem)
        assertFalse(failed.retry().useSystemThisSession)
        val chosen = failed.chooseSystem()
        assertNull(chosen.problem)
        assertTrue(chosen.useSystemThisSession)
        assertFalse(AloudVoiceSelection().chooseSystem().useSystemThisSession)
    }
}
