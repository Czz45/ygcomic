package com.yg.comic.music.lyrics

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 370 歌词页 11 套舞台的纯数学 / 纯颜色 / 纯排版几何函数。
 *
 * 本文件不 import 任何 Android / Compose 类（只依赖 kotlin.math 与纯数据类 [LyricLine]/[LyricWord]），
 * 可直接在 JVM 单元测试里运行。所有运动都由 positionMs（歌词时钟）驱动：暂停即冻结、拖动进度可 scrub。
 */
const val LYRIC_STAGE_PORT_KEY: String = "lyric-stage-port"
const val LYRIC_STAGE_WIDE_KEY: String = "lyric-stage-wide"
const val MANUAL_SCROLL_RESUME_MS: Long = 3500L

object LyricStageMath {

    // ---------------- 行与词进度 ----------------

    /** 行的有效结束时间：兼容最后一行 endMs<=beginMs 或异常超短行。 */
    fun effectiveEndMs(lines: List<LyricLine>, index: Int): Long {
        val line = lines.getOrNull(index) ?: return 0L
        val nextBegin = lines.getOrNull(index + 1)?.beginMs
        val minEnd = line.beginMs + 600L
        return when {
            line.endMs > line.beginMs -> max(line.endMs, minEnd)
            nextBegin != null && nextBegin > line.beginMs -> nextBegin
            else -> line.beginMs + 4000L
        }
    }

    /**
     * 373：给「扫光推进」用的行结束时间。
     *
     * 普通 LRC 的 line.endMs 常常是下一句的 beginMs（句间伴奏空白也被算进扫光），
     * 导致人早唱完了亮条还在慢慢扫。这里把扫光推进窗口收敛到句长的一个比例：
     *   begin + minOf(span, maxOf(1600L, minOf(6000L, span * 0.75f)))
     * 即 75% 的句长，至少 1.6 秒、最多 6 秒（剩余句尾空白保持「已唱完」不动）。
     * 逐词模式（isWordLevel）返回原 [effectiveEndMs]。
     */
    fun sweepEndMs(lines: List<LyricLine>, index: Int): Long {
        val line = lines.getOrNull(index) ?: return 0L
        val effEnd = effectiveEndMs(lines, index)
        if (line.isWordLevel) return effEnd
        val span = (effEnd - line.beginMs).coerceAtLeast(1L)
        val capped = minOf(span, maxOf(1600L, minOf(6000L, (span * 0.75f).toLong())))
        return line.beginMs + capped
    }

    /** 单行（含无逐词普通 LRC）的整句线性推进比例 0..1。 */
    fun lineSpanProgress(line: LyricLine, positionMs: Long, effectiveEndMs: Long = line.endMs): Float {
        val span = (effectiveEndMs - line.beginMs).coerceAtLeast(1L)
        return ((positionMs - line.beginMs).toFloat() / span.toFloat()).coerceIn(0f, 1f)
    }

    data class WordSegment(
        val text: String,
        val startChar: Int,
        val endChar: Int,
        val startMs: Long,
        val durMs: Long,
    )

    /**
     * 把逐词时间轴对齐到 line.text 的字符区间。
     * 若逐词文本拼接与行文本完全一致（去掉空白后一致也兼容），走顺序精确对齐；否则逐个 indexOf 兜底。
     * 非逐词（普通 LRC）返回 emptyList()。
     */
    fun wordSegments(line: LyricLine): List<WordSegment> {
        if (line.words.isEmpty()) return emptyList()
        val full = line.text
        val out = ArrayList<WordSegment>(line.words.size)
        var cursor = 0
        val exactJoin = line.words.joinToString("") == full
        for (w in line.words) {
            if (w.text.isEmpty()) continue
            var start: Int
            if (exactJoin) {
                start = full.indexOf(w.text, cursor)
                if (start < 0) start = cursor.coerceIn(0, full.length)
            } else {
                start = full.indexOf(w.text, cursor)
                if (start < 0) start = full.indexOf(w.text)
                if (start < 0) {
                    // 文本有轻微差异（如多余空格）：顺序找第一个非空字符位置兜底
                    start = cursor.coerceIn(0, full.length)
                }
            }
            val end = (start + w.text.length).coerceIn(start, full.length)
            out.add(WordSegment(w.text, start, end, w.startMs, w.durMs))
            cursor = maxOf(cursor, end)
        }
        return out
    }

