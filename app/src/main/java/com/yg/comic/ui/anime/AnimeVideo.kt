@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.yg.comic.ui.anime

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.os.Build
import android.provider.MediaStore
import android.view.TextureView
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import com.yg.comic.anime.ClearKazumiHlsParserFactory
import com.yg.comic.anime.animeGestureBrightness
import com.yg.comic.anime.animeGestureVolume
import com.yg.comic.anime.animeIsLeftSide
import com.yg.comic.anime.animeSeekDeltaMs
import com.yg.comic.anime.animeSkipTarget
import com.yg.comic.anime.formatAnimeSpeed
import com.yg.comic.anime.kazumiMediaFactory
import com.yg.comic.anime.kazumiVpnDetector
import com.yg.comic.anime.AnimePlayerPrefs
import com.yg.comic.anime.AnimePlayerSettings
import com.yg.comic.R
import com.yg.comic.data.ActivityKind
import com.yg.comic.data.ActivityWork
import com.yg.comic.data.ReadingActivityStore
import com.yg.comic.ui.activity.TrackActivity
import com.yg.comic.anime.AnimeAttempt
import com.yg.comic.anime.AnimeViewModel
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.Text

private class AnimeVideoClient(val player: ExoPlayer) {
    var rendered = false
    var ratio by mutableStateOf(16f / 9f)
    var position by mutableStateOf(0L)
    var duration by mutableStateOf(0L)
    var playing by mutableStateOf(false)
    /** 只表示真正在出画面/声音（不含缓冲与暂停），用于阅读时长统计。 */
    var playingForStats by mutableStateOf(false)
    var seekable by mutableStateOf(false)
    /** 308：外挂/内嵌字幕文本（ExoPlayer 解出来的 Cue） */
    var cues by mutableStateOf<List<String>>(emptyList())
    /** 308：截图要拿到 TextureView 自己 */
    var textureView: TextureView? = null

    fun update() {
        position = player.currentPosition.coerceAtLeast(0L)
        duration = player.duration.coerceAtLeast(0L)
        playing = player.playWhenReady && player.playbackState != Player.STATE_ENDED
        playingForStats = player.isPlaying
        seekable = player.isCurrentMediaItemSeekable
    }
}

