package com.yg.comic.tts

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.os.Build
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** One output owner per novel playback session. Accessed only on Main. */
internal class AndroidAloudPlayback(private val volume: Float) {
    private var active: Output? = null

    private inner class Output(private val release: () -> Unit) {
        private var released = false
        fun close() {
            if (released) return
            released = true
            if (active === this) active = null
            release()
        }
    }

    fun stop() { active?.close() }

    fun pcmOutput(): AloudPcmOutput {
        check(active == null)
        val minBytes = AudioTrack.getMinBufferSize(
            ALOUD_PCM_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(4096)
        val track = AudioTrack.Builder()
            .setAudioAttributes(speechAttributes())
            .setAudioFormat(AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(ALOUD_PCM_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build())
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(minBytes * 2, 96_000))
            .build()
        val owner = Output { runCatching { track.release() } }
        active = owner
        try {
            check(track.state == AudioTrack.STATE_INITIALIZED) { "音轨初始化失败" }
            track.setVolume(volume)
            val bufferFrames = track.bufferSizeInFrames.coerceAtLeast(1)
            val startThreshold = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val preRoll = minOf(28_800, bufferFrames)
                runCatching { track.setStartThresholdInFrames(preRoll) }.getOrDefault(bufferFrames)
                    .coerceIn(1, bufferFrames)
            } else bufferFrames
            return object : AloudPcmOutput {
                override val startFrames = startThreshold
                override fun start() = track.play()
                override suspend fun write(bytes: ByteArray, offset: Int, length: Int): Int =
                    track.write(bytes, offset, length, AudioTrack.WRITE_NON_BLOCKING)

                override suspend fun drain(frames: Int): Boolean {
                    val outstanding = (frames.toLong() - track.playbackHeadPosition.toUInt().toLong()).coerceAtLeast(0)
                    val deadline = SystemClock.elapsedRealtime() + outstanding * 1000L / ALOUD_PCM_RATE + 1_500L
                    while (true) {
                        if (track.playbackHeadPosition.toUInt().toLong() >= frames.toLong()) return true
                        if (SystemClock.elapsedRealtime() >= deadline) return false
                        delay(15)
                    }
                }

                override fun close() = owner.close()
            }
        } catch (e: Exception) {
            owner.close()
            throw e
        }
    }

    suspend fun playWhole(audio: AloudAudio, onStarted: () -> Unit) {
        check(active == null)
        val source = AloudMediaDataSource(audio.bytes)
        val player = MediaPlayer()
        val owner = Output {
            runCatching { player.release() }
            source.close()
        }
        active = owner
        try {
            player.setDataSource(source)
            player.setAudioAttributes(speechAttributes())
            player.setVolume(volume, volume)
            check(withTimeoutOrNull(8_000L) {
                suspendCancellableCoroutine { continuation ->
                    player.setOnPreparedListener { if (continuation.isActive) continuation.resume(Unit) }
                    player.setOnErrorListener { _, what, extra ->
                        if (continuation.isActive) continuation.resumeWithException(audioError(what, extra))
                        true
                    }
                    player.prepareAsync()
                }
                true
            } == true) { "等待音频准备超时" }

            val duration = maxOf(player.duration.toLong(), audio.durationMs, 1_000L)
            check(withTimeoutOrNull(duration + 8_000L) {
                suspendCancellableCoroutine { continuation ->
                    player.setOnCompletionListener { if (continuation.isActive) continuation.resume(Unit) }
                    player.setOnErrorListener { _, what, extra ->
                        if (continuation.isActive) continuation.resumeWithException(audioError(what, extra))
                        true
                    }
                    player.start()
                    onStarted()
                }
                true
            } == true) { "等待音频播完超时" }
        } finally {
            owner.close()
        }
    }

    private fun speechAttributes() = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private fun audioError(what: Int, extra: Int) = IllegalStateException("音频播放失败 ($what/$extra)")
}

internal suspend fun describeAloudAudio(bytes: ByteArray, text: String, rate: Float): AloudAudio =
    withContext(Dispatchers.IO) {
        val format = detectAloudFormat(bytes) ?: error("服务端返回的音频格式不受支持")
        val duration = AloudMediaDataSource(bytes).use { source ->
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(source)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                    ?.takeIf { it > 0 }
            } catch (_: RuntimeException) {
                null
            } finally {
                runCatching { retriever.release() }
            }
        }
        AloudAudio(bytes, format, duration ?: estimateAloudDuration(text, rate))
    }

private class AloudMediaDataSource(private val data: ByteArray) : MediaDataSource() {
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        if (position < 0L || position >= data.size) return -1
        val pos = position.toInt()
        val count = minOf(size, data.size - pos)
        data.copyInto(buffer, offset, pos, pos + count)
        return count
    }

    override fun getSize(): Long = data.size.toLong()
    override fun close() = Unit
}