    /**
     * 整行横向扫光位置（0..1，按字符宽度近似映射）：
     * 逐词模式按当前唱到的词内进度映射字符区间，行间空隙用平滑过渡；普通 LRC 按整句比例。
     */
    fun sweepOverallProgress(line: LyricLine, positionMs: Long, effectiveEndMs: Long = line.endMs): Float {
        val segs = wordSegments(line)
        if (segs.isEmpty() || line.text.isEmpty()) return lineSpanProgress(line, positionMs, effectiveEndMs)
        val total = line.text.length.toFloat().coerceAtLeast(1f)
        var frac = 0f
        for (s in segs) {
            val wp = LyricEffectMath.wordProgress(LyricWord(s.startMs, s.durMs, s.text), positionMs)
            val reached = s.startChar + (s.endChar - s.startChar) * wp
            frac = max(frac, reached / total)
        }
        return frac.coerceIn(0f, 1f)
    }

    /**
     * 373：把「0..1 的总字符进度」映射成真实文字像素 x。
     *
     * [boundaries] 是长度 n+1 的字符右边界 x 数组（boundaries[0] 通常是行首 0，
     * boundaries[i] 是第 i 个字符的右边缘；boundaries[n] 是末字符右边缘）。
     * 进度按「字符序号 = progress * n」定位：落在哪个字符区间就在该区间的
     * boundaries[i]..boundaries[i+1] 之间线性插值，输入输出都 coerce。
     * 这是纯函数（窗口宽度不等时也不会「按字数等分」切错字）。
     */
    fun progressToX(progress: Float, boundaries: FloatArray): Float {
        if (boundaries.isEmpty()) return 0f
        if (boundaries.size == 1) return boundaries[0]
        val p = progress.coerceIn(0f, 1f)
        val n = boundaries.size - 1
        val scaled = p * n
        val i = scaled.toInt().coerceIn(0, n - 1)
        val local = (scaled - i).coerceIn(0f, 1f)
        val a = boundaries[i]
        val b = boundaries[i + 1]
        return (a + (b - a) * local).coerceIn(minOf(a, b), maxOf(a, b))
    }

    /** 当前正在唱的词下标（无则 -1；普通 LRC 返回 -1）。 */
    fun activeWordIndex(segments: List<WordSegment>, positionMs: Long): Int {
        for (i in segments.indices) {
            val s = segments[i]
            if (positionMs >= s.startMs && positionMs < s.startMs + s.durMs.coerceAtLeast(1L)) return i
        }
        return -1
    }

    /** 固定窗口下标：返回围绕 current 的 [current-radius, current+radius] 中合法的下标。 */
    fun stageWindowIndices(current: Int, total: Int, radius: Int): List<Int> {
        if (total <= 0 || radius < 0) return emptyList()
        val from = (current - radius).coerceAtLeast(0)
        val to = (current + radius).coerceAtMost(total - 1)
        if (from > to) return emptyList()
        return (from..to).toList()
    }

    // ---------------- 缓动与通用包络 ----------------

