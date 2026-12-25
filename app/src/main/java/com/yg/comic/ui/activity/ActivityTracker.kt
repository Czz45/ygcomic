package com.yg.comic.ui.activity

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.yg.comic.data.ActivityWork
import com.yg.comic.data.ReadingActivityStore
import kotlinx.coroutines.delay

/**
 * 只在「当前页面真正在前台」且 [active] 为 true 时累计时长。
 *
 * - 小说 / 漫画：[active] 传页面已加载完成；退出页面或 App 进后台（ON_PAUSE）立即结算尾差并停止；
 * - 番剧：[active] 传播放器正在播放；
 * - 听书 / 音乐：由 MusicController 按真实播放状态计时（后台听书也计入）。
 */
@Composable
fun TrackActivity(
    store: ReadingActivityStore,
    work: ActivityWork?,
    active: Boolean,
) {
    val owner = LocalLifecycleOwner.current
    var resumed by remember(owner) {
        mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> resumed = true
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> resumed = false
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }

    val tracking = work != null && active && resumed && work.workKey.isNotBlank() && work.title.isNotBlank()
    val latestWork by rememberUpdatedState(work)
    var openedKey by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(tracking, work?.workKey) {
        if (!tracking) return@LaunchedEffect
        val startWork = latestWork ?: return@LaunchedEffect
        if (openedKey != startWork.workKey) {
            openedKey = startWork.workKey
            store.recordOpen(startWork)
        } else {
            store.touch(startWork)
        }
        var lastMark = SystemClock.elapsedRealtime()
        var pending = 0L
        // 固定按开始时的作品 key 记账；切到另一本书时尾差不能算到新书上。
        var flushWork = startWork
        try {
            while (true) {
                delay(1_000L)
                val now = SystemClock.elapsedRealtime()
                // 设备休眠 / 主线程卡顿时单次最多按 5 秒计，避免把挂起时间算成阅读时间。
                val delta = (now - lastMark).coerceIn(0L, 5_000L)
                lastMark = now
                pending += delta
                latestWork?.takeIf { it.workKey == startWork.workKey }?.let { flushWork = it }
                if (pending >= 10_000L) {
                    store.addActiveTime(flushWork, pending)
                    pending = 0L
                }
            }
        } finally {
            val now = SystemClock.elapsedRealtime()
            val delta = (now - lastMark).coerceIn(0L, 5_000L)
            pending += delta
            latestWork?.takeIf { it.workKey == startWork.workKey }?.let { flushWork = it }
            if (pending > 0L) {
                store.addActiveTime(flushWork, pending)
            }
        }
    }
}