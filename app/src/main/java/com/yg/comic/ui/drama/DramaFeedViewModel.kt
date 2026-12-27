package com.yg.comic.ui.drama

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yg.comic.source.hongguo.DramaCard
import com.yg.comic.source.hongguo.HongguoDramaProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class DramaFeedUiState(
    val categoryKey: String = "home",
    val books: List<DramaCard> = emptyList(),
    val page: Int = 0,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val hasMore: Boolean = true,
    val error: String = "",
    val appendError: String = "",
)

/** 首页短剧推荐流：分类切换 + 分页到底自动加载。 */
class DramaFeedViewModel : ViewModel() {
    private val _state = MutableStateFlow(DramaFeedUiState())
    val state: StateFlow<DramaFeedUiState> = _state.asStateFlow()
    private var job: Job? = null

    fun loadIfEmpty() {
        if (_state.value.books.isEmpty() && !_state.value.loading) load("home", force = false)
    }

    fun load(categoryKey: String, force: Boolean = false) {
        val cur = _state.value
        val key = categoryKey.ifBlank { "home" }
        if (!force && cur.categoryKey == key && cur.books.isNotEmpty()) return
        job?.cancel()
        _state.value = DramaFeedUiState(categoryKey = key, loading = true, hasMore = key != "home")
        job = viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching { HongguoDramaProvider.loadFeed(key, 0) }
            result.onSuccess { list ->
                _state.value = _state.value.copy(
                    books = list.distinctBy { it.seriesId },
                    page = 0,
                    loading = false,
                    hasMore = key != "home" && list.isNotEmpty(),
                    error = if (list.isEmpty()) "短剧加载为空，稍后重试" else "",
                )
            }.onFailure { e ->
                _state.value = _state.value.copy(
                    books = emptyList(),
                    loading = false,
                    hasMore = false,
                    error = "短剧加载失败：${e.message ?: "网络异常"}",
                )
            }
        }
    }

    fun loadMore() {
        val cur = _state.value
        if (cur.loading || cur.loadingMore || !cur.hasMore || cur.categoryKey == "home") return
        job = viewModelScope.launch(Dispatchers.IO) {
            _state.value = _state.value.copy(loadingMore = true, appendError = "")
            val nextPage = cur.page + 1
            val result = runCatching { HongguoDramaProvider.loadFeed(cur.categoryKey, nextPage) }
            result.onSuccess { more ->
                val merged = (cur.books + more).distinctBy { it.seriesId }
                val added = merged.size > cur.books.size
                _state.value = _state.value.copy(
                    books = merged,
                    page = nextPage,
                    loadingMore = false,
                    hasMore = added && more.isNotEmpty(),
                )
            }.onFailure {
                _state.value = _state.value.copy(
                    loadingMore = false,
                    appendError = "加载更多失败，点此重试",
                )
            }
        }
    }

    fun refresh() = load(_state.value.categoryKey, force = true)
}