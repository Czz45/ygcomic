package com.yg.comic.music.lyrics

/**
 * 370 歌词页 11 种整页舞台特效（用户拍板 b 授权重做：整页布局 + 舞台场景 + 运动方式 + 色彩氛围全部独立）。
 *
 * - 全部用 Compose 原生 Canvas / drawWithCache / graphicsLayer 自写，无 WebView/WebGL，不抄 AGPL 代码。
 * - 本文件只放枚举元数据 + 基础逐词/行进度纯函数；11 套独立舞台绘制见各 LyricStage* 文件。
 * - 旧持久化 key（如 "classic" 或 369 的文字动效 key）经 [byKey] 一律兜底到 [FROSTED_SCROLL]。
 */
enum class LyricEffect(
    val key: String,
    val label: String,
    val desc: String,
) {
    FROSTED_SCROLL("frosted_scroll", "磨砂滚动", "毛玻璃光晕背景 + 滚动歌词流双遍裁切扫光"),
    AM_STYLE("am_style", "AM 样式", "封面取色大卡分栏 + 当前句大字抬升点亮"),
    VINYL("vinyl", "黑胶唱片", "唱机黑胶纹理唱臂旋转 + 底部字幕条"),
    SCATTERED("scattered", "零散", "手写感错落倾角漂浮 + 当前句聚拢归位"),
    DEPTH_OVERLAY("depth_overlay", "重合", "歌词层叠封面景深 + 前后句缩放退远"),
    ROOM_3D("room_3d", "3D 房间", "透视光柱网格纵深隧道 + 歌词悬浮推进"),
    FLASH_SHARDS("flash_shards", "文闪", "拆词碎片错位切入 + 几何色块节奏闪现"),
    INK_TEXT("ink_text", "纯字", "纸纹墨晕宣纸底 + 超大墨迹竖排落字"),
    GEOMETRIC("geometric", "几何", "封面四色流动几何块 + 强对比大字底衬"),
    PV_SHORT("pv_short", "PV 文字短片", "宽银幕遮幅暗角颗粒 + 字幕卡推拉镜头"),
    PIXEL_JOURNEY("pixel_journey", "像素旅途", "像素小狐狸赶路 + 海港森林星河三段风景"),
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
