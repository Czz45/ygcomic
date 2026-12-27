package com.yg.comic.source.hongguo

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** MP4/CENC 流式重建与解密的回归测试：合成样本 + 可选的真实官方样本。 */
class Mp4StreamingPlanTest {
    private val keyHex = "00112233445566778899aabbccddeeff"
    private val key = ByteArray(16) { i -> keyHex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }

    @Test fun rebuildsEncryptedMp4AndDecryptsSamples() {
        val plain1 = ByteArray(16) { (0x10 + it).toByte() }
        val plain2 = ByteArray(24) { (0x40 + it).toByte() }
        val iv1 = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val iv2 = byteArrayOf(9, 10, 11, 12, 13, 14, 15, 16)
        val cipher1 = ctrCrypt(plain1, iv1, 0, encrypt = true)
        val cipher2 = ctrCrypt(plain2, iv2, 0, encrypt = true)
        val mdatData = cipher1 + cipher2

        val ftyp = box("ftyp", "isom".toByteArray() + ByteArray(12))
        val moovPlaceholder = buildMoov(mdatDataOffset = 0, iv1 = iv1, iv2 = iv2, s1 = plain1.size, s2 = plain2.size)
        val mdatDataOffset = ftyp.size + moovPlaceholder.size + 8
        val moov = buildMoov(mdatDataOffset, iv1, iv2, plain1.size, plain2.size)
        assertEquals(moovPlaceholder.size, moov.size)

        val top = listOf(
            RemoteBox("ftyp", 0, ftyp.size.toLong(), 8),
            RemoteBox("moov", ftyp.size.toLong(), moov.size.toLong(), 8),
            RemoteBox("mdat", (ftyp.size + moov.size).toLong(), (8 + mdatData.size).toLong(), 8),
        )
        val plan = Mp4StreamingPlanBuilder.build((ftyp.size + moov.size + 8 + mdatData.size).toLong(), top, moov, keyHex)

        assertEquals(2, plan.samples.size)
        assertEquals(mdatDataOffset.toLong(), plan.samples[0].offset)
        assertEquals(plain1.size, plan.samples[0].size)
        assertEquals(mdatDataOffset + plain1.size.toLong(), plan.samples[1].offset)
        assertTrue(plan.key != null && plan.key!!.size == 16)

        // 虚拟布局：ftyp | 新 moov | mdat，moov 移到 mdat 前
        assertEquals(3, plan.segments.size)
        assertTrue(plan.segments[0] is StreamSegment.Remote)
        val mem = plan.segments[1] as StreamSegment.InMemory
        val md = plan.segments[2] as StreamSegment.Remote
        assertEquals((ftyp.size + mem.data.size).toLong(), md.start)
        assertEquals((ftyp.size + moov.size).toLong(), md.remoteOffset)
        assertEquals((8 + mdatData.size).toLong(), md.size)
        assertTrue("moov 应比加密原版小", mem.data.size < moov.size)
        assertEquals(keyHex, plan.key!!.joinToString("") { "%02x".format(it) })

        // 重建后的 moov 必须去掉加密盒子，并把 encv 还原为 hvc1
        val rebuilt = mem.data
        val texts = collectBoxTypes(rebuilt)
        assertFalse(texts.contains("encv"))
        assertFalse(texts.contains("senc"))
        assertFalse(texts.contains("saio"))
        assertFalse(texts.contains("saiz"))
        assertFalse(texts.contains("sinf"))
        assertTrue(texts.contains("hvc1"))
        assertTrue(texts.contains("hvcC"))

        // stco 必须重定位到新布局下 mdat 的块起点 = 新 mdat 虚拟偏移 + 8
        val stco = findBox(rebuilt, "stco")!!
        val relocated = readU32(rebuilt, stco.second + 16)
        assertEquals(mem.data.size.toLong() + ftyp.size + 8L, relocated)

        // 解密整块 + 非 16 字节对齐的局部切片
        val block = mdatData.copyOf()
        plan.decryptBlock(mdatDataOffset.toLong(), block)
        assertArrayEquals(plain1 + plain2, block)
        val sliceStart = 5
        val slice = mdatData.copyOfRange(sliceStart, mdatData.size)
        plan.decryptBlock(mdatDataOffset.toLong() + sliceStart, slice)
        assertArrayEquals((plain1 + plain2).copyOfRange(sliceStart, mdatData.size), slice)
    }

