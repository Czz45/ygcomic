// Ported from ShaoZhige/Mineradio-paused「流光」 (AGPL-3.0, originally based on Folia by chthollyphile)
// 376 · 流光 WebView 舞台的就绪/失败/播放门控（纯 Kotlin，供 JVM 单测覆盖失败回调与暂停停更）。
// Upstream: https://github.com/ShaoZhige/Mineradio-paused (Tauri branch)
// License notes: docs/THIRD_PARTY_PORTS.md; AGPL-3.0 text: docs/licenses/AGPL-3.0.txt

package com.yg.comic.music.lyrics

import kotlinx.coroutines.delay

/**
 * 流光 WebView 舞台的门控状态机：
 * - WebGL/three.js 初始化失败时进入 [failed]，绝不置 [ready]，并触发 [onRuntimeError]；
 * - 暂停态停止 33ms 进度推送循环，恢复播放再续；失败态同样立即停推。
 */
internal class LiuguangStagePolicy(
    private val intervalMs: Long = 33L,
    private val onRuntimeError: (String) -> Unit = {},
) {
    var ready: Boolean = false
        private set

    var failed: Boolean = false
        private set

    var playing: Boolean = false
        private set

    fun markReady() {
        if (failed) return
        ready = true
    }

    fun markError(message: String) {
        if (failed) return
        failed = true
        ready = false
        playing = false
        onRuntimeError(message)
    }

    /** 释放资源时静默停机，不触发错误提示。 */
    fun stop() {
        failed = true
        ready = false
        playing = false
    }

    fun setPlaying(value: Boolean) {
        if (failed) return
        playing = value
    }

    fun shouldPushPosition(): Boolean = ready && !failed && playing

    /** 播放中每 [intervalMs] 推一帧；暂停或失败立即退出，由调用方在恢复播放时重启循环。 */
    suspend fun runPositionLoop(onPosition: () -> Unit) {
        while (shouldPushPosition()) {
            onPosition()
            delay(intervalMs)
        }
    }
}
