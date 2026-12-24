package com.yg.comic.music.lyrics

/**
 * 统一歌词数据模型（369 歌词页）。
 *
 * 所有歌词源（本地 LRC / AMLL TTML / 网易 YRC / 网易 LRC / 酷狗 KRC / 酷狗 LRC）最终都归一成这个结构：
 * - 逐词（word-level）：每个字/词有开始 ms + 持续 ms + 文本；
 * - 行级（line-level，只有普通 LRC 时）：整行一个 [begin, end)，逐词列表为空，UI 整行点亮。
 */
data class LyricWord(
    val startMs: Long,
    val durMs: Long,
    val text: String,
) {
    val endMs: Long get() = startMs + durMs
}

data class LyricLine(
    val beginMs: Long,
    val endMs: Long,
    val text: String,
    /** 逐词时间轴；为空表示只有行级时间（普通 LRC，整行点亮）。 */
    val words: List<LyricWord> = emptyList(),
    /** 翻译文本（可选，目前顶层直接拼在行里，预留）。 */
    val translation: String? = null,
) {
    val isWordLevel: Boolean get() = words.isNotEmpty()
}

enum class LyricSourceKind(val label: String) {
    LOCAL_LRC("本地 .lrc"),
    AMLL("AMLL"),
    NETEASE_YRC("网易云 YRC"),
    NETEASE_LRC("网易云 LRC"),
    KUGOU_KRC("酷狗 KRC"),
    KUGOU_LRC("酷狗 LRC"),
}

data class LyricDocument(
    val lines: List<LyricLine>,
    val source: LyricSourceKind,
    /** 原始文本（调试/缓存用，可为空）。 */
    val raw: String? = null,
    /** 370：本次歌词来源的细标签（如 "local:sibling" / "local:tree" / "local_notfound"），UI 可选展示。 */
    val sourceTag: String = "",
) {
    val isWordLevel: Boolean get() = lines.any { it.isWordLevel }

    /** 二分/线性找当前播放位置所在行；找不到返回 -1。 */
    fun indexAt(positionMs: Long): Int {
        var lo = 0
        var hi = lines.size - 1
        var ans = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (lines[mid].beginMs <= positionMs) {
                ans = mid
                lo = mid + 1
            } else hi = mid - 1
        }
        return ans
    }

    /** 句间空白（下一句 begin - 上一句 end）是否超过阈值（呼吸点）。 */
    fun gapAfter(index: Int): Long {
        val cur = lines.getOrNull(index) ?: return 0
        val next = lines.getOrNull(index + 1) ?: return 0
        return (next.beginMs - cur.endMs).coerceAtLeast(0)
    }
}

/** 歌词源优先级，回退链顺序。 */
enum class LyricProvider { LOCAL, AMLL, NETEASE, KUGOU }
