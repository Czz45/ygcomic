package com.yg.comic.diagnostics

import com.yg.comic.BuildConfig
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Interceptor

internal object AppDiagnostics {
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var state: State? = null
    private class State(val journal: DiagnosticJournal) {
        val queue = Channel<DiagEvent>(128, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    }

    @Synchronized fun init(privateDir: File) {
        if (state != null) return
        val active = State(DiagnosticJournal(privateDir.resolve("diagnostics-v2"), BuildConfig.VERSION_NAME))
        state = active
        io.launch { for (event in active.queue) runCatching { active.journal.append(event) } }
        record(DiagEvent(DiagModule.APP, DiagPhase.START))
    }

    fun record(event: DiagEvent) { state?.queue?.trySend(event) }

    fun crash(error: Throwable) { state?.journal?.crash(error) }

    suspend fun sessions(): List<DiagSession> = withContext(Dispatchers.IO) { state?.journal?.sessions().orEmpty() }

    /** 实时读指定会话文件（带中文标注），不缓存快照。 */
    suspend fun readSession(fileName: String): String = withContext(Dispatchers.IO) { state?.journal?.read(fileName).orEmpty() }

    /** 兼容旧调用：读当前会话（带中文标注）。 */
    suspend fun snapshot(): String = withContext(Dispatchers.IO) { state?.journal?.snapshot().orEmpty() }

    fun failure(module: DiagModule, phase: DiagPhase, error: Throwable, startNanos: Long? = null) {
        val kind = diagError(error)
        if (kind != DiagError.CANCELLED) record(DiagEvent(module, phase, kind, elapsedMs = startNanos?.let(::elapsedDiag)))
    }

    fun network(module: DiagModule) = Interceptor { chain ->
        val start = System.nanoTime()
        val response = try { chain.proceed(chain.request()) } catch (error: java.io.IOException) {
            if (!chain.call().isCanceled()) failure(module, DiagPhase.NETWORK, error, start)
            throw error
        }
        record(DiagEvent.http(module, response.code, response.header("Content-Type"), elapsedDiag(start)))
        response
    }
}
