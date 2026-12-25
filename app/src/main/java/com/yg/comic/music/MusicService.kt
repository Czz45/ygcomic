package com.yg.comic.music

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadata
import android.media.MediaMetadataRetriever
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import coil3.BitmapImage
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import kotlinx.coroutines.runBlocking
import java.util.concurrent.Executors
import kotlin.math.max

/**
 * 音乐后台前台服务 + MediaSession。
 *
 * e2：退出阅读器/切走 App 后音乐继续播放。只在"有歌装载"期间常驻前台通知。
 * 通知栏/锁屏/耳机按键通过 MediaSession 与广播控制 MusicController。
 */
class MusicService : Service() {

    companion object {
        private const val CHANNEL_ID = "yg_music"
        private const val NOTIF_ID = 20260101
        private const val ACTION_TOGGLE = "com.yg.comic.music.TOGGLE"
        private const val ACTION_NEXT = "com.yg.comic.music.NEXT"
        private const val ACTION_PREV = "com.yg.comic.music.PREV"
        private const val ACTION_STOP = "com.yg.comic.music.STOP"

        fun ensureRunning(context: Context) {
            val i = Intent(context, MusicService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(i)
            else context.startService(i)
        }

        fun stopService(context: Context) {
            runCatching { context.stopService(Intent(context, MusicService::class.java)) }
        }
    }

    private lateinit var controller: MusicController
    private var session: MediaSession? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val artExecutor = Executors.newSingleThreadExecutor()
    private val artCache = HashMap<String, Bitmap?>()
    private val artLoading = HashSet<String>()
    private var currentArtKey: String? = null
    private var currentArt: Bitmap? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_TOGGLE -> controller.toggle(this@MusicService)
                ACTION_NEXT -> controller.next(this@MusicService)
                ACTION_PREV -> controller.prev(this@MusicService)
                ACTION_STOP -> controller.stop()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        controller = MusicController.get(this)
        controller.onChanged = { pushNotification() }
        createChannel()
        setupSession()
        registerReceiverCompat()
        // 服务一创建就给出一条通知，避免 startForegroundService 5 秒内没 startForeground 被 ANR/崩溃。
        startForegroundSafe(buildNotification())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        pushNotification()
        return START_STICKY
    }