@Composable
internal fun AnimeVideo(
    attempt: AnimeAttempt,
    vm: AnimeViewModel,
    title: String,
    onNext: (() -> Unit)? = null,
    fill: Boolean = false,
    fullscreenRequestKey: Int = 0,
) =
    key(attempt.token) {
        val uiContext = LocalContext.current
        val ctx = uiContext.applicationContext
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val prefs = remember { AnimePlayerPrefs.from(ctx) }
        val showKey = remember(attempt.target.episodeKey) { animeShowKeyOf(attempt.target.episodeKey) }
        var settings by remember { mutableStateOf(prefs.load(showKey)) }
        val applySettings: (AnimePlayerSettings) -> Unit = { updated ->
            settings = updated
            prefs.save(updated, showKey)
        }
        val latestSettings by rememberUpdatedState(settings)
        var client by remember { mutableStateOf<AnimeVideoClient?>(null) }
        var subtitleUri by remember { mutableStateOf<String?>(null) }
        var panel by remember { mutableStateOf(false) }
        val activity = remember(uiContext) { uiContext.hostActivity() }
        val autoNextFired = remember { mutableStateOf(false) }
        val animeState by vm.state.collectAsState()

        val subtitlePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                runCatching {
                    ctx.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                subtitleUri = uri.toString()
            }
        }

        // 331：播放时保持亮屏（仅实际播放时亮，暂停/结束/离开即熄灭，不做全局常亮）。
        val keepOnView = LocalView.current
        DisposableEffect(lifecycle, attempt) {
            val player = ExoPlayer.Builder(ctx).build()
            val active = AnimeVideoClient(player)
            val listener = object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    keepOnView.keepScreenOn = isPlaying
                }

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

                override fun onCues(cueGroup: CueGroup) {
                    active.cues = cueGroup.cues.mapNotNull { cue -> cue.text?.toString()?.takeIf { it.isNotBlank() } }
                }

                override fun onEvents(player: Player, events: Player.Events) {
                    active.update()
                    if (events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) && player.playbackState == Player.STATE_ENDED) {
                        vm.checkpoint(attempt.token, player.currentPosition)
                        // 308：播完自动下一集（有下一集且开关打开时只触发一次）
                        if (latestSettings.autoNext && !autoNextFired.value && onNext != null) {
                            autoNextFired.value = true
                            onNext()
                        }
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    val reason = when (error.errorCode) {
                        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
                        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> R.string.anime_startup_network_failed
                        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                        PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
                        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                        PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED -> R.string.anime_startup_format_failed
                        else -> R.string.anime_startup_failed
                    }
                    vm.fail(attempt.token, player.currentPosition, reason, error.errorCode)
                }
            }
            val lifecycleObserver = LifecycleEventObserver { _, event ->
                when (event) {
                    // 310：画中画只在「用户自己按 Home 离开」时才进。
                    // 308 的写法是只要 Activity 进后台就进小窗，于是从播放页按返回
                    // 也会把小窗（还是整个界面）弹到桌面上。现在用 AnimePipGate 挡一道：
                    // 设置里的「后台继续播放」默认也是关的，关了永远不进。
                    Lifecycle.Event.ON_STOP -> {
                        if (!latestSettings.backgroundPlayback) {
                            player.pause()
                            vm.checkpoint(attempt.token, player.currentPosition)
                        } else if (AnimePipGate.consume()) {
                            enterAnimePip(activity, active.textureView)
                        }
                    }
                    else -> Unit
                }
            }
            player.addListener(listener)
            lifecycle.addObserver(lifecycleObserver)
            vm.attach(attempt.token) { player.currentPosition }
            client = active
            try {
                player.setAudioAttributes(
                    AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true,
                )
                player.setMediaSource(animeMediaSource(ctx, attempt, subtitleUri), attempt.target.positionMs)
                player.playWhenReady = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                player.setPlaybackSpeed(settings.speed)
                vm.playerPreparing(attempt.token)
                player.prepare()
            } catch (_: RuntimeException) {
                vm.fail(attempt.token, -1)
            }
            onDispose {
                keepOnView.keepScreenOn = false
                lifecycle.removeObserver(lifecycleObserver)
                player.removeListener(listener)
                vm.detach(attempt.token, player.currentPosition)
                player.release()
                client = null
            }
        }

        // 番剧观看历史与时长：只在播放器真正 playing 时计时，暂停 / 缓冲 / 退出自动结算。
        val animeWork = remember(showKey, animeState.show?.title, animeState.episode?.number, animeState.episode?.title, animeState.subject?.cover) {
            val ep = animeState.episode
            val showTitle = animeState.show?.title?.takeIf { it.isNotBlank() }
                ?: ep?.showTitle?.takeIf { it.isNotBlank() }
                ?: title.ifBlank { "番剧" }
            val epLabel = ep?.let { e ->
                "第${e.number}集" + (e.title?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "")
            } ?: "播放中"
            ActivityWork(
                workKey = "anime:$showKey",
                kind = ActivityKind.ANIME,
                title = showTitle,
                subtitle = "番剧",
                cover = animeState.subject?.cover,
                progressText = epLabel,
                route = "anime:$showKey",
            )
        }
        val activityStore = remember(ctx) { ReadingActivityStore.get(ctx) }
        TrackActivity(
            store = activityStore,
            work = animeWork,
            active = client?.playingForStats == true,
        )

        // 308：倍速随时改随时生效
        LaunchedEffect(client, settings.speed) {
            client?.player?.setPlaybackSpeed(settings.speed)
        }
        // 308：选好外挂字幕后就地换源，保持当前进度
        LaunchedEffect(client, subtitleUri) {
            val active = client ?: return@LaunchedEffect
            val uri = subtitleUri ?: return@LaunchedEffect
            runCatching {
                val position = active.player.currentPosition
                active.player.setMediaSource(animeMediaSource(ctx, attempt, uri), position)
                active.player.prepare()
                active.player.playWhenReady = true
            }
        }
        // 308：睡眠定时到点就暂停
        LaunchedEffect(client, settings.sleepMinutes, attempt.token) {
            val active = client ?: return@LaunchedEffect
            val minutes = settings.sleepMinutes
            if (minutes <= 0) return@LaunchedEffect
            delay(minutes * 60_000L)
            active.player.pause()
            vm.checkpoint(attempt.token, active.player.currentPosition)
            Toast.makeText(ctx, R.string.anime_sleep_timer, Toast.LENGTH_SHORT).show()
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

        // 341：fullscreen 用 rememberSaveable，跨旋转/配置变化不丢失；配合 wideWatch 按最短边判断，
        // AnimeVideo 不再因分支切换被重建，Dialog 不被关闭、ExoPlayer 实例与播放位置都保持。
        var fullscreen by rememberSaveable { mutableStateOf(false) }
        // 332：宽屏左栏边缘的"全屏"按钮通过递增 key 请求全屏，不改变/重建 ExoPlayer 实例。
        LaunchedEffect(fullscreenRequestKey) {
            if (fullscreenRequestKey != 0) fullscreen = true
        }
        var locked by remember { mutableStateOf(false) }
        var skipHint by remember { mutableStateOf<Long?>(null) }
        // 308：进播放自动横屏全屏（默认关，设置里可开）
        LaunchedEffect(client) {
            if (client != null && latestSettings.autoFullscreen) fullscreen = true
        }
        val active = client
        // 332：宽屏左栏要铺满左栏（黑底+画面居中留黑边），普通竖屏仍保持 16:9。
        val inline = if (fill) Modifier.fillMaxSize() else Modifier.fillMaxWidth().aspectRatio(16f / 9f)
        if (active == null || fullscreen) {
            Box(inline.background(Color.Black))
        } else {
            AnimeVideoSurface(
                active, attempt, vm, title, false, inline, settings,
                locked = locked,
                onToggleFullscreen = { fullscreen = true },
                onOpenPanel = { panel = true },
                onLockChange = { locked = it },
                onNext = onNext,
            )
        }
        if (fullscreen && active != null) {
            val dialogActivity = activity
            DisposableEffect(dialogActivity) {
                val previous = dialogActivity?.requestedOrientation
                dialogActivity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                onDispose { if (dialogActivity != null && previous != null) dialogActivity.requestedOrientation = previous }
            }
            Dialog(
                onDismissRequest = { fullscreen = false },
                properties = DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
            ) {
                val view = LocalView.current
                DisposableEffect(view) {
                    val window = (view.parent as? DialogWindowProvider)?.window
                    window?.let {
                        val controller = WindowCompat.getInsetsController(it, view)
                        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                        controller.hide(WindowInsetsCompat.Type.systemBars())
                    }
                    onDispose { }
                }
                AnimeVideoSurface(
                    active, attempt, vm, title, true, Modifier.fillMaxSize(), settings,
                    locked = locked,
                    onToggleFullscreen = { fullscreen = false },
                    onOpenPanel = { panel = true },
                    onLockChange = { locked = it },
                    onNext = onNext,
                )
            }
        }
        if (panel) {
            AnimePlayerSettingsSheet(
                settings = settings,
                onChange = applySettings,
                onLoadSubtitle = { panel = false; subtitlePicker.launch(arrayOf("text/*", "application/x-subrip", "*/*")) },
                onScreenshot = {
                    panel = false
                    val view = active?.textureView
                    val ok = view != null && saveAnimeScreenshot(ctx, view)
                    Toast.makeText(ctx, if (ok) R.string.anime_shot_saved else R.string.anime_shot_failed, Toast.LENGTH_SHORT).show()
                },
                // 310：这是用户自己点"画中画"，属于主动行为，直接放行
                onPictureInPicture = { panel = false; enterAnimePip(activity, client?.textureView) },
                onDismiss = { panel = false },
            )
        }
        // sk提片头/片尾的手动按钮状态：只在没开自动跳的时候给按钮
        LaunchedEffect(client, settings.introMs, settings.outroMs) {
            skipHint = null
        }
    }

