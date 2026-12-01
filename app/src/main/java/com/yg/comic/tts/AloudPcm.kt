package com.yg.comic.tts

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

internal const val ALOUD_PCM_RATE = 24_000
internal const val ALOUD_PCM_FRAME_BYTES = 2
internal const val ALOUD_LOOKAHEAD_BYTES = 6 * 1024 * 1024

internal interface AloudPcmOutput {
    val startFrames: Int
    fun start()
    suspend fun write(bytes: ByteArray, offset: Int, length: Int): Int
    suspend fun drain(frames: Int): Boolean
    fun close()
}

/** EOF below the device threshold uses the received audio, not a second synthesis. */
internal suspend fun playAloudPcm(
    output: AloudPcmOutput,
    keepAudio: Boolean,
    receive: suspend (suspend (ByteArray) -> Unit) -> Boolean,
    playWhole: suspend (AloudAudio) -> Unit,
    onPlaybackStarted: () -> Unit,
): AloudAudio? {
    val head = ByteArrayOutputStream()
    var recording = if (keepAudio) ByteArrayOutputStream() else null
    var remainder: Byte? = null
    var writtenFrames = 0
    var started = false
    var whole: AloudAudio? = null
    var recorded: AloudAudio? = null
    val threshold = output.startFrames.coerceAtLeast(1)

    suspend fun writeFully(bytes: ByteArray, from: Int = 0, to: Int = bytes.size) {
        var offset = from
        var stalls = 0
        while (offset < to) {
            currentCoroutineContext().ensureActive()
            val length = minOf(to - offset, 16_384)
            val n = output.write(bytes, offset, length)
            check(n in 0..length && n % ALOUD_PCM_FRAME_BYTES == 0) { "音频写入失败 ($n)" }
            if (n == 0) {
                check(++stalls < 200) { "音频缓冲写入超时" }
                delay(10)
            } else {
                stalls = 0
                offset += n
                writtenFrames += n / ALOUD_PCM_FRAME_BYTES
            }
        }
    }

    try {
        val got = receive { chunk ->
            currentCoroutineContext().ensureActive()
            if (chunk.isNotEmpty()) {
                val previous = remainder
                val data = if (previous == null) chunk else byteArrayOf(previous) + chunk
                val completeBytes = data.size - (data.size % ALOUD_PCM_FRAME_BYTES)
                remainder = if (completeBytes < data.size) data.last() else null
                if (completeBytes > 0) {
                    recording?.let {
                        if (completeBytes <= ALOUD_LOOKAHEAD_BYTES - 44 - it.size()) {
                            it.write(data, 0, completeBytes)
                        } else recording = null
                    }
                    if (started) {
                        writeFully(data, to = completeBytes)
                    } else {
                        val headBytes = minOf(completeBytes, threshold * ALOUD_PCM_FRAME_BYTES - head.size())
                        head.write(data, 0, headBytes)
                        if (head.size() / ALOUD_PCM_FRAME_BYTES == threshold) {
                            // Start before the blocking phase, but only after we can feed the entire threshold.
                            output.start()
                            writeFully(head.toByteArray())
                            head.reset()
                            started = true
                            onPlaybackStarted()
                            writeFully(data, from = headBytes, to = completeBytes)
                        }
                    }
                }
            }
        }
        check(got && (started || head.size() > 0)) { "服务端没有返回可播放的音频" }
        if (started) {
            check(output.drain(writtenFrames)) { "流式音频播放未完成" }
            recorded = recording?.toByteArray()?.let(::aloudPcmWav)
        } else {
            whole = aloudPcmWav(head.toByteArray())
        }
    } finally {
        output.close()
    }
    whole?.let { playWhole(it) }
    return recorded ?: whole?.takeIf { keepAudio }
}

private fun aloudPcmWav(pcm: ByteArray): AloudAudio {
    val byteRate = ALOUD_PCM_RATE * ALOUD_PCM_FRAME_BYTES
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
    header.put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVEfmt ".toByteArray())
    header.putInt(16).putShort(1).putShort(1).putInt(ALOUD_PCM_RATE).putInt(byteRate)
    header.putShort(ALOUD_PCM_FRAME_BYTES.toShort()).putShort(16)
    header.put("data".toByteArray()).putInt(pcm.size)
    return AloudAudio(header.array() + pcm, "wav", (pcm.size * 1000L / byteRate).coerceAtLeast(1))
}

internal fun detectAloudFormat(bytes: ByteArray): String? {
    fun at(offset: Int, signature: String): Boolean = bytes.size >= offset + signature.length &&
        signature.indices.all { bytes[offset + it] == signature[it].code.toByte() }
    return when {
        at(0, "RIFF") && at(8, "WAVE") -> "wav"
        at(0, "OggS") -> "ogg"
        at(0, "fLaC") -> "flac"
        at(4, "ftyp") -> "mp4"
        at(0, "ID3") -> "mp3"
        bytes.size >= 2 && bytes[0] == 0xff.toByte() -> {
            val second = bytes[1].toInt() and 0xff
            when {
                second and 0xf6 == 0xf0 -> "aac"
                second and 0xe0 == 0xe0 && second and 0x06 != 0 -> "mp3"
                else -> null
            }
        }
        else -> null
    }
}

/** Used only if Android cannot recover metadata: estimate speech, not compressed byte count. */
internal fun estimateAloudDuration(text: String, rate: Float): Long {
    val characters = text.count { it.isLetterOrDigit() }.coerceAtLeast(1)
    return (characters * 180f / rate.coerceIn(0.5f, 2.5f)).toLong().coerceIn(150L, 8_000L)
}
