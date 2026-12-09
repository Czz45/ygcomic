package com.yg.comic.anime

import android.app.Application
import androidx.annotation.MainThread
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.yg.comic.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class KazumiUiState(
    val summary: KazumiSummary = KazumiSummary(),
    val selected: KazumiRepository? = null,
    val preview: KazumiPreview? = null,
    val unsupportedItems: Set<Triple<String, String, String>> = emptySet(),
    val busy: Boolean = false,
    @StringRes val problem: Int? = null,
)

@MainThread
internal class KazumiViewModel(app: Application) : AndroidViewModel(app) {
    private val store = KazumiStore.from(app)
    private val _state = MutableStateFlow(KazumiUiState())
    val state = _state.asStateFlow()

    init { reloadLocal() }

    fun reloadLocal() = run { current -> current.copy(summary = io { store.summary() }) }

    fun openRepository(repository: KazumiRepository) {
        if (_state.value.busy) return
        _state.update { current ->
            current.copy(selected = repository, preview = current.preview?.takeIf { it.repository == repository })
        }
        run { current -> current.copy(preview = io { store.preview(repository.url) }) }
    }

    fun refresh() { _state.value.selected?.let(::openRepository) }

    fun addRepository(url: String) = run { current ->
        val added = io { store.add(url) }
        current.copy(summary = added.summary, selected = added.preview?.repository, preview = added.preview)
    }

    fun install(item: KazumiItem) {
        val repository = _state.value.preview?.repository ?: return
        run(rejected = Triple(repository.url, item.name, item.version)) { current ->
            current.copy(summary = io { store.install(repository.url, item) })
        }
    }

    fun setEnabled(id: String, enabled: Boolean) = run { current ->
        current.copy(summary = io { store.setEnabled(id, enabled) })
    }

    fun remove(id: String) = run { current -> current.copy(summary = io { store.remove(id) }) }

    fun clearProblem() { _state.update { it.copy(problem = null) } }

    private fun run(
        rejected: Triple<String, String, String>? = null,
        action: suspend (KazumiUiState) -> KazumiUiState,
    ) {
        if (_state.value.busy) return
        val current = _state.value.copy(busy = true, problem = null)
        _state.value = current
        viewModelScope.launch {
            try {
                _state.value = action(current).copy(busy = false)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val code = (error as? AnimeEngineException)?.code
                val knownUnsupported = code == "kazumi_unsupported_rule" || code == "kazumi_unsupported_selector"
                _state.update {
                    it.copy(
                        busy = false,
                        problem = message(code),
                        unsupportedItems = if (knownUnsupported && rejected != null) it.unsupportedItems + rejected else it.unsupportedItems,
                    )
                }
            }
        }
    }

    private suspend fun <T> io(action: () -> T): T = withContext(Dispatchers.IO) { action() }

    @StringRes
    private fun message(code: String?): Int = when (code) {
        "native_unavailable", "native_failure" -> R.string.anime_engine_unavailable
        "kazumi_invalid_url", "kazumi_invalid_index_url" -> R.string.kazumi_invalid_url
        "kazumi_duplicate_repository" -> R.string.kazumi_duplicate_repository
        "kazumi_already_installed" -> R.string.kazumi_already_installed
        "kazumi_invalid_index", "kazumi_index_too_large", "kazumi_response_too_large" -> R.string.kazumi_invalid_index
        "kazumi_invalid_rule", "kazumi_rule_mismatch", "kazumi_rule_too_large" -> R.string.kazumi_invalid_rule
        "kazumi_unsupported_rule", "kazumi_unsupported_selector" -> R.string.kazumi_unsupported_rule
        "kazumi_active_limit" -> R.string.kazumi_active_limit
        "kazumi_install_limit", "kazumi_repository_limit" -> R.string.kazumi_list_limit
        "kazumi_invalid_registry" -> R.string.kazumi_invalid_registry
        "kazumi_storage_failed" -> R.string.kazumi_storage_failed
        "kazumi_access_restricted" -> R.string.kazumi_access_restricted
        "kazumi_unknown_rule", "kazumi_unknown_repository" -> R.string.kazumi_unavailable
        else -> R.string.kazumi_network_failed
    }
}
