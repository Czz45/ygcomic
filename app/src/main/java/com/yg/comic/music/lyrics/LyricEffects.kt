package com.yg.comic.music.lyrics

/**
 * 369 歌词页 11 种特效（用户拍板「1b，可以切换」：全部实现、随时切换、持久化）。
 *
 * 实现策略：本文件只放「枚举 + 参数 + 可测的数学」；绘制层在 LyricsScreen.kt。
 * 全部为轻量 Canvas / 文字着色特效，不引入第三方库、不引 AGPL 参考项目代码。
 */
enum class LyricEffect(
    val key: String,
    val label: String,
    val desc: String,
) {
    CLASSIC("classic", "经典逐字", "整行高亮 + 已唱逐字填充"),
    KARAOKE_GLOW("karaoke_glow", "卡拉OK发光", "逐字填充 + 发光描边"),
    WAVE("wave", "波浪起伏", "当前行按字正弦跳动"),
    POP("pop", "弹跳字", "每个字逐个弹起"),
    TYPEWRITER("typewriter", "打字机", "逐字擦出，未唱处透明"),
    BLUR_FADE("blur_fade", "景深模糊", "非当前行虚化 + 距离衰减"),
    SLIDE_UP("slide_up", "上滑入场", "新行从下方滑入"),
    SCALE("scale", "缩放聚焦", "当前行放大，其它行缩小"),
    NEON("neon", "霓虹管", "双重描边霓虹光晕"),
    GRADIENT_SWEEP("gradient_sweep", "流光扫过", "高光条沿行扫过"),
    BREATH("breath", "呼吸淡入", "行间按节拍相位轻微呼吸"),
    ;

    companion object {
        val all: List<LyricEffect> get() = entries
        fun byKey(key: String?): LyricEffect = entries.firstOrNull { it.key == key } ?: CLASSIC
    }
}

/**
 * 特效的纯数学部分（JVM 单测可验）：
 *  - 逐字进度：当前行内每个字的「已唱比」0..1；
 *  - 节拍相位（不用真实 DSP 的占位实现，于这里如实标注「时间相位模拟」）；
 *  - 每行随距离的缩放/透明衰减。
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

    /** 节拍相位（0..1）：以 500ms 周期相位模拟，仅作视觉脉动，不是真实音频分析。 */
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
        val p = (positionMs - line.beginMs).toFloat() / durMs.toFloat()
        return p.coerceIn(0f, 1f)
    }
}
