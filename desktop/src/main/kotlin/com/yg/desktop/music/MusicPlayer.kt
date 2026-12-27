package com.yg.desktop.music

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.yg.desktop.model.LocalTrack
import javafx.application.Platform
import javafx.scene.media.Media
import javafx.scene.media.MediaPlayer
import javafx.util.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.SwingUtilities

/**
 * 桌面端最小播放器：JavaFX Media（Windows 自带 mp3/aac/wav/flac 解码）。
 * JavaFX 线程与 Compose(AWT/EDT) 线程分离，状态回写统一切回 EDT。
 */
class MusicPlayer(private val scope: CoroutineScope) {
    var currentTrack by mutableStateOf<LocalTrack?>(null)
        private set
    var playing by mutableStateOf(false)
        private set
    var preparing by mutableStateOf(false)
        private set
    var positionMs by mutableStateOf(0L)
        private set
    var durationMs by mutableStateOf(0L)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    var onTrackEnded: (() -> Unit)? = null

    private var mediaPlayer: MediaPlayer? = null
    private var tickerJob: Job? = null
    private val fxStarted = AtomicBoolean(false)

    fun play(track: LocalTrack) {
        val file = File(track.path)
        if (!file.isFile) {
            error = "文件不存在：${track.path}"
            currentTrack = track
            playing = false
            return
        }
        currentTrack = track
        preparing = true
        playing = false
        positionMs = 0L
        durationMs = 0L
        error = null

        if (!ensureFxStarted()) return
        Platform.runLater {
            runCatching {
                tickerJob?.cancel()
                mediaPlayer?.stop()
                mediaPlayer?.dispose()
                val media = Media(file.toURI().toString())
                val mp = MediaPlayer(media)
                mp.setOnReady {
                    runOnEdt {
                        preparing = false
                        durationMs = (media.duration?.toMillis() ?: 0.0).toLong().coerceAtLeast(0L)
                    }
                    mp.play()
                }
                mp.setOnPlaying { runOnEdt { playing = true; preparing = false; error = null } }
                mp.setOnPaused { runOnEdt { playing = false } }
                mp.setOnStopped { runOnEdt { playing = false } }
                mp.setOnEndOfMedia {
                    runOnEdt { playing = false; positionMs = durationMs }
                    onTrackEnded?.invoke()
                }
                mp.setOnError {
                    runOnEdt {
                        playing = false
                        preparing = false
                        error = mp.error?.message ?: "播放失败（格式不支持或文件损坏）"
                    }
                }
                mediaPlayer = mp
                startTicker()
            }.onFailure { t ->
                runOnEdt {
                    preparing = false
                    playing = false
                    error = t.message ?: "无法启动播放器"
                }
            }
        }
    }

    fun togglePlay() {
        val track = currentTrack ?: return
        if (error != null) {
            play(track)
            return
        }
        if (!ensureFxStarted()) return
        Platform.runLater {
            val mp = mediaPlayer ?: return@runLater
            runCatching {
                if (mp.status == MediaPlayer.Status.PLAYING) {
                    mp.pause()
                } else {
                    if (mp.status == MediaPlayer.Status.STOPPED && durationMs > 0) mp.seek(Duration.ZERO)
                    mp.play()
                }
            }.onFailure { t -> runOnEdt { error = t.message ?: "播放控制失败" } }
        }
    }

    fun seekTo(ms: Long) {
        val clamped = ms.coerceIn(0L, if (durationMs > 0) durationMs else Long.MAX_VALUE)
        positionMs = clamped
        Platform.runLater {
            runCatching { mediaPlayer?.seek(Duration.millis(clamped.toDouble())) }
        }
    }

    fun stop() {
        tickerJob?.cancel()
        Platform.runLater {
            runCatching {
                mediaPlayer?.stop()
                mediaPlayer?.dispose()
            }
            mediaPlayer = null
        }
        playing = false
        preparing = false
        currentTrack = null
        positionMs = 0L
        durationMs = 0L
        error = null
    }

    private fun ensureFxStarted(): Boolean {
        if (!fxStarted.compareAndSet(false, true)) return true
        return try {
            Platform.startup { Platform.setImplicitExit(false) }
            true
        } catch (_: IllegalStateException) {
            true
        } catch (t: Throwable) {
            fxStarted.set(false)
            error = "无法初始化音频引擎：${t.message ?: t.javaClass.simpleName}"
            preparing = false
            false
        }
    }

    private fun startTicker() {
        tickerJob?.cancel()
        tickerJob = scope.launch {
            while (isActive) {
                val mp = mediaPlayer
                if (mp != null) {
                    Platform.runLater {
                        runCatching {
                            val cur = (mp.currentTime?.toMillis() ?: 0.0).toLong().coerceAtLeast(0L)
                            val total = (mp.totalDuration?.toMillis() ?: 0.0).toLong()
                            runOnEdt {
                                positionMs = cur
                                if (total > 0) durationMs = total
                            }
                        }
                    }
                }
                delay(350)
            }
        }
    }

    private fun runOnEdt(block: () -> Unit) {
        if (SwingUtilities.isEventDispatchThread()) block() else SwingUtilities.invokeLater(block)
    }
}