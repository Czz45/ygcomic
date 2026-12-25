package com.yg.comic.music.lyrics

/**
 * 歌词页整页舞台特效，共 22 种：
 * - 前 6 种为 372 新增的原生 AGSL GPU 舞台（`RuntimeShader` 片元着色器 + 原生逐词动效）
 * - 中间 11 种为 371 的 Zilux2 原版源码直译舞台（AGPL-3.0）
 * - 后 5 种为 375/381 的 Folia 前排主题（流光 + 浮名 / 心象 / 群唱 / 云阶，AGPL-3.0）
 *
 * - 枚举名 / key 是全组约定死的（B/C 组按同名接各自舞台函数），不要改。
 * - 本文件只放枚举元数据 + 基础逐词/行进度纯函数；17 套独立舞台绘制见各 Stage* 文件。
 * - 旧持久化 key（如 "classic" 或 370 的 key）经 [byKey] 一律兜底到 [FROSTED_SCROLL]。
 */
enum class LyricEffect(
    val key: String,
    val label: String,
    val desc: String,
) {
    STAR_DUST_GALAXY("star_dust_galaxy", "星尘银河", "银河旋臂星尘坠聚成字，星云随声呼吸"),
    VOLUMETRIC_HALO("volumetric_halo", "丁达尔圣光", "体积圣光穿透雾海，歌词背环光盾随乐共鸣"),
    SAND_GLITTER("sand_glitter", "流麻闪粉", "流麻颜料淌彩，歌词逐字凝金再散作星砂"),
    MOON_STAIRWAY("moon_stairway", "月落星阶", "螺旋金阶直上巨月，月相随歌声渐盈"),
    CRT_SIGNAL("crt_signal", "失真频道", "复古 CRT 监视器墙，换句信号撕裂噪波故障"),
    NEON_FRACTAL("neon_fractal", "霓虹分形", "Menger 分形超空间隧道，霓虹灯管字逐词爆亮"),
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
    LIUGUANG("liuguang", "流光", "Folia「流光」：随机机位逐词流光 + 星河粒子镜头（粒子逐句打散重组）"),
    FOLIA_FUME("folia_fume", "浮名", "Folia「浮名」：歌词排成文章版面，镜头逐句推近 + 字随旋律浮沉"),
    FOLIA_CADENZA("folia_cadenza", "心象", "Folia「心象」：散字如云，从朦胧四散收敛清晰，旧句漂远淡出"),
    FOLIA_CAPPELLA("folia_cappella", "群唱", "Folia「群唱」：聊天气泡左右交替演唱，头像 + 气泡弹出 + 逐词点亮"),
    FOLIA_PARTITA("folia_partita", "云阶", "Folia「云阶」：阶梯式分块 + 左右引导线 + 弹簧横移入场 + 逐词高亮"),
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
