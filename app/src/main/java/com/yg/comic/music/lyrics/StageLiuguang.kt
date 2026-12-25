// Ported from ShaoZhige/Mineradio-paused「流光」 (AGPL-3.0, originally based on Folia by chthollyphile)
// Original: public/js/modules/02-visual/16-folia-classic-lyrics.js (AGPL-3.0),
//           public/js/modules/02-visual/17-cjk-word-segmenter.js,
//           public/js/modules/02-visual/03-lyrics-star-river.js,
//           public/css/lyrics.css (#folia-classic-lyrics)
// Upstream port notes: docs/THIRD_PARTY_PORTS.md; license text: docs/licenses/AGPL-3.0.txt
//
// 375 · 流光 (LIUGUANG)
// - 镜头：每行由 linePose(seed) 得到随机机位（rx/ry/rz/scale/scaleX），7.5s ease-in-out 漫游；
//   0.72s cubic-bezier(.22,.9,.28,1) 入场，0.22s 退场（仅透明度 + .965 缩放，不平移/模糊/旋转），
//   唱到的词以 -(activeCenter)*0.08 夹在 ±36px 驱动镜头平移（0.6px 去抖，.55s 过渡）。
// - 逐词：waiting → active → passed 三态 + 每词哈希姿态、轻浮 bob、四层 text-shadow 发光与 1~2 个呼吸光环。
// - 中文按词组走：移植 17-cjk-word-segmenter 的最大词典匹配 / 虚词吸附 / 单字合并规则。
// - 配套星河镜头背景：移植 03-lyrics-star-river.js 的 5 泳道粒子流、呼吸/闪烁与加色混合，
//   粒子数随屏幕面积缩放，扁平 FloatArray 缓存，帧内零对象分配。

package com.yg.comic.music.lyrics

import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint as AndroidPaint
import android.graphics.Typeface
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

// ---------------------------------------------------------------------------
// 17-cjk-word-segmenter.js 核心规则（中文按词组走，不一字一顿）
// ---------------------------------------------------------------------------

/** 中文按词分词器：词典最大匹配 → 虚词/空白/标点吸附 → 相邻非虚词单字合并。 */
object LiuguangCjkSegmenter {

    private val STOP_CHARS = setOf(
        '的', '了', '着', '过', '们', '吗', '呢', '吧', '啊', '呀', '哦', '嗯',
        '在', '是', '不', '没', '就', '都', '也', '又', '还', '很', '太', '最', '更',
        '我', '你', '他', '她', '它', '这', '那', '哪', '谁', '什', '么', '怎',
        '和', '与', '或', '而', '但', '却', '把', '被', '给', '让', '对', '从', '向',
        '为', '以', '于', '之', '其', '个', '些', '点', '上', '下', '中', '里', '外',
        '来', '到', '会', '能', '要', '想', '说', '看', '听', '有', '无', '曾', '刚', '正',
        '一', '二', '三', '四', '五', '六', '七', '八', '九', '十',
        '啦', '嘛', '喔', '诶', '唉', '嘿', '哈',
    )

    /** 精简常用词表（对应 JS 版 jieba-dict.txt.gz 的高频条目；未携带完整词典资产）。 */
    private val KNOWN_WORDS = setOf(
        "我们", "你们", "他们", "她们", "它们", "什么", "怎么", "为什么", "因为", "所以",
        "但是", "如果", "可以", "没有", "已经", "还是", "就是", "只是", "不是", "这个",
        "那个", "这些", "那些", "这里", "那里", "现在", "时候", "自己", "一个", "一些",
        "一切", "一直", "一起", "一样", "知道", "觉得", "看见", "听见", "想起", "记得",
        "忘记", "喜欢", "温柔", "等待", "想念", "沉默", "勇敢", "自由", "永远", "曾经",
        "忽然", "慢慢", "悄悄", "轻轻", "静静", "远远", "深深", "缓缓", "偷偷", "偏偏",
        "明明", "终于", "依然", "依旧", "也许", "或许", "其实", "原来", "后来", "然后",
        "可是", "不过", "而且", "并且", "以及", "或者", "虽然", "即使", "无论", "只要",
        "只有", "除了", "关于", "为了", "通过", "按照", "随着", "沿着", "穿过", "走过",
        "越过", "跨过", "山海", "星光", "月亮", "太阳", "天空", "大海", "风儿", "雨滴",
        "眼泪", "微笑", "留住", "放开", "拥抱", "再见", "你好", "可否", "能否", "愿意",
        "需要", "应该", "必须", "可能", "大概", "仿佛", "好像", "如果", "假如", "哪怕",
        "不论", "直到", "从此", "每次", "一回", "一遍", "一天", "一年", "一生", "一世",
        "心中", "心里", "梦里", "眼中", "指尖", "掌心", "背影", "侧脸", "声音", "旋律",
        "歌声", "歌词", "夜晚", "清晨", "黄昏", "午后", "春天", "夏天", "秋天", "冬天",
        "城市", "街角", "车站", "路口", "窗边", "门外", "世界", "人间", "时间", "岁月",
        "故事", "秘密", "愿望", "约定", "答案", "方向", "远方", "归途", "流浪", "停留",
        "相信", "期待", "遇见", "分开", "重逢", "陪伴", "失去", "拥有", "珍惜", "遗憾",
        "快乐", "悲伤", "孤单", "寂寞", "幸福", "平安", "安静", "灿烂", "明亮", "温暖",
        "晴朗", "柔软", "坚强", "纯粹", "真实", "虚幻", "短暂", "漫长", "旋转", "飘落",
        "奔跑", "飞翔", "坠落", "升起", "闪烁", "流淌", "燃烧", "融化", "凝结", "绽放",
    )

