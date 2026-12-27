package com.yg.comic.source.hongguo

import java.io.ByteArrayOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 官方红果短剧的加密 MP4 是标准 CENC (cenc-aes-ctr) 布局：
 * moov 里的 encv/enca 样本表带 senc（每样本 8 字节 IV），mdat 为密文。
 * 这里按 MP4/CENC 规范自行实现「虚拟解密视图」：
 *  - 去掉 moov 里的 sinf/senc/saio/saiz 等加密描述，把 encv/enca 还原成原始 codec；
 *  - 按 moov 提前到首个 mdat 之前的布局重算 stco/co64；
 *  - 播放器读到的是明文 MP4，代理按样本边界实时做 AES-128-CTR 解密。
 *
 * 纯 JVM 实现（不依赖 Android），便于单测覆盖。
 */
internal data class Sample(
    val offset: Long,
    val size: Int,
    val iv: ByteArray,
)

internal sealed class StreamSegment {
    abstract val start: Long
    abstract val size: Long

    class InMemory(override val start: Long, val data: ByteArray) : StreamSegment() {
        override val size: Long get() = data.size.toLong()
    }

    class Remote(override val start: Long, val remoteOffset: Long, override val size: Long) : StreamSegment()
}

internal class Mp4StreamingPlan(
    val remoteSize: Long,
    val virtualSize: Long,
    val key: ByteArray?,
    val samples: List<Sample>,
    val segments: List<StreamSegment>,
) {
    fun decryptBlock(blockStart: Long, block: ByteArray) {
        if (samples.isEmpty()) return
        val k = key ?: error("加密视频缺少内容密钥")
        var lo = 0
        var hi = samples.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            val s = samples[mid]
            if (s.offset + s.size <= blockStart) lo = mid + 1 else hi = mid
        }
        val blockEnd = blockStart + block.size
        var i = lo
        while (i < samples.size) {
            val s = samples[i]
            if (s.offset >= blockEnd) break
            val begin = maxOf(blockStart, s.offset)
            val finish = minOf(blockEnd, s.offset + s.size)
            if (begin < finish) {
                decryptSampleSlice(
                    key = k,
                    sample = s,
                    target = block,
                    targetOffset = (begin - blockStart).toInt(),
                    sampleByteOffset = (begin - s.offset).toLong(),
                    length = (finish - begin).toInt(),
                )
            }
            i++
        }
    }
}