    @Test fun plainMp4KeepsTrackAndNeedsNoKey() {
        val payload = ByteArray(32) { it.toByte() }
        val ftyp = box("ftyp", "isom".toByteArray() + ByteArray(12))
        val moov = buildMoov(0, null, null, 16, 16, encrypted = false)
        val dataOffset = ftyp.size + moov.size + 8
        val moov2 = buildMoov(dataOffset, null, null, 16, 16, encrypted = false)
        val top = listOf(
            RemoteBox("ftyp", 0, ftyp.size.toLong(), 8),
            RemoteBox("moov", ftyp.size.toLong(), moov2.size.toLong(), 8),
            RemoteBox("mdat", (ftyp.size + moov2.size).toLong(), (8 + payload.size).toLong(), 8),
        )
        val plan = Mp4StreamingPlanBuilder.build((ftyp.size + moov2.size + 8 + payload.size).toLong(), top, moov2, "")
        assertTrue(plan.samples.isEmpty())
        assertEquals(null, plan.key)
        val mem = plan.segments[1] as StreamSegment.InMemory
        val types = collectBoxTypes(mem.data)
        assertFalse(types.contains("senc"))
        assertFalse(types.contains("sinf"))
        // 未加密轨道 encv->hvc1 仍会走还原逻辑，stco 同样重定位
        assertTrue(types.contains("stsd"))
    }

    @Test fun officialSampleRebuildsWhenProvided() {
        val path = System.getenv("OHG_SAMPLE_MP4").orEmpty()
        if (path.isBlank()) return
        val f = File(path)
        if (!f.isFile) return
        val k = System.getenv("OHG_SAMPLE_KEY").orEmpty()
        val bytes = f.readBytes()
        var off = 0
        val boxes = ArrayList<RemoteBox>()
        val heads = HashMap<String, Pair<Int, Int>>()
        while (off + 8 <= bytes.size) {
            var size = readU32(bytes, off)
            val type = String(bytes, off + 4, 4, Charsets.ISO_8859_1)
            var hdr = 8
            if (size == 1L) {
                size = readU64(bytes, off + 8)
                hdr = 16
            } else if (size == 0L) {
                size = (bytes.size - off).toLong()
            }
            boxes.add(RemoteBox(type, off.toLong(), size, hdr))
            heads[type] = off to size.toInt()
            off += size.toInt()
        }
        val (moovOff, moovSize) = heads["moov"] ?: return
        val moov = bytes.copyOfRange(moovOff, moovOff + moovSize)
        val plan = Mp4StreamingPlanBuilder.build(bytes.size.toLong(), boxes, moov, k)
        assertTrue(plan.samples.isNotEmpty())
        assertTrue(plan.virtualSize < plan.remoteSize)
        val mem = plan.segments.first { it is StreamSegment.InMemory } as StreamSegment.InMemory
        val moovTypes = collectBoxTypes(mem.data)
        assertFalse(moovTypes.contains("encv"))
        assertFalse(moovTypes.contains("enca"))
        assertFalse(moovTypes.contains("senc"))
        assertTrue(moovTypes.contains("hvc1"))
        assertEquals(4469, plan.samples.size)
    }

    // ---------- 测试用 MP4 构造 ----------

    private fun buildMoov(
        mdatDataOffset: Int,
        iv1: ByteArray?,
        iv2: ByteArray?,
        s1: Int,
        s2: Int,
        encrypted: Boolean = true,
    ): ByteArray {
        val entryType = if (encrypted) "encv" else "hvc1"
        val children = ByteArrayOutputStream()
        children.write(box("hvcC", ByteArray(4) { 1 }))
        if (encrypted) {
            val frma = box("frma", "hvc1".toByteArray())
            val sinf = box("sinf", frma)
            children.write(sinf)
        }
        val body = ByteArray(78)
        writeU32(body, 0, 0)
        val entry = box(entryType, body + children.toByteArray())

        val vf = byteArrayOf(0, 0, 0, 0)
        val stsd = fullBox("stsd", vf + u32(1) + entry)
        val stts = fullBox("stts", vf + u32(1) + u32(2) + u32(1))
        val stsc = fullBox("stsc", vf + u32(1) + u32(1) + u32(2) + u32(1))
        val stsz = fullBox("stsz", vf + u32(0) + u32(2) + u32(s1.toLong()) + u32(s2.toLong()))
        val stco = fullBox("stco", vf + u32(1) + u32(mdatDataOffset.toLong()))
        val senc = if (encrypted) {
            fullBox("senc", vf + u32(2) + iv1!! + iv2!!)
        } else {
            ByteArray(0)
        }
        val stbl = containerBox(
            "stbl",
            stsd + stts + stsc + stsz + stco + senc,
        )
        val minf = containerBox("minf", stbl)
        val mdia = containerBox("mdia", box("mdhd", ByteArray(24)) + minf)
        val trak = containerBox("trak", box("tkhd", ByteArray(84)) + mdia)
        return containerBox("moov", box("mvhd", ByteArray(100)) + trak)
    }

