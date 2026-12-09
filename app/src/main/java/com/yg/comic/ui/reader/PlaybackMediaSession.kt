package com.yg.comic.ui.reader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import com.yg.comic.R
import com.yg.comic.ui.reader.AloudPlaybackService.Companion.OWNER
import com.yg.comic.ui.reader.AloudPlaybackService.Companion.PAUSE
import com.yg.comic.ui.reader.AloudPlaybackService.Companion.PLAY
import com.yg.comic.ui.reader.AloudPlaybackService.Companion.STOP

/** MediaSession plus its foreground notification, owned by AloudPlaybackService. */
internal class PlaybackMediaSession(
    private val context: Context,
    private val control: (String, Int) -> Unit,
) {
    companion object {
        private const val CHANNEL_ID = "yg_comic_aloud"
        const val NOTIFICATION_ID = 1001
    }

    private val manager = context.getSystemService(NotificationManager::class.java)
    private val contentIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
        PendingIntent.getActivity(
            context, 0, it.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
    private var ownerId: Int? = null
    private var lastState: AloudPlaybackService.State? = null
    private val session = MediaSession(context, "YGComicAloud").apply {
        setSessionActivity(contentIntent)
        setCallback(object : MediaSession.Callback() {
            override fun onPlay() { ownerId?.let { control(PLAY, it) } }
            override fun onPause() { ownerId?.let { control(PAUSE, it) } }
            override fun onStop() { ownerId?.let { control(STOP, it) } }
            override fun onCustomAction(action: String, extras: Bundle?) {
                if (action == STOP) onStop()
            }
        })
    }

    init {
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, context.getString(R.string.aloud_channel),
            NotificationManager.IMPORTANCE_LOW).apply {
            description = context.getString(R.string.aloud_channel_description)
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
        })
    }

    fun render(state: AloudPlaybackService.State?): Notification {
        val title = state?.title?.takeIf { it.isNotBlank() } ?: context.getString(R.string.aloud_playing)
        val subtitle = state?.problem ?: state?.book?.takeIf { it.isNotBlank() } ?: context.getString(R.string.app_name)
        val paused = state?.paused == true
        ownerId = state?.id
        lastState = state
        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setContentIntent(contentIntent)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setOngoing(state != null && !paused)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
        if (state != null) {
            val toggle = if (paused) PLAY else PAUSE
            val playLabel = if (state.problem != null) R.string.aloud_retry else R.string.aloud_resume
            val stopIcon = android.R.drawable.ic_menu_close_clear_cancel
            val stopLabel = context.getString(R.string.aloud_stop)
            val actions = PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP or
                (if (paused) PlaybackState.ACTION_PLAY else PlaybackState.ACTION_PAUSE)
            val playback = PlaybackState.Builder()
                .setActions(actions)
                .setState(if (paused) PlaybackState.STATE_PAUSED else PlaybackState.STATE_PLAYING,
                    PlaybackState.PLAYBACK_POSITION_UNKNOWN, if (paused) 0f else 1f)
            // API 33+ draws media controls from PlaybackState instead of Notification actions.
            if (Build.VERSION.SDK_INT >= 33) playback.addCustomAction(STOP, stopLabel, stopIcon)
            session.setPlaybackState(playback.build())
            session.setMetadata(MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, subtitle)
                .build())
            session.isActive = true
            builder.addAction(action(toggle, state.id,
                if (paused) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause,
                context.getString(if (paused) playLabel else R.string.aloud_pause)))
            builder.addAction(action(STOP, state.id, stopIcon, stopLabel))
            builder.setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1))
        }
        return builder.build()
    }

    private fun action(action: String, owner: Int, icon: Int, label: String): Notification.Action {
        val intent = Intent(context, AloudPlaybackService::class.java).setAction(action).putExtra(OWNER, owner)
        return Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(context, icon), label,
            PendingIntent.getService(context, owner, intent, PendingIntent.FLAG_IMMUTABLE)).build()
    }

    fun publish(state: AloudPlaybackService.State) {
        if (state != lastState) runCatching { manager.notify(NOTIFICATION_ID, render(state)) }
    }

    fun clearNotification() {
        ownerId = null
        lastState = null
        session.isActive = false
        manager.cancel(NOTIFICATION_ID)
    }

    fun release() {
        clearNotification()
        session.release()
    }
}
