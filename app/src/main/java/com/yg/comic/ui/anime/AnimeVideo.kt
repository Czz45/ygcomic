@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.yg.comic.ui.anime

import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.yg.comic.R
import com.yg.comic.anime.AnimeAttempt
import com.yg.comic.anime.AnimeViewModel
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.Text

private class AnimeVideoClient(val player: ExoPlayer) {
    var rendered = false
    var ratio by mutableStateOf(16f / 9f)
    var position by mutableStateOf(0L)
    var duration by mutableStateOf(0L)
    var playing by mutableStateOf(false)
    var seekable by mutableStateOf(false)

    fun update() {
        position = player.currentPosition.coerceAtLeast(0L)
        duration = player.duration.coerceAtLeast(0L)
        playing = player.playWhenReady && player.playbackState != Player.STATE_ENDED
        seekable = player.isCurrentMediaItemSeekable
    }
}

@Composable
internal fun AnimeVideo(attempt: AnimeAttempt, vm: AnimeViewModel) = key(attempt.token) {
    val ctx = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var client by remember { mutableStateOf<AnimeVideoClient?>(null) }
    DisposableEffect(lifecycle, attempt) {
        val player = ExoPlayer.Builder(ctx).build()
        val active = AnimeVideoClient(player)
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                if (active.rendered) return
                val position = player.currentPosition
                if (attempt.target.positionMs > position + 1_000) {
                    vm.fail(attempt.token, position)
                    return
                }
                active.rendered = true
                vm.firstFrame(attempt.token, position)
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    val ratio = videoSize.width.toFloat() * videoSize.pixelWidthHeightRatio / videoSize.height
                    if (ratio.isFinite() && ratio > 0f) active.ratio = ratio
                }
            }

            override fun onEvents(player: Player, events: Player.Events) {
                active.update()
                if (events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) && player.playbackState == Player.STATE_ENDED) {
                    vm.checkpoint(attempt.token, player.currentPosition)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                vm.fail(attempt.token, player.currentPosition)
            }
        }
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                player.pause()
                vm.checkpoint(attempt.token, player.currentPosition)
            }
        }
        player.addListener(listener)
        lifecycle.addObserver(lifecycleObserver)
        vm.attach(attempt.token) { player.currentPosition }
        client = active
        try {
            val http = DefaultHttpDataSource.Factory()
                .setConnectTimeoutMs(6_000)
                .setReadTimeoutMs(8_000)
                .setAllowCrossProtocolRedirects(false)
            val source = ProgressiveMediaSource.Factory(http).createMediaSource(
                MediaItem.Builder().setUri(attempt.target.mediaUrl).setMediaId(attempt.target.episodeKey).build(),
            )
            player.setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true,
            )
            player.setMediaSource(source, attempt.target.positionMs)
            player.playWhenReady = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            player.prepare()
        } catch (_: RuntimeException) {
            vm.fail(attempt.token, -1)
        }
        onDispose {
            lifecycle.removeObserver(lifecycleObserver)
            player.removeListener(listener)
            vm.detach(attempt.token, player.currentPosition)
            player.release()
            client = null
        }
    }
    LaunchedEffect(client, attempt.token, lifecycle) {
        val active = client ?: return@LaunchedEffect
        var stalledMs = 0
        var sinceSaveMs = 0
        while (true) {
            delay(250)
            active.update()
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) || !active.playing) {
                stalledMs = 0
                continue
            }
            if (!active.rendered || active.player.playbackState == Player.STATE_BUFFERING) {
                stalledMs += 250
                if (stalledMs >= 18_000) {
                    vm.fail(attempt.token, active.position)
                    break
                }
            } else {
                stalledMs = 0
                sinceSaveMs += 250
                if (sinceSaveMs >= 5_000) {
                    vm.checkpoint(attempt.token, active.position)
                    sinceSaveMs = 0
                }
            }
        }
    }

    BoxWithConstraints(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black),
        contentAlignment = Alignment.Center) {
        val active = client
        if (active != null) {
            val ratio = active.ratio
            val width = minOf(maxWidth, maxHeight * ratio)
            AndroidView(factory = { viewContext ->
                TextureView(viewContext).also { active.player.setVideoTextureView(it) }
            }, modifier = Modifier.size(width, width / ratio))
        }
    }
    val active = client
    if (active != null) AnimeVideoControls(active, attempt.token, vm)
}

@Composable
private fun AnimeVideoControls(active: AnimeVideoClient, token: Long, vm: AnimeViewModel) {
    var drag by remember(token) { mutableStateOf<Float?>(null) }
    val sliderLabel = stringResource(R.string.anime_progress)
    val total = active.duration
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (total > 0 && active.seekable) {
            val fraction = (active.position.toDouble() / total).toFloat().coerceIn(0f, 1f)
            Slider(value = drag ?: fraction, onValueChange = { drag = it }, onValueChangeFinished = {
                drag?.let { pending -> active.player.seekTo((pending.toDouble() * total).toLong()) }
                drag = null
            }, modifier = Modifier.fillMaxWidth().semantics { contentDescription = sliderLabel })
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AnimeButton(stringResource(if (active.playing) R.string.anime_pause else R.string.anime_play), primary = true) {
                val player = active.player
                if (active.playing) {
                    player.pause()
                    vm.checkpoint(token, player.currentPosition)
                } else {
                    if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
                    player.play()
                }
            }
            val shownPosition = drag?.let { (it.toDouble() * total).toLong() } ?: active.position
            Text("${animeTime(shownPosition)} / ${animeTime(total)}")
        }
    }
}