    private fun box(type: String, payload: ByteArray): ByteArray {
        val out = ByteArray(8 + payload.size)
        writeU32(out, 0, out.size.toLong())
        out[4] = type[0].code.toByte()
        out[5] = type[1].code.toByte()
        out[6] = type[2].code.toByte()
        out[7] = type[3].code.toByte()
        System.arraycopy(payload, 0, out, 8, payload.size)
        return out
    }

    private fun fullBox(type: String, payload: ByteArray): ByteArray = box(type, payload)

    private fun containerBox(type: String, children: ByteArray): ByteArray = box(type, children)

    private fun u32(v: Long): ByteArray {
        val b = ByteArray(4)
        writeU32(b, 0, v)
        return b
    }

    private fun writeU32(b: ByteArray, pos: Int, v: Long) {
        b[pos] = ((v ushr 24) and 0xFF).toByte()
        b[pos + 1] = ((v ushr 16) and 0xFF).toByte()
        b[pos + 2] = ((v ushr 8) and 0xFF).toByte()
        b[pos + 3] = (v and 0xFF).toByte()
    }

    private fun readU32(b: ByteArray, pos: Int): Long =
        ((b[pos].toLong() and 0xFF) shl 24) or
            ((b[pos + 1].toLong() and 0xFF) shl 16) or
            ((b[pos + 2].toLong() and 0xFF) shl 8) or
            (b[pos + 3].toLong() and 0xFF)

    private fun readU64(b: ByteArray, pos: Int): Long = (readU32(b, pos) shl 32) or readU32(b, pos + 4)

    private fun ctrCrypt(plain: ByteArray, iv8: ByteArray, skip: Int, encrypt: Boolean): ByteArray {
        val iv = ByteArray(16)
        System.arraycopy(iv8, 0, iv, 0, 8)
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(plain)
    }

    private fun collectBoxTypes(moov: ByteArray): List<String> {
        val out = ArrayList<String>()
        walkBoxes(moov, 0, moov.size, out)
        return out
    }

    private fun walkBoxes(buf: ByteArray, start: Int, end: Int, out: MutableList<String>) {
        var p = start
        while (p + 8 <= end) {
            val size = readU32(buf, p).toInt()
            if (size < 8 || p + size > end) return
            val type = String(buf, p + 4, 4, Charsets.ISO_8859_1)
            out.add(type)
            if (type in setOf("moov", "trak", "mdia", "minf", "stbl", "edts", "dinf", "udta")) {
                walkBoxes(buf, p + 8, p + size, out)
            }
            if (type == "stsd") {
                // 只记录样本条目类型（encv/enca 或原 codec）
                var q = p + 16
                val count = readU32(buf, p + 12).toInt()
                repeat(count) {
                    if (q + 8 > p + size) return@repeat
                    val es = readU32(buf, q).toInt()
                    if (es < 8 || q + es > p + size) return@repeat
                    val et = String(buf, q + 4, 4, Charsets.ISO_8859_1)
                    out.add(et)
                    if (et in setOf("hvc1", "hev1", "avc1", "avc3", "encv") && es >= 86) {
                        walkBoxes(buf, q + 86, q + es, out)
                    }
                    q += es
                }
            }
            p += size
        }
    }

    private fun findBox(moov: ByteArray, target: String): Pair<String, Int>? {
        var result: Pair<String, Int>? = null
        fun walk(start: Int, end: Int) {
            var p = start
            while (p + 8 <= end && result == null) {
                val size = readU32(moov, p).toInt()
                if (size < 8 || p + size > end) return
                val type = String(moov, p + 4, 4, Charsets.ISO_8859_1)
                if (type == target) {
                    result = type to p
                    return
                }
                if (type in setOf("moov", "trak", "mdia", "minf", "stbl", "edts", "dinf", "udta")) {
                    walk(p + 8, p + size)
                }
                p += size
            }
        }
        walk(0, moov.size)
        return result
    }
}