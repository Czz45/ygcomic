package com.yg.comic.source.hongguo

import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 短剧本地流媒体代理：
 * 打开一集时只做 Range 探测（64KB）+ 拉取 moov 并重建，随后在 127.0.0.1 起 HTTP 服务，
 * 播放器按 Range 读多少，代理就从官方 CDN 按 256KB 分块拉取并即时解密多少，不再整集下载。
 */
internal object DramaStreamProxy {
    private const val TAG = "DramaStream"
    private const val BLOCK_SIZE = 256 * 1024L
    private const val PREFIX_SIZE = 64 * 1024
    private const val MAX_CACHED_BLOCKS = 64
    private const val MAX_SESSIONS = 6
    private const val UA =
        "Mozilla/5.0 (Linux; Android 13; K3511) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private val sessions = ConcurrentHashMap<String, Session>()
    private val sessionOrder = ArrayList<String>()
    private val executor = Executors.newCachedThreadPool { r ->
        Thread(r, "DramaStream").apply { isDaemon = true }
    }

    @Volatile private var server: ServerSocket? = null
    @Volatile private var port: Int = 0

    data class Handle(val url: String, val size: Long, val sessionId: String)

    private data class Probe(val body: ByteArray, val total: Long)

    /**
     * 准备一集的流媒体会话。只拉取元数据（几十 KB），不在主流程下载整集。
     * 调用方拿到 [Handle] 后应把 [Handle.url] 交给 ExoPlayer，并在离开/切集时调用 [closeSession]。
     */
    fun open(streamUrl: String, backupUrl: String, keyHex: String): Handle {
        val urls = listOf(streamUrl, backupUrl).filter { it.isNotBlank() }.distinct()
        require(urls.isNotEmpty()) { "缺少播放地址" }
        ensureServer()
        val probe = probeRange(urls)
        val total = probe.total
        val top = readTopBoxes(urls, total, probe.body)
        val moovTop = top.firstOrNull { it.type == "moov" } ?: error("MP4 缺少 moov")
        require(moovTop.size in 1..(8L * 1024 * 1024)) { "MP4 moov 过大" }
        val moovBytes = fetchExact(urls, moovTop.offset, moovTop.offset + moovTop.size - 1, total)
        val plan = Mp4StreamingPlanBuilder.build(total, top, moovBytes, keyHex)
        val id = UUID.randomUUID().toString().replace("-", "")
        val session = Session(id, plan, urls, probe.body)
        synchronized(sessionOrder) {
            sessions[id] = session
            sessionOrder.add(id)
            while (sessionOrder.size > MAX_SESSIONS) {
                val old = sessionOrder.removeAt(0)
                sessions.remove(old)?.close()
            }
        }
        return Handle("http://127.0.0.1:$port/stream/$id.mp4", plan.virtualSize, id)
    }

    fun closeSession(id: String?) {
        if (id.isNullOrBlank()) return
        val s = sessions.remove(id) ?: return
        synchronized(sessionOrder) { sessionOrder.remove(id) }
        s.close()
    }

    // ---------- 官方流地址读取 ----------

    private fun probeRange(urls: List<String>): Probe {
        var last: Throwable? = null
        for (u in urls) {
            try {
                val r = fetchRange(u, 0, PREFIX_SIZE - 1L)
                return Probe(r.body, r.total)
            } catch (e: Exception) {
                last = e
            }
        }
        error("短剧媒体加载失败：${last?.message ?: "网络异常"}")
    }

    private fun fetchExact(urls: List<String>, start: Long, end: Long, total: Long): ByteArray {
        var last: Throwable? = null
        for (u in urls) {
            try {
                val r = fetchRange(u, start, end)
                if (r.total != total) error("媒体文件大小发生变化")
                if (r.end != end) error("Range 响应区间不完整")
                return r.body
            } catch (e: Exception) {
                last = e
            }
        }
        error("短剧媒体加载失败：${last?.message ?: "网络异常"}")
    }

    private data class RangeResult(val body: ByteArray, val total: Long, val end: Long)

    private fun fetchRange(url: String, start: Long, end: Long): RangeResult {
        val req = Request.Builder()
            .url(url)
            .header("Range", "bytes=$start-$end")
            .header("User-Agent", UA)
            .header("Accept", "*/*")
            .get()
            .build()
        http.newCall(req).execute().use { resp ->
            if (resp.code != 206) error("HTTP ${resp.code}")
            val cr = resp.header("Content-Range") ?: error("缺少 Content-Range")
            val m = CONTENT_RANGE.matchEntire(cr.trim()) ?: error("Content-Range 无效：$cr")
            val s = m.groupValues[1].toLong()
            val e = m.groupValues[2].toLong()
            val total = m.groupValues[3].toLong()
            if (s != start) error("Range 起点不符")
            if (e < s || e > end) error("Range 响应区间异常")
            if (total <= 0 || e >= total) error("Range 总大小异常")
            val body = resp.body?.bytes() ?: error("空响应")
            if (body.size.toLong() != e - s + 1) error("Range 响应长度不符")
            return RangeResult(body, total, e)
        }
    }

