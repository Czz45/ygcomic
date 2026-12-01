package com.yg.comic.tts

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkAloudTest {
    @Test fun threeOrdinarySegmentsReachTheTimeTarget() = runBlocking {
        val requested = mutableListOf<Int>()
        val queue = NetworkAloudQueue(this, 0, 30) { index ->
            requested += index
            audio(2_200)
        }
        queue.refill()?.join()
        assertEquals(listOf(1, 2, 3), requested)
        queue.close()
    }

    @Test fun shortDialogueExtendsTheWindowWithoutGeneratingTheChapter() = runBlocking {
        val requested = mutableListOf<Int>()
        val queue = NetworkAloudQueue(this, 0, 50) { index ->
            requested += index
            audio(320)
        }
        queue.refill()?.join()
        assertEquals((1..12).toList(), requested)
        repeat(8) { index ->
            assertEquals(index + 1, queue.complete(index))
            assertNotNull(queue.take(index + 1))
        }
        queue.close()
    }

    @Test fun nextSegmentCanBeConsumedWithoutAnyReplayCache() = runBlocking {
        val queue = NetworkAloudQueue(this, 0, 2) { audio(470) }
        queue.refill()?.join()
        assertEquals(1, queue.complete(0))
        assertEquals(470L, queue.take(1)?.durationMs)
        assertNull(queue.take(1))
        queue.close()
    }

    @Test fun playbackJoinsARequestAlreadyInFlight() = runBlocking {
        withTimeout(2_000) {
            val fetching = CompletableDeferred<Unit>()
            val result = CompletableDeferred<AloudAudio>()
            var requests = 0
            val queue = NetworkAloudQueue(this, 0, 2) {
                requests++
                fetching.complete(Unit)
                result.await()
            }
            queue.refill()
            fetching.await()
            assertEquals(1, queue.complete(0))
            val next = async { queue.take(1) }
            result.complete(audio(400))
            assertEquals(400L, next.await()?.durationMs)
            assertEquals(1, requests)
            queue.close()
        }
    }

    @Test fun resultArrivingAfterJumpCannotBeConsumedByTheOldSession() = runBlocking {
        withTimeout(2_000) {
            val fetching = CompletableDeferred<Unit>()
            val result = CompletableDeferred<AloudAudio>()
            val old = NetworkAloudQueue(this, 0, 2) {
                withContext(NonCancellable) {
                    fetching.complete(Unit)
                    result.await()
                }
            }
            val request = old.refill()
            fetching.await()
            old.close()
            val fresh = NetworkAloudQueue(this, 0, 2) { audio(850) }
            fresh.refill()?.join()
            result.complete(audio(999))
            request?.join()
            assertNull(old.complete(0))
            assertNull(old.take(1))
            assertEquals(1, fresh.complete(0))
            assertEquals(850L, fresh.take(1)?.durationMs)
            fresh.close()
        }
    }

    @Test fun pausingKeepsTheNextPreparedSegmentWithoutContinuingToRefill() = runBlocking {
        withTimeout(2_000) {
            val fetching = CompletableDeferred<Unit>()
            val result = CompletableDeferred<AloudAudio>()
            val requested = mutableListOf<Int>()
            val queue = NetworkAloudQueue(this, 0, 6) { index ->
                requested += index
                if (index == 1) {
                    fetching.complete(Unit)
                    result.await()
                } else audio(2_200)
            }
            val worker = queue.refill()
            fetching.await()
            queue.pauseRefill()
            result.complete(audio(400))
            worker?.join()
            assertEquals(listOf(1), requested)
            assertEquals(1, queue.complete(0))
            assertEquals(400L, queue.take(1)?.durationMs)
            queue.refill()?.join()
            assertEquals(listOf(1, 2, 3, 4), requested)
            queue.close()
        }
    }

    @Test fun windowStopsAtItsByteLimit() = runBlocking {
        val requested = mutableListOf<Int>()
        val queue = NetworkAloudQueue(this, 0, 50, maxBytes = 6) { index ->
            requested += index
            audio(250, size = 3)
        }
        queue.refill()?.join()
        assertEquals(listOf(1, 2), requested)
        assertEquals(1, queue.complete(0))
        assertNotNull(queue.take(1))
        assertEquals(2, queue.complete(1))
        assertNotNull(queue.take(2))
        assertEquals(3, queue.complete(2))
        assertNull(queue.take(3))
        queue.close()
    }

    @Test fun shortPcmUsesOneCompletePlaybackAndAdvancesOnlyOnce() = runBlocking {
        val trace = mutableListOf<String>()
        val sink = FakeOutput(trace, startFrames = 28_800)
        val queue = NetworkAloudQueue(this, 0, 2) { error("No network should be needed") }
        var receives = 0
        var completePlays = 0
        playAloudPcm(
            output = sink,
            keepAudio = false,
            receive = { emit ->
                receives++
                emit(ByteArray(9_600))
                emit(ByteArray(9_600))
                true
            },
            playWhole = { whole ->
                completePlays++
                assertEquals("wav", whole.format)
                assertEquals(400L, whole.durationMs)
                assertEquals(19_244, whole.bytes.size)
                trace += "whole"
            },
            onPlaybackStarted = { trace += "stream started" },
        )
        assertEquals(listOf("close", "whole"), trace)
        assertEquals(1, receives)
        assertEquals(1, completePlays)
        assertEquals(1, queue.complete(0))
        assertNull(queue.complete(0))
        queue.close()
    }

    @Test fun longPcmDrainsTheFramesActuallyAcceptedByTheSink() = runBlocking {
        val trace = mutableListOf<String>()
        val sink = FakeOutput(trace, startFrames = 4, maxWrite = 4)
        val recorded = playAloudPcm(
            output = sink,
            keepAudio = true,
            receive = { emit ->
                emit(byteArrayOf(1, 2, 3))
                emit(byteArrayOf(4, 5, 6, 7, 8))
                emit(byteArrayOf(9, 10))
                true
            },
            playWhole = { error("The stream already played") },
            onPlaybackStarted = { trace += "stream started" },
        )
        assertEquals((1..10).map(Int::toByte), sink.accepted)
        assertEquals(listOf("play", "stream started", "drain:5", "close"), trace)
        assertTrue(recorded!!.bytes.copyOfRange(44, 54).contentEquals((1..10).map(Int::toByte).toByteArray()))
    }

    @Test fun audioFormatComesFromTheDataNotTheSelectedExtension() {
        assertEquals("wav", detectAloudFormat("RIFF0000WAVEfmt ".toByteArray()))
        assertEquals("mp3", detectAloudFormat("ID3sample".toByteArray()))
        assertEquals("ogg", detectAloudFormat("OggSsample".toByteArray()))
        assertNull(detectAloudFormat("{\"error\":true}".toByteArray()))
    }

    private fun audio(ms: Long, size: Int = 32) = AloudAudio(ByteArray(size), "wav", ms)

    private class FakeOutput(
        private val trace: MutableList<String>,
        override val startFrames: Int,
        private val maxWrite: Int = Int.MAX_VALUE,
    ) : AloudPcmOutput {
        val accepted = mutableListOf<Byte>()
        override fun start() { trace += "play" }
        override suspend fun write(bytes: ByteArray, offset: Int, length: Int): Int {
            val count = minOf(length, maxWrite)
            accepted.addAll(bytes.copyOfRange(offset, offset + count).toList())
            return count
        }
        override suspend fun drain(frames: Int): Boolean {
            trace += "drain:$frames"
            return true
        }
        override fun close() { trace += "close" }
    }
}
