package com.yg.comic.anime

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.annotation.MainThread
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.yg.comic.R
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlin.coroutines.coroutineContext

internal data class AnimeUiState(
    val busy: Boolean = true,
    val sourceCount: Int = 0,
    val enabledRuleCount: Int = 0,
    val report: AnimeResult? = null,
    val show: AnimeShow? = null,
    val episode: AnimeEpisode? = null,
    val history: AnimeHistory = AnimeHistory(),
    val attempt: AnimeAttempt? = null,
    val resolvingEpisode: Boolean = false,
    @StringRes val problem: Int? = null,
    @StringRes val playMessage: Int? = null,
) {
    val hasSources get() = sourceCount > 0 || enabledRuleCount > 0
}

/** Network/catalog IO runs off main. Player callbacks and history mutations stay ordered on main. */
@MainThread
internal class AnimeViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("anime_engine", Context.MODE_PRIVATE)
    private val engine = AnimeEngine()
    private val rules = KazumiStore.from(app, engine)
    private val session = AnimePlaybackSession()
    private val _state = MutableStateFlow(AnimeUiState())
    val state = _state.asStateFlow()

    private var config: AnimeConfig? = null
    private var knownRules: JsonObject? = null
    private var locateJob: Job? = null
    private var resolveJob: Job? = null
    private var playhead: Pair<Long, () -> Long>? = null

    init {
        operation(R.string.anime_invalid_config) {
            _state.update { it.copy(history = AnimeEngine.loadHistory(prefs.getString(HISTORY, null))) }
            val saved = prefs.getString(CONFIG, null) ?: return@operation
            val loaded = withContext(Dispatchers.IO) { engine.validate(saved) }
            config = loaded
            _state.update { it.copy(sourceCount = loaded.sourceCount) }
        }
    }

    fun importSources(uri: Uri) {
        if (_state.value.busy) return
        operation(R.string.anime_invalid_config) {
            val current = config
            val next = withContext(Dispatchers.IO) { engine.importSources(current, readConfigFile(uri)) }
            closePlayer()
            prefs.edit().putString(CONFIG, next.payload.toString()).apply()
            config = next
            _state.update { it.copy(sourceCount = next.sourceCount, report = null, show = null) }
        }
    }

    fun refreshHistory() {
        val history = AnimeEngine.loadHistory(prefs.getString(HISTORY, null))
        _state.update { it.copy(history = history) }
    }

    suspend fun refreshRules() {
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val snapshot = rules.snapshot()
                snapshot to (snapshot?.let { engine.kazumiSummary(it).enabledCount } ?: 0)
            }
        }
        val (snapshot, count) = result.getOrNull() ?: run {
            _state.update { it.copy(problem = R.string.kazumi_invalid_registry, enabledRuleCount = 0) }
            return
        }
        if (knownRules == snapshot && _state.value.enabledRuleCount == count) return
        knownRules = snapshot
        _state.update { current ->
            current.copy(
                enabledRuleCount = count,
                report = null,
                show = current.show?.takeUnless { it.key.startsWith("kazumi:") },
            )
        }
    }

    fun openSavedShow(key: String) {
        if (_state.value.busy) return
        val activeConfig = config
        locateJob = operation(R.string.anime_shelf_unavailable) {
            val report = withContext(Dispatchers.IO) {
                val registry = if (key.startsWith("kazumi:")) rules.snapshot() else null
                engine.locateShow(activeConfig, key, registry)
            }
            val show = report.shows.singleOrNull { it.key == key }
                ?: throw AnimeEngineException("missing_saved_show")
            selectShow(show)
        }
    }

    fun search(query: String) {
        if (_state.value.busy || !_state.value.hasSources || query.isBlank()) return
        val activeConfig = config
        locateJob = operation(R.string.anime_search_failed) {
            val report = withContext(Dispatchers.IO) {
                val registry = if (_state.value.enabledRuleCount > 0) rules.snapshot() else null
                engine.search(activeConfig, query, registry)
            }
            _state.update { it.copy(report = report, show = null) }
        }
    }

    fun chooseShow(show: AnimeShow) {
        if (_state.value.busy) return
        if (show.key.startsWith("kazumi:")) openSavedShow(show.key) else selectShow(show)
    }

    fun selectShow(show: AnimeShow?) {
        closePlayer()
        _state.update { it.copy(show = show, problem = null) }
    }

    fun resume(entry: AnimeResume) {
        val activeConfig = config
        if (_state.value.busy) return
        _state.value.report?.shows?.firstOrNull { show -> show.episodes.any { it.key == entry.episodeKey } }
            ?.let { show ->
                selectShow(show)
                play(show.episodes.first { it.key == entry.episodeKey })
                return
            }
        locateJob = operation(R.string.anime_resume_unavailable) {
            val report = withContext(Dispatchers.IO) {
                val registry = if (entry.episodeKey.startsWith("kazumi:")) rules.snapshot() else null
                engine.locate(activeConfig, entry.episodeKey, registry)
            }
            val show = report.shows.firstOrNull { it.key == entry.showKey }
            val episode = show?.episodes?.firstOrNull { it.key == entry.episodeKey }
            if (episode == null) {
                _state.update { it.copy(problem = R.string.anime_resume_unavailable) }
            } else {
                selectShow(show)
                play(episode)
            }
        }
    }

    fun play(episode: AnimeEpisode) {
        closePlayer()
        session.select(episode.key)
        _state.update { it.copy(episode = episode, problem = null) }
        prepareEpisode(episode, session.options())
    }

    private fun prepareEpisode(episode: AnimeEpisode, options: AnimePlanOptions) {
        if (episode.variants.none { it.pageUrl != null }) {
            openAttempt(episode, options)
            return
        }
        resolveJob?.cancel()
        _state.update { it.copy(resolvingEpisode = true, playMessage = R.string.anime_loading_video) }
        resolveJob = viewModelScope.launch {
            try {
                val resolved = withContext(Dispatchers.IO) { engine.resolveKazumi(rules.snapshot(), episode) }
                if (_state.value.episode?.key == episode.key) {
                    openAttempt(resolved, options)
                    _state.update { it.copy(resolvingEpisode = false) }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _state.update {
                    it.copy(resolvingEpisode = false, playMessage = when ((error as? AnimeEngineException)?.code) {
                        "kazumi_unsupported_media" -> R.string.kazumi_unsupported_media
                        "kazumi_rule_disabled_or_missing" -> R.string.kazumi_disabled
                        "kazumi_access_restricted" -> R.string.kazumi_access_restricted
                        else -> R.string.kazumi_network_failed
                    })
                }
            }
        }
    }

    fun switchSource(sourceId: String) {
        val current = _state.value
        val episode = current.episode ?: return
        if (sourceId == current.attempt?.target?.sourceId) return
        saveActive()
        openAttempt(episode, session.options(sourceId))
    }

    fun retry() {
        val episode = _state.value.episode ?: return
        prepareEpisode(episode, session.retry())
    }

    fun attach(token: Long, currentPosition: () -> Long) {
        if (_state.value.attempt?.token == token) playhead = token to currentPosition
    }

    fun detach(token: Long, position: Long) {
        checkpoint(token, position)
        if (playhead?.first == token) playhead = null
    }

    fun firstFrame(token: Long, position: Long) {
        val checkpoint = session.firstFrame(token, position) ?: return
        save(checkpoint)
        _state.update { it.copy(playMessage = null) }
    }

    fun checkpoint(token: Long, position: Long) {
        session.checkpoint(token, position)?.let(::save)
    }

    fun fail(token: Long, position: Long) {
        val current = _state.value
        val episode = current.episode ?: return
        if (current.attempt?.token != token) return
        checkpoint(token, position)
        val retry = session.fail(token, position) ?: return
        openAttempt(episode, retry, R.string.anime_switching_source)
    }

    fun closePlayer() {
        resolveJob?.cancel()
        resolveJob = null
        saveActive()
        playhead = null
        session.select(null)
        _state.update { it.copy(episode = null, attempt = null, playMessage = null, resolvingEpisode = false) }
    }

    fun leavePane() {
        locateJob?.cancel()
        closePlayer()
    }

    private fun openAttempt(episode: AnimeEpisode, options: AnimePlanOptions, @StringRes message: Int? = null) {
        try {
            val target = engine.plan(episode, _state.value.history, options)
            val attempt = session.start(target) ?: throw AnimeEngineException("invalid_episode_key")
            _state.update { it.copy(attempt = attempt, playMessage = message ?: R.string.anime_loading_video) }
        } catch (error: AnimeEngineException) {
            // A failed manual selection must not tear down a valid existing player.
            val keep = options.manualSource != null && _state.value.attempt != null
            if (!keep) playhead = null
            _state.update {
                it.copy(
                    attempt = if (keep) it.attempt else null,
                    playMessage = if (error.code == "no_matching_episode") R.string.anime_no_playable_source
                    else R.string.anime_engine_unavailable,
                )
            }
        }
    }

    private fun saveActive() {
        val (token, readPosition) = playhead ?: return
        checkpoint(token, readPosition())
    }

    private fun save(checkpoint: AnimeCheckpoint) {
        val current = _state.value
        val episode = current.episode?.takeIf { it.key == checkpoint.episodeKey } ?: return
        val previous = current.history.entries.firstOrNull()
        if (previous?.episodeKey == episode.key && previous.sourceId == checkpoint.sourceId &&
            previous.positionMs == checkpoint.positionMs
        ) return
        try {
            val updated = engine.record(episode, current.history, checkpoint)
            prefs.edit().putString(HISTORY, AnimeEngine.serializeHistory(updated)).apply()
            _state.update { it.copy(history = updated) }
        } catch (_: AnimeEngineException) {
            // Playback continues even if the progress bridge fails.
        }
    }

    private fun operation(@StringRes onError: Int, work: suspend () -> Unit): Job = viewModelScope.launch {
        _state.update { it.copy(busy = true, problem = null) }
        try {
            work()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            _state.update {
                it.copy(problem = when ((error as? AnimeEngineException)?.code) {
                    "native_unavailable" -> R.string.anime_engine_unavailable
                    "too_many_sources" -> R.string.anime_source_limit
                    else -> onError
                })
            }
        } finally {
            _state.update { it.copy(busy = false) }
        }
    }

    private suspend fun readConfigFile(uri: Uri): String {
        val input = getApplication<Application>().contentResolver.openInputStream(uri)
            ?: throw IOException("missing config")
        return input.use { stream ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                coroutineContext.ensureActive()
                val read = stream.read(buffer)
                if (read < 0) break
                if (output.size() + read > 2 * 1024 * 1024) throw IOException("oversized config")
                output.write(buffer, 0, read)
            }
            output.toByteArray().decodeToString(throwOnInvalidSequence = true)
        }
    }

    private companion object {
        const val CONFIG = "source_config"
        const val HISTORY = "history"
    }
}