    private fun setupSession() {
        val svc = this
        val s = MediaSession(this, "YGComicMusic").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() { if (!svc.controller.state.value.playing) svc.controller.toggle(svc) }
                override fun onPause() { if (svc.controller.state.value.playing) svc.controller.toggle(svc) }
                override fun onSkipToNext() { svc.controller.next(svc) }
                override fun onSkipToPrevious() { svc.controller.prev(svc) }
                override fun onStop() { svc.controller.stop() }
                override fun onSeekTo(pos: Long) { svc.controller.seekTo(pos) }
            })
            isActive = true
        }
        session = s
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val ch = NotificationChannel(CHANNEL_ID, "音乐播放", NotificationManager.IMPORTANCE_LOW).apply {
                description = "本地音乐播放控制"
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun actionIntent(action: String): PendingIntent = PendingIntent.getBroadcast(
        this, action.hashCode(),
        Intent(action).setPackage(packageName),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun contentIntent(): PendingIntent? {
        val launch = packageManager.getLaunchIntentForPackage(packageName) ?: return null
        return PendingIntent.getActivity(this, 0, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun artKeyOf(st: MusicController.PlaybackState): String? {
        val track = st.current ?: return null
        return "${track.coverArt.orEmpty()}|${track.trackUri}"
    }

    /** 当前曲目封面已命中缓存时直接返回；否则后台加载完成后刷新通知与锁屏封面。 */
    private fun requestArtIfNeeded(st: MusicController.PlaybackState) {
        val key = artKeyOf(st)
        if (key == null) {
            currentArtKey = null
            currentArt = null
            return
        }
        if (currentArtKey == key) return
        currentArtKey = key
        if (artCache.containsKey(key)) {
            currentArt = artCache[key]
            return
        }
        currentArt = null
        if (!artLoading.add(key)) return
        val cover = st.current?.coverArt?.takeIf { it.isNotBlank() }
        val uri = st.current?.trackUri
        val audiobook = st.current?.folderUri?.startsWith("audiobook:") == true
        artExecutor.execute {
            val bmp = runCatching {
                if (cover != null) loadCoverWithCoil(cover)
                else if (!audiobook && !uri.isNullOrBlank()) loadEmbeddedArt(uri)
                else null
            }.getOrNull()
            mainHandler.post {
                if (artCache.size > 8) artCache.clear()
                artCache[key] = bmp
                artLoading.remove(key)
                if (artKeyOf(controller.state.value) == key) {
                    currentArt = bmp
                    pushNotification()
                }
            }
        }
    }

    private fun loadCoverWithCoil(cover: String): Bitmap? = runBlocking {
        val request = ImageRequest.Builder(this@MusicService)
            .data(cover)
            .allowHardware(false)
            .build()
        (imageLoader.execute(request).image as? BitmapImage)?.bitmap
    }

    private fun loadEmbeddedArt(trackUri: String): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(this, Uri.parse(trackUri))
            val bytes = retriever.embeddedPicture ?: return null
            val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
            val side = max(raw.width, raw.height)
            if (side <= 512) raw
            else {
                val scale = 512f / side
                Bitmap.createScaledBitmap(
                    raw,
                    (raw.width * scale).toInt().coerceAtLeast(1),
                    (raw.height * scale).toInt().coerceAtLeast(1),
                    true,
                )
            }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun buildNotification(): Notification {
        val st = controller.state.value
        val title = st.current?.title ?: "音乐"
        val artist = st.current?.artist?.ifBlank { "YGComic" } ?: "YGComic"
        val playing = st.playing
        val art = currentArt
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL_ID)
        else @Suppress("DEPRECATION") Notification.Builder(this)
        builder
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText(artist)
            .setOngoing(playing)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(android.R.drawable.ic_media_previous, "上一首", actionIntent(ACTION_PREV))
            .addAction(
                if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (playing) "暂停" else "播放",
                actionIntent(ACTION_TOGGLE),
            )
            .addAction(android.R.drawable.ic_media_next, "下一首", actionIntent(ACTION_NEXT))
        if (art != null) builder.setLargeIcon(art)
        contentIntent()?.let { builder.setContentIntent(it) }
        session?.let { sess ->
            if (Build.VERSION.SDK_INT >= 21) {
                builder.setStyle(Notification.MediaStyle().setMediaSession(sess.sessionToken).setShowActionsInCompactView(0, 1, 2))
            }
        }
        return builder.build()
    }

    private fun pushNotification() {
        val st = controller.state.value
        requestArtIfNeeded(st)
        val art = currentArt
        // 更新媒体会话状态
        session?.let { sess ->
            val stateInt = when {
                st.playing -> PlaybackState.STATE_PLAYING
                st.hasTrack -> PlaybackState.STATE_PAUSED
                else -> PlaybackState.STATE_STOPPED
            }
            runCatching {
                val metadata = MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, st.current?.title ?: "音乐")
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, st.current?.artist ?: "YGComic")
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, st.durationMs)
                if (art != null) {
                    metadata.putBitmap(MediaMetadata.METADATA_KEY_ART, art)
                    metadata.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art)
                }
                sess.setMetadata(metadata.build())
                sess.setPlaybackState(
                    PlaybackState.Builder()
                        .setActions(
                            PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                                PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP or
                                PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                                PlaybackState.ACTION_SEEK_TO,
                        )
                        .setState(stateInt, st.positionMs.coerceAtLeast(0L), st.playbackSpeed.coerceIn(0.5f, 2f))
                        .build()
                )
            }
        }
        if (!st.hasTrack) {
            // 没有歌装载了：撤掉通知并停服务
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            runCatching { (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIF_ID) }
            stopSelf()
            return
        }
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        runCatching { nm.notify(NOTIF_ID, buildNotification()) }
        // 保证服务处于前台态
        startForegroundSafe(buildNotification())
    }

    private fun startForegroundSafe(notif: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun registerReceiverCompat() {
        val f = IntentFilter().apply {
            addAction(ACTION_TOGGLE); addAction(ACTION_NEXT); addAction(ACTION_PREV); addAction(ACTION_STOP)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, f, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(receiver, f)
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(receiver) }
        controller.onChanged = null
        runCatching { mainHandler.removeCallbacksAndMessages(null) }
        runCatching { artExecutor.shutdownNow() }
        runCatching { session?.isActive = false; session?.release() }
        session = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
