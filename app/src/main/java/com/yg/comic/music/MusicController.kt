package com.yg.comic.music

import android.content.Context
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.yg.comic.data.MusicTrackEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 本地音乐播放内核（App 级单例）。
 *
 * 只负责 MediaPlayer 与播放状态；前台服务 MusicService 负责保活 + 通知栏/锁屏控制，
 * UI（歌单页、阅读器迷你条）只读这里的 StateFlow 并调这里的方法。
 *
 * 循环模式 f1：队列顺序播放 + 单曲循环，都自动下一首。
 */
class MusicController private constructor(private val appContext: Context) {

    companion object {
        @Volatile
        private var INSTANCE: MusicController? = null

        fun get(context: Context): MusicController =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: MusicController(context.applicationContext).also { INSTANCE = it }
            }
    }

    enum class LoopMode { LIST, ONE }

    data class PlaybackState(
        val queue: List<MusicTrackEntity> = emptyList(),
        val index: Int = -1,
        val playing: Boolean = false,
        val positionMs: Long = 0L,
        val durationMs: Long = 0L,
        val loopMode: LoopMode = LoopMode.LIST,
        /** 是否已装载了一首歌（哪怕暂停）。用于阅读器迷你条"播时现停时藏"的判断。 */
        val hasTrack: Boolean = false,
    ) {
        val current: MusicTrackEntity? get() = queue.getOrNull(index)
    }

    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    /** 播放状态变化时通知服务刷新通知栏。 */
    var onChanged: (() -> Unit)? = null

    private var player: MediaPlayer? = null
    private val main = Handler(Looper.getMainLooper())
    private var tickerRunning = false
    private var errorStreak = 0

    private val ticker = object : Runnable {
        override fun run() {
            val p = player
            if (p != null && _state.value.playing) {
                runCatching {
                    _state.value = _state.value.copy(
                        positionMs = p.currentPosition.toLong(),
                        durationMs = safeDuration(p),
                    )
                }
            }
            if (tickerRunning) main.postDelayed(this, 500)
        }
    }

    private fun safeDuration(p: MediaPlayer): Long =
        runCatching { p.duration.toLong() }.getOrDefault(0L).coerceAtLeast(0L)

    /** 用新队列开始播放第 startIndex 首。 */
    fun playQueue(context: Context, queue: List<MusicTrackEntity>, startIndex: Int) {
        if (queue.isEmpty()) return
        val idx = startIndex.coerceIn(0, queue.lastIndex)
        _state.value = _state.value.copy(queue = queue, index = idx)
        startCurrent(context)
    }

    /** 播放/暂停切换。 */
    fun toggle(context: Context) {
        val p = player
        if (p == null || !_state.value.hasTrack) {
            // 没装载：尝试从队列当前项开始
            val s = _state.value
            if (s.current != null) startCurrent(context)
            return
        }
        if (_state.value.playing) {
            runCatching { p.pause() }
            _state.value = _state.value.copy(playing = false)
            stopTicker()
            syncService()
            notifyChanged()
        } else {
            runCatching { p.start() }
            _state.value = _state.value.copy(playing = true)
            startTicker()
            syncService()
            notifyChanged()
        }
    }

    fun next(context: Context) {
        val s = _state.value
        if (s.queue.isEmpty()) return
        val next = s.index + 1
        if (next > s.queue.lastIndex) {
            // 到底：顺序模式回到 0；单曲模式也回 0（整个列表循环更符合直觉）
            _state.value = s.copy(index = 0)
        } else {
            _state.value = s.copy(index = next)
        }
        startCurrent(context)
    }

    fun prev(context: Context) {
        val s = _state.value
        if (s.queue.isEmpty()) return
        val prev = s.index - 1
        val idx = if (prev < 0) s.queue.lastIndex else prev
        _state.value = s.copy(index = idx)
        startCurrent(context)
    }

    /** 点歌单里某一首。 */
    fun playAt(context: Context, index: Int) {
        val s = _state.value
        if (index !in s.queue.indices) return
        _state.value = s.copy(index = index)
        startCurrent(context)
    }

    fun seekTo(positionMs: Long) {
        runCatching { player?.seekTo(positionMs.toInt()) }
        _state.value = _state.value.copy(positionMs = positionMs)
    }

    fun setLoopMode(mode: LoopMode) {
        _state.value = _state.value.copy(loopMode = mode)
        notifyChanged()
    }

    fun toggleLoopMode() {
        setLoopMode(if (_state.value.loopMode == LoopMode.LIST) LoopMode.ONE else LoopMode.LIST)
    }

    /** 停止并清空（服务停止时调）。 */
    fun stop() {
        stopTicker()
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        _state.value = PlaybackState(loopMode = _state.value.loopMode)
        syncService()
        notifyChanged()
    }

    private fun startCurrent(context: Context) {
        val track = _state.value.current ?: return
        errorStreak = 0
        releasePlayer()
        val mp = MediaPlayer()
        player = mp
        try {
            mp.setDataSource(appContext, Uri.parse(track.trackUri))
            mp.setOnPreparedListener { p ->
                val loop = _state.value.loopMode == LoopMode.ONE
                p.isLooping = loop
                p.start()
                _state.value = _state.value.copy(
                    playing = true,
                    hasTrack = true,
                    positionMs = 0L,
                    durationMs = safeDuration(p),
                )
                startTicker()
                syncService()
                notifyChanged()
            }
            mp.setOnCompletionListener {
                // 单曲循环由 isLooping 处理；列表播完 -> next（自动下一首）
                if (_state.value.loopMode != LoopMode.ONE) {
                    advanceAfterComplete(context)
                }
            }
            mp.setOnErrorListener { _, _, _ ->
                // 坏文件跳过，避免卡死；连续出错太多则停止
                errorStreak++
                if (errorStreak > 5) {
                    stop()
                } else {
                    main.post { advanceAfterComplete(context) }
                }
                true
            }
            mp.prepareAsync()
            _state.value = _state.value.copy(hasTrack = true, playing = false)
            notifyChanged()
        } catch (e: Exception) {
            runCatching { mp.release() }
            player = null
            errorStreak++
            if (errorStreak <= 5) main.post { advanceAfterComplete(context) }
        }
    }

    private fun advanceAfterComplete(context: Context) {
        val s = _state.value
        if (s.queue.isEmpty()) return
        val next = s.index + 1
        if (next > s.queue.lastIndex) {
            // 列表循环：回到第一首
            _state.value = s.copy(index = 0)
        } else {
            _state.value = s.copy(index = next)
        }
        startCurrent(context)
    }

    private fun releasePlayer() {
        stopTicker()
        runCatching { player?.reset() }
        runCatching { player?.release() }
        player = null
    }

    private fun startTicker() {
        if (tickerRunning) return
        tickerRunning = true
        main.post(ticker)
    }

    private fun stopTicker() {
        tickerRunning = false
        main.removeCallbacks(ticker)
    }

    /** 让服务在"有任何歌装载"时保持前台，全停时退出。 */
    private fun syncService() {
        runCatching {
            val s = _state.value
            if (s.hasTrack) MusicService.ensureRunning(appContext)
            else MusicService.stopService(appContext)
        }
    }

    private fun notifyChanged() {
        runCatching { onChanged?.invoke() }
    }

    /** 首次播放前把队列装载进状态（歌单页也可用于"仅装载不播"）。 */
    fun setQueueOnly(queue: List<MusicTrackEntity>) {
        if (_state.value.queue == queue) return
        _state.value = _state.value.copy(queue = queue)
        notifyChanged()
    }
}
