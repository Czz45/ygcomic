package com.yg.comic.ui.reader

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.yg.comic.R

/** System media controls and foreground priority for the reader's active playback session. */
class AloudPlaybackService : Service() {
    companion object {
        private const val START = "com.yg.comic.aloud.START"
        internal const val PLAY = "com.yg.comic.aloud.PLAY"
        internal const val PAUSE = "com.yg.comic.aloud.PAUSE"
        internal const val STOP = "com.yg.comic.aloud.STOP"
        internal const val OWNER = "aloud_owner"

        // The reader and service run in the same process, on Main. Never restore audio on process restart.
        private var owner: Client? = null
        private var instance: AloudPlaybackService? = null
        private var promotionPending = false
        private var nextId = 0
    }

    internal data class State(
        val id: Int,
        val title: String = "",
        val book: String = "",
        val paused: Boolean = false,
        val problem: String? = null,
    )

    internal class Client(
        private val context: Context,
        val onPlay: () -> Unit,
        val onPause: () -> Unit,
        val onStop: () -> Unit,
        val onUnavailable: (String) -> Unit,
    ) {
        var state = State(++nextId)
            private set

        fun setPlaying() {
            state = state.copy(paused = false, problem = null)
            val previous = owner
            owner = this
            if (previous !== this) previous?.onStop?.invoke()
            if (instance?.foreground == true) {
                instance?.refresh()
            } else if (!promotionPending) {
                promotionPending = true
                try {
                    ContextCompat.startForegroundService(context, Intent(context, AloudPlaybackService::class.java).setAction(START))
                } catch (e: RuntimeException) {
                    promotionPending = false
                    Log.w("YGAloudService", "Could not start playback service: ${e.javaClass.simpleName}")
                    onUnavailable(context.getString(R.string.aloud_background_unavailable))
                }
            }
        }

        fun setPaused(problem: String? = null) {
            state = state.copy(paused = true, problem = problem)
            if (owner === this) instance?.refresh()
        }

        fun setMetadata(chapter: String, book: String) {
            val next = state.copy(title = chapter, book = book)
            if (next == state) return
            state = next
            if (owner === this) instance?.refresh()
        }

        fun setStopped() {
            state = State(++nextId)
            if (owner !== this) return
            owner = null
            instance?.refresh()
        }
    }

    private lateinit var media: PlaybackMediaSession
    private var foreground = false
    private var stopping = false

    override fun onCreate() {
        super.onCreate()
        media = PlaybackMediaSession(this, ::control)
        instance = this
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action == START) {
            promotionPending = false
            val current = owner
            stopping = false
            try {
                // Fulfil startForegroundService even if the user already paused or stopped.
                ServiceCompat.startForeground(
                    this, PlaybackMediaSession.NOTIFICATION_ID, media.render(current?.state),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                )
                foreground = true
                refresh()
            } catch (e: RuntimeException) {
                Log.w("YGAloudService", "Could not promote playback service: ${e.javaClass.simpleName}")
                current?.onUnavailable?.invoke(getString(R.string.aloud_background_unavailable))
                finish()
            }
        } else if (action != null) {
            control(action, intent.getIntExtra(OWNER, -1))
            if (owner == null && !promotionPending) finish()
        } else if (!promotionPending) {
            finish()
        }
        return START_NOT_STICKY
    }

    private fun control(action: String, id: Int) {
        val client = owner?.takeIf { it.state.id == id } ?: return
        when (action) {
            PLAY -> client.onPlay()
            PAUSE -> client.onPause()
            STOP -> client.onStop()
        }
    }

    private fun refresh() {
        if (stopping || promotionPending) return
        val state = owner?.state
        if (state == null) {
            finish()
            return
        }
        if (state.paused && foreground) {
            // Retain a resumable media control, but don't hold foreground priority while silent.
            stopForeground(STOP_FOREGROUND_DETACH)
            foreground = false
        }
        media.publish(state)
    }

    private fun finish() {
        stopping = true
        if (foreground) stopForeground(STOP_FOREGROUND_REMOVE)
        foreground = false
        media.clearNotification()
        stopSelf()
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
            if (!stopping && !promotionPending) {
                val ended = owner
                owner = null
                ended?.onStop?.invoke()
            }
        }
        media.release()
        super.onDestroy()
    }
}