    private enum class Kind { HAN, LATIN, SPACE, PUNCT }

    private data class Unit(val text: String, val kind: Kind)

    private fun isHan(c: Char): Boolean =
        c in '\u3400'..'\u4DBF' || c in '\u4E00'..'\u9FFF' || c in '\uF900'..'\uFAFF'

    private fun isLatin(c: Char): Boolean = c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9'

    /** 把文本切成词典词 / 汉字单字 / 拉丁数字连续 run / 空白 / 标点单元。 */
    private fun initialUnits(text: String): List<Unit> {
        val out = ArrayList<Unit>()
        var i = 0
        val n = text.length
        while (i < n) {
            val c = text[i]
            when {
                c.isWhitespace() -> {
                    out.add(Unit(c.toString(), Kind.SPACE))
                    i++
                }
                isLatin(c) -> {
                    val s = i
                    while (i < n && isLatin(text[i])) i++
                    out.add(Unit(text.substring(s, i), Kind.LATIN))
                }
                isHan(c) -> {
                    // 词典最大匹配（最长 4 字），命中即成词；否则单字
                    var matched = ""
                    for (len in min(4, n - i) downTo 2) {
                        val cand = text.substring(i, i + len)
                        if (cand.all(::isHan) && KNOWN_WORDS.contains(cand)) {
                            matched = cand
                            break
                        }
                    }
                    if (matched.isNotEmpty()) {
                        out.add(Unit(matched, Kind.HAN))
                        i += matched.length
                    } else {
                        out.add(Unit(c.toString(), Kind.HAN))
                        i++
                    }
                }
                else -> {
                    out.add(Unit(c.toString(), Kind.PUNCT))
                    i++
                }
            }
        }
        return out
    }

    /** 对应 17-cjk-word-segmenter.js normalizeUnits：空白/标点/虚词吸附前词，单字两两合并。 */
    fun splitWords(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val units = initialUnits(text)
        val out = ArrayList<String>()
        for (u in units) {
            val t = u.text
            when (u.kind) {
                Kind.SPACE, Kind.PUNCT -> {
                    if (out.isNotEmpty()) out[out.size - 1] += t
                }
                Kind.LATIN -> out.add(t)
                Kind.HAN -> {
                    val isSingleHan = t.length == 1
                    val isStop = isSingleHan && STOP_CHARS.contains(t[0])
                    if (out.isNotEmpty() && (isStop || u.kind == Kind.SPACE)) {
                        out[out.size - 1] += t
                    } else if (
                        out.isNotEmpty() &&
                        isSingleHan && !isStop &&
                        out[out.size - 1].length == 1 &&
                        isHan(out[out.size - 1][0]) &&
                        !STOP_CHARS.contains(out[out.size - 1][0])
                    ) {
                        // 相邻两个非虚词单字合并成词
                        out[out.size - 1] += t
                    } else {
                        out.add(t)
                    }
                }
            }
        }
        return out.filter { it.isNotEmpty() }
    }
}

// ---------------------------------------------------------------------------
// 16-folia-classic-lyrics.js 镜头 / 时序纯函数（JVM 单测可验）
// ---------------------------------------------------------------------------

/** 「流光」时序与镜头模型，全部为纯函数：逐帧只依赖 f(now)，seek 确定性。 */
object LiuguangTiming {

    const val SUNG_SEC_PER_CHAR = 0.34f
    const val SUNG_SEC_PER_LATIN = 0.35f
    const val SUNG_TAIL_SEC = 0.9f

    enum class RevealMode { INSTANT, FAST, NORMAL }

    enum class WordState { WAITING, ACTIVE, PASSED }

    data class Pose(
        val rx: Float, val ry: Float, val rz: Float,
        val scale: Float, val scaleX: Float, val driftDeg: Float,
    )

    data class TimedWord(val text: String, val startMs: Long, val endMs: Long)

    /** 原版 hashUnit(seed) = fract(sin(seed * 12.9898) * 43758.5453)。 */
    fun hashUnit(seed: Double): Float {
        val x = sin(seed * 12.9898) * 43758.5453
        return (x - floor(x)).toFloat()
    }

    fun hashUnit(seed: Float): Float = hashUnit(seed.toDouble())

    /** 原版 linePose(seed)：每行像被一台随机角度的摄影机拍到。 */
    fun linePose(seed: Double): Pose {
        val s = max(0.01, seed)
        return Pose(
            rx = (hashUnit(s * 3.13 + 0.7) - 0.5f) * 28f,
            ry = (hashUnit(s * 5.71 + 1.3) - 0.5f) * 44f,
            rz = (hashUnit(s * 7.37 + 2.1) - 0.5f) * 20f,
            scale = 0.88f + hashUnit(s * 9.19 + 3.7) * 0.16f,
            scaleX = 0.92f + hashUnit(s * 17.41 + 7.3) * 0.16f,
            driftDeg = (hashUnit(s * 19.73 + 8.1) - 0.5f) * 4.4f,
        )
    }

