package com.yg.comic.anime

import android.content.Context
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 308：播放器设置与手势换算。
 * 这里只放**纯数据 + 纯函数**，方便单测；UI 与 ExoPlayer 的具体调用在 ui/anime/AnimePlayerPanel.kt 与 AnimeVideo.kt。
 */
data class AnimePlayerSettings(
    val speed: Float = 1f,
    /** 播完自动跳下一集 */
    val autoNext: Boolean = true,
    /** 进播放自动横屏全屏（默认关，避免每次都被强制转向） */
    val autoFullscreen: Boolean = false,
    /** 310：默认关。只有用户在设置里手动打开，且只有按 Home 才可能进画中画 */
    val backgroundPlayback: Boolean = false,
    val skipIntroEnabled: Boolean = false,
    val skipOutroEnabled: Boolean = false,
    /** 每部番单独记，跨番不串 */
    val introMs: Long = 0L,
    val outroMs: Long = 0L,
    val subtitleSizeSp: Int = 16,
    /** ARGB，默认白字 */
    val subtitleColorArgb: Long = 0xFFFFFFFFL,
    val subtitleBottomDp: Int = 12,
    /** 0 = 不定时 */
    val sleepMinutes: Int = 0,
)

/** 用户可选的倍速档位（1-15 项里的第 1 条） */
val animePlaybackSpeeds: List<Float> = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)

/** 快捷循环切倍速（长按播放器不放只借用 2x，不改这里的档位） */
fun nextAnimeSpeed(current: Float, forward: Boolean = true): Float {
    val list = animePlaybackSpeeds
    val index = list.indexOfFirst { abs(it - current) < 0.001f }.let { if (it >= 0) it else list.indexOf(1f) }
    val next = if (forward) (index + 1) % list.size else (index - 1 + list.size) % list.size
    return list[next]
}

/** "1x" / "1.25x"，整数档不带 .0 */
fun formatAnimeSpeed(speed: Float): String {
    val rounded = (speed * 100f).roundToInt()
    return if (rounded % 100 == 0) "${rounded / 100}x" else "${rounded / 100f}x"
}

/**
 * 片头片尾跳过点：返回应当跳去的毫秒数，null 表示现在不用跳。
 * 片头只在开头一段内触发，片尾只在结尾一段内触发，避免用户拖到中间还往回跳。
 */
fun animeSkipTarget(positionMs: Long, durationMs: Long, settings: AnimePlayerSettings): Long? {
    if (positionMs < 0) return null
    // 时长还没拿到（0）时任何跳转都不可信，宁可不动
    if (durationMs <= 1_000L) return null
    if (settings.skipIntroEnabled && settings.introMs > 1_000L && positionMs < settings.introMs) {
        return settings.introMs
    }
    if (settings.skipOutroEnabled && settings.outroMs > 1_000L && durationMs > settings.outroMs * 2) {
        val threshold = durationMs - settings.outroMs
        if (positionMs >= threshold) return durationMs
    }
    return null
}

/** 手势换算：一整屏高度对应 0.0~1.0，边滑边算 */
fun animeGestureRatio(current: Float, deltaFraction: Float): Float = (current + deltaFraction).coerceIn(0f, 1f)

/** 亮度下限留一点，避免滑到 0 全黑以为坏了 */
fun animeGestureBrightness(current: Float, deltaFraction: Float): Float =
    animeGestureRatio(current, deltaFraction).coerceIn(0.05f, 1f)

fun animeGestureVolume(current: Float, deltaFraction: Float): Float = animeGestureRatio(current, deltaFraction)

/** 左右半屏：左边调亮度，右边调音量 */
fun animeIsLeftSide(x: Float, width: Float): Boolean = width <= 0f || x < width / 2f

/** 自动连播：当前集在剧集列表里的下一集下标，没有则 null */
fun animeNextEpisodeIndex(currentIndex: Int, size: Int): Int? {
    if (size <= 0) return null
    val next = currentIndex + 1
    return if (next in 0 until size) next else null
}

/** 横滑快进：位移 → 毫秒，全宽约等于 120 秒，太灵敏会让人找不准 */
fun animeSeekDeltaMs(dxFraction: Float): Long = (dxFraction * 120_000f).toLong()

private const val PREFS = "anime_player"

