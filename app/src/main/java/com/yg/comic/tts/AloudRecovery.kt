package com.yg.comic.tts

import java.io.IOException
import java.io.InterruptedIOException
import java.net.ProtocolException
import java.net.UnknownHostException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

internal class TtsHttpFailure(val status: Int, val retryAfterMs: Long? = null) :
    IOException(httpErrorMessage(status, null))

internal fun retryAfterMillis(header: String?, nowMs: Long = System.currentTimeMillis()): Long? {
    val value = header?.trim() ?: return null
    value.toLongOrNull()?.takeIf { it >= 0 }?.let {
        return it.coerceAtMost(Long.MAX_VALUE / 1_000) * 1_000
    }
    return runCatching {
        (ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - nowMs)
            .coerceAtLeast(0L)
    }.getOrNull()
}

internal suspend fun <T> retryAloudRequest(
    canRetry: () -> Boolean = { true },
    wait: suspend (Long) -> Unit = { delay(it) },
    request: suspend () -> T,
): T {
    var retries = 0
    while (true) {
        currentCoroutineContext().ensureActive()
        try {
            return request()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            val retryAfter = (e as? TtsHttpFailure)?.retryAfterMs ?: 0L
            val temporary = when (e) {
                is TtsHttpFailure -> e.status in setOf(408, 429, 500, 502, 503, 504, 529)
                is SSLException, is ProtocolException -> false
                else -> true
            }
            if (!temporary || retries == 2 || retryAfter > 5_000 || !canRetry()) throw e
            val backoff = if (e is TtsHttpFailure && e.status == 429) 1_000L else 500L
            wait(maxOf(backoff * (1L shl retries), retryAfter))
            retries++
        }
    }
}

internal fun aloudFailureMessage(error: Exception): String = when (error) {
    is TtsHttpFailure -> httpErrorMessage(error.status, null)
    is UnknownHostException -> "网络朗读连接不上服务器，请检查网络或服务地址"
    is InterruptedIOException -> "网络朗读连接超时"
    is SSLException -> "网络朗读的安全连接失败，请检查服务地址"
    is IOException -> "网络朗读连接中断"
    is AloudKeyMissing -> "未填写网络朗读 API Key"
    else -> "网络朗读未收到可播放的音频，或音频播放失败"
}

internal class AloudKeyMissing : IllegalStateException()

internal data class AloudVoiceSelection(val useSystemThisSession: Boolean = false, val problem: String? = null) {
    fun failed(message: String) = AloudVoiceSelection(problem = message)
    fun retry() = copy(problem = null)
    fun chooseSystem() = if (problem == null) this else AloudVoiceSelection(useSystemThisSession = true)
}