    /** 原版 sungSpanSeconds：按实测吐字速度估演唱时长。 */
    fun sungSpanSeconds(text: String?): Float {
        val raw = text ?: return 0f
        var weight = 0f
        for (ch in raw) {
            when {
                ch in '\u3400'..'\u9FFF' || ch in '\u3040'..'\u30FF' || ch in '\uAC00'..'\uD7AF' -> weight += 1f
                ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' -> weight += SUNG_SEC_PER_LATIN
            }
        }
        return if (weight > 0f) weight * SUNG_SEC_PER_CHAR + SUNG_TAIL_SEC else 0f
    }

    /** 拖音行（~／～／…／...／---）不收束。 */
    fun isSustainedVocalLine(text: String?): Boolean {
        val raw = text ?: return false
        if (raw.any { it == '~' || it == '～' || it == '…' }) return true
        if (raw.contains("...")) return true
        var dash = 0
        for (ch in raw) {
            if (ch == '—' || ch == '―' || ch == '-') {
                dash++
                if (dash >= 3) return true
            } else dash = 0
        }
        return false
    }

    /** 原版 lineSpanEnd(line, nextLine)：长间奏时把行级 LRC 收束到演唱时长。 */
    fun lineSpanEnd(line: LyricLine, nextBeginMs: Long): Long {
        val start = line.beginMs.coerceAtLeast(0L)
        val nextT = if (nextBeginMs > start) nextBeginMs else 0L
        var duration = if (nextT > 0L) nextT - start else maxOf(600L, line.endMs - start)
        val hasWords = line.words.isNotEmpty()
        val sung = sungSpanSeconds(line.text)
        if (
            !hasWords && nextT > 0L && sung > 0f &&
            !isSustainedVocalLine(line.text) &&
            duration > sung * 1000f + 300f
        ) {
            duration = (sung * 1000f).toLong()
        }
        var end = start + maxOf(500L, minOf(duration, 12000L))
        if (hasWords) {
            for (w in line.words) {
                val wordEnd = w.startMs + maxOf(0L, if (w.durMs > 0L) w.durMs else 240L)
                if (wordEnd > end) end = wordEnd
            }
        }
        return end
    }

    /** 原版 spreadUnits：active = (end-start)*0.9，最后 10% 留尾音；标点权 0.05s。 */
    fun spreadUnits(words: List<String>, startMs: Long, endMs: Long): List<TimedWord> {
        if (words.isEmpty()) return emptyList()
        val weights = FloatArray(words.size) { i ->
            val units = words[i]
            when {
                units.all { !isHanChar(it) && !isLatinChar(it) } -> 0.05f
                else -> {
                    var w = 0f
                    for (ch in units) {
                        if (isHanChar(ch)) w += 1f
                        else if (isLatinChar(ch)) w += 0.15f
                    }
                    1f + w
                }
            }
        }
        val total = weights.sum()
        val span = (endMs - startMs).coerceAtLeast(1L)
        val active = (span * 0.9f).toLong().coerceAtLeast(1L)
        val result = ArrayList<TimedWord>(words.size)
        var acc = 0f
        for (i in words.indices) {
            val s = startMs + (active.toFloat() * acc / total).toLong()
            acc += weights[i]
            val e = startMs + (active.toFloat() * acc / total).toLong()
            result.add(TimedWord(words[i], s, maxOf(e, s + 1L)))
        }
        return result
    }

    private fun isHanChar(c: Char): Boolean =
        c in '\u3400'..'\u4DBF' || c in '\u4E00'..'\u9FFF' || c in '\uF900'..'\uFAFF'

    private fun isLatinChar(c: Char): Boolean = c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9'

    /** 原版 buildWords：优先逐词时间轴（YRC），否则按中文分词铺到行时间窗。 */
    fun buildWords(line: LyricLine, nextBeginMs: Long): List<TimedWord> {
        val endMs = lineSpanEnd(line, nextBeginMs)
        if (line.words.isNotEmpty()) {
            val first = line.words.first().startMs
            if (line.words.any { it.startMs != first }) {
                return line.words.map { w ->
                    TimedWord(w.text, w.startMs, w.startMs + maxOf(0L, if (w.durMs > 0L) w.durMs else 240L))
                }
            }
        }
        val segs = LiuguangCjkSegmenter.splitWords(line.text)
        return spreadUnits(segs, line.beginMs, endMs)
    }

    /** 原版 renderLine：按行时长选揭示模式。 */
    fun revealMode(durationMs: Long): RevealMode = when {
        durationMs < 100L -> RevealMode.INSTANT
        durationMs < 180L -> RevealMode.FAST
        else -> RevealMode.NORMAL
    }

    fun lookaheadMs(mode: RevealMode): Long = when (mode) {
        RevealMode.INSTANT -> 30L
        RevealMode.FAST -> 80L
        RevealMode.NORMAL -> 150L
    }

    fun renderTailMs(mode: RevealMode): Long = when (mode) {
        RevealMode.INSTANT -> 67L
        RevealMode.FAST -> 40L
        RevealMode.NORMAL -> 240L
    }

