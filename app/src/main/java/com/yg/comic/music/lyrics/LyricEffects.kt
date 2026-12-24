package com.yg.comic.music.lyrics

/**
 * 371 歌词页 11 种整页舞台特效 —— 全部按 Zilux2 原版源码直译（AGPL-3.0）。
 *
 * - 枚举名 / key 是全组约定死的（B/C 组按同名接各自舞台函数），不要改。
 * - 本文件只放枚举元数据 + 基础逐词/行进度纯函数；11 套独立舞台绘制见各 Stage* 文件。
 * - 旧持久化 key（如 "classic" 或 370 的 key）经 [byKey] 一律兜底到 [FROSTED_SCROLL]。
 */
enum class LyricEffect(
    val key: String,
    val label: String,
    val desc: String,
) {
    FROSTED_SCROLL("frosted_scroll", "磨砂滚动", "原版默认滚动歌词：居中大字滚动 + 逐词点亮"),
    AM_STYLE("am_style", "AM 样式", "原版 AM 舞台：左对齐大字歌词列 + 逐词扫白抬升"),
    VINYL("vinyl", "黑胶唱片", "原版黑胶唱片：唱片旋转 + 唱臂落下 + 歌词字幕"),
    SCATTERED("zhiye", "零散", "原版零散：散字拼句，当前句聚拢归位"),
    DEPTH_OVERLAY("overlap", "重合", "原版重合：多层字叠景深 + 前后句缩放退远"),
    ROOM_3D("room", "3D 房间", "原版 3D 房间：薄荷绿纵深地毯 + 散词镜头推进"),
    FLASH_SHARDS("wenflash", "文闪", "原版文闪：逐字闪切入场 + 退场碎片"),
    INK_TEXT("text", "纯字", "原版纯字：发光大字 + 光柱"),
    FLOW("flow", "拼合", "原版拼合：分镜构图 + 网点几何底纹 + 镜头连续推移"),
    CANDY("candy", "糖果飞行", "原版糖果飞行：纵深穿越 / 高空下坠"),
    PIXEL_JOURNEY("pixel", "像素旅途", "原版像素旅途：像素小狐狸赶路三段风景"),
    ;

    companion object {
        val all: List<LyricEffect> get() = entries
        fun byKey(key: String?): LyricEffect = entries.firstOrNull { it.key == key } ?: FROSTED_SCROLL
    }
}

/**
 * 歌词特效基础纯数学部分（JVM 单测可验）。
 */
object LyricEffectMath {

    /** 单字已唱比例：0=未唱，1=唱完。word 起点/时长 + positionMs。 */
    fun wordProgress(word: LyricWord, positionMs: Long): Float {
        if (word.durMs <= 0L) return if (positionMs >= word.startMs) 1f else 0f
        val p = (positionMs - word.startMs).toFloat() / word.durMs.toFloat()
        return p.coerceIn(0f, 1f)
    }

    /** 整行已唱比例（0..1；无逐词时按行首行尾线性算）。 */
    fun lineProgress(line: LyricLine, positionMs: Long): Float {
        if (line.words.isNotEmpty()) return lineProgressFromWords(line.words, positionMs)
        val span = (line.endMs - line.beginMs).coerceAtLeast(1L)
        return ((positionMs - line.beginMs).toFloat() / span).coerceIn(0f, 1f)
    }

    private fun lineProgressFromWords(words: List<LyricWord>, positionMs: Long): Float {
        var acc = 0f
        var n = 0
        for (w in words) {
            acc += wordProgress(w, positionMs)
            n++
        }
        return if (n == 0) 0f else acc / n
    }

    /** 节拍相位（0..1）：以固定周期相位模拟，仅作视觉脉动，不是真实音频分析。 */
    fun beatPhase(positionMs: Long, periodMs: Long = 500L): Float {
        if (periodMs <= 0L) return 0f
        return ((positionMs % periodMs).toFloat() / periodMs.toFloat()).coerceIn(0f, 1f)
    }

    /** 行距衰减（0..1）：距离当前行越远 → 越小。用于景深/缩放。 */
    fun distanceWeight(lineIndex: Int, currentIndex: Int, factor: Float = 0.35f): Float {
        val d = kotlin.math.abs(lineIndex - currentIndex)
        if (d == 0) return 1f
        return (1f / (1f + d * factor)).coerceIn(0f, 1f)
    }

    /** 当前行入场进度（0..1）：从行开始到 0.35s 内 0→1。 */
    fun enterProgress(line: LyricLine, positionMs: Long, durMs: Long = 350L): Float {
        if (durMs <= 0L) return 1f
        val p = (positionMs - line.beginMs).toFloat() / durMs.toFloat()
        return p.coerceIn(0f, 1f)
    }
}
