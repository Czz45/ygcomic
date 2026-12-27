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
import com.yg.comic.music.kugou.KugouConceptClient
import com.yg.comic.music.kugou.KugouException
import com.yg.comic.music.kugou.KugouSong
import com.yg.comic.music.kugou.KugouTrackCodec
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
        /** 非空表示当前队列来自无限电台，值为电台主题检索词；普通歌单为 null。 */
        val radioKeyword: String? = null,
    ) {
        val current: MusicTrackEntity? get() = queue.getOrNull(index)
        /** 当前装载的是听书队列（不是本地音乐歌单）。 */
        val isAudiobook: Boolean
            get() = queue.firstOrNull()?.folderUri?.startsWith("audiobook:") == true
        val isRadio: Boolean get() = radioKeyword != null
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
    /** 在线歌曲播放直链短缓存（hash -> url + 获取时间），避免暂停重进/循环重复解析。 */
    private val onlineUrlCache = HashMap<String, Pair<String, Long>>()
    /** 电台无限流：下一批要拉的酷狗搜索页码、是否已加载失败/没更多、是否正在拉取。 */
    private var radioNextPage = 2
    private var radioExhausted = false
    private var radioLoading = false
    private var radioLoadJob: Job? = null
    private var radioGeneration = 0
    /** 歌曲播完/手动下一首正好到电台队尾时，等下一批加载完再接着播。 */
    private var pendingRadioAdvance = false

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

    private fun isOnlineTrack(track: MusicTrackEntity?): Boolean =
        KugouTrackCodec.isKugouFolder(track?.folderUri) || KugouTrackCodec.isKugouUri(track?.trackUri)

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
            val online = isOnlineTrack(track)
            ActivityWork(
                workKey = "music:${track.trackUri}",
                kind = ActivityKind.MUSIC,
                title = track.title.ifBlank { if (online) "酷狗概念版" else "本地音乐" },
                subtitle = track.artist.ifBlank { if (online) "酷狗概念版" else "本地音乐" },
                cover = track.coverArt?.takeIf { it.isNotBlank() },
                progressText = if (online) "正在播放 · 酷狗概念版" else "正在播放",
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
            // 听书与音乐实际出声时都计入「阅读/观看/收听时长」；暂停/切歌/停止按真实播放区间结算。
            activityWorkFor(_state.value.current)
                ?.takeIf { it.kind == ActivityKind.AUDIOBOOK || it.kind == ActivityKind.MUSIC }
                ?.let { activityStore.addActiveTime(it, delta) }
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
        listenMarkMs = if (work.kind == ActivityKind.AUDIOBOOK || work.kind == ActivityKind.MUSIC) {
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
            activityWorkFor(_state.value.current)
                ?.takeIf { it.kind == ActivityKind.AUDIOBOOK || it.kind == ActivityKind.MUSIC }
                ?.let { activityStore.addActiveTime(it, delta) }
            listenMarkMs = now
        }
    }

    /** 用新队列开始播放第 startIndex 首；startAtMs 用于听书恢复上次进度。 */
    fun playQueue(
        context: Context,
        queue: List<MusicTrackEntity>,
        startIndex: Int,
        startAtMs: Long = 0L,
        radioKeyword: String? = null,
    ) {
        if (queue.isEmpty()) return
        settleListen()
        openedWorkKey = null
        radioLoadJob?.cancel()
        radioLoadJob = null
        radioGeneration++
        radioLoading = false
        radioNextPage = 2
        radioExhausted = false
        pendingRadioAdvance = false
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
            radioKeyword = radioKeyword,
        )
        startCurrent(context)
    }

    /** 从酷狗主题电台开播；播到当前批次末尾会自动拉下一批并追加队列。 */
    fun playRadio(context: Context, keyword: String, queue: List<MusicTrackEntity>, startIndex: Int = 0) {
        if (keyword.isBlank() || queue.isEmpty()) return
        playQueue(context, queue, startIndex, 0L, radioKeyword = keyword)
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
            if (s.radioKeyword != null) {
                beginRadioAdvance(context, s)
                return
            }
            val idx = 0
            pendingStartMs = 0L
            _state.value = s.copy(index = idx, positionMs = 0L, error = null)
            startCurrent(context)
        } else {
            pendingRadioAdvance = false
            pendingStartMs = 0L
            _state.value = s.copy(index = next, positionMs = 0L, error = null)
            startCurrent(context)
        }
    }

    fun prev(context: Context) {
        val s = _state.value
        if (s.queue.isEmpty()) return
        settleListen()
        pendingRadioAdvance = false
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
        pendingRadioAdvance = false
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
        radioLoadJob?.cancel()
        radioLoadJob = null
        radioGeneration++
        radioLoading = false
        radioNextPage = 2
        radioExhausted = false
        pendingRadioAdvance = false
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
        val online = isOnlineTrack(track)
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
            durationMs = if (online) track.durationMs else 0L,
        )
        syncService()
        notifyChanged()
        maybePrefetchRadio()

        prepareJob = scope.launch {
            val uri = try {
                when {
                    audioBook -> withContext(Dispatchers.IO) {
                        AudiobookPlayback.resolve(track.folderUri, track.trackUri)
                    }
                    online -> withContext(Dispatchers.IO) {
                        val ref = KugouTrackCodec.decode(track.trackUri)
                            ?: throw KugouException("在线歌曲信息无效，请重新从酷狗列表点播")
                        val now = System.currentTimeMillis()
                        val cached = synchronized(onlineUrlCache) {
                            onlineUrlCache[ref.hash]?.takeIf { now - it.second < 15 * 60_000L }?.first
                        }
                        cached ?: run {
                            val song = KugouSong(
                                hash = ref.hash,
                                albumAudioId = ref.albumAudioId,
                                mixSongId = ref.mixSongId,
                                title = track.title,
                                artist = track.artist,
                                album = "",
                                durationMs = if (ref.durationMs > 0L) ref.durationMs else track.durationMs,
                                coverUrl = ref.coverUrl,
                            )
                            val url = KugouConceptClient.get(appContext).songUrl(song, "128")
                            synchronized(onlineUrlCache) { onlineUrlCache[ref.hash] = url to System.currentTimeMillis() }
                            url
                        }
                    }
                    else -> track.trackUri
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (gen == generation) failTrack(context, gen, e.message ?: "音频解析失败", audioBook || online)
                return@launch
            }
            if (gen != generation) return@launch
            if (uri.isBlank()) {
                failTrack(context, gen, if (online) "酷狗未返回播放地址" else "音频地址为空", audioBook || online)
                return@launch
            }
            val mp = MediaPlayer()
            player = mp
            try {
                @Suppress("DEPRECATION")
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
                        durationMs = safeDuration(p).takeIf { it > 0L } ?: _state.value.durationMs,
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
                            online && what == MediaPlayer.MEDIA_ERROR_SERVER_DIED -> "播放服务异常，请重试"
                            online && extra == MediaPlayer.MEDIA_ERROR_IO -> "酷狗音频流读取失败，请检查网络或重新登录后重试"
                            what == MediaPlayer.MEDIA_ERROR_SERVER_DIED -> "播放服务异常"
                            extra == MediaPlayer.MEDIA_ERROR_IO -> "音频文件读取失败"
                            extra == MediaPlayer.MEDIA_ERROR_MALFORMED -> "音频格式无法播放"
                            extra == MediaPlayer.MEDIA_ERROR_UNSUPPORTED -> "音频格式不支持"
                            else -> "播放失败（$what/$extra）"
                        }
                        if (online) {
                            val curHash = KugouTrackCodec.decode(track.trackUri)?.hash
                            if (curHash != null) synchronized(onlineUrlCache) { onlineUrlCache.remove(curHash) }
                        }
                        failTrack(context, gen, msg, audioBook || online)
                    }
                    true
                }
                mp.prepareAsync()
            } catch (e: Exception) {
                if (gen == generation) failTrack(context, gen, e.message ?: "播放器初始化失败", audioBook || online)
            }
        }
    }

    private fun failTrack(context: Context, gen: Int, message: String, noAutoAdvance: Boolean) {
        if (gen != generation) return
        settleListen()
        releasePlayer()
        errorStreak++
        if (noAutoAdvance) {
            // 听书与在线音源不做自动跳歌：可能是网络/签名/验证临时失败，停在当前曲目给用户重试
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
        if (s.radioKeyword != null && next > s.queue.lastIndex) {
            beginRadioAdvance(context, s)
            return
        }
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

    /**
     * 电台播到当前批次末尾：还有下一页就拉下一批后接着播；没有更多/加载失败则回到第一首。
     * 拉取中把 loading 置为 true，避免停在队尾不动。
     */
    private fun beginRadioAdvance(context: Context, s: PlaybackState) {
        val keyword = s.radioKeyword ?: return
        if (radioExhausted) {
            _state.value = s.copy(index = 0, positionMs = 0L, error = null)
            startCurrent(context)
            return
        }
        pendingRadioAdvance = true
        runCatching { player?.pause() }
        _state.value = s.copy(playing = false, loading = true, positionMs = 0L, error = null)
        stopTicker()
        syncService()
        notifyChanged()
        requestRadioBatch(context, keyword)
    }

    /** 离队尾只剩两首时提前预取下一批，让切歌尽量无缝。 */
    private fun maybePrefetchRadio() {
        val s = _state.value
        val keyword = s.radioKeyword ?: return
        if (radioLoading || radioExhausted || s.queue.isEmpty() || pendingRadioAdvance) return
        if (s.index < s.queue.lastIndex - 1) return
        requestRadioBatch(appContext, keyword)
    }

    /** 用当前电台关键词拉下一页搜索结果的 30 首，去重后追加到播放队列。 */
    private fun requestRadioBatch(context: Context, keyword: String) {
        if (radioLoading) return
        val cur = _state.value
        if (cur.radioKeyword != keyword) return
        radioLoading = true
        val page = radioNextPage
        val gen = radioGeneration
        radioLoadJob = scope.launch {
            val search = try {
                withContext(Dispatchers.IO) { KugouConceptClient.get(appContext).search(keyword, page, 30) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (gen != radioGeneration) return@launch
            radioLoading = false
            val latest = _state.value
            if (latest.radioKeyword != keyword) return@launch
            if (search == null) {
                finishRadioBatch(context, keyword, added = false)
                return@launch
            }
            if (search.songs.isEmpty()) {
                radioExhausted = true
                finishRadioBatch(context, keyword, added = false)
                return@launch
            }
            val existing = latest.queue.mapNotNull { KugouTrackCodec.decode(it.trackUri)?.hash }.toSet()
            val fresh = search.songs.filter { it.hash !in existing }
            if (fresh.isEmpty()) {
                radioExhausted = true
                finishRadioBatch(context, keyword, added = false)
                return@launch
            }
            val base = latest.queue.size
            val added = fresh.mapIndexed { i, song ->
                MusicTrackEntity(
                    id = -(base + i + 1).toLong(),
                    folderUri = KugouTrackCodec.FOLDER,
                    trackUri = KugouTrackCodec.encode(song),
                    title = song.title,
                    artist = song.artist,
                    durationMs = song.durationMs,
                    sortIndex = base + i,
                    coverArt = song.coverUrl.takeIf { it.isNotBlank() },
                )
            }
            radioNextPage = page + 1
            _state.value = latest.copy(queue = latest.queue + added)
            finishRadioBatch(context, keyword, added = true)
        }
    }

    private fun finishRadioBatch(context: Context, keyword: String, added: Boolean) {
        if (!pendingRadioAdvance) {
            if (added) notifyChanged()
            return
        }
        pendingRadioAdvance = false
        val s = _state.value
        if (s.radioKeyword != keyword) return
        val target = if (added) (s.index + 1).coerceAtMost(s.queue.lastIndex) else 0
        _state.value = s.copy(index = target, positionMs = 0L, error = null)
        startCurrent(context)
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

    /** 首次播放前把本地歌单装载进状态（音乐页进入时调用）。
     *
     * 关键：听书与音乐共用同一个 controller，但音乐页重新进入/歌单刷新时
     * 绝不能用本地歌单覆盖正在播放（或暂停）的听书队列——之前这里直接 copy(queue=歌单)，
     * 导致听书播着播着状态变成另一首音乐：圆钮封面变歌、点击进歌词页，播完本章还接着放歌。
     */
    fun setQueueOnly(queue: List<MusicTrackEntity>) {
        val s = _state.value
        if (s.isAudiobook) return
        if (isOnlineTrack(s.current)) return
        if (s.queue == queue) return
        val cur = s.current
        val newIndex = if (cur != null && !cur.folderUri.startsWith("audiobook:")) {
            queue.indexOfFirst { it.id == cur.id }.takeIf { it >= 0 }
                ?: s.index.coerceIn(0, (queue.size - 1).coerceAtLeast(0))
        } else 0
        _state.value = s.copy(
            queue = queue,
            index = if (queue.isEmpty()) 0 else newIndex.coerceIn(0, queue.lastIndex),
        )
        notifyChanged()
    }
}