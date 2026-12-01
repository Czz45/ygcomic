package com.yg.comic.tts

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal data class AloudAudio(val bytes: ByteArray, val format: String, val durationMs: Long)

/** Confined to the playback scope's dispatcher. Only the nearest missing segment is fetched. */
internal class NetworkAloudQueue(
    private val scope: CoroutineScope,
    startIndex: Int,
    private val segmentCount: Int,
    private val maxBytes: Int = ALOUD_LOOKAHEAD_BYTES,
    private val load: suspend (Int) -> AloudAudio?,
) {
    private class Pending(val index: Int, val result: CompletableDeferred<AloudAudio?>)

    private val ready = LinkedHashMap<Int, AloudAudio>()
    private var worker: Job? = null
    private var pending: Pending? = null
    private var closed = false
    private var paused = false
    private var cursor = startIndex

    fun isCurrent(index: Int): Boolean = !closed && index == cursor && index < segmentCount

    fun complete(index: Int): Int? {
        if (!isCurrent(index)) return null
        ready.remove(index)
        return ++cursor
    }

    suspend fun take(index: Int): AloudAudio? {
        if (!isCurrent(index)) return null
        ready.remove(index)?.let { return it }
        val inFlight = pending?.takeIf { it.index == index } ?: return null
        val audio = inFlight.result.await()
        return if (isCurrent(index)) ready.remove(index) ?: audio else null
    }

    fun refill(): Job? {
        paused = false
        worker?.takeIf { it.isActive }?.let { return it }
        val readyMs = futureDurationMs()
        if (closed || cursor >= segmentCount - 1 ||
            (ready.size >= MIN_AHEAD && readyMs >= LOW_WATER_MS)
        ) return null
        return scope.launch {
            while (!closed && !paused && (ready.size < MIN_AHEAD || futureDurationMs() < TARGET_MS)) {
                val limit = minOf(segmentCount, cursor + 1 + MAX_AHEAD)
                val next = (cursor + 1 until limit).firstOrNull { it !in ready } ?: break
                if (readyBytes() >= maxBytes) break

                val request = Pending(next, CompletableDeferred())
                pending = request
                try {
                    val audio = load(next)
                    ensureActive()
                    if (closed || next < cursor || audio == null) break
                    if (audio.bytes.size <= maxBytes - readyBytes()) {
                        ready[next] = audio
                        request.result.complete(audio)
                    } else if (next == cursor) {
                        request.result.complete(audio)
                    } else {
                        break
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Foreground synthesis will handle failure if playback reaches this segment.
                    break
                } finally {
                    request.result.complete(null)
                    if (pending === request) pending = null
                }
            }
        }.also { worker = it }
    }

    // Keep prepared audio, including the single in-flight request, but do not request more.
    fun pauseRefill() { paused = true }

    fun close() {
        closed = true
        ready.clear()
        pending?.result?.cancel()
        pending = null
        worker?.cancel()
        worker = null
    }

    private fun readyBytes(): Int = ready.values.sumOf { it.bytes.size }

    private fun futureDurationMs(): Long = ready.entries.sumOf { (index, audio) ->
        if (index > cursor) audio.durationMs else 0L
    }

    private companion object {
        const val MIN_AHEAD = 2
        const val MAX_AHEAD = 12
        const val LOW_WATER_MS = 4_000L
        const val TARGET_MS = 6_000L
    }
}
