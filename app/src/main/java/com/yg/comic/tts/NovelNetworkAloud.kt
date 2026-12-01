package com.yg.comic.tts

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Main-confined playback for one chapter, with a fixed voice/configuration. */
internal class NovelNetworkAloud(
    parent: CoroutineScope,
    private val profile: TtsProfile,
    private val rate: Float,
    private val segments: List<String>,
    startIndex: Int,
    private val replay: MutableMap<String, AloudAudio>,
) {
    private val lifetime = Job(parent.coroutineContext[Job])
    private val scope = CoroutineScope(parent.coroutineContext + lifetime)
    private val provider = NetworkTtsRegistry.providerFor(profile)
    private val voice = profile.voice.ifBlank { provider.capabilities.defaultVoiceId }
    private val format = profile.format.takeIf { it in provider.capabilities.formats }
        ?: provider.capabilities.defaultFormat
    private val streaming = (provider as? OpenAiCompatTtsProvider)
        ?.takeIf { NetworkTtsRegistry.preset(profile.providerId).supportsStreaming }
    private val output = AndroidAloudPlayback(profile.volume)
    private val queue = NetworkAloudQueue(scope, startIndex, segments.size) { index ->
        val text = segments[index]
        replayAudio(text) ?: synthesize(text)
    }
    private var playback: Job? = null
    private var index = startIndex
    private var currentWhole: AloudAudio? = null

    fun play(onSegment: (Int) -> Unit, onChapterDone: () -> Unit, onFailure: (Int, String) -> Unit) {
        if (!lifetime.isActive || playback?.isActive == true) return
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                require(!provider.capabilities.requiresApiKey || profile.apiKey.isNotBlank()) { "未填写网络朗读 API Key" }
                while (queue.isCurrent(index)) {
                    currentCoroutineContext().ensureActive()
                    val text = segments[index]
                    onSegment(index)
                    val prepared = currentWhole ?: queue.take(index) ?: replayAudio(text)
                    // Start lookahead only after current audio starts; it never gates a cold start.
                    val onStarted: () -> Unit = { queue.refill() }
                    suspend fun playComplete(audio: AloudAudio) {
                        currentWhole = audio
                        output.playWhole(audio, onStarted)
                    }
                    val played = when {
                        prepared != null -> prepared.also { playComplete(it) }
                        streaming != null -> playAloudPcm(
                            output = output.pcmOutput(),
                            keepAudio = profile.cacheSegments >= 0,
                            receive = { emit ->
                                streaming.streamPcm(text, profile.apiKey, voice, rate, profile.style) { pcm ->
                                    withContext(Dispatchers.Main.immediate) { emit(pcm) }
                                }
                            },
                            playWhole = { playComplete(it) },
                            onPlaybackStarted = onStarted,
                        )
                        else -> synthesize(text).also { playComplete(it) }
                    }
                    currentCoroutineContext().ensureActive()
                    if (played != null) rememberPlayed(text, played)
                    currentWhole = null
                    index = queue.complete(index) ?: return@launch
                }
                finish()
                onChapterDone()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                com.yg.comic.diagnostics.AppDiagnostics.failure(com.yg.comic.diagnostics.DiagModule.TTS, com.yg.comic.diagnostics.DiagPhase.LOAD, e)
                segments.getOrNull(index)?.let { replay.remove(it) }
                finish()
                onFailure(index, "网络朗读失败（${e.message ?: "未收到可播放音频"}），已自动切回系统朗读")
            }
        }
        playback = job
        job.start()
    }

    fun pause() {
        queue.pauseRefill()
        playback?.cancel()
        playback = null
        output.stop()
    }

    fun close() {
        queue.close()
        lifetime.cancel()
        playback = null
        currentWhole = null
        output.stop()
    }

    private fun finish() {
        queue.close()
        currentWhole = null
        output.stop()
        lifetime.complete()
    }

    private suspend fun synthesize(text: String): AloudAudio = describeAloudAudio(
        provider.synthesize(text, profile.apiKey, voice, rate, profile.style, format).bytes,
        text,
        rate,
    )

    private fun replayAudio(text: String): AloudAudio? =
        if (profile.cacheSegments < 0) null else replay[text]

    private fun rememberPlayed(text: String, audio: AloudAudio) {
        val limit = profile.cacheSegments
        if (limit < 0) return
        replay[text] = audio
        if (limit > 0) {
            while (replay.size > limit) replay.remove(replay.keys.first())
        }
    }
}