    private fun readTopBoxes(urls: List<String>, total: Long, prefix: ByteArray): List<RemoteBox> {
        val out = ArrayList<RemoteBox>()
        var off = 0L
        while (off < total) {
            val head: ByteArray = if (off + 16 <= prefix.size) {
                prefix.copyOfRange(off.toInt(), off.toInt() + 16)
            } else {
                val end = minOf(total - 1, off + 15)
                fetchExact(urls, off, end, total)
            }
            if (head.size < 8) error("MP4 顶层 box 头截断")
            var size = getU32(head, 0)
            val type = String(head, 4, 4, Charsets.ISO_8859_1)
            var hdr = 8
            if (size == 1L) {
                if (head.size < 16) error("MP4 扩展 box 头截断")
                size = getU64(head, 8)
                hdr = 16
            } else if (size == 0L) {
                size = total - off
            }
            if (size < hdr || off + size > total) error("MP4 顶层 box 结构异常（$type）")
            out.add(RemoteBox(type, off, size, hdr))
            off += size
            if (out.size > 64) error("MP4 顶层 box 过多")
        }
        if (off != total) error("MP4 顶层 box 未对齐")
        return out
    }

    // ---------- 本地 HTTP 服务 ----------

    private fun ensureServer() {
        if (server?.isClosed == false) return
        synchronized(this) {
            if (server?.isClosed == false) return
            val ss = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
            server = ss
            port = ss.localPort
            Thread({ acceptLoop(ss) }, "DramaStreamAccept").apply { isDaemon = true }.start()
        }
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (!ss.isClosed) {
            try {
                val socket = ss.accept()
                executor.execute { handle(socket) }
            } catch (e: IOException) {
                if (!ss.isClosed) Log.w(TAG, "accept failed: ${e.message}")
            }
        }
    }

    private fun handle(socket: Socket) {
        socket.use { s ->
            try {
                s.soTimeout = 15_000
                val input = BufferedInputStream(s.getInputStream())
                val header = readHeaders(input) ?: return
                val lines = header.split("\r\n")
                val first = lines.firstOrNull().orEmpty().split(' ')
                if (first.size < 2) return
                val method = first[0].uppercase()
                val path = first[1].substringBefore('?')
                val id = if (path.startsWith("/stream/") && path.endsWith(".mp4")) {
                    path.removePrefix("/stream/").removeSuffix(".mp4")
                } else {
                    ""
                }
                val session = if (id.isNotBlank()) sessions[id] else null
                val out = BufferedOutputStream(s.getOutputStream(), 32 * 1024)
                if (session == null || session.closed) {
                    writeSimple(out, "404 Not Found", "not found".toByteArray())
                    out.flush()
                    return
                }
                if (method != "GET" && method != "HEAD") {
                    writeSimple(out, "405 Method Not Allowed", ByteArray(0))
                    out.flush()
                    return
                }
                val size = session.plan.virtualSize
                val rangeHeader = lines.firstOrNull { it.lowercase().startsWith("range:") }
                    ?.substringAfter(':')?.trim()
                val range: Pair<Long, Long>? = if (rangeHeader == null) {
                    0L to size - 1
                } else {
                    parseRange(rangeHeader, size)
                }
                if (range == null) {
                    val headText = buildString {
                        append("HTTP/1.1 416 Range Not Satisfiable\r\n")
                        append("Content-Range: bytes */$size\r\n")
                        append("Content-Length: 0\r\n")
                        append("Connection: close\r\n\r\n")
                    }.toByteArray(Charsets.US_ASCII)
                    out.write(headText)
                    out.flush()
                    return
                }
                val (start, end) = range
                val length = end - start + 1
                val partial = rangeHeader != null
                val status = if (partial) "206 Partial Content" else "200 OK"
                val head = buildString {
                    append("HTTP/1.1 $status\r\n")
                    append("Content-Type: video/mp4\r\n")
                    append("Accept-Ranges: bytes\r\n")
                    append("Content-Length: $length\r\n")
                    if (partial) append("Content-Range: bytes $start-$end/$size\r\n")
                    append("Cache-Control: no-store\r\n")
                    append("Connection: close\r\n\r\n")
                }.toByteArray(Charsets.US_ASCII)
                out.write(head)
                if (method == "GET") {
                    session.writeRange(start, end, out)
                }
                out.flush()
            } catch (e: SocketException) {
                // 播放器切集/拖动时主动断开连接，属正常现象
            } catch (e: Exception) {
                Log.w(TAG, "stream failed: ${e.message}")
            }
        }
    }

    private fun readHeaders(input: BufferedInputStream): String? {
        val buf = ByteArrayOutputStream()
        var state = 0
        while (buf.size() < 16 * 1024) {
            val b = input.read()
            if (b < 0) return null
            buf.write(b)
            state = when (state) {
                0 -> if (b == '\r'.code) 1 else 0
                1 -> if (b == '\n'.code) 2 else if (b == '\r'.code) 1 else 0
                2 -> if (b == '\r'.code) 3 else 0
                else -> if (b == '\n'.code) return buf.toString("ISO-8859-1") else 0
            }
        }
        return null
    }