/** 从集 key 推番 key（anich:39419:1 → anich:39419；kazumi:xxx:1 → kazumi:xxx），片头片尾按番记 */
internal fun animeShowKeyOf(episodeKey: String): String {
    val parts = episodeKey.split(':')
    return if (parts.size >= 3) parts.dropLast(1).joinToString(":") else episodeKey
}

/** 308：统一在这里建 MediaSource，主播放和外挂字幕换源共用，避免两套逻辑走偏 */
private fun animeMediaSource(context: Context, attempt: AnimeAttempt, subtitleUri: String?): MediaSource {
    val target = attempt.target
    val item = MediaItem.Builder().setUri(target.mediaUrl).setMediaId(target.episodeKey).apply {
        when (target.mediaType) {
            "mp4" -> setMimeType("video/mp4")
            "hls" -> setMimeType("application/x-mpegURL")
        }
        if (!subtitleUri.isNullOrBlank()) {
            setSubtitleConfigurations(
                listOf(
                    MediaItem.SubtitleConfiguration.Builder(android.net.Uri.parse(subtitleUri))
                        .setMimeType(subtitleMimeTypeOf(subtitleUri))
                        .setLanguage("und")
                        .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                        .build(),
                ),
            )
        }
    }.build()
    return if (target.episodeKey.startsWith("kazumi:")) {
        val hls = target.mediaType == "hls"
        require(hls || target.mediaType == "mp4")
        val http = kazumiMediaFactory(target.mediaUrl, hls, kazumiVpnDetector(context), target.userAgent, target.referer)
        if (hls) {
            HlsMediaSource.Factory(http).setPlaylistParserFactory(ClearKazumiHlsParserFactory()).createMediaSource(item)
        } else {
            ProgressiveMediaSource.Factory(http).createMediaSource(item)
        }
    } else {
        // AniCh 直链走普通通道，不碰 Kazumi 媒体安全闸
        val http = DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(6_000)
            .setReadTimeoutMs(8_000)
            .setAllowCrossProtocolRedirects(false)
        if (target.mediaType == "hls") HlsMediaSource.Factory(http).createMediaSource(item)
        else ProgressiveMediaSource.Factory(http).createMediaSource(item)
    }
}

