package com.yg.comic.ui.drama

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yg.comic.source.hongguo.DramaCard
import com.yg.comic.source.hongguo.HongguoDramaProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class DramaSearchUiState(
    val keyword: String = "",
    val books: List<DramaCard> = emptyList(),
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val hasMore: Boolean = false,
    val error: String = "",
    val appendError: String = "",
)

/** 短剧搜索页：openhongguo 关键词搜索 + 游标翻页 + 缺失封面/热度异步补全。 */
class DramaSearchViewModel : ViewModel() {
    private val _state = MutableStateFlow(DramaSearchUiState())
    val state: StateFlow<DramaSearchUiState> = _state.asStateFlow()

    private var searchJob: Job? = null
    private var loadMoreJob: Job? = null
    private var enrichJob: Job? = null
    private var gen = 0
    private var nextCursor = ""
    private val enrichedIds = HashSet<String>()

    fun search(rawKeyword: String) {
        val keyword = rawKeyword.trim()
        if (keyword.isBlank()) return
        gen++
        val token = gen
        searchJob?.cancel()
        loadMoreJob?.cancel()
        enrichJob?.cancel()
        nextCursor = ""
        enrichedIds.clear()
        _state.value = DramaSearchUiState(keyword = keyword, loading = true)
        searchJob = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { HongguoDramaProvider.search(keyword, null) }
            }
            if (token != gen) return@launch
            result.onSuccess { page ->
                nextCursor = page.nextCursor
                val fresh = page.items.distinctBy { it.seriesId }
                _state.value = DramaSearchUiState(
                    keyword = keyword,
                    books = fresh,
                    loading = false,
                    hasMore = page.hasMore && fresh.isNotEmpty(),
                )
                enrichMissing(token, fresh)
            }.onFailure { e ->
                _state.value = DramaSearchUiState(
                    keyword = keyword,
                    loading = false,
                    error = "搜索失败：${e.message ?: "网络异常"}",
                )
            }
        }
    }

    fun loadMore() {
        val cur = _state.value
        if (cur.loading || cur.loadingMore || !cur.hasMore || nextCursor.isBlank()) return
        val token = gen
        loadMoreJob?.cancel()
        loadMoreJob = viewModelScope.launch {
            _state.value = _state.value.copy(loadingMore = true, appendError = "")
            val result = withContext(Dispatchers.IO) {
                runCatching { HongguoDramaProvider.search(cur.keyword, nextCursor) }
            }
            if (token != gen) return@launch
            result.onSuccess { page ->
                val existing = _state.value.books.map { it.seriesId }.toSet()
                val fresh = page.items.filter { it.seriesId !in existing }
                nextCursor = page.nextCursor
                val merged = (_state.value.books + fresh).distinctBy { it.seriesId }
                _state.value = _state.value.copy(
                    books = merged,
                    loadingMore = false,
                    // 匿名搜索接口跨页会大量重复；某页没有新剧就停止追页，避免无限“加载更多”
                    hasMore = page.hasMore && fresh.isNotEmpty(),
                )
                enrichMissing(token, fresh)
            }.onFailure {
                _state.value = _state.value.copy(
                    loadingMore = false,
                    appendError = "加载更多失败，点此重试",
                )
            }
        }
    }

    fun retry() {
        val cur = _state.value
        if (cur.keyword.isBlank()) return
        if (cur.books.isEmpty()) {
            search(cur.keyword)
        } else {
            _state.value = _state.value.copy(appendError = "")
            loadMore()
        }
    }

    /** 搜索摘要常缺封面/热度，按批并发拉轻量详情回填，不阻塞首屏结果展示。 */
    private fun enrichMissing(token: Int, cards: List<DramaCard>) {
        val targets = cards.map { it.seriesId }.filter { it.isNotBlank() && enrichedIds.add(it) }
        if (targets.isEmpty()) return
        val job = viewModelScope.launch {
            targets.chunked(6).forEach { chunk ->
                if (token != gen) return@launch
                val results = withContext(Dispatchers.IO) {
                    coroutineScope {
                        chunk.map { id ->
                            async {
                                id to runCatching { HongguoDramaProvider.enrichCard(id) }.getOrNull()
                            }
                        }.awaitAll()
                    }
                }
                if (token != gen) return@launch
                val map = results.mapNotNull { (id, card) -> card?.let { id to it } }.toMap()
                if (map.isEmpty()) return@forEach
                _state.value = _state.value.copy(
                    books = _state.value.books.map { old ->
                        val rich = map[old.seriesId] ?: return@map old
                        old.copy(
                            title = rich.title.ifBlank { old.title },
                            cover = rich.cover.ifBlank { old.cover },
                            intro = rich.intro.ifBlank { old.intro },
                            tags = rich.tags.ifEmpty { old.tags },
                            episodeCount = rich.episodeCount.coerceAtLeast(old.episodeCount),
                            episodeText = rich.episodeText.ifBlank { old.episodeText },
                            heatText = rich.heatText.ifBlank { old.heatText },
                        )
                    },
                )
            }
        }
        enrichJob = job
    }
}