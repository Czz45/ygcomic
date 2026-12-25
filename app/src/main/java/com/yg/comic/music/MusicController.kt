package com.yg.comic.music

import android.content.Context
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.yg.comic.data.ActivityKind
import com.yg.comic.data.ActivityWork
import com.yg.comic.data.MusicTrackEntity
import com.yg.comic.data.ReadingActivityStore
import com.yg.comic.ui.reader.AudiobookPlayback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 本地音乐 / 听书共用的播放内核（App 级单例）。
 *
 * 只负责 MediaPlayer 与播放状态；前台服务 MusicService 负责保活 + 通知栏/锁屏控制。
 * 听书队列的 trackUri 是章节地址（fya:c:...），prepare 前先通过 AudiobookPlayback
 * 解析成真实本地音频文件；解析/加载期间状态为 loading=true，失败则 error!=null
 * 且不会像本地音乐那样无限跳下一章。
 *
 * 循环模式 f1：队列顺序播放 + 单曲循环，都自动下一首（仅本地音乐；听书播完最后一章停下）。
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
        /** 正在解析音频地址 / prepare（听书切章时网络+解密需要时间）。 */
        val loading: Boolean = false,
        /** 最近一次加载/播放失败原因；换章或重试时清空。 */
        val error: String? = null,
        /** 当前播放倍速（听书页面控制；新队列开始时回到 1.0）。 */
        val playbackSpeed: Float = 1f,
    ) {
        val current: MusicTrackEntity? get() = queue.getOrNull(index)
    }

    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    /** 播放状态变化时通知服务刷新通知栏。 */
    var onChanged: (() -> Unit)? = null

    private var player: MediaPlayer? = null
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var prepareJob: Job? = null
    private var generation = 0
    private var tickerRunning = false
    private var errorStreak = 0
    private var pendingStartMs: Long = 0L
    private val activityStore by lazy { ReadingActivityStore.get(appContext) }
    private var openedWorkKey: String? = null
    private var listenMarkMs: Long = 0L

    private val ticker = object : Runnable {
        override fun run() {
            val p = player
            if (p != null && _state.value.playing) {
                tickListen()
                runCatching {
                    _state.value = _state.value.copy(
                        positionMs = p.currentPosition.toLong().coerceAtLeast(0L),
                        durationMs = safeDuration(p),
                    )
                }
            }
            if (tickerRunning) main.postDelayed(this, 500)
        }
    }

    private fun safeDuration(p: MediaPlayer): Long =
        runCatching { p.duration.toLong() }.getOrDefault(0L).coerceAtLeast(0L)

    private fun isAudiobookTrack(track: MusicTrackEntity?): Boolean =
        track?.folderUri?.startsWith("audiobook:") == true

    private fun isAudiobookState(s: PlaybackState): Boolean = isAudiobookTrack(s.current)

    /** 当前播放项映射成统一历史 / 时长条目。听书按整本书聚合，音乐按单曲记录。 */
    private fun activityWorkFor(track: MusicTrackEntity?): ActivityWork? {
        if (track == null) return null
        return if (isAudiobookTrack(track)) {
            val queueId = track.folderUri.removePrefix("audiobook:")
            val bookId = queueId.toLongOrNull()
            ActivityWork(
                workKey = "audiobook:$queueId",
                kind = ActivityKind.AUDIOBOOK,
                title = track.artist.ifBlank { "听书" },
                subtitle = "听书",
                cover = track.coverArt?.takeIf { it.isNotBlank() },
                progressText = track.title,
                route = when {
                    bookId != null && bookId > 0L -> "reader:$bookId"
                    queueId.startsWith("temp:") -> "reader:-1"
                    else -> "music"
                },
            )
        } else {
            ActivityWork(
                workKey = "music:${track.trackUri}",
                kind = ActivityKind.MUSIC,
                title = track.title.ifBlank { "本地音乐" },
                subtitle = track.artist.ifBlank { "本地音乐" },
                cover = track.coverArt?.takeIf { it.isNotBlank() },
                progressText = "正在播放",
                route = "music",
            )
        }
    }

    /** 结算从上次落库到现在的真实播放时长（暂停 / 切歌 / 停止 / 进后台前调用）。 */
    private fun settleListen() {
        val mark = listenMarkMs
        if (mark <= 0L) return
        listenMarkMs = 0L
        val now = SystemClock.elapsedRealtime()
        val delta = (now - mark).coerceAtLeast(0L)
        if (delta >= 1_000L) {
            // 只有听书计入「阅读/收听时长」；本地音乐只记播放历史，不污染阅读统计。
            activityWorkFor(_state.value.current)?.takeIf { it.kind == ActivityKind.AUDIOBOOK }?.let {
                activityStore.addActiveTime(it, delta)
            }
        }
    }

    /** 真正开始出声时调用：记历史；听书额外开始计时。 */
    private fun beginListen() {
        val work = activityWorkFor(_state.value.current) ?: return
        activityStore.touch(work)
        if (openedWorkKey != work.workKey) {
            openedWorkKey = work.workKey
            activityStore.recordOpen(work)
        }
        listenMarkMs = if (work.kind == ActivityKind.AUDIOBOOK) {
            if (listenMarkMs == 0L) SystemClock.elapsedRealtime() else listenMarkMs
        } else 0L
    }

    /** 播放中每 500ms 检查一次；满 10 秒落库一次，避免每帧写库。 */
    private fun tickListen() {
        val mark = listenMarkMs
        if (mark <= 0L) return
        val now = SystemClock.elapsedRealtime()
        val delta = now - mark
        if (delta >= 10_000L) {
            activityWorkFor(_state.value.current)?.takeIf { it.kind == ActivityKind.AUDIOBOOK }?.let {
                activityStore.addActiveTime(it, delta)
            }
            listenMarkMs = now
        }
    }

    /** 用新队列开始播放第 startIndex 首；startAtMs 用于听书恢复上次进度。 */
    fun playQueue(context: Context, queue: List<MusicTrackEntity>, startIndex: Int, startAtMs: Long = 0L) {
        if (queue.isEmpty()) return
        settleListen()
        openedWorkKey = null
        val idx = startIndex.coerceIn(0, queue.lastIndex)
        pendingStartMs = startAtMs.coerceAtLeast(0L)
        errorStreak = 0
        _state.value = _state.value.copy(
            queue = queue,
            index = idx,
            playing = false,
            positionMs = startAtMs.coerceAtLeast(0L),
            durationMs = 0L,
            loading = true,
            error = null,
            playbackSpeed = 1f,
        )
        startCurrent(context)
    }

    /** 播放/暂停切换；失败状态下点击会重试当前章。 */
    fun toggle(context: Context) {
        val s = _state.value
        if (s.loading) return
        if (s.error != null && !s.playing) {
            errorStreak = 0
            startCurrent(context)
            return
        }
        val p = player
        if (p == null || !s.hasTrack) {
            if (s.current != null) startCurrent(context)
            return
        }
        if (s.playing) {
            settleListen()
            runCatching { p.pause() }
            _state.value = s.copy(playing = false)
            stopTicker()
            syncService()
            notifyChanged()
        } else {
            runCatching { p.start() }
            applySpeed(p, s.playbackSpeed)
            _state.value = s.copy(playing = true)
            beginListen()
            startTicker()
            syncService()
            notifyChanged()
        }
    }

    fun next(context: Context) {
        val s = _state.value
        if (s.queue.isEmpty()) return
        settleListen()
        val audio = isAudiobookState(s)
        val next = s.index + 1
        if (next > s.queue.lastIndex) {
            if (audio) return   // 听书播到最后一章不回到第一章
            val idx = 0
            pendingStartMs = 0L
            _state.value = s.copy(index = idx, positionMs = 0L, error = null)
            startCurrent(context)
        } else {
            pendingStartMs = 0L
            _state.value = s.copy(index = next, positionMs = 0L, error = null)
            startCurrent(context)
        }
    }

    fun prev(context: Context) {
        val s = _state.value
        if (s.queue.isEmpty()) return
        settleListen()
        val audio = isAudiobookState(s)
        val prev = s.index - 1
        if (prev < 0) {
            if (audio) return
            val idx = s.queue.lastIndex
            pendingStartMs = 0L
            _state.value = s.copy(index = idx, positionMs = 0L, error = null)
            startCurrent(context)
        } else {
            pendingStartMs = 0L
            _state.value = s.copy(index = prev, positionMs = 0L, error = null)
            startCurrent(context)
        }
    }

    /** 点歌单里某一首 / 点目录某一章。 */
    fun playAt(context: Context, index: Int) {
        val s = _state.value
        if (index !in s.queue.indices) return
        settleListen()
        pendingStartMs = 0L
        errorStreak = 0
        _state.value = s.copy(index = index, positionMs = 0L, error = null)
        startCurrent(context)
    }

    fun seekTo(positionMs: Long) {
        val s = _state.value
        if (s.loading) {
            pendingStartMs = positionMs.coerceAtLeast(0L)
            _state.value = s.copy(positionMs = positionMs.coerceAtLeast(0L))
            return
        }
        runCatching { player?.seekTo(positionMs.toInt()) }
        _state.value = s.copy(positionMs = positionMs)
    }

    /** 修改倍速；听书页使用，范围限制在 0.5x~2.0x。 */
    fun setPlaybackSpeed(speed: Float) {
        val v = speed.coerceIn(0.5f, 2.0f)
        val s = _state.value
        if (s.playbackSpeed == v) return
        _state.value = s.copy(playbackSpeed = v)
        val p = player
        if (p != null && s.playing && !s.loading) applySpeed(p, v)
        // 通知栏/MediaSession 的倍速也同步刷新
        notifyChanged()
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
        settleListen()
        openedWorkKey = null
        generation++
        prepareJob?.cancel()
        prepareJob = null
        pendingStartMs = 0L
        errorStreak = 0
        stopTicker()
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        _state.value = PlaybackState(loopMode = _state.value.loopMode)
        syncService()
        notifyChanged()
    }

    private fun startCurrent(context: Context) {
        settleListen()
        val track = _state.value.current ?: return
        val gen = ++generation
        val audioBook = isAudiobookTrack(track)
        prepareJob?.cancel()
        stopTicker()
        releasePlayer()
        val s0 = _state.value
        _state.value = s0.copy(
            playing = false,
            hasTrack = true,
            loading = true,
            error = null,
            positionMs = 0L,
            durationMs = 0L,
        )
        syncService()
        notifyChanged()

        prepareJob = scope.launch {
            val uri = try {
                if (audioBook) {
                    withContext(Dispatchers.IO) {
                        AudiobookPlayback.resolve(track.folderUri, track.trackUri)
                    }
                } else {
                    track.trackUri
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen == generation) failTrack(context, gen, e.message ?: "音频解析失败", audioBook)
                return@launch
            }
            if (gen != generation) return@launch
            if (uri.isBlank()) {
                failTrack(context, gen, "音频地址为空", audioBook)
                return@launch
            }
            val mp = MediaPlayer()
            player = mp
            try {
                mp.setDataSource(appContext, Uri.parse(uri))
                mp.setOnPreparedListener { p ->
                    if (gen != generation) return@setOnPreparedListener
                    val loopOne = _state.value.loopMode == LoopMode.ONE && !audioBook
                    p.isLooping = loopOne
                    val startAt = pendingStartMs.coerceAtLeast(0L)
                    pendingStartMs = 0L
                    if (startAt > 0L) runCatching { p.seekTo(startAt.toInt()) }
                    p.start()
                    applySpeed(p, _state.value.playbackSpeed)
                    _state.value = _state.value.copy(
                        playing = true,
                        hasTrack = true,
                        loading = false,
                        error = null,
                        positionMs = startAt,
                        durationMs = safeDuration(p),
                    )
                    beginListen()
                    errorStreak = 0
                    startTicker()
                    syncService()
                    notifyChanged()
                }
                mp.setOnCompletionListener {
                    if (gen != generation) return@setOnCompletionListener
                    val st = _state.value
                    if (audioBook) {
                        if (st.index < st.queue.lastIndex) {
                            advanceAfterComplete(context)
                        } else {
                            settleListen()
                            stopTicker()
                            _state.value = st.copy(playing = false, positionMs = st.durationMs)
                            syncService()
                            notifyChanged()
                        }
                    } else if (st.loopMode != LoopMode.ONE) {
                        advanceAfterComplete(context)
                    }
                }
                mp.setOnErrorListener { _, what, extra ->
                    if (gen == generation) {
                        val msg = when {
                            what == MediaPlayer.MEDIA_ERROR_SERVER_DIED -> "播放服务异常"
                            extra == MediaPlayer.MEDIA_ERROR_IO -> "音频文件读取失败"
                            extra == MediaPlayer.MEDIA_ERROR_MALFORMED -> "音频格式无法播放"
                            extra == MediaPlayer.MEDIA_ERROR_UNSUPPORTED -> "音频格式不支持"
                            else -> "播放失败（$what/$extra）"
                        }
                        failTrack(context, gen, msg, audioBook)
                    }
                    true
                }
                mp.prepareAsync()
            } catch (e: Exception) {
                if (gen == generation) failTrack(context, gen, e.message ?: "播放器初始化失败", audioBook)
            }
        }
    }

    private fun failTrack(context: Context, gen: Int, message: String, audioBook: Boolean) {
        if (gen != generation) return
        settleListen()
        releasePlayer()
        errorStreak++
        if (audioBook) {
            // 听书不做自动跳章：可能是网络/签名临时失败，停在当前章给用户重试
            _state.value = _state.value.copy(
                playing = false,
                loading = false,
                hasTrack = true,
                error = message,
            )
            syncService()
            notifyChanged()
            return
        }
        if (errorStreak > 5) {
            stop()
        } else {
            main.post { advanceAfterComplete(context) }
        }
    }

    private fun advanceAfterComplete(context: Context) {
        settleListen()
        val s = _state.value
        if (s.queue.isEmpty()) return
        val audio = isAudiobookState(s)
        val next = s.index + 1
        if (next > s.queue.lastIndex) {
            if (audio) {
                stopTicker()
                _state.value = s.copy(playing = false, positionMs = s.durationMs)
                syncService()
                notifyChanged()
                return
            }
            val idx = 0
            _state.value = s.copy(index = idx, positionMs = 0L, error = null)
            startCurrent(context)
        } else {
            _state.value = s.copy(index = next, positionMs = 0L, error = null)
            startCurrent(context)
        }
    }

    private fun applySpeed(p: MediaPlayer, speed: Float) {
        runCatching {
            val params = p.playbackParams
            params.speed = speed
            params.pitch = 1f
            p.playbackParams = params
        }
    }

    private fun releasePlayer() {
        val p = player
        player = null
        runCatching { p?.setOnPreparedListener(null) }
        runCatching { p?.setOnCompletionListener(null) }
        runCatching { p?.setOnErrorListener(null) }
        runCatching { p?.reset() }
        runCatching { p?.release() }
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