    fun smoothStep(edge0: Float, edge1: Float, x: Float): Float {
        if (edge1 <= edge0) return if (x >= edge1) 1f else 0f
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /** 入场包络：从 beginMs 起 durationMs 内 0→1 平滑过渡，之后保持 1。 */
    fun enterEnvelope(positionMs: Long, beginMs: Long, durationMs: Long = 420L): Float {
        if (durationMs <= 0L) return 1f
        return smoothStep(0f, 1f, (positionMs - beginMs).toFloat() / durationMs.toFloat())
    }

    // ---------------- 零散（手写错落漂浮） ----------------

    data class ScatterPose(
        val dxFrac: Float,
        val dyFrac: Float,
        val tiltDeg: Float,
        val scale: Float,
        val italic: Boolean,
    )

    internal fun hash01(seed: Int): Float {
        var x = seed * 0x7FEB352D
        x = x xor (x ushr 15)
        x *= -0x7B935975  // 0x846CA68B as signed Int
        x = x xor (x ushr 16)
        return (x and 0xFFFFFF) / 16777216f
    }

    /** 各句确定性错落位姿 + 随 positionMs 缓慢浮沉；当前句（index==currentIndex）高亮归位。 */
    fun scatterPose(index: Int, currentIndex: Int, positionMs: Long): ScatterPose {
        if (index == currentIndex) {
            return ScatterPose(0f, 0f, 0f, 1.08f, false)
        }
        val dist = abs(index - currentIndex).coerceIn(1, 6)
        val r1 = hash01(index * 31 + 7)
        val r2 = hash01(index * 97 + 13)
        val r3 = hash01(index * 57 + 29)
        // 聚拢因子：离当前句越近越往中心聚，越远越散开
        val spread = (0.42f + 0.12f * dist).coerceAtMost(0.95f)
        val baseX = (r1 * 2f - 1f) * 0.30f * spread
        val baseY = (r2 * 2f - 1f) * 0.32f * spread + (if (index < currentIndex) -0.06f else 0.06f) * dist
        val t = positionMs / 1000.0
        val floatX = (sin(t * 0.62 + index * 1.7) * 0.014).toFloat()
        val floatY = (cos(t * 0.51 + index * 2.3) * 0.018).toFloat()
        val tilt = ((r3 * 2f - 1f) * 11f) + (sin(t * 0.43 + index) * 1.4).toFloat()
        val scale = (1.04f - dist * 0.08f).coerceIn(0.62f, 1f)
        return ScatterPose(baseX + floatX, baseY + floatY, tilt.coerceIn(-12f, 12f), scale, index % 2 == 0)
    }

    // ---------------- 重合景深 ----------------

    data class DepthLayerSpec(
        val scale: Float,
        val alpha: Float,
        val offsetXFrac: Float,
        val offsetYFrac: Float,
        val zIndex: Float,
    )

    /** offset = index - currentIndex；0 在最前最大最清晰，前后句按层级缩放退远+透明度+偏移叠加。 */
    fun depthLayerSpec(offset: Int): DepthLayerSpec = when {
        offset == 0 -> DepthLayerSpec(1f, 1f, 0f, 0f, 100f)
        offset > 0 -> {
            val d = offset.coerceAtMost(4)
            val scales = floatArrayOf(1f, 0.82f, 0.68f, 0.56f, 0.48f)
            val alphas = floatArrayOf(1f, 0.55f, 0.30f, 0.14f, 0.07f)
            val ys = floatArrayOf(0f, 0.14f, 0.25f, 0.33f, 0.40f)
            DepthLayerSpec(
                scale = scales[d],
                alpha = alphas[d],
                offsetXFrac = (if (d % 2 == 1) 1 else -1) * 0.035f * d,
                offsetYFrac = ys[d],
                zIndex = 100f - d * 10f,
            )
        }
        else -> {
            val d = (-offset).coerceAtMost(4)
            val scales = floatArrayOf(1f, 0.86f, 0.72f, 0.60f, 0.50f)
            val alphas = floatArrayOf(1f, 0.42f, 0.22f, 0.11f, 0.06f)
            val ys = floatArrayOf(0f, -0.14f, -0.25f, -0.33f, -0.40f)
            DepthLayerSpec(
                scale = scales[d],
                alpha = alphas[d],
                offsetXFrac = (if (d % 2 == 1) -1 else 1) * 0.045f * d,
                offsetYFrac = ys[d],
                zIndex = 100f - d * 10f,
            )
        }
    }

    // ---------------- 文闪碎片 ----------------

    data class ShardSpec(
        val text: String,
        val wordStart: Int,
        val dx: Float,
        val dy: Float,
        val tilt: Float,
        val accentIndex: Int,
    )

    /**
     * 把一行歌词切成碎片：
     * - 逐词：按 1~2 词一片（长词单独成片），保留空格使 joinToString("") == line.text（拼接逐词时）；
     * - 普通 LRC：按 3~5 字切成片段，拼接严格等于原行文本。
     */
    fun splitLyricShards(line: LyricLine): List<ShardSpec> {
        val rawChunks: List<Pair<String, Int>> = if (line.words.isNotEmpty()) {
            val out = ArrayList<Pair<String, Int>>()
            var i = 0
            var wordIdx = 0
            while (i < line.words.size) {
                val w = line.words[i]
                val takeTwo = w.text.length <= 3 && i + 1 < line.words.size && line.words[i + 1].text.length <= 4
                if (takeTwo) {
                    val joined = w.text + line.words[i + 1].text
                    out.add(joined to wordIdx)
                    wordIdx += 2
                    i += 2
                } else {
                    out.add(w.text to wordIdx)
                    wordIdx += 1
                    i += 1
                }
            }
            // 对齐拼接后与原行文本的差异（如原词列表不带空格但行文本有空格）：用原行文本切片兜底
            val candidate = out.map { it.first }.joinToString("")
            if (candidate == line.text) {
                out
            } else {
                // 行文本与 words 拼接不同（含空格或归一化差异）：按原行字符位置重切，保证不丢字
                val res = ArrayList<Pair<String, Int>>()
                var c = 0
                var k = 0
                val segs = wordSegments(line)
                if (segs.isEmpty()) {
                    line.text.chunked(4).forEach { res.add(it to k++) }
                } else {
                    for (seg in segs) {
                        if (seg.startChar > c && seg.startChar <= line.text.length) {
                            val gap = line.text.substring(c, seg.startChar)
                            if (res.isNotEmpty() && gap.isNotBlank()) {
                                // 把空格附到前一片，保持阅读自然
                                val last = res.removeAt(res.lastIndex)
                                res.add((last.first + gap) to last.second)
                            } else if (gap.isNotEmpty()) {
                                res.add(gap to k)
                            }
                        }
                        val s = seg.startChar.coerceIn(0, line.text.length)
                        val e = seg.endChar.coerceIn(s, line.text.length)
                        if (e > s) res.add(line.text.substring(s, e) to k)
                        k++
                        c = e
                    }
                    if (c < line.text.length) {
                        val tail = line.text.substring(c)
                        if (res.isNotEmpty()) {
                            val last = res.removeAt(res.lastIndex)
                            res.add((last.first + tail) to last.second)
                        } else res.add(tail to 0)
                    }
                }
                res
            }
        } else {
            val s = line.text
            val out = ArrayList<Pair<String, Int>>()
            var pos = 0
            var k = 0
            while (pos < s.length) {
                val remaining = s.length - pos
                val step = when {
                    remaining <= 6 -> remaining
                    else -> 3 + (hash01(s.length * 13 + pos * 7 + k) * 3).toInt().coerceIn(0, 2)
                }
                val end = (pos + step).coerceAtMost(s.length)
                out.add(s.substring(pos, end) to pos)
                pos = end
                k++
            }
            out
        }
        return rawChunks.mapIndexed { idx, (txt, wStart) ->
            val seed = line.beginMs.toInt() + idx * 131 + txt.hashCode() * 17
            val dx = (hash01(seed) * 2f - 1f) * 44f
            val dy = (hash01(seed + 91) * 2f - 1f) * 30f
            val tilt = (hash01(seed + 53) * 2f - 1f) * 16f
            ShardSpec(txt, wStart, dx, dy, tilt, idx % 4)
        }
    }

    /**
     * 碎片爆发包络：triggerMs 之前与刚触发为 1（错位态），durationMs 内单调衰减到 0（归位态）。
     */
    fun shardBurstEnvelope(positionMs: Long, triggerMs: Long, durationMs: Long = 460L): Float {
        if (durationMs <= 0L) return 0f
        if (positionMs >= triggerMs + durationMs) return 0f
        val p = ((positionMs - triggerMs).toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        return (1f - p).let { it * it }
    }

    /** 碎片色块底衬强度：切入瞬间最亮（0.92），随后回落到轻微底色 0.16（不刺眼）。 */
    fun shardAccentAlpha(positionMs: Long, triggerMs: Long, holdMs: Long = 700L): Float {
        val p = ((positionMs - triggerMs).toFloat() / holdMs.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)
        return (0.92f * (1f - smoothStep(0f, 1f, p)) + 0.16f).coerceIn(0f, 1f)
    }

    // ---------------- 纯字墨迹 ----------------

    /** 单字墨迹落纸进度（0..1）：在行时间轴前 75% 内按字序号错峰落下。 */
    fun inkRevealProgress(
        positionMs: Long,
        lineBeginMs: Long,
        charIndex: Int,
        charCount: Int,
        lineEndMs: Long,
    ): Float {
        val n = charCount.coerceAtLeast(1)
        val idx = charIndex.coerceIn(0, n - 1)
        val span = (lineEndMs - lineBeginMs).coerceAtLeast(1200L)
        val window = min(span * 0.75f, 2200f)
        val step = window / (n + 2f)
        val start = lineBeginMs + idx * step
        val dur = max(260f, step * 2.2f)
        return smoothStep(0f, 1f, ((positionMs - start) / dur).coerceIn(0f, 1f))
    }

    // ---------------- 黑胶旋转 ----------------

    /** 黑胶角速度积分（角度制，0..360 循环）：角速度 degPerSec × dtMs。 */
    fun advanceVinylAngle(angleDeg: Float, speedDegPerSec: Float, dtMs: Long): Float {
        if (dtMs <= 0L) return ((angleDeg % 360f) + 360f) % 360f
        val next = angleDeg + speedDegPerSec * (dtMs / 1000f)
        return ((next % 360f) + 360f) % 360f
    }

    // ---------------- 3D 透视投影 ----------------

    /**
     * 针孔相机透视投影，返回 [screenX, screenY, scaleFactor]。
     * z 为离相机距离（越大越远），z <= near 时夹紧防除零。
     */
    fun projectPerspective(
        x: Float,
        y: Float,
        z: Float,
        focalPx: Float,
        centerX: Float,
        centerY: Float,
    ): FloatArray {
        val zz = max(z, 24f)
        val s = focalPx / zz
        return floatArrayOf(centerX + x * s, centerY + y * s, s)
    }

    // ---------------- 像素旅途 ----------------

    enum class PixelBiome(
        val label: String,
        val skyTopArgb: Int,
        val skyMidArgb: Int,
        val skyBottomArgb: Int,
        val sunArgb: Int,
        val mountainFarArgb: Int,
        val mountainNearArgb: Int,
        val groundArgb: Int,
        val roadArgb: Int,
        val accentArgb: Int,
    ) {
        HARBOR(
            "落日海港",
            skyTopArgb = 0xFF2B1B4E.toInt(),
            skyMidArgb = 0xFFB84A62.toInt(),
            skyBottomArgb = 0xFFF6A15B.toInt(),
            sunArgb = 0xFFFFD27A.toInt(),
            mountainFarArgb = 0xFF5A3464.toInt(),
            mountainNearArgb = 0xFF352248.toInt(),
            groundArgb = 0xFF241936.toInt(),
            roadArgb = 0xFF3B2C50.toInt(),
            accentArgb = 0xFFFFB86B.toInt(),
        ),
        FOREST(
            "森林暮色",
            skyTopArgb = 0xFF102D3A.toInt(),
            skyMidArgb = 0xFF265E5E.toInt(),
            skyBottomArgb = 0xFF8BB880.toInt(),
            sunArgb = 0xFFE9F7B0.toInt(),
            mountainFarArgb = 0xFF1E4A4C.toInt(),
            mountainNearArgb = 0xFF16363B.toInt(),
            groundArgb = 0xFF112B2A.toInt(),
            roadArgb = 0xFF274A3C.toInt(),
            accentArgb = 0xFF9BF0B0.toInt(),
        ),
        STARFIELD(
            "星河旅途",
            skyTopArgb = 0xFF070A24.toInt(),
            skyMidArgb = 0xFF1A2156.toInt(),
            skyBottomArgb = 0xFF3E3B82.toInt(),
            sunArgb = 0xFFE8ECFF.toInt(),
            mountainFarArgb = 0xFF1A1D45.toInt(),
            mountainNearArgb = 0xFF10132E.toInt(),
            groundArgb = 0xFF0B0D21.toInt(),
            roadArgb = 0xFF1E234A.toInt(),
            accentArgb = 0xFF8FD3FF.toInt(),
        ),
    }

    /** 歌曲进度 0..1（durationMs<=0 时安全回 0）。 */
    fun songProgress(positionMs: Long, durationMs: Long): Float {
        if (durationMs <= 0L) return 0f
        return (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    }

    /** 三段风景：0~0.34 落日海港 / 0.34~0.67 森林暮色 / 0.67~1 星河旅途。 */
    fun pixelBiomeAt(positionMs: Long, durationMs: Long): PixelBiome {
        val p = songProgress(positionMs, durationMs)
        return when {
            p < 0.34f -> PixelBiome.HARBOR
            p < 0.67f -> PixelBiome.FOREST
            else -> PixelBiome.STARFIELD
        }
    }

    /**
     * 带 8 秒交叉渐变的天空色板插值：返回 [skyTop, skyMid, skyBottom] 三色 ARGB Int。
     * 只在边界前后各 4 秒窗口内平滑过渡，其余时间纯色段色。
     */
    fun pixelSkyColors(positionMs: Long, durationMs: Long): IntArray {
        val biomes = PixelBiome.entries
        val segDurMs = if (durationMs > 0L) (durationMs / 3.0).toLong() else Long.MAX_VALUE
        val halfFadeMs = if (segDurMs == Long.MAX_VALUE) 0L else min(4000L, segDurMs / 4)
        val p = songProgress(positionMs, durationMs)
        val current = pixelBiomeAt(positionMs, durationMs)
        if (durationMs <= 0L || halfFadeMs <= 0L) {
            return intArrayOf(current.skyTopArgb, current.skyMidArgb, current.skyBottomArgb)
        }
        val boundaries = listOf(0.34, 0.67)
        for ((bi, b) in boundaries.withIndex()) {
            val boundaryMs = (b * durationMs).toLong()
            if (positionMs >= boundaryMs - halfFadeMs && positionMs < boundaryMs + halfFadeMs) {
                val t = smoothStep(0f, 1f, (positionMs - (boundaryMs - halfFadeMs)).toFloat() / (2f * halfFadeMs))
                val from = biomes[bi]
                val to = biomes[bi + 1]
                return intArrayOf(
                    lerpArgbInt(from.skyTopArgb, to.skyTopArgb, t),
                    lerpArgbInt(from.skyMidArgb, to.skyMidArgb, t),
                    lerpArgbInt(from.skyBottomArgb, to.skyBottomArgb, t),
                )
            }
        }
        // 段内缓慢日夜呼吸（不改变段主色身份）
        val segProgress = (p * 3f).coerceIn(0f, 3f)
        val topLift = (sin(segProgress * PI.toFloat() / 3f) * 8f).toInt()
        return intArrayOf(
            lerpArgbInt(current.skyTopArgb, current.skyMidArgb, topLift / 255f),
            current.skyMidArgb,
            current.skyBottomArgb,
        )
    }

    data class PixelFoxPose(
        val legAngleA: Float,
        val legAngleB: Float,
        val tailSwing: Float,
        val bodyBobPx: Float,
        val jumpHeightPx: Float,
        val earTilt: Float,
    )

    /** 小狐狸姿态：双腿反相交替迈步、尾巴摆动、每 4.8 秒一次抛物线跳跃（jumpHeightPx >= 0）。 */
    fun pixelFoxPose(positionMs: Long): PixelFoxPose {
        val t = positionMs.coerceAtLeast(0L) / 1000.0
        val walkPhase = t * 2.0 * PI * 2.6 // 每秒 2.6 步循环
        val legA = (sin(walkPhase) * 28.0).toFloat()
        val legB = -legA
        val bob = (abs(sin(walkPhase)) * -1.6).toFloat()
        val tail = (sin(t * 2.0 * PI * 1.3) * 14.0).toFloat()

        val cycleMs = 4800L
        val jumpDurMs = 760L
        val m = positionMs.coerceAtLeast(0L) % cycleMs
        val jumpH = if (m < jumpDurMs) {
            val u = m.toFloat() / jumpDurMs.toFloat()
            (4f * u * (1f - u) * 26f).toFloat()
        } else 0f
        val earTilt = if (m < jumpDurMs) ((m.toFloat() / jumpDurMs) * 180f - 90f) * 0.15f else 0f
        return PixelFoxPose(legA, legB, tail, bob, jumpH, earTilt)
    }

    // ---------------- 纯颜色与取色（无 android.graphics.Color 依赖） ----------------

    fun redOf(c: Int): Int = (c ushr 16) and 0xFF
    fun greenOf(c: Int): Int = (c ushr 8) and 0xFF
    fun blueOf(c: Int): Int = c and 0xFF
    fun alphaOf(c: Int): Int = (c ushr 24) and 0xFF

    fun argbInt(a: Int, r: Int, g: Int, b: Int): Int =
        ((a and 0xFF) shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    fun lerpArgbInt(a: Int, b: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        val ai = (alphaOf(a) + (alphaOf(b) - alphaOf(a)) * k).roundToInt()
        val r = (redOf(a) + (redOf(b) - redOf(a)) * k).roundToInt()
        val g = (greenOf(a) + (greenOf(b) - greenOf(a)) * k).roundToInt()
        val bl = (blueOf(a) + (blueOf(b) - blueOf(a)) * k).roundToInt()
        return argbInt(ai, r, g, bl)
    }

    /** h in 0..360，s/v in 0..1。 */
    fun rgbToHsvPure(r: Int, g: Int, b: Int): FloatArray {
        val rf = (r and 0xFF) / 255f
        val gf = (g and 0xFF) / 255f
        val bf = (b and 0xFF) / 255f
        val mx = max(rf, max(gf, bf))
        val mn = min(rf, min(gf, bf))
        val df = mx - mn
        val h = when {
            df == 0f -> 0f
            mx == rf -> 60f * (((gf - bf) / df) % 6f)
            mx == gf -> 60f * (((bf - rf) / df) + 2f)
            else -> 60f * (((rf - gf) / df) + 4f)
        }.let { if (it < 0f) it + 360f else it }
        val s = if (mx == 0f) 0f else df / mx
        return floatArrayOf(h, s, mx)
    }

    fun hsvToArgbInt(h: Float, s: Float, v: Float, a: Int = 255): Int {
        val hh = ((h % 360f) + 360f) % 360f
        val ss = s.coerceIn(0f, 1f)
        val vv = v.coerceIn(0f, 1f)
        val c = vv * ss
        val x = c * (1f - abs(((hh / 60f) % 2f) - 1f))
        val m = vv - c
        val (r1, g1, b1) = when {
            hh < 60f -> Triple(c, x, 0f)
            hh < 120f -> Triple(x, c, 0f)
            hh < 180f -> Triple(0f, c, x)
            hh < 240f -> Triple(0f, x, c)
            hh < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        return argbInt(
            a.coerceIn(0, 255),
            ((r1 + m) * 255f).roundToInt(),
            ((g1 + m) * 255f).roundToInt(),
            ((b1 + m) * 255f).roundToInt(),
        )
    }

    fun relLuminance(argb: Int): Float {
        fun lin(v: Int): Float {
            val c = (v and 0xFF) / 255f
            return if (c <= 0.03928f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)
        }
        return 0.2126f * lin(redOf(argb)) + 0.7152f * lin(greenOf(argb)) + 0.0722f * lin(blueOf(argb))
    }

    /** 在指定底色上自动选高对比文字色（白或深墨黑）。 */
    fun contrastTextOn(bgArgb: Int): Int {
        val lum = relLuminance(bgArgb)
        val cWhite = (1.0f + 0.05f) / (lum + 0.05f)
        val dark = 0xFF141418.toInt()
        val cDark = (lum + 0.05f) / (relLuminance(dark) + 0.05f)
        return if (cWhite >= cDark) 0xFFFFFFFF.toInt() else dark
    }

    /** 让封面提取色更鲜亮，避免灰扑扑：提升饱和度并限制明度区间。 */
    fun boostVibrancy(argb: Int, minSat: Float = 0.38f): Int {
        val hsv = rgbToHsvPure(redOf(argb), greenOf(argb), blueOf(argb))
        val s = max(hsv[1], minSat)
        val v = hsv[2].coerceIn(0.45f, 0.95f)
        return hsvToArgbInt(hsv[0], s, v)
    }

    /**
     * 从像素数组提取 count 个鲜明主色（纯 Kotlin 直方图量化 + 色相互斥 + 补齐旋转色）。
     * 返回值保证恰好 count 个元素，且全部为不透明 ARGB。
     */
    fun paletteFromPixels(pixels: IntArray, count: Int = 4): List<Int> {
        val n = count.coerceAtLeast(1)
        if (pixels.isEmpty()) {
            val fallback = intArrayOf(0xFF6D7CFF.toInt(), 0xFFFF7A9E.toInt(), 0xFF4ED0C5.toInt(), 0xFFFFC46B.toInt())
            return List(n) { fallback[it % fallback.size] }
        }
        // 12bit 色桶直方图，统计亮度适中的像素优先
        val buckets = HashMap<Int, Int>()
        for (p in pixels) {
            val r = redOf(p)
            val g = greenOf(p)
            val b = blueOf(p)
            val lum = 0.2126f * r + 0.7152f * g + 0.0722f * b
            if (lum < 16f || lum > 246f) continue
            val key = ((r shr 4) shl 8) or ((g shr 4) shl 4) or (b shr 4)
            buckets[key] = (buckets[key] ?: 0) + 1
        }
        val sorted = buckets.entries.sortedByDescending { it.value }.map { it.key }
        val chosen = ArrayList<Int>()
        val hues = ArrayList<Float>()
        for (key in sorted) {
            val r = (key shr 8) and 0xF
            val g = (key shr 4) and 0xF
            val b = key and 0xF
            val full = argbInt(255, r * 17 + 8, g * 17 + 8, b * 17 + 8)
            val hsv = rgbToHsvPure(redOf(full), greenOf(full), blueOf(full))
            if (hsv[1] < 0.14f) continue
            val hue = hsv[0]
            val tooClose = hues.any { h ->
                val dh = min(abs(h - hue), 360f - abs(h - hue))
                dh < 26f
            }
            if (!tooClose) {
                chosen.add(boostVibrancy(full))
                hues.add(hue)
                if (chosen.size >= n) break
            }
        }
        // 不足 count 个时：先用次亮桶（允许更低饱和），再用首个主色色相旋转补齐
        if (chosen.size < n) {
            for (key in sorted) {
                val r = ((key shr 8) and 0xF) * 17
                val g = ((key shr 4) and 0xF) * 17
                val b = (key and 0xF) * 17
                val full = argbInt(255, r, g, b)
                val hsv = rgbToHsvPure(r, g, b)
                val hue = hsv[0]
                if (hues.none { min(abs(it - hue), 360f - abs(it - hue)) < 18f }) {
                    chosen.add(boostVibrancy(full, 0.28f))
                    hues.add(hue)
                    if (chosen.size >= n) break
                }
            }
        }
        var seedHue = if (hues.isNotEmpty()) hues[0] else 215f
        while (chosen.size < n) {
            seedHue = (seedHue + 360f / n + 17f) % 360f
            val candidate = hsvToArgbInt(seedHue, 0.62f, 0.92f)
            if (hues.none { min(abs(it - seedHue), 360f - abs(it - seedHue)) < 14f }) {
                chosen.add(candidate)
                hues.add(seedHue)
            }
        }
        return chosen.take(n).map { it or 0xFF000000.toInt() }
    }

    /** 3D 房间光柱透视深度（给定 positionMs 与光柱序号，返回循环深度 z ∈ [160, 1500]）。 */
    fun tunnelPillarZ(positionMs: Long, pillarIndex: Int, spacingMs: Float = 520f): Float {
        val span = 5200L
        val offset = (pillarIndex * spacingMs).toLong()
        val phase = (((positionMs + offset) % span) + span).mod(span).toFloat() / span.toFloat()
        return 1500f - phase * 1340f
    }

    /** 平方根平滑工具（供画布光束宽度插值使用）。 */
    fun smoothSqrt01(v: Float): Float = sqrt(v.coerceIn(0f, 1f))

    /**
     * 纯 Kotlin 可分离多趟盒式模糊（ARGB IntArray，零 Android 依赖）。
     * 只在小尺寸缩略图（如 96×96）上离线运行一次并缓存成 ImageBitmap，严禁每帧调用。
     */
    fun boxBlurArgb(src: IntArray, width: Int, height: Int, radius: Int, passes: Int = 3): IntArray {
        if (width <= 0 || height <= 0 || src.size < width * height) return src.copyOf()
        if (radius <= 0 || passes <= 0) return src.copyOf()
        var cur = src.copyOf(width * height)
        var tmp = IntArray(width * height)
        val div = radius * 2 + 1
        repeat(passes) {
            // 水平
            for (y in 0 until height) {
                val row = y * width
                for (x in 0 until width) {
                    var a = 0L
                    var r = 0L
                    var g = 0L
                    var b = 0L
                    for (k in -radius..radius) {
                        val xx = (x + k).coerceIn(0, width - 1)
                        val c = cur[row + xx]
                        a += (c ushr 24) and 0xFF
                        r += (c ushr 16) and 0xFF
                        g += (c ushr 8) and 0xFF
                        b += c and 0xFF
                    }
                    tmp[row + x] = (((a / div).toInt() and 0xFF) shl 24) or
                        (((r / div).toInt() and 0xFF) shl 16) or
                        (((g / div).toInt() and 0xFF) shl 8) or
                        ((b / div).toInt() and 0xFF)
                }
            }
            // 垂直
            for (y in 0 until height) {
                for (x in 0 until width) {
                    var a = 0L
                    var r = 0L
                    var g = 0L
                    var b = 0L
                    for (k in -radius..radius) {
                        val yy = (y + k).coerceIn(0, height - 1)
                        val c = tmp[yy * width + x]
                        a += (c ushr 24) and 0xFF
                        r += (c ushr 16) and 0xFF
                        g += (c ushr 8) and 0xFF
                        b += c and 0xFF
                    }
                    cur[y * width + x] = (((a / div).toInt() and 0xFF) shl 24) or
                        (((r / div).toInt() and 0xFF) shl 16) or
                        (((g / div).toInt() and 0xFF) shl 8) or
                        ((b / div).toInt() and 0xFF)
                }
            }
        }
        return cur
    }
}