private fun subtitleMimeTypeOf(uri: String): String {
    val path = uri.substringBefore('?').lowercase()
    return when {
        path.endsWith(".vtt") -> MimeTypes.TEXT_VTT
        path.endsWith(".ass") || path.endsWith(".ssa") -> MimeTypes.TEXT_SSA
        else -> MimeTypes.APPLICATION_SUBRIP
    }
}

/**
 * 310：画中画闸门。
 * 只有 MainActivity.onUserLeaveHint()（用户主动按 Home / 从最近任务离开）才会 arm；
 * 返回键、应用内导航、进程被系统收起都不会 arm，因此也不会再弹出小窗。
 */
internal object AnimePipGate {
    @Volatile
    private var armed = false

    fun arm() {
        armed = true
    }

    /** 取走一次许可：进过一次就复位，避免下一次随手进后台又被弹窗 */
    fun consume(): Boolean {
        val value = armed
        armed = false
        return value
    }

    fun disarm() {
        armed = false
    }
}

/** 画中画：API 26+ 且系统允许才进，失败静默（不代表播放坏了） */
private fun enterAnimePip(activity: Activity?, view: TextureView?) {
    if (activity == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    if (activity.isFinishing || activity.isDestroyed) return
    runCatching {
        if (activity.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
            val builder = android.app.PictureInPictureParams.Builder()
                .setAspectRatio(android.util.Rational(16, 9))
            // 310：尽量只框住视频那一块，别把小窗搞成整个界面
            if (view != null && view.isAttachedToWindow && view.width > 0 && view.height > 0) {
                val location = IntArray(2)
                view.getLocationOnScreen(location)
                builder.setSourceRectHint(
                    android.graphics.Rect(
                        location[0], location[1],
                        location[0] + view.width, location[1] + view.height,
                    ),
                )
            }
            activity.enterPictureInPictureMode(builder.build())
        }
    }
}

/** 截图：TextureView 取一帧写进系统相册的 Pictures/YGComic */
private fun saveAnimeScreenshot(context: Context, view: TextureView): Boolean = runCatching {
    val bitmap = view.bitmap ?: return false
    val name = "ygcomic_${System.currentTimeMillis()}.png"
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, name)
        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/YGComic")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
    }
    val resolver = context.contentResolver
    val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
    resolver.openOutputStream(uri)?.use { out -> bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out) }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
    }
    true
}.getOrDefault(false)