class AnimePlayerPrefs private constructor(
    private val read: (String) -> String?,
    private val write: (String, String) -> Unit,
    private val erase: (String) -> Unit,
) {
    fun load(showKey: String?): AnimePlayerSettings = AnimePlayerSettings(
        speed = read(KEY_SPEED)?.toFloatOrNull()?.takeIf { it in 0.25f..4f } ?: 1f,
        autoNext = read(KEY_AUTO_NEXT)?.toBooleanStrictOrNull() ?: true,
        autoFullscreen = read(KEY_AUTO_FULLSCREEN)?.toBooleanStrictOrNull() ?: false,
        backgroundPlayback = read(KEY_BACKGROUND)?.toBooleanStrictOrNull() ?: false,
        skipIntroEnabled = read(KEY_SKIP_INTRO)?.toBooleanStrictOrNull() ?: false,
        skipOutroEnabled = read(KEY_SKIP_OUTRO)?.toBooleanStrictOrNull() ?: false,
        introMs = showKey?.let { read("intro:$it")?.toLongOrNull() } ?: 0L,
        outroMs = showKey?.let { read("outro:$it")?.toLongOrNull() } ?: 0L,
        subtitleSizeSp = read(KEY_SUB_SIZE)?.toIntOrNull()?.coerceIn(10, 30) ?: 16,
        subtitleColorArgb = read(KEY_SUB_COLOR)?.toLongOrNull() ?: 0xFFFFFFFFL,
        subtitleBottomDp = read(KEY_SUB_BOTTOM)?.toIntOrNull()?.coerceIn(0, 120) ?: 12,
        sleepMinutes = read(KEY_SLEEP)?.toIntOrNull()?.coerceIn(0, 180) ?: 0,
    )

    fun save(settings: AnimePlayerSettings, showKey: String?) {
        write(KEY_SPEED, settings.speed.toString())
        write(KEY_AUTO_NEXT, settings.autoNext.toString())
        write(KEY_AUTO_FULLSCREEN, settings.autoFullscreen.toString())
        write(KEY_BACKGROUND, settings.backgroundPlayback.toString())
        write(KEY_SKIP_INTRO, settings.skipIntroEnabled.toString())
        write(KEY_SKIP_OUTRO, settings.skipOutroEnabled.toString())
        write(KEY_SUB_SIZE, settings.subtitleSizeSp.toString())
        write(KEY_SUB_COLOR, settings.subtitleColorArgb.toString())
        write(KEY_SUB_BOTTOM, settings.subtitleBottomDp.toString())
        write(KEY_SLEEP, settings.sleepMinutes.toString())
        if (showKey != null) {
            write("intro:$showKey", settings.introMs.toString())
            write("outro:$showKey", settings.outroMs.toString())
        }
    }

    fun clearSleep() = erase(KEY_SLEEP)

    companion object {
        private const val KEY_SPEED = "speed"
        private const val KEY_AUTO_NEXT = "auto_next"
        private const val KEY_AUTO_FULLSCREEN = "auto_fullscreen"
        private const val KEY_BACKGROUND = "background"
        private const val KEY_SKIP_INTRO = "skip_intro"
        private const val KEY_SKIP_OUTRO = "skip_outro"
        private const val KEY_SUB_SIZE = "sub_size"
        private const val KEY_SUB_COLOR = "sub_color"
        private const val KEY_SUB_BOTTOM = "sub_bottom"
        private const val KEY_SLEEP = "sleep"

        /**
         * 310：308 里这个开关默认是开的，老用户本地已经存了 "true"，
         * 只改默认值对老用户无效，所以用一次性迁移把它按新默认关掉。
         * 之后用户在设置里自己打开，不会再被改回去。
         */
        private const val KEY_PIP_MIGRATION = "pip_migrated_310"

        @Volatile
        private var instance: AnimePlayerPrefs? = null

        fun from(context: Context): AnimePlayerPrefs = instance ?: synchronized(this) {
            instance ?: run {
                val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                if (!prefs.getBoolean(KEY_PIP_MIGRATION, false)) {
                    prefs.edit()
                        .putString(KEY_BACKGROUND, "false")
                        .putBoolean(KEY_PIP_MIGRATION, true)
                        .apply()
                }
                AnimePlayerPrefs(
                    read = { key -> prefs.getString(key, null) },
                    write = { key, value -> prefs.edit().putString(key, value).apply() },
                    erase = { key -> prefs.edit().remove(key).apply() },
                ).also { instance = it }
            }
        }

        internal fun resetForTest() {
            instance = null
        }
    }
}
