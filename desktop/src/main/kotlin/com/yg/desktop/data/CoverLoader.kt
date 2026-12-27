package com.yg.desktop.data

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

/** 极简封面加载：java.net.http 拉字节，Skia 解码，内存缓存。 */
object CoverLoader {
    private val client = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NORMAL)
        .connectTimeout(Duration.ofSeconds(8))
        .build()
    private val cache = ConcurrentHashMap<String, ImageBitmap>()

    suspend fun load(url: String): ImageBitmap? = withContext(Dispatchers.IO) {
        val key = url.trim()
        if (key.isBlank()) return@withContext null
        cache[key]?.let { return@withContext it }
        val bitmap = runCatching {
            val request = HttpRequest.newBuilder(URI.create(key))
                .timeout(Duration.ofSeconds(12))
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Safari/537.36",
                )
                .GET()
                .build()
            val response = client.send(request, HttpResponse.BodyHandlers.ofByteArray())
            if (response.statusCode() !in 200..299 || response.body().isEmpty()) return@runCatching null
            Image.makeFromEncoded(response.body()).toComposeImageBitmap()
        }.getOrNull()
        if (bitmap != null) cache[key] = bitmap
        bitmap
    }
}