    /** 原版 paintStates：waiting / active / passed 判定（零分配重载，供逐帧绘制调用）。 */
    fun paintStateAt(
        nowMs: Long,
        startMs: Long,
        endMs: Long,
        mode: RevealMode,
        renderEndMs: Long,
    ): WordState {
        val activeEnd = when (mode) {
            RevealMode.INSTANT -> renderEndMs
            RevealMode.FAST -> minOf(renderEndMs, maxOf(endMs, startMs + 120L))
            RevealMode.NORMAL -> endMs
        }
        return when {
            nowMs < startMs - lookaheadMs(mode) -> WordState.WAITING
            nowMs > activeEnd -> WordState.PASSED
            else -> WordState.ACTIVE
        }
    }

    fun paintState(
        nowMs: Long,
        word: TimedWord,
        mode: RevealMode,
        renderEndMs: Long,
    ): WordState = paintStateAt(nowMs, word.startMs, word.endMs, mode, renderEndMs)

    /** 原版 cameraTarget = clamp(-(activeCenter)*0.08, -36, 36)。 */
    fun cameraTarget(activeCenterX: Float): Float = (-activeCenterX * 0.08f + 0f).coerceIn(-36f, 36f)

    /** 精确 cubic-bezier 缓动（求解 x(t)=p 后取 y(t)）。 */
    fun cubicBezier(p: Float, x1: Float, y1: Float, x2: Float, y2: Float): Float {
        val x = p.coerceIn(0f, 1f)
        if (x <= 0f) return 0f
        if (x >= 1f) return 1f
        var t = x
        for (i in 0..5) {
            val mt = 1f - t
            val bx = 3f * mt * mt * t * x1 + 3f * mt * t * t * x2 + t * t * t
            val dx = 3f * mt * mt * x1 + 6f * mt * t * (x2 - x1) + 3f * t * t * (1f - x2)
            if (abs(dx) < 1e-5f) break
            t = (t - (bx - x) / dx).coerceIn(0f, 1f)
        }
        val mt = 1f - t
        return 3f * mt * mt * t * y1 + 3f * mt * t * t * y2 + t * t * t
    }