private tailrec fun Context.hostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.hostActivity()
    else -> null
}

@Composable
private fun AnimeVideoSurface(
    active: AnimeVideoClient,
    attempt: AnimeAttempt,
    vm: AnimeViewModel,
    title: String,
    fullscreen: Boolean,
    modifier: Modifier,
    settings: AnimePlayerSettings,
    locked: Boolean,
    onToggleFullscreen: () -> Unit,
    onOpenPanel: () -> Unit,
    onLockChange: (Boolean) -> Unit,
    onNext: (() -> Unit)?,
) {
    val context = LocalContext.current
    val activity = remember(context) { context.hostActivity() }
    val scope = rememberCoroutineScope()
    var controls by remember { mutableStateOf(true) }
    var dragging by remember { mutableStateOf(false) }
    var badge by remember { mutableStateOf<String?>(null) }
    var seekPreview by remember { mutableStateOf<Long?>(null) }
    var skipTargetMs by remember { mutableStateOf<Long?>(null) }
    // 311：横屏手势时左右边缘那根玻璃亮条（亮度/音量）
    var edgeLevel by remember { mutableStateOf<Float?>(null) }
    var edgeLeft by remember { mutableStateOf(true) }

    fun showBadge(text: String) {
        badge = text
        scope.launch {
            delay(1100)
            if (badge == text) badge = null
        }
    }

    LaunchedEffect(controls, dragging, active.playing, locked) {
        if (controls && !dragging && active.playing && !locked) {
            delay(3500)
            controls = false
        }
    }
    // 308：片头片尾，到点自动跳（自动）或显示按钮（手动）
    LaunchedEffect(attempt.token, settings.introMs, settings.outroMs, settings.skipIntroEnabled, settings.skipOutroEnabled) {
        // 片头片尾各自只自动跳一次，否则每 400ms 会把用户手动拖回去的位置又拽走
        var introHandled = false
        var outroHandled = false
        while (true) {
            delay(400)
            val pos = active.player.currentPosition
            val duration = active.player.duration.coerceAtLeast(0L)
            val target = animeSkipTarget(pos, duration, settings)
            skipTargetMs = target
            if (target != null && (settings.skipIntroEnabled || settings.skipOutroEnabled)) {
                if (target == duration) {
                    // 片尾：跳到结尾，让「自动连播」接手（关掉连播就停在这一集末尾）
                    if (!outroHandled) {
                        outroHandled = true
                        active.player.seekTo((duration - 300).coerceAtLeast(0L))
                    }
                } else {
                    if (!introHandled) {
                        introHandled = true
                        active.player.seekTo(target)
                        showBadge(context.getString(R.string.anime_skip_intro))
                    }
                }
                skipTargetMs = null
            }
        }
    }

    val toggleLabel = stringResource(if (controls) R.string.anime_hide_controls else R.string.anime_show_controls)
    BoxWithConstraints(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        val ratio = active.ratio
        val width = minOf(maxWidth, maxHeight * ratio)
        AndroidView(
            factory = { ctx ->
                TextureView(ctx).also {
                    active.textureView = it
                    active.player.setVideoTextureView(it)
                }
            },
            modifier = Modifier.size(width, width / ratio),
            onReset = null,
            onRelease = { active.player.clearVideoTextureView(it) },
        )

        // 手势层：左右滑=亮度/音量，横滑=快进，双击左右=±10 秒，双击中间=暂停，长按=2x
        val length = active.duration
        var dragMode by remember { mutableStateOf(0) } // 0 未定 1 快进 2 亮度/音量
        var dragStartPosition by remember { mutableStateOf(0L) }
        var dragAccum by remember { mutableStateOf(0f) }
        var levelStart by remember { mutableStateOf(0f) }
        var onLeft by remember { mutableStateOf(true) }
        var boosting by remember { mutableStateOf(false) }

        Box(
            Modifier
                .matchParentSize()
                .pointerInput(attempt.token, locked, length) {
                    if (locked) return@pointerInput
                    detectDragGestures(
                        onDragStart = { offset ->
                            dragMode = 0
                            dragAccum = 0f
                            dragStartPosition = active.player.currentPosition
                            onLeft = animeIsLeftSide(offset.x, size.width.toFloat())
                            edgeLeft = onLeft
                            levelStart = if (onLeft) currentBrightness(activity) else currentVolume(context)
                            dragging = true
                        },
                        onDrag = { change, amount ->
                            change.consume()
                            if (dragMode == 0) {
                                dragMode = if (abs(amount.x) > abs(amount.y)) 1 else 2
                            }
                            if (dragMode == 1) {
                                dragAccum += amount.x
                                val delta = animeSeekDeltaMs(dragAccum / size.width.toFloat())
                                seekPreview = (dragStartPosition + delta).coerceIn(0L, if (length > 0) length else Long.MAX_VALUE)
                            } else {
                                val fraction = -amount.y / size.height.toFloat()
                                if (onLeft) {
                                    val value = animeGestureBrightness(levelStart, fraction)
                                    levelStart = value
                                    edgeLevel = value
                                    applyBrightness(activity, value)
                                    showBadge(context.getString(R.string.anime_gesture_brightness, (value * 100).roundToInt()))
                                } else {
                                    val value = animeGestureVolume(levelStart, fraction)
                                    levelStart = value
                                    edgeLevel = value
                                    applyVolume(context, value)
                                    showBadge(context.getString(R.string.anime_gesture_volume, (value * 100).roundToInt()))
                                }
                            }
                        },
                        onDragEnd = {
                            seekPreview?.let { active.player.seekTo(it) }
                            seekPreview = null
                            edgeLevel = null
                            dragMode = 0
                            dragging = false
                        },
                        onDragCancel = {
                            seekPreview = null
                            edgeLevel = null
                            dragMode = 0
                            dragging = false
                        },
                    )
                }
                .pointerInput(attempt.token, locked) {
                    if (locked) return@pointerInput
                    detectTapGestures(
                        onTap = { controls = !controls },
                        onDoubleTap = { offset ->
                            val left = animeIsLeftSide(offset.x, size.width.toFloat())
                            val middle = offset.x > size.width * 0.35f && offset.x < size.width * 0.65f
                            val target = active.player.currentPosition + if (left) -10_000 else 10_000
                            if (middle) {
                                if (active.playing) {
                                    active.player.pause()
                                    vm.checkpoint(attempt.token, active.player.currentPosition)
                                } else {
                                    active.player.play()
                                }
                            } else {
                                active.player.seekTo(target.coerceAtLeast(0L))
                                showBadge(if (left) "−10s" else "+10s")
                            }
                        },
                        onPress = {
                            val released = withTimeoutOrNullSafe(viewConfiguration.longPressTimeoutMillis) {
                                tryAwaitRelease()
                            }
                            if (released == null && !boosting) {
                                boosting = true
                                val before = active.player.playbackParameters.speed
                                active.player.setPlaybackSpeed(2f)
                                showBadge("2x")
                                tryAwaitRelease()
                                active.player.setPlaybackSpeed(before)
                                boosting = false
                            }
                        },
                    )
                },
        )

        if (seekPreview != null) {
            // 311：横滑快进时中间给一个大号剩余时间，跟视觉稿一致
            Column(
                Modifier.align(Alignment.Center).clip(RoundedCornerShape(14.dp))
                    .background(Color.Black.copy(alpha = .62f))
                    .padding(horizontal = 18.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(animeTime(seekPreview ?: 0L), color = AnimeWatchStyle.Gold,
                    fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
                Text("/ ${animeTime(length)}", color = Color.White.copy(alpha = .6f), fontSize = 11.5.sp)
            }
        }
        // 311：左右边缘玻璃亮条（调亮度/音量时出现，松手消失）
        edgeLevel?.let { level ->
            Box(
                Modifier.matchParentSize().padding(horizontal = 12.dp, vertical = 20.dp),
                contentAlignment = if (edgeLeft) Alignment.CenterStart else Alignment.CenterEnd,
            ) {
                Box(
                    Modifier.width(5.dp).fillMaxHeight().clip(CircleShape)
                        .background(Color.White.copy(alpha = .18f)),
                ) {
                    Box(
                        Modifier.fillMaxWidth().fillMaxHeight(level.coerceIn(0f, 1f))
                            .align(Alignment.BottomCenter).clip(CircleShape)
                            .background(AnimeWatchStyle.Gold),
                    )
                }
            }
        }
        AnimeGestureBadge(badge)
        AnimeSubtitleOverlay(active.cues, settings)

        if (locked) {
            Box(
                Modifier
                    .matchParentSize()
                    .clickable(interactionSource = null, indication = null) { onLockChange(false) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    stringResource(R.string.anime_locked_hint),
                    color = Color.White.copy(alpha = .85f),
                    modifier = Modifier.background(Color.Black.copy(alpha = .5f)).padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        } else if (controls) {
            if (fullscreen) {
                Text(
                    title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .windowInsetsPadding(WindowInsets.displayCutout)
                        .background(Color.Black.copy(alpha = .55f)).padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            // 手动跳过片头/片尾
            val manualSkip = skipTargetMs
            if (manualSkip != null) {
                Box(Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = 96.dp)) {
                    Text(
                        stringResource(
                            if (length > 0 && manualSkip >= length) R.string.anime_skip_outro_action else R.string.anime_skip_intro_action,
                        ),
                        color = Color.White,
                        modifier = Modifier
                            .background(Color.Black.copy(alpha = .6f))
                            .clickable {
                                if (length > 0 && manualSkip >= length) onNext?.invoke() else active.player.seekTo(manualSkip)
                                skipTargetMs = null
                            }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
            }
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .88f))))
                    .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)),
            ) {
                AnimeVideoControls(
                    active, attempt, vm, fullscreen, onToggleFullscreen, onOpenPanel,
                    speedLabel = formatAnimeSpeed(settings.speed),
                    onLock = { onLockChange(true) },
                ) { dragging = it }
            }
        }
    }
}