    private fun parseRange(header: String, size: Long): Pair<Long, Long>? {
        if (size <= 0) return null
        val m = Regex("bytes=(\\d*)-(\\d*)").matchEntire(header.trim()) ?: return null
        val a = m.groupValues[1]
        val b = m.groupValues[2]
        if (a.isEmpty() && b.isEmpty()) return null
        if (a.isEmpty()) {
            val suffix = b.toLongOrNull() ?: return null
            if (suffix <= 0) return null
            val start = maxOf(0L, size - suffix)
            return start to size - 1
        }
        val start = a.toLongOrNull() ?: return null
        if (start < 0 || start >= size) return null
        val end = if (b.isEmpty()) size - 1 else minOf(size - 1, b.toLongOrNull() ?: return null)
        if (end < start) return null
        return start to end
    }

    private fun writeSimple(out: OutputStream, status: String, body: ByteArray) {
        val head = "HTTP/1.1 $status\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
            .toByteArray(Charsets.US_ASCII)
        out.write(head)
        if (body.isNotEmpty()) out.write(body)
    }

    private fun getU32(data: ByteArray, pos: Int): Long {
        return ((data[pos].toLong() and 0xFF) shl 24) or
            ((data[pos + 1].toLong() and 0xFF) shl 16) or
            ((data[pos + 2].toLong() and 0xFF) shl 8) or
            (data[pos + 3].toLong() and 0xFF)
    }

    private fun getU64(data: ByteArray, pos: Int): Long {
        val hi = getU32(data, pos)
        val lo = getU32(data, pos + 4)
        if (hi > 0x7FFFFFFFL) error("MP4 64 位字段溢出")
        return (hi shl 32) or lo
    }

    private val CONTENT_RANGE = Regex("bytes (\\d+)-(\\d+)/(\\d+)")

    // ---------- 会话 ----------

    private class Session(
        val id: String,
        val plan: Mp4StreamingPlan,
        val urls: List<String>,
        val prefix: ByteArray,
    ) {
        @Volatile var closed: Boolean = false
            private set

        private val cache = object : LinkedHashMap<Long, ByteArray>(16, 0.75f, true) {}

        fun close() {
            closed = true
            synchronized(this) { cache.clear() }
        }

        @Synchronized
        private fun getBlock(index: Long): ByteArray {
            check(!closed) { "会话已关闭" }
            cache[index]?.let { return it }
            val blockStart = index * BLOCK_SIZE
            val blockEnd = minOf(blockStart + BLOCK_SIZE, plan.remoteSize) - 1
            val blockLen = (blockEnd - blockStart + 1).toInt()
            if (blockLen <= 0) error("媒体块越界")
            val data = ByteArray(blockLen)
            val fromPrefix = if (blockStart == 0L) minOf(prefix.size, blockLen) else 0
            if (fromPrefix > 0) System.arraycopy(prefix, 0, data, 0, fromPrefix)
            if (fromPrefix < blockLen) {
                val remoteStart = blockStart + fromPrefix
                val chunk = fetchExact(urls, remoteStart, blockEnd, plan.remoteSize)
                System.arraycopy(chunk, 0, data, fromPrefix, chunk.size)
            }
            plan.decryptBlock(blockStart, data)
            cache[index] = data
            while (cache.size > MAX_CACHED_BLOCKS) {
                val it = cache.entries.iterator()
                if (it.hasNext()) {
                    it.next()
                    it.remove()
                } else {
                    break
                }
            }
            return data
        }

        fun writeRange(vStart: Long, vEnd: Long, out: OutputStream) {
            var pos = vStart
            var remaining = vEnd - vStart + 1
            for (seg in plan.segments) {
                if (remaining <= 0) break
                val segEnd = seg.start + seg.size - 1
                if (pos > segEnd) continue
                if (pos < seg.start) error("流位置越界")
                val local = pos - seg.start
                val take = minOf(remaining, seg.size - local)
                if (seg is StreamSegment.InMemory) {
                    out.write(seg.data, local.toInt(), take.toInt())
                    out.flush()
                    pos += take
                    remaining -= take
                } else if (seg is StreamSegment.Remote) {
                    var remotePos = seg.remoteOffset + local
                    var left = take
                    while (left > 0) {
                        check(!closed) { "会话已关闭" }
                        val blockIndex = remotePos / BLOCK_SIZE
                        val blockStart = blockIndex * BLOCK_SIZE
                        val block = getBlock(blockIndex)
                        val inBlock = (remotePos - blockStart).toInt()
                        if (inBlock !in block.indices) error("媒体块位置异常")
                        val n = minOf(left, (block.size - inBlock).toLong()).toInt()
                        out.write(block, inBlock, n)
                        out.flush()
                        remotePos += n
                        left -= n
                        pos += n
                        remaining -= n
                    }
                }
            }
            if (remaining != 0L) error("流区间未读完")
        }
    }
}