internal fun decryptSampleSlice(
    key: ByteArray,
    sample: Sample,
    target: ByteArray,
    targetOffset: Int,
    sampleByteOffset: Long,
    length: Int,
) {
    require(sampleByteOffset >= 0 && sampleByteOffset + length <= sample.size) { "样本解密区间越界" }
    val iv = ByteArray(16)
    System.arraycopy(sample.iv, 0, iv, 0, 8)
    writeU64(iv, 8, sampleByteOffset / 16L)
    val cipher = Cipher.getInstance("AES/CTR/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
    val skip = (sampleByteOffset % 16L).toInt()
    if (skip > 0) cipher.update(ByteArray(skip))
    val plain = cipher.doFinal(target, targetOffset, length)
    System.arraycopy(plain, 0, target, targetOffset, length)
}

internal data class RemoteBox(
    val type: String,
    val offset: Long,
    val size: Long,
    val hdr: Int,
)

internal object Mp4StreamingPlanBuilder {
    private val CONTAINERS = setOf("moov", "trak", "mdia", "minf", "stbl", "edts", "dinf", "udta")
    private val PRUNE = setOf("senc", "saio", "saiz", "sgpd", "sbgp", "pssh")
    private const val MAX_SAMPLES = 200_000

    private class Box(
        val type: String,
        val offset: Int,
        val size: Int,
        val hdr: Int,
        val children: MutableList<Box>?,
    )

    private class MBox(
        val type: String,
        val offset: Int,
        val size: Int,
        val hdr: Int,
        val children: MutableList<MBox>?,
    )

    private class Track(
        val sizes: IntArray,
        val offsets: LongArray,
        val ivs: List<ByteArray>,
    )

    private class SampleEntry(
        val type: String,
        val start: Int,
        val size: Int,
        val children: List<Box>,
    )

    private class OrderBox(
        val type: String,
        val offset: Long,
        val size: Long,
        val isMoov: Boolean,
    )

    fun build(remoteSize: Long, top: List<RemoteBox>, moovBytes: ByteArray, keyHex: String): Mp4StreamingPlan {
        require(remoteSize > 0) { "媒体大小无效" }
        require(top.none { it.type == "moof" }) { "暂不支持分段 MP4 流" }
        val moovTop = top.firstOrNull { it.type == "moov" } ?: error("MP4 缺少 moov")
        require(moovBytes.size.toLong() == moovTop.size) { "moov 大小不一致" }
        val moovLocal = parseBoxes(moovBytes, 0, moovBytes.size).firstOrNull { it.type == "moov" }
            ?: error("moov 解析失败")
        val key = if (keyHex.isNotBlank()) parseKey(keyHex) else null

        // 1. 读取各轨样本大小、块偏移、senc IV，并计算每个样本在远端文件中的绝对偏移。
        val tracks = ArrayList<Track>()
        val stbls = ArrayList<Box>()
        collectStbl(moovLocal, stbls)
        for (stbl in stbls) {
            tracks.add(parseTrack(moovBytes, stbl, remoteSize))
        }
        val samples = ArrayList<Sample>()
        for (t in tracks) {
            if (t.ivs.isEmpty()) continue
            for (i in t.ivs.indices) {
                val s = Sample(t.offsets[i], t.sizes[i], t.ivs[i])
                require(s.offset >= 0 && s.offset + s.size <= remoteSize) { "MP4 样本偏移越界" }
                samples.add(s)
            }
        }
        samples.sortBy { it.offset }
        val encrypted = samples.isNotEmpty()
        if (encrypted) {
            require(key != null && key.size == 16) { "加密视频缺少合法的内容密钥" }
        }

        // 2. 深拷贝 moov，去掉加密盒子，重建 stsd 与 stco，并把 moov 移到首个 mdat 之前。
        val clone = cloneBox(moovLocal)
        pruneEncryptionBoxes(clone)
        val moovPatches = HashMap<Int, ByteArray>()
        patchStsd(moovBytes, clone, moovPatches)
        val initialMoov = serializeBox(clone, moovBytes, moovPatches)
        val rebuiltSize = initialMoov.size.toLong()

        val nonMoov = top.filter { it.type != "moov" }
        val firstMdat = nonMoov.indexOfFirst { it.type == "mdat" }
        require(firstMdat >= 0) { "MP4 缺少 mdat" }
        val ordered = ArrayList<OrderBox>()
        for (b in nonMoov) ordered.add(OrderBox(b.type, b.offset, b.size, false))
        ordered.add(firstMdat, OrderBox("moov", moovTop.offset, rebuiltSize, true))

        val patchBoxes = ArrayList<MBox>()
        collectStcoBoxes(clone, patchBoxes)
        for (b in patchBoxes) {
            moovPatches[b.offset] = patchChunkOffsets(moovBytes, b, ordered, rebuiltSize)
        }
        val rebuiltMoov = serializeBox(clone, moovBytes, moovPatches)
        require(rebuiltMoov.size.toLong() == rebuiltSize) { "moov 重建大小不一致" }

        // 3. 生成虚拟文件的分段视图（与原文件同序，仅 moov 内容/位置变化）。
        val segments = ArrayList<StreamSegment>()
        var virtualPos = 0L
        for (b in ordered) {
            if (b.isMoov) {
                segments.add(StreamSegment.InMemory(virtualPos, rebuiltMoov))
                virtualPos += rebuiltMoov.size
            } else {
                segments.add(StreamSegment.Remote(virtualPos, b.offset, b.size))
                virtualPos += b.size
            }
        }
        return Mp4StreamingPlan(
            remoteSize = remoteSize,
            virtualSize = virtualPos,
            key = key,
            samples = samples,
            segments = segments,
        )
    }

    // ---------- 解析 ----------

    private fun parseBoxes(data: ByteArray, start: Int, end: Int, depth: Int = 0): MutableList<Box> {
        check(depth <= 32) { "MP4 嵌套过深" }
        val out = ArrayList<Box>()
        var off = start
        while (off + 8 <= end) {
            var size = u32(data, off)
            val type = fourcc(data, off + 4)
            var hdr = 8
            if (size == 1L) {
                check(off + 16 <= end) { "MP4 box 头截断" }
                size = u64(data, off + 8)
                hdr = 16
            } else if (size == 0L) {
                size = (end - off).toLong()
            }
            check(size >= hdr && off.toLong() + size <= end.toLong()) { "MP4 box 结构异常（$type）" }
            val children = if (type in CONTAINERS) {
                parseBoxes(data, off + hdr, off + size.toInt(), depth + 1)
            } else {
                null
            }
            out.add(Box(type, off, size.toInt(), hdr, children))
            off += size.toInt()
        }
        check(off == end) { "MP4 box 数据被截断" }
        return out
    }

    private fun collectStbl(box: Box, out: MutableList<Box>) {
        if (box.type == "stbl") out.add(box)
        box.children?.forEach { collectStbl(it, out) }
    }

    private fun collectStcoBoxes(box: MBox, out: MutableList<MBox>) {
        if (box.type == "stco" || box.type == "co64") out.add(box)
        box.children?.forEach { collectStcoBoxes(it, out) }
    }

    private fun parseSampleEntries(data: ByteArray, stsd: Box): List<SampleEntry> {
        check(stsd.size >= 16) { "stsd 结构异常" }
        val count = u32(data, stsd.offset + 12).toInt()
        check(count in 0..64) { "stsd 条目过多" }
        val out = ArrayList<SampleEntry>(count)
        var pos = stsd.offset + 16
        val end = stsd.offset + stsd.size
        repeat(count) {
            check(pos + 8 <= end) { "stsd 条目截断" }
            val size = u32(data, pos).toInt()
            val type = fourcc(data, pos + 4)
            check(size >= 8 && pos + size <= end) { "stsd 条目大小异常" }
            val children = ArrayList<Box>()
            val hdrSize = when (type) {
                "encv" -> 78
                "enca" -> 28
                else -> 0
            }
            if (hdrSize > 0) {
                check(size >= 8 + hdrSize) { "加密样本条目过短" }
                val childStart = pos + 8 + hdrSize
                var p = childStart
                while (p + 8 <= pos + size) {
                    val cs = u32(data, p).toInt()
                    val ct = fourcc(data, p + 4)
                    check(cs >= 8 && p + cs <= pos + size) { "样本条目子 box 异常" }
                    children.add(Box(ct, p, cs, 8, null))
                    p += cs
                }
                check(p == pos + size) { "样本条目子 box 截断" }
            }
            out.add(SampleEntry(type, pos, size, children))
            pos += size
        }
        check(pos == end) { "stsd 条目与长度不一致" }
        return out
    }

    private fun parseTrack(buf: ByteArray, stbl: Box, remoteSize: Long): Track {
        val kids = stbl.children ?: error("stbl 结构异常")
        fun child(type: String): Box? = kids.firstOrNull { it.type == type }

        val stsd = child("stsd")
        val entries = stsd?.let { parseSampleEntries(buf, it) }.orEmpty()
        val senc = child("senc")
        val encrypted = entries.any { it.type == "encv" || it.type == "enca" } || senc != null
        val stsz = child("stsz") ?: error("MP4 轨道缺少 stsz")
        val stco = child("stco") ?: child("co64") ?: error("MP4 轨道缺少块偏移表")
        val stsc = child("stsc") ?: error("MP4 轨道缺少 stsc")
        if (encrypted && senc == null) {
            if (kids.any { it.type == "saio" || it.type == "saiz" }) {
                error("不支持外部 CENC 辅助数据布局")
            }
            error("加密轨道缺少 senc")
        }

        val fixedSize = u32(buf, stsz.offset + 12)
        val n = u32(buf, stsz.offset + 16).toInt()
        check(n in 0..MAX_SAMPLES) { "MP4 样本数量异常" }
        val sizes = IntArray(n)
        if (fixedSize == 0L) {
            check(20 + n * 4 <= stsz.size) { "stsz 表截断" }
            for (i in 0 until n) sizes[i] = u32(buf, stsz.offset + 20 + i * 4).toInt()
        } else {
            java.util.Arrays.fill(sizes, fixedSize.toInt())
        }
        check(sizes.all { it > 0 }) { "MP4 样本大小异常" }

        val stride = if (stco.type == "co64") 8 else 4
        val chunkCount = u32(buf, stco.offset + 12).toInt()
        check(chunkCount in 0..MAX_SAMPLES) { "MP4 块数量异常" }
        check(16 + chunkCount * stride <= stco.size) { "stco 表截断" }
        val chunkOffsets = LongArray(chunkCount)
        for (i in 0 until chunkCount) {
            chunkOffsets[i] = if (stride == 8) u64(buf, stco.offset + 16 + i * 8) else u32(buf, stco.offset + 16 + i * 4)
            check(chunkOffsets[i] >= 0 && chunkOffsets[i] <= remoteSize) { "chunk 偏移越界" }
        }

        val entryCount = u32(buf, stsc.offset + 12).toInt()
        check(entryCount in 0..MAX_SAMPLES) { "stsc 表异常" }
        check(16 + entryCount * 12 <= stsc.size) { "stsc 表截断" }
        val firstChunks = IntArray(entryCount)
        val perChunk = IntArray(entryCount)
        for (i in 0 until entryCount) {
            firstChunks[i] = u32(buf, stsc.offset + 16 + i * 12).toInt()
            perChunk[i] = u32(buf, stsc.offset + 20 + i * 12).toInt()
            check(firstChunks[i] in 1..maxOf(1, chunkCount)) { "stsc 起始块无效" }
            check(perChunk[i] in 1..maxOf(1, n)) { "stsc 每块样本数无效" }
            if (i > 0) check(firstChunks[i] > firstChunks[i - 1]) { "stsc 顺序异常" }
        }
        if (n > 0) check(entryCount > 0 && firstChunks[0] == 1) { "stsc 未从第 1 块开始" }
        val chunkSpc = IntArray(chunkCount) { 1 }
        for (i in 0 until entryCount) {
            val start = firstChunks[i] - 1
            val next = if (i + 1 < entryCount) firstChunks[i + 1] else chunkCount + 1
            val end = minOf(chunkCount, next - 1)
            var ci = start
            while (ci < end) {
                chunkSpc[ci] = perChunk[i]
                ci++
            }
        }

        val offsets = LongArray(n)
        var sampleIndex = 0
        for (ci in 0 until chunkCount) {
            var off = chunkOffsets[ci]
            val spc = chunkSpc[ci].coerceAtLeast(1)
            var k = 0
            while (k < spc && sampleIndex < n) {
                offsets[sampleIndex] = off
                off += sizes[sampleIndex]
                sampleIndex++
                k++
            }
        }
        check(sampleIndex == n) { "MP4 样本表与分块表不匹配" }

        val ivs = ArrayList<ByteArray>(if (senc != null) n else 0)
        if (senc != null) {
            val vf = u32(buf, senc.offset + 8)
            val sc = u32(buf, senc.offset + 12).toInt()
            check(vf == 0L) { "不支持带子样本信息的 senc" }
            check(sc == n && senc.size == 16 + n * 8) { "senc 样本数与布局不匹配" }
            for (i in 0 until n) {
                ivs.add(buf.copyOfRange(senc.offset + 16 + i * 8, senc.offset + 24 + i * 8))
            }
        }
        return Track(sizes, offsets, ivs)
    }

    // ---------- 重建 moov ----------

    private fun cloneBox(box: Box): MBox = MBox(
        type = box.type,
        offset = box.offset,
        size = box.size,
        hdr = box.hdr,
        children = box.children?.mapTo(ArrayList()) { cloneBox(it) },
    )

    private fun pruneEncryptionBoxes(box: MBox) {
        val kids = box.children ?: return
        kids.removeAll { it.type in PRUNE }
        kids.forEach { pruneEncryptionBoxes(it) }
    }

    private fun patchStsd(buf: ByteArray, box: MBox, patches: MutableMap<Int, ByteArray>) {
        if (box.type == "stsd") {
            patches[box.offset] = rebuildStsd(buf, box)
            return
        }
        box.children?.forEach { patchStsd(buf, it, patches) }
    }

    private fun rebuildStsd(buf: ByteArray, stsd: MBox): ByteArray {
        val srcStsd = Box(stsd.type, stsd.offset, stsd.size, stsd.hdr, null)
        val entries = parseSampleEntries(buf, srcStsd)
        val entriesOut = ByteArrayOutputStream()
        for (e in entries) {
            when (e.type) {
                "encv" -> entriesOut.write(rebuildVideoEntry(buf, e))
                "enca" -> entriesOut.write(rebuildAudioEntry(buf, e))
                else -> entriesOut.write(buf, e.start, e.size)
            }
        }
        val entryBytes = entriesOut.toByteArray()
        val out = ByteArray(16 + entryBytes.size)
        System.arraycopy(buf, stsd.offset, out, 0, 16)
        writeU32(out, 0, out.size.toLong())
        writeU32(out, 12, entries.size.toLong())
        System.arraycopy(entryBytes, 0, out, 16, entryBytes.size)
        return out
    }

    private fun rebuildVideoEntry(buf: ByteArray, e: SampleEntry): ByteArray {
        check(e.size >= 8 + 78) { "encv 条目过短" }
        val hasHvcC = e.children.any { it.type == "hvcC" }
        val hasAvcC = e.children.any { it.type == "avcC" }
        val original = findOriginalFormat(buf, e.children)
        val newType = when {
            original != null -> original
            hasHvcC && !hasAvcC -> "hvc1"
            hasAvcC && !hasHvcC -> "avc1"
            else -> error("不支持的视频加密样本描述")
        }
        val ok = if (newType == "avc1" || newType == "avc3") {
            hasAvcC && !hasHvcC
        } else if (newType == "hvc1" || newType == "hev1") {
            hasHvcC && !hasAvcC
        } else {
            false
        }
        check(ok) { "加密视频编码与配置不匹配（$newType）" }
        val extras = ByteArrayOutputStream()
        for (c in e.children) if (c.type != "sinf") extras.write(buf, c.offset, c.size)
        val extraBytes = extras.toByteArray()
        val out = ByteArray(8 + 78 + extraBytes.size)
        writeU32(out, 0, out.size.toLong())
        writeFourcc(out, 4, newType)
        System.arraycopy(buf, e.start + 8, out, 8, 78)
        System.arraycopy(extraBytes, 0, out, 86, extraBytes.size)
        return out
    }

    private fun rebuildAudioEntry(buf: ByteArray, e: SampleEntry): ByteArray {
        check(e.size >= 8 + 28) { "enca 条目过短" }
        val version = ((buf[e.start + 16].toInt() and 0xFF) shl 8) or (buf[e.start + 17].toInt() and 0xFF)
        check(version == 0) { "不支持的音频样本描述版本" }
        val original = findOriginalFormat(buf, e.children) ?: error("加密音频缺少原始编码标记")
        check(original in setOf("mp4a", "ac-3", "ec-3", "Opus", "fLaC")) { "不支持的音频编码（$original）" }
        val extras = ByteArrayOutputStream()
        for (c in e.children) if (c.type != "sinf") extras.write(buf, c.offset, c.size)
        val extraBytes = extras.toByteArray()
        val out = ByteArray(8 + 28 + extraBytes.size)
        writeU32(out, 0, out.size.toLong())
        writeFourcc(out, 4, original)
        System.arraycopy(buf, e.start + 8, out, 8, 28)
        System.arraycopy(extraBytes, 0, out, 36, extraBytes.size)
        return out
    }

    private fun findOriginalFormat(buf: ByteArray, children: List<Box>): String? {
        for (c in children) {
            if (c.type != "sinf") continue
            var p = c.offset + c.hdr
            val end = c.offset + c.size
            while (p + 8 <= end) {
                val size = u32(buf, p).toInt()
                val type = fourcc(buf, p + 4)
                check(size >= 8 && p + size <= end) { "sinf 子 box 异常" }
                if (type == "frma" && size >= 12) return fourcc(buf, p + 8)
                p += size
            }
        }
        return null
    }

    private fun patchChunkOffsets(buf: ByteArray, box: MBox, order: List<OrderBox>, rebuiltSize: Long): ByteArray {
        val stride = if (box.type == "co64") 8 else 4
        val count = u32(buf, box.offset + 12).toInt()
        check(16 + count * stride <= box.size) { "块偏移表截断" }
        val out = buf.copyOfRange(box.offset, box.offset + box.size)
        for (i in 0 until count) {
            val pos = 16 + i * stride
            val old = if (stride == 8) u64(out, pos) else u32(out, pos)
            val relocated = relocate(old, order, rebuiltSize)
            if (stride == 8) {
                writeU64(out, pos, relocated)
            } else {
                check(relocated <= 0xFFFFFFFFL) { "MP4 超出 4GB 限制" }
                writeU32(out, pos, relocated)
            }
        }
        return out
    }

    private fun relocate(oldOffset: Long, order: List<OrderBox>, rebuiltSize: Long): Long {
        var dest = 0L
        for (b in order) {
            val size = if (b.isMoov) rebuiltSize else b.size
            if (!b.isMoov && oldOffset >= b.offset && oldOffset < b.offset + b.size) {
                return dest + (oldOffset - b.offset)
            }
            dest += size
        }
        error("块偏移不在任何媒体段内")
    }

    private fun serializeBox(box: MBox, src: ByteArray, patches: Map<Int, ByteArray>): ByteArray {
        patches[box.offset]?.let { return it }
        val kids = box.children
        if (kids == null) return src.copyOfRange(box.offset, box.offset + box.size)
        val body = ByteArrayOutputStream()
        for (k in kids) body.write(serializeBox(k, src, patches))
        val bodyBytes = body.toByteArray()
        val total = box.hdr.toLong() + bodyBytes.size
        val out = ByteArray(box.hdr + bodyBytes.size)
        if (box.hdr == 8) {
            require(total <= 0xFFFFFFFFL) { "moov 超出 4GB" }
            writeU32(out, 0, total)
        } else {
            writeU32(out, 0, 1)
            writeU64(out, 8, total)
        }
        writeFourcc(out, 4, box.type)
        System.arraycopy(bodyBytes, 0, out, box.hdr, bodyBytes.size)
        return out
    }

    // ---------- 基础工具 ----------

    private fun parseKey(hex: String): ByteArray {
        val clean = hex.trim()
        check(clean.length == 32 && clean.all { it in "0123456789abcdefABCDEF" }) { "内容密钥格式无效" }
        return ByteArray(16) { i -> clean.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }

    private fun u32(data: ByteArray, pos: Int): Long {
        check(pos >= 0 && pos + 4 <= data.size) { "MP4 读取越界" }
        return ((data[pos].toLong() and 0xFF) shl 24) or
            ((data[pos + 1].toLong() and 0xFF) shl 16) or
            ((data[pos + 2].toLong() and 0xFF) shl 8) or
            (data[pos + 3].toLong() and 0xFF)
    }

    private fun u64(data: ByteArray, pos: Int): Long {
        check(pos >= 0 && pos + 8 <= data.size) { "MP4 读取越界" }
        val hi = u32(data, pos)
        val lo = u32(data, pos + 4)
        check(hi <= 0x7FFFFFFFL) { "MP4 64 位字段溢出" }
        return (hi shl 32) or lo
    }

    private fun fourcc(data: ByteArray, pos: Int): String {
        check(pos >= 0 && pos + 4 <= data.size) { "MP4 读取越界" }
        return String(data, pos, 4, Charsets.ISO_8859_1)
    }
}

private fun writeU32(data: ByteArray, pos: Int, value: Long) {
    data[pos] = ((value ushr 24) and 0xFF).toByte()
    data[pos + 1] = ((value ushr 16) and 0xFF).toByte()
    data[pos + 2] = ((value ushr 8) and 0xFF).toByte()
    data[pos + 3] = (value and 0xFF).toByte()
}

private fun writeU64(data: ByteArray, pos: Int, value: Long) {
    writeU32(data, pos, (value ushr 32) and 0xFFFFFFFFL)
    writeU32(data, pos + 4, value and 0xFFFFFFFFL)
}

private fun writeFourcc(data: ByteArray, pos: Int, type: String) {
    val bytes = type.toByteArray(Charsets.ISO_8859_1)
    System.arraycopy(bytes, 0, data, pos, 4)
}

/** 公开给同包测试的纯工具，避免测试直接碰私有实现。 */
internal fun decryptRangeForTest(
    plan: Mp4StreamingPlan,
    blockStart: Long,
    block: ByteArray,
) = plan.decryptBlock(blockStart, block)