/** withTimeoutOrNull 的包一层：手势里 awaitRelease 抛取消也当「没等到」处理 */
private suspend fun <T> withTimeoutOrNullSafe(timeoutMs: Long, block: suspend () -> T): T? =
    try {
        kotlinx.coroutines.withTimeoutOrNull(timeoutMs) { block() }
    } catch (_: Throwable) {
        null
    }

@Composable
private fun AnimeVideoControls(
    active: AnimeVideoClient,
    attempt: AnimeAttempt,
    vm: AnimeViewModel,
    fullscreen: Boolean,
    toggleFullscreen: () -> Unit,
    onOpenPanel: () -> Unit,
    speedLabel: String,
    onLock: () -> Unit,
    onSeekInteraction: (Boolean) -> Unit,
) {
    var drag by remember(attempt.token) { mutableStateOf<Float?>(null) }
    val sliderLabel = stringResource(R.string.anime_progress)
    val total = active.duration
    // 311：底部一行控制条——细金进度、左侧播放键＋时间、右侧倍速胶囊/锁/设置/全屏，不放标题栏。
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp)) {
        if (total > 0 && active.seekable) {
            val fraction = (active.position.toDouble() / total).toFloat().coerceIn(0f, 1f)
            WatchProgress(
                fraction = drag ?: fraction,
                label = sliderLabel,
                onScrub = {
                    drag = it
                    onSeekInteraction(true)
                },
                onCommit = {
                    drag?.let { pending -> active.player.seekTo((pending.toDouble() * total).toLong()) }
                    drag = null
                    onSeekInteraction(false)
                },
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                Modifier.size(32.dp).clip(CircleShape).clickable {
                    val player = active.player
                    if (active.playing) {
                        player.pause()
                        vm.checkpoint(attempt.token, player.currentPosition)
                    } else {
                        if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
                        player.play()
                    }
                },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (active.playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                    stringResource(if (active.playing) R.string.anime_pause else R.string.anime_play),
                    tint = Color.White,
                    modifier = Modifier.size(22.dp),
                )
            }
            val shownPosition = drag?.let { (it.toDouble() * total).toLong() } ?: active.position
            Text(
                animeTime(shownPosition),
                color = Color.White.copy(alpha = .88f),
                fontSize = 11.5.sp,
            )
            Text(
                "/ ${animeTime(total)}",
                color = Color.White.copy(alpha = .45f),
                fontSize = 11.5.sp,
                modifier = Modifier.weight(1f),
            )
            // 倍速小胶囊（金色，跟视觉稿一致）
            Box(
                Modifier.clip(RoundedCornerShape(9.dp)).background(AnimeWatchStyle.GoldBg)
                    .clickable { onOpenPanel() }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text(speedLabel, color = AnimeWatchStyle.Gold, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
            }
            WatchGlassButton(
                contentDescription = stringResource(R.string.anime_player_settings),
                size = 30.dp,
                onClick = onOpenPanel,
            ) {
                Icon(Icons.Default.Settings, contentDescription = null, tint = Color.White,
                    modifier = Modifier.size(16.dp))
            }
            WatchGlassButton(contentDescription = stringResource(R.string.anime_locked_hint), size = 30.dp, onClick = onLock) {
                Text("\uD83D\uDD12", color = Color.White, fontSize = 13.sp)
            }
            WatchGlassButton(
                contentDescription = stringResource(if (fullscreen) R.string.anime_exit_fullscreen else R.string.anime_fullscreen),
                size = 30.dp,
                onClick = toggleFullscreen,
            ) {
                Icon(
                    if (fullscreen) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                    contentDescription = null, tint = Color.White,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

/**
 * 311：细进度条（3dp 轨道 + 金色进度 + 白色圆点），自己画以便完全贴合视觉稿；
 * 手势沿用原来的语义——拖动只预览、松手才 seek，避免边拖边卡。
 */
@Composable
private fun WatchProgress(
    fraction: Float,
    label: String,
    onScrub: (Float) -> Unit,
    onCommit: () -> Unit,
) {
    BoxWithConstraints(
        Modifier.fillMaxWidth().height(20.dp)
            .semantics { contentDescription = label }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        onScrub((offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f))
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        onScrub((change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f))
                    },
                    onDragEnd = { onCommit() },
                    onDragCancel = { onCommit() },
                )
            },
    ) {
        val p = fraction.coerceIn(0f, 1f)
        Box(Modifier.align(Alignment.CenterStart).fillMaxWidth().height(3.dp).clip(CircleShape)
            .background(Color.White.copy(alpha = .22f)))
        Box(Modifier.align(Alignment.CenterStart).fillMaxWidth(p).height(3.dp).clip(CircleShape)
            .background(AnimeWatchStyle.Gold))
        Box(
            Modifier.align(Alignment.CenterStart)
                .offset(x = (maxWidth - 10.dp) * p)
                .size(10.dp)
                .clip(CircleShape)
                .background(Color.White),
        )
    }
}

private fun currentBrightness(activity: Activity?): Float {
    val window = activity?.window ?: return 0.5f
    val value = window.attributes.screenBrightness
    return if (value < 0f) 0.5f else value.coerceIn(0.05f, 1f)
}

private fun applyBrightness(activity: Activity?, value: Float) {
    val window = activity?.window ?: return
    val attributes = window.attributes
    attributes.screenBrightness = value.coerceIn(0.05f, 1f)
    window.attributes = attributes
}

private fun currentVolume(context: Context): Float {
    val manager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return 0.5f
    val max = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    return manager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / max
}

private fun applyVolume(context: Context, value: Float) {
    val manager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
    val max = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    runCatching { manager.setStreamVolume(AudioManager.STREAM_MUSIC, (value * max).roundToInt(), 0) }
}