    fun smoothstep(a: Float, b: Float, v: Float): Float {
        if (b <= a) return if (v >= b) 1f else 0f
        val t = ((v - a) / (b - a)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}

// ---------------------------------------------------------------------------
// 03-lyrics-star-river.js 配套星河粒子镜头背景（零帧内分配）
// ---------------------------------------------------------------------------

private class LiuguangStarRiver(count: Int, seedBase: Float) {
    private val seeds = FloatArray(count)
    private val lanes = FloatArray(count)
    private val depths = FloatArray(count)
    private val count = count

    var width = 4.2f
    var height = 0.58f
    var opacity = 0f
    var posY = 0.20f
    var posZ = 1.53f

    init {
        for (i in 0 until count) {
            val k = seedBase + i * 1.6180339f
            // 等价 hash(k) = fract(sin(k) * 43758.5453123)
            seeds[i] = LiuguangTiming.hashUnit(k * 13.71) * 1000f
            lanes[i] = LiuguangTiming.hashUnit(k * 27.13 + 4.7)
            depths[i] = LiuguangTiming.hashUnit(k * 41.39 + 9.1)
        }
    }

    /** 对应 03-lyrics-star-river.js vertexShader + fragmentShader 的 CPU 直译。 */
    fun draw(
        scope: DrawScope,
        tSec: Float,
        beat: Float,
        bass: Float,
        textWorldW: Float,
        textWorldH: Float,
        dtSec: Float,
        highQuality: Boolean,
    ) {
        val w = scope.size.width
        val h = scope.size.height
        if (w <= 0f || h <= 0f) return

        val targetW = textWorldW.coerceIn(2.25f, 7.20f)
        val targetH = textWorldH.coerceIn(0.52f, 1.35f)
        width += (targetW - width) * min(1f, dtSec * 5.2f)
        height += (targetH - height) * min(1f, dtSec * 4.6f)

        val targetOpacity = (0.22f + 0.34f + 0.06f + beat * 0.12f).coerceIn(0.16f, 0.86f)
        opacity += (targetOpacity - opacity) * (if (targetOpacity > opacity) 0.10f else 0.055f)

        val tPosY = 0.18f + sin(tSec * 0.44f) * 0.035f + sin(tSec * 0.91f + 1.7f) * 0.018f
        val tPosZ = 1.54f + cos(tSec * 0.31f) * 0.060f
        posY += (tPosY - posY) * 0.08f
        posZ += (tPosZ - posZ) * 0.08f
        val rotZ = sin(tSec * 0.22f) * 0.012f

        // 世界坐标 → 屏幕像素（+Y 向上）
        val scaleX = w * 0.82f / 4.2f
        val scaleY = h * 0.34f / 0.58f
        val cx = w * 0.5f
        val cy = h * 0.50f
        val cosR = cos(rotZ)
        val sinR = sin(rotZ)

        // NDC 近似焦距，使 z 变化带来透视缩放
        val focus = 1.53f + posZ * 0.5f
        val colorA = Color(0xFF9CFFDF)
        val colorB = Color(0xFFFFF7D2)

        for (i in 0 until count) {
            val seed = seeds[i]
            val lane = lanes[i]
            val depthSeed = depths[i]
            val h0 = LiuguangTiming.hashUnit(seed * 1.71f)
            val laneBand = floor(lane * 5f)
            val laneLocal = lane * 5f - laneBand
            val speed = 0.030f + h0 * 0.055f + laneBand * 0.005f
            val flow = fract(LiuguangTiming.hashUnit(seed * 2.13f) + tSec * speed)
            val wx = (flow - 0.5f) * width * (1.08f + LiuguangTiming.hashUnit(seed * 5.1f) * 0.18f)
            val curve = sin(
                flow * 6.2831853f * (0.92f + LiuguangTiming.hashUnit(seed * 4.0f) * 0.46f) +
                    seed * 0.071f + tSec * 0.34f,
            )
            val breath = sin(tSec * (0.42f + LiuguangTiming.hashUnit(seed * 6.9f) * 0.42f) + seed * 0.093f)
            val wy = (laneBand - 2f) * height * 0.135f +
                curve * height * (0.20f + LiuguangTiming.hashUnit(seed * 9f) * 0.18f) +
                (laneLocal - 0.5f) * height * 0.16f + breath * height * 0.10f
            val z = -0.08f + (depthSeed - 0.5f) * 0.44f +
                sin(tSec * (0.18f + LiuguangTiming.hashUnit(seed) * 0.24f) + seed) * 0.08f

            val edge = LiuguangTiming.smoothstep(0f, 0.18f, flow) *
                (1f - LiuguangTiming.smoothstep(0.82f, 1f, flow))
            val vGlow = edge * (0.62f + 0.38f * sin(tSec * (0.9f + LiuguangTiming.hashUnit(seed * 8f) * 0.7f) + seed))

            val persp = focus / max(0.45f, focus - z)
            val sx = wx * scaleX
            val sy = (wy + posY) * scaleY
            val px = cx + (sx * cosR - sy * sinR) * persp
            val py = cy - (sx * sinR + sy * cosR) * persp
            if (px < -12f || px > w + 12f || py < -12f || py > h + 12f) continue

            val tw = pow4(0.5f + 0.5f * sin(tSec * (0.55f + fract(seed) * 0.35f) + seed))
            val size = (0.030f + LiuguangTiming.hashUnit(seed * 12f) * 0.040f + vGlow * 0.024f + beat * 0.010f) *
                (1f + bass * 0.18f)
            val radius = (size * 120f * persp * 0.42f).coerceIn(0.7f, if (highQuality) 4.6f else 3.2f)
            val mixT = (LiuguangTiming.smoothstep(0.12f, 0.92f, lane) * 0.45f + tw * 0.42f + vGlow * 0.26f).coerceIn(0f, 1f)
            val alpha = (opacity * (0.20f + vGlow * 0.78f + tw * 0.32f + beat * 0.10f)).coerceIn(0f, 0.95f)
            if (alpha < 0.02f) continue

            val col = Color(
                red = (colorA.red + (colorB.red - colorA.red) * mixT),
                green = (colorA.green + (colorB.green - colorA.green) * mixT),
                blue = (colorA.blue + (colorB.blue - colorA.blue) * mixT),
                alpha = alpha,
            )
            scope.drawCircle(
                color = col,
                radius = radius,
                center = Offset(px, py),
                blendMode = BlendMode.Plus,
            )
            if (highQuality && vGlow > 0.55f && tw > 0.45f) {
                scope.drawCircle(
                    color = col.copy(alpha = alpha * 0.22f),
                    radius = radius * 2.8f,
                    center = Offset(px, py),
                    blendMode = BlendMode.Plus,
                )
            }
        }
    }

    private fun fract(v: Float): Float = v - floor(v)

    private fun pow4(v: Float): Float {
        val s = v * v
        return s * s
    }
}

// ---------------------------------------------------------------------------
// 词布局与每词哈希姿态（16-folia-classic-lyrics.js makeWordNode / lyrics.css）
// ---------------------------------------------------------------------------

private data class LgWordSpec(
    val text: String,
    val startMs: Long,
    val endMs: Long,
    var x: Float,          // 行内排版中心 X（相对行中心）
    var y: Float,          // 行内排版中心 Y（相对行中心）
    val width: Float,
    val scale: Float,      // wScale 1.10..1.30
    val rotate: Float,
    val passedRotate: Float,
    val offsetX: Float,
    val offsetY: Float,
    val bobX: Float,
    val bobY: Float,
    val bobR: Float,
    val bobDur: Float,
    val bobDelay: Float,
    val driftX: Float,
    val driftY: Float,
    val ringCount: Int,
)

private data class LgLineSpec(
    val index: Int,
    val line: LyricLine,
    val beginMs: Long,
    val endMs: Long,
    val renderEndMs: Long,
    val mode: LiuguangTiming.RevealMode,
    val pose: LiuguangTiming.Pose,
    val words: List<LgWordSpec>,
    val translation: String?,
    val textWidth: Float,
)

private fun lgBuildLineSpec(
    line: LyricLine,
    index: Int,
    nextBeginMs: Long,
    fontSizePx: Float,
    maxWidthPx: Float,
    paint: AndroidPaint,
): LgLineSpec {
    val seed = max(0.01, line.beginMs.toDouble() / 1000.0)
    val pose = LiuguangTiming.linePose(seed)
    val timed = LiuguangTiming.buildWords(line, nextBeginMs)
    val spanEndMs = LiuguangTiming.lineSpanEnd(line, nextBeginMs)
    val duration = (spanEndMs - line.beginMs).coerceAtLeast(1L)
    val mode = LiuguangTiming.revealMode(duration)
    val renderEndMs = spanEndMs + LiuguangTiming.renderTailMs(mode)

    val gap = fontSizePx * 0.22f // 词间距 1.1em 去除字身后的视觉间距
    val rowGap = fontSizePx * 1.22f
    val rows = ArrayList<ArrayList<LgWordSpec>>()
    var row = ArrayList<LgWordSpec>()
    var rowW = 0f
    var maxRowW = 0f

    for (i in timed.indices) {
        val tw = timed[i]
        fun rnd(n: Int): Float = LiuguangTiming.hashUnit(seed * 1000.0 + i * 7.13 + n * 1.71)
        val twWidth = paint.measureText(tw.text).coerceAtLeast(fontSizePx * 0.4f)
        if (row.isNotEmpty() && rowW + gap + twWidth > maxWidthPx) {
            rows.add(row)
            maxRowW = maxOf(maxRowW, rowW)
            row = ArrayList()
            rowW = 0f
        }
        if (row.isNotEmpty()) rowW += gap
        rowW += twWidth
        val hanCount = tw.text.count { it in '\u4E00'..'\u9FFF' }
        val ringCount = if (hanCount > 1 && rnd(11) > 0.5f) 2 else 1
        row.add(
            LgWordSpec(
                text = tw.text,
                startMs = tw.startMs,
                endMs = tw.endMs,
                x = 0f, y = 0f, width = twWidth,
                scale = 1.10f + rnd(1) * 0.20f,
                rotate = (rnd(2) - 0.5f) * 10f,
                passedRotate = (rnd(3) - 0.5f) * 45f,
                offsetX = (rnd(4) - 0.5f) * 26f,
                offsetY = (rnd(5) - 0.5f) * 26f,
                bobX = (rnd(6) - 0.5f) * 5f,
                bobY = (rnd(7) - 0.5f) * 9f,
                bobR = (rnd(8) - 0.5f) * 2.2f,
                bobDur = 3.4f + rnd(9) * 2.6f,
                bobDelay = -rnd(10) * (3.4f + rnd(9) * 2.6f),
                driftX = (rnd(6) - 0.5f) * 30f,
                driftY = (rnd(7) - 0.5f) * 18f,
                ringCount = ringCount,
            )
        )
    }
    if (row.isNotEmpty()) rows.add(row)
    maxRowW = maxOf(maxRowW, rowW)

    // 词坐标：相对整行中心（0,0）
    val totalH = (rows.size - 1) * rowGap
    var cursorX = 0f
    var cursorY = -totalH / 2f
    for (r in rows) {
        var x = -r.sumOf { it.width.toDouble() }.toFloat() - gap * (r.size - 1).coerceAtLeast(0) / 2f
        for (w in r) {
            w.x = x + w.width / 2f
            w.y = cursorY
            x += w.width + gap
        }
        cursorY += rowGap
    }
    val flat = ArrayList<LgWordSpec>(timed.size)
    for (r in rows) flat.addAll(r)
    return LgLineSpec(index, line, line.beginMs, spanEndMs, renderEndMs, mode, pose, flat, line.translation, maxRowW)
}

/** 模拟 CSS text-shadow 四层发光；不改 Paint 对象本身以外状态，无每帧分配。 */
private fun lgDrawWord(
    canvas: AndroidCanvas,
    paint: AndroidPaint,
    spec: LgWordSpec,
    cx: Float,
    cy: Float,
    fontSizePx: Float,
    alpha: Float,
    state: LiuguangTiming.WordState,
    glowLevel: Float,
    density: Float,
    reducedMotion: Boolean,
    nowSec: Float,
) {
    if (alpha <= 0.01f) return
    val bobScale = if (reducedMotion) 0f else 1f
    val bobT = (nowSec + spec.bobDelay) / spec.bobDur * 2f * PI.toFloat()
    var dx = spec.offsetX
    var dy = spec.offsetY
    var rot = spec.rotate
    var sc = spec.scale
    var textAlpha = alpha
    var inkColor = 0xFFEAF3FF.toInt()
    var glowColor = 0xFFA9D4FF.toInt()

    when (state) {
        LiuguangTiming.WordState.WAITING -> {
            dx += sin(spec.offsetY) * 100f
            dy += cos(spec.offsetX) * 50f
            rot += 24f
            sc = 0.55f
            textAlpha *= 0.12f
        }
        LiuguangTiming.WordState.ACTIVE -> {
            val activeT = ((nowSec * 1000f - spec.startMs) / 340f).coerceIn(0f, 1f)
            val overshoot = LiuguangTiming.cubicBezier(activeT, 0.2f, 1.45f, 0.35f, 1f)
            sc = spec.scale * (0.96f + 0.12f * overshoot)
            dx += bobScale * sin(bobT) * spec.bobX
            dy += bobScale * cos(bobT * 0.87f) * spec.bobY
            rot += bobScale * sin(bobT) * spec.bobR
            inkColor = 0xFFFFFFFF.toInt()
        }
        LiuguangTiming.WordState.PASSED -> {
            dx += spec.driftX
            dy += spec.driftY
            rot += spec.passedRotate
            sc *= 0.96f
            textAlpha *= 0.72f
            dy += bobScale * sin(bobT) * spec.bobY * 0.5f
        }
    }

    paint.textAlign = AndroidPaint.Align.CENTER
    paint.textSize = fontSizePx * sc
    paint.isFakeBoldText = true
    val fm = paint.fontMetrics
    val baseY = cy - (fm.ascent + fm.descent) / 2f

    // 四层发光：6 / 16 / 32 / 72 px（CSS .folia-classic-word.is-active .folia-classic-body）
    if (state == LiuguangTiming.WordState.ACTIVE) {
        val l = glowLevel.coerceIn(0.4f, 1.3f)
        paint.setShadowLayer(6f * density, 0f, 0f, argb(0.90f * l, 0xFFFFFF))
        paint.color = argb(textAlpha, inkColor)
        canvas.drawText(spec.text, cx + dx, baseY + dy, paint)
        paint.setShadowLayer(16f * density, 0f, 0f, argb(0.55f * l, 0xFFFFFF))
        canvas.drawText(spec.text, cx + dx, baseY + dy, paint)
        paint.setShadowLayer(32f * density, 0f, 0f, argb(0.60f * l, glowColor))
        canvas.drawText(spec.text, cx + dx, baseY + dy, paint)
        paint.setShadowLayer(72f * density, 0f, 0f, argb(0.34f * l, glowColor))
        paint.color = argb(textAlpha, inkColor)
        canvas.drawText(spec.text, cx + dx, baseY + dy, paint)
    } else {
        paint.setShadowLayer(
            if (state == LiuguangTiming.WordState.PASSED) 14f * density else 0f,
            0f, 0f,
            argb(0.22f * glowLevel, glowColor),
        )
        paint.color = argb(textAlpha, inkColor)
        canvas.drawText(spec.text, cx + dx, baseY + dy, paint)
    }
    paint.setShadowLayer(0f, 0f, 0f, 0)
}

private fun argb(alpha: Float, rgb: Int): Int {
    val a = (alpha.coerceIn(0f, 1f) * 255f).toInt() shl 24
    return a or (rgb and 0x00FFFFFF)
}

private fun lgDrawRing(
    scope: DrawScope,
    spec: LgWordSpec,
    cx: Float,
    cy: Float,
    fontSizePx: Float,
    alpha: Float,
    glowLevel: Float,
    nowSec: Float,
    density: Float,
) {
    if (alpha <= 0.01f) return
    for (j in 0 until spec.ringCount) {
        val phase = nowSec * (2f * PI.toFloat() / 2.4f) - j * 0.18f * (2f * PI.toFloat() / 2.4f)
        val breath = 0.5f + 0.5f * sin(phase)
        val ringAlpha = (0.28f + 0.50f * breath) * alpha * glowLevel
        val ringScale = (0.94f + 0.12f * breath) * (1.45f + j * 0.15f)
        val r = fontSizePx * ringScale * 0.5f
        scope.drawCircle(
            color = Color(0xFFA9D4FF).copy(alpha = (0.62f * ringAlpha).coerceIn(0f, 1f)),
            radius = r,
            center = Offset(cx + spec.offsetX, cy + spec.offsetY),
            style = Stroke(width = max(1f, density)),
        )
    }
}

// ---------------------------------------------------------------------------
// 主舞台 Composable
// ---------------------------------------------------------------------------

/**
 * 流光 (LIUGUANG)：Mineradio-paused「流光」+ 星河粒子镜头背景原生移植。
 * 数据接现有 lines / curIndex / posProvider；切歌立即清空 ghost 与星河状态。
 */
@Composable
fun LiuguangPortStage(
    lines: List<LyricLine>,
    curIndex: Int,
    posProvider: () -> Long,
    onSeek: (Int) -> Unit,
    cover: StageCoverArt,
    isWide: Boolean,
    modifier: Modifier = Modifier,
    playing: Boolean = true,
    durationMs: Long = 0L,
    trackTitle: String = "",
    trackArtist: String = "",
) {
    val idx = curIndex.coerceIn(0, (lines.size - 1).coerceAtLeast(0))
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    val highQuality = remember { Build.VERSION.SDK_INT >= 31 }

    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(playing) {
        if (playing) {
            while (true) {
                withFrameNanos { tick = it }
            }
        }
    }

    // 切歌签名：切歌后立刻清空上一首的所有行/ghost/星河相位
    val trackKey = remember(lines, durationMs, trackTitle) {
        "${durationMs}|${trackTitle}|${lines.size}|${lines.firstOrNull()?.text.orEmpty()}"
    }
    val wordPaint = remember(trackKey) {
        AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
    }
    val translationPaint = remember(trackKey) {
        AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT
            textAlign = AndroidPaint.Align.CENTER
        }
    }

    BoxWithConstraints(
        modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { onSeek(idx) } }
    ) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        val fontSizePx = max(36f, min(72f, w * 0.055f)) * 1.0f
        val maxTextW = w * (if (isWide) 0.56f else 0.80f)
        wordPaint.textSize = fontSizePx

