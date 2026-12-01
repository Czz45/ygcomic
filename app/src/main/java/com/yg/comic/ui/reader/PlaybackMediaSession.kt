package com.yg.comic.ui.reader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build

/**
 * 把朗读接到系统媒体控制里：通知栏、锁屏、蓝牙/耳机按键都能看到"正在朗读"并控制播放。
 *
 * 不依赖 Media3、也不要前台服务：朗读本身跑在 ViewModel 里，进程活着就能继续；
 * 这里只维护一个 MediaSession + 一条 MediaStyle 通知，状态由朗读流程主动推过来。
 */
class PlaybackMediaSession(
    private val context: Context,
    private val onPlayCb: () -> Unit,
    private val onPauseCb: () -> Unit,
    private val onStopCb: () -> Unit,
) {
    companion object {
        private const val CHANNEL_ID = "yg_comic_aloud"
        private const val NOTIFICATION_ID = 1001
        private const val ACTION_PLAY = "com.yg.comic.aloud.PLAY"
        private const val ACTION_PAUSE = "com.yg.comic.aloud.PAUSE"
        private const val ACTION_STOP = "com.yg.comic.aloud.STOP"
    }

    private val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private var title: String = "正在朗读"
    private var subtitle: String = ""
    private var playing = false
    private var paused = false
    private var started = false

    private val session: MediaSession = MediaSession(context, "YGComicAloud").apply {
        setCallback(object : MediaSession.Callback() {
            override fun onPlay() { onPlayCb() }
            override fun onPause() { onPauseCb() }
            override fun onStop() { onStopCb() }
        })
        isActive = true
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_PLAY -> onPlayCb()
                ACTION_PAUSE -> onPauseCb()
                ACTION_STOP -> onStopCb()
            }
        }
    }

    init {
        createChannel()
        // Android 13+ 必须显式声明不导出，否则系统会拒绝注册
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, IntentFilter().apply {
                addAction(ACTION_PLAY); addAction(ACTION_PAUSE); addAction(ACTION_STOP)
            }, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(receiver, IntentFilter().apply {
                addAction(ACTION_PLAY); addAction(ACTION_PAUSE); addAction(ACTION_STOP)
            })
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val ch = NotificationChannel(CHANNEL_ID, "朗读播放", NotificationManager.IMPORTANCE_LOW).apply {
            description = "朗读时的播放控制"
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
        }
        manager.createNotificationChannel(ch)
    }

    private fun actionIntent(action: String): PendingIntent = PendingIntent.getBroadcast(
        context,
        action.hashCode(),
        Intent(action).setPackage(context.packageName),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun contentIntent(): PendingIntent? {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return null
        return PendingIntent.getActivity(
            context, 0, launch,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    /** 通知标题（章节名）与副标题（书名）。 */
    fun setMetadata(title: String, subtitle: String) {
        this.title = title.ifBlank { "正在朗读" }
        this.subtitle = subtitle
        if (started) {
            session.setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, this.title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, this.subtitle)
                    .build()
            )
            notifyIfPlaying()
        }
    }

    /** 朗读开始/恢复。 */
    fun setPlaying() {
        playing = true
        paused = false
        started = true
        pushState()
        notifyIfPlaying()
    }

    /** 朗读暂停（保留进度，可继续）。 */
    fun setPaused() {
        playing = false
        paused = true
        pushState()
        notifyIfPlaying()
    }

    /** 朗读结束/停止：撤掉通知与媒体会话状态。 */
    fun setStopped() {
        playing = false
        paused = false
        started = false
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_STOP)
                .setState(PlaybackState.STATE_STOPPED, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                .build()
        )
        session.setMetadata(null)
        runCatching { manager.cancel(NOTIFICATION_ID) }
    }

    private fun pushState() {
        val state = when {
            playing -> PlaybackState.STATE_PLAYING
            paused -> PlaybackState.STATE_PAUSED
            else -> PlaybackState.STATE_STOPPED
        }
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_STOP
                )
                .setState(state, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                .build()
        )
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, subtitle)
                .build()
        )
    }

    private fun notifyIfPlaying() {
        if (!playing && !paused) return
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(context, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }
        // 用系统图标表示播放/暂停动作
        val iconPause = android.R.drawable.ic_media_pause
        val iconPlay = android.R.drawable.ic_media_play
        val iconStop = android.R.drawable.ic_media_pause
        builder
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText(subtitle.ifBlank { "YGComic" })
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(
                if (playing) iconPause else iconPlay,
                if (playing) "暂停" else "继续",
                actionIntent(if (playing) ACTION_PAUSE else ACTION_PLAY),
            )
            .addAction(iconStop, "停止", actionIntent(ACTION_STOP))
        contentIntent()?.let { builder.setContentIntent(it) }
        if (Build.VERSION.SDK_INT >= 21) {
            builder.setStyle(
                Notification.MediaStyle()
                    .setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(0, 1)
            )
        }
        runCatching { manager.notify(NOTIFICATION_ID, builder.build()) }
    }

    fun release() {
        runCatching { context.unregisterReceiver(receiver) }
        runCatching { manager.cancel(NOTIFICATION_ID) }
        runCatching { session.isActive = false }
        runCatching { session.release() }
    }
}
