package com.yg.comic.ui.reader

import com.yg.comic.data.BookRepository
import com.yg.comic.source.SourceRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * 听书章节音频解析器（进程内单例）。
 *
 * MusicController / 通知栏切章时队列里只有章节地址（如 `fya:c:0:<bookId>:<itemId>`），
 * 真正播放前由这里按队列 tag 取回 sourceJson/contentKey，调 SourceRepository.content
 * 拿到本地 `file://`（番茄音频会在这步下载+解密落盘），并写回章节缓存。
 * 同一章并发请求用 Mutex 串行，预取和点击不会重复下载。
 */
object AudiobookPlayback {
    data class BookContext(
        val repo: BookRepository,
        val sourceJson: String,
        val contentKey: String,
        val bookUrl: String,
    )

    private val contexts = ConcurrentHashMap<String, BookContext>()
    private val mutexes = ConcurrentHashMap<String, Mutex>()

    fun queueTag(bookId: Long): String = "audiobook:$bookId"

    fun register(queueTag: String, ctx: BookContext) {
        contexts[queueTag] = ctx
    }

    /** File.toURI() 在 Android 上常是 `file:/data/...`（单斜杠），MediaPlayer 更稳妥的是 `file:///data/...`。 */
    fun isPlayableUri(s: String): Boolean =
        s.startsWith("http://") || s.startsWith("https://") || s.startsWith("file:") || s.startsWith("content://")

    fun normalizePlayableUri(raw: String): String {
        val s = raw.trim()
        if (!s.startsWith("file:")) return s
        val rest = s.removePrefix("file:")
        return when {
            rest.startsWith("///") -> s
            rest.startsWith("//") -> s
            rest.startsWith("/") -> "file://$rest"
            else -> s
        }
    }

    /** 解析某章成可播放 URI（http/https/file/content）；失败抛带原因异常。 */
    suspend fun resolve(queueTag: String, chapterUrl: String): String = withContext(Dispatchers.IO) {
        if (isPlayableUri(chapterUrl)) return@withContext normalizePlayableUri(chapterUrl)
        val ctx = contexts[queueTag]
            ?: throw RuntimeException("听书数据已失效，请返回重新打开")
        val mutex = mutexes.computeIfAbsent("$queueTag|$chapterUrl") { Mutex() }
        mutex.withLock {
            val cached = runCatching { ctx.repo.cachedChapterContent(ctx.contentKey, chapterUrl) }
                .getOrNull()?.trim().orEmpty()
            if (cached.isNotBlank() && isPlayableUri(cached)) return@withLock normalizePlayableUri(cached)
            val result = SourceRepository.content(ctx.sourceJson, chapterUrl)
            val text = result.getOrNull()?.text?.trim().orEmpty()
            if (text.isBlank()) {
                val err = result.exceptionOrNull()?.message
                throw RuntimeException(err?.takeIf { it.isNotBlank() } ?: "这一章没有解析到音频")
            }
            if (!isPlayableUri(text)) throw RuntimeException("这一章返回的不是音频地址")
            val uri = normalizePlayableUri(text)
            runCatching { ctx.repo.saveChapterContent(ctx.contentKey, chapterUrl, uri) }
            uri
        }
    }

    fun clear() {
        contexts.clear()
        mutexes.clear()
    }
}