        val specs = remember(idx, w, h, trackKey) {
            val out = ArrayList<LgLineSpec>(3)
            for (i in maxOf(0, idx - 1)..minOf(lines.size - 1, idx + 1)) {
                val nextBegin = if (i + 1 < lines.size) lines[i + 1].beginMs else 0L
                out.add(lgBuildLineSpec(lines[i], i, nextBegin, fontSizePx, maxTextW, wordPaint))
            }
            out
        }
        val curSpec = specs.firstOrNull { it.index == idx }
        val bgBrush = remember(w, h) {
            Brush.radialGradient(
                0f to Color(0xFF14263C),
                0.55f to Color(0xFF0A1222),
                1f to Color(0xFF05070F),
                center = Offset(w * 0.5f, h * 0.48f),
                radius = kotlin.math.hypot(w, h) * 0.70f,
            )
        }
        val river = remember(trackKey, w, h, highQuality) {
            val area = w * h
            val base = (420f * area / (1200f * 800f)).toInt().coerceIn(140, if (highQuality) 560 else 240)
            LiuguangStarRiver(base, (durationMs % 10000L) * 0.001f + 1.7f)
        }

        Canvas(Modifier.fillMaxSize()) {
            tick
            val posMs = posProvider()
            val nowSec = posMs / 1000f
            val beat = (posMs % 200L).toFloat() / 200f // 5Hz 量化节拍（syncPalette beatStep）
            val bass = 0.18f + 0.12f * sin(nowSec * 2.3f)
            val glowLevel = (1f + beat * 0.35f).coerceAtMost(1.3f)
            val dtSec = 1f / 60f

            // ---- 背景：深空渐变 + 星河粒子 ----
            drawRect(brush = bgBrush, size = size)
            val textWorldW = 3.4f + (curSpec?.textWidth ?: 0f) / maxTextW * 2.2f
            river.draw(
                scope = this,
                tSec = nowSec,
                beat = beat,
                bass = bass,
                textWorldW = textWorldW,
                textWorldH = 0.58f,
                dtSec = dtSec,
                highQuality = highQuality,
            )

            // ---- 行入场 / 退场包络 ----
            val lineSpecs = specs
            for (sp in lineSpecs) {
                val elapsed = posMs - sp.beginMs
                val exitP = ((posMs - sp.renderEndMs).toFloat() / 220f).coerceIn(0f, 1f)
                if (elapsed < -200L || exitP >= 1f) continue
                val enterDur = when (sp.mode) {
                    LiuguangTiming.RevealMode.INSTANT -> 1L
                    LiuguangTiming.RevealMode.FAST -> 180L
                    LiuguangTiming.RevealMode.NORMAL -> 720L
                }
                val enterP = if (enterDur <= 1L) 1f else LiuguangTiming.cubicBezier(
                    (elapsed.toFloat() / enterDur).coerceIn(0f, 1f), 0.22f, 0.90f, 0.28f, 1f,
                )
                val alphaMul = enterP * (1f - exitP)
                if (alphaMul <= 0.01f) continue

                // activeCenter 驱动镜头平移（原版 cameraTarget = -center*0.08 clamp ±36）
                var activeCenter = 0f
                for (wd in sp.words) {
                    if (posMs >= wd.startMs - 150L && posMs <= wd.endMs + 120L) {
                        activeCenter = wd.x
                        break
                    }
                }
                val camX = LiuguangTiming.cameraTarget(activeCenter) * density
                val drift = (sp.pose.driftDeg + sin(nowSec * 2f * PI.toFloat() / 7.5f) * 1.2f) * (1f - enterP)
                val poseRot = sp.pose.rz + sp.pose.ry * 0.22f + drift
                val poseScale = sp.pose.scale * (1f - 0.035f * exitP)

                // 环境浮动 7s（±14px）
                val floatY = sin(nowSec * 2f * PI.toFloat() / 7f) * 14f * density
                val floatScale = 1f + 0.005f * sin(nowSec * 2f * PI.toFloat() / 7f)
                val centerX = if (isWide) w * 0.42f else w * 0.5f
                val centerY = if (isWide) h * 0.47f else h * 0.50f

                translate(left = centerX + camX, top = centerY + floatY) {
                    scale(scaleX = floatScale * poseScale, scaleY = floatScale * poseScale * sp.pose.scaleX) {
                        rotate(degrees = poseRot) {
                            // 1~2 个呼吸光环：按宿主词中心
                            if (sp.index == idx) {
                                for (wd in sp.words) {
                                    if (wd.ringCount > 0) {
                                        val st = LiuguangTiming.paintStateAt(posMs, wd.startMs, wd.endMs, sp.mode, sp.renderEndMs)
                                        if (st == LiuguangTiming.WordState.ACTIVE) {
                                            lgDrawRing(
                                                this, wd, wd.x, wd.y, fontSizePx,
                                                alphaMul, glowLevel, nowSec, density,
                                            )
                                        }
                                    }
                                }
                            }
                            drawIntoCanvas { c ->
                                for (wd in sp.words) {
                                    val st = LiuguangTiming.paintStateAt(
                                        posMs, wd.startMs, wd.endMs,
                                        sp.mode, sp.renderEndMs,
                                    )
                                    lgDrawWord(
                                        c.nativeCanvas, wordPaint, wd,
                                        wd.x, wd.y, fontSizePx, alphaMul, st,
                                        glowLevel, density, false, nowSec,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // ---- 译文（bottom 15%，rgba(205,228,255,.58)）----
            curSpec?.translation?.takeIf { it.isNotBlank() }?.let { tr ->
                translationPaint.textSize = max(13f, min(17f, w * 0.013f)) * density
                translationPaint.color = argb(0.58f * (1f - ((posMs - curSpec.renderEndMs).toFloat() / 220f).coerceIn(0f, 1f)), 0xFFCDE4FF.toInt())
                drawIntoCanvas { c ->
                    c.nativeCanvas.drawText(tr, w * 0.5f, h * 0.85f, translationPaint)
                }
            }
        }
    }
}
