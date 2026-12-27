package com.yg.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.yg.desktop.data.LibraryStore
import com.yg.desktop.data.NovelRepository
import com.yg.desktop.data.SourceRepository
import com.yg.desktop.model.BookSource
import com.yg.desktop.model.Chapter
import com.yg.desktop.model.ChapterContent
import com.yg.desktop.model.LibraryData
import com.yg.desktop.model.LocalTrack
import com.yg.desktop.model.SearchResult
import com.yg.desktop.model.ShelfBook
import com.yg.desktop.music.LocalMusicScanner
import com.yg.desktop.music.MusicPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

sealed interface Screen {
    data object Library : Screen
    data object Search : Screen
    data object Music : Screen
    data object Settings : Screen
    data object About : Screen
    data object Reader : Screen
}

enum class LibraryTab(val label: String) {
    ALL("全部"),
    NOVEL("小说"),
    MUSIC("音乐"),
}

class AppState(private val scope: CoroutineScope) {
    val sources: List<BookSource> = SourceRepository.loadBundled()

    val books = mutableStateListOf<ShelfBook>()
    val tracks = mutableStateListOf<LocalTrack>()
    val player = MusicPlayer(scope)

    var screen by mutableStateOf<Screen>(Screen.Library)
    var libraryTab by mutableStateOf(LibraryTab.ALL)

    var toast by mutableStateOf<String?>(null)
        private set
    private var toastJob: Job? = null

    // Search
    var searchQuery by mutableStateOf("")
    var searchSourceUrl by mutableStateOf("all")
    val searchResults = mutableStateListOf<SearchResult>()
    var searching by mutableStateOf(false)
        private set
    var searchError by mutableStateOf<String?>(null)
        private set
    var searchSummary by mutableStateOf("")
        private set
    var openingBook by mutableStateOf(false)
        private set
    private var searchJob: Job? = null

    // Reader
    var readerBook by mutableStateOf<ShelfBook?>(null)
        private set
    var readerChapters by mutableStateOf<List<Chapter>>(emptyList())
        private set
    var readerChapterIndex by mutableStateOf(0)
        private set
    var readerContent by mutableStateOf<ChapterContent?>(null)
        private set
    var readerLoading by mutableStateOf(false)
        private set
    var readerError by mutableStateOf<String?>(null)
        private set
    var readerFontSize by mutableStateOf(18f)
        private set
    private var readerJob: Job? = null

    init {
        val data = LibraryStore.load()
        books.addAll(data.books)
        tracks.addAll(data.tracks)
        player.onTrackEnded = {
            scope.launch { nextTrack() }
        }
    }

    fun navigate(target: Screen) {
        if (target == Screen.Reader) return
        screen = target
    }

    fun showToast(message: String) {
        toast = message
        toastJob?.cancel()
        toastJob = scope.launch {
            delay(2800)
            if (toast == message) toast = null
        }
    }

    fun persist() {
        LibraryStore.save(LibraryData(books = books.toList(), tracks = tracks.toList()))
    }

    // ---------------------------------------------------------------- library

    private fun updateBook(book: ShelfBook) {
        val index = books.indexOfFirst { it.id == book.id }
        if (index >= 0) books[index] = book else books.add(0, book)
        persist()
    }

    fun removeBook(book: ShelfBook) {
        books.removeAll { it.id == book.id }
        persist()
        showToast("已从资源库移除《${book.title}》")
    }

    // ---------------------------------------------------------------- search

    fun runSearch(queryOverride: String? = null) {
        val query = (queryOverride ?: searchQuery).trim()
        if (query.isBlank()) {
            showToast("请输入书名或作者")
            return
        }
        searchQuery = query
        searchJob?.cancel()
        searching = true
        searchError = null
        searchSummary = ""
        searchResults.clear()
        searchJob = scope.launch {
            val selected = if (searchSourceUrl == "all") sources else sources.filter { it.url == searchSourceUrl }
            if (selected.isEmpty()) {
                searching = false
                searchError = "没有可用书源"
                return@launch
            }
            val started = System.currentTimeMillis()
            val outcomes = selected.map { source ->
                async(Dispatchers.IO) { source to searchOne(source, query) }
            }.awaitAll()
            outcomes.forEach { (_, result) ->
                result.onSuccess { searchResults.addAll(it) }
            }
            val failures = outcomes.mapNotNull { (source, result) ->
                result.exceptionOrNull()?.let { "${source.name}: ${it.message ?: "失败"}" }
            }
            val successCount = outcomes.count { it.second.isSuccess }
            val elapsed = (System.currentTimeMillis() - started) / 1000.0
            if (searchResults.isNotEmpty()) {
                searchSummary = "找到 ${searchResults.size} 条结果 · $successCount/${selected.size} 个书源可用 · ${"%.1f".format(elapsed)}s"
            }
            searchError = when {
                searchResults.isNotEmpty() -> null
                failures.isEmpty() -> "没有找到相关书籍，换个关键词试试"
                failures.size == selected.size -> "搜索失败：${failures.first()}"
                else -> "没有找到相关书籍（部分书源失败：${failures.first()}）"
            }
            searching = false
        }
    }

    private suspend fun searchOne(source: BookSource, query: String): Result<List<SearchResult>> {
        return try {
            Result.success(NovelRepository.search(source, query, 1))
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    fun openSearchResult(result: SearchResult) {
        if (openingBook) return
        val source = sources.firstOrNull { it.url == result.sourceUrl }
            ?: sources.firstOrNull { it.name == result.sourceName }
        if (source == null) {
            showToast("找不到对应书源：${result.sourceName}")
            return
        }
        openingBook = true
        scope.launch {
            try {
                val detail = NovelRepository.detail(source, result.bookUrl)
                val existing = books.firstOrNull { it.sourceUrl == source.url && it.bookUrl == result.bookUrl }
                val book = existing?.copy(
                    title = detail.name.ifBlank { result.name },
                    author = detail.author.ifBlank { result.author },
                    intro = detail.intro.ifBlank { result.intro },
                    coverUrl = detail.coverUrl.ifBlank { result.coverUrl },
                    kind = detail.kind.ifBlank { result.kind },
                    lastChapter = detail.lastChapter.ifBlank { result.lastChapter },
                    tocUrl = detail.tocUrl.ifBlank { result.bookUrl },
                ) ?: ShelfBook(
                    id = "book:${source.url}:${result.bookUrl}",
                    title = detail.name.ifBlank { result.name },
                    author = detail.author.ifBlank { result.author },
                    intro = detail.intro.ifBlank { result.intro },
                    coverUrl = detail.coverUrl.ifBlank { result.coverUrl },
                    kind = detail.kind.ifBlank { result.kind },
                    bookUrl = result.bookUrl,
                    tocUrl = detail.tocUrl.ifBlank { result.bookUrl },
                    sourceUrl = source.url,
                    sourceName = source.name,
                    lastChapter = detail.lastChapter.ifBlank { result.lastChapter },
                    addedAt = System.currentTimeMillis(),
                )
                updateBook(book)
                openReader(book)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                showToast("打开失败：${t.message ?: "未知错误"}")
            } finally {
                openingBook = false
            }
        }
    }

    // ---------------------------------------------------------------- reader

    private fun findSource(url: String): BookSource? = sources.firstOrNull { it.url == url }

    fun openReader(book: ShelfBook) {
        readerJob?.cancel()
        readerBook = book
        readerChapters = emptyList()
        readerContent = null
        readerError = null
        readerLoading = true
        readerChapterIndex = book.chapterIndex.coerceAtLeast(0)
        screen = Screen.Reader
        readerJob = scope.launch { loadReader(book) }
    }

    private suspend fun loadReader(initial: ShelfBook) {
        readerLoading = true
        readerError = null
        try {
            val source = findSource(initial.sourceUrl) ?: error("书源不存在，可能来自旧版本")
            var book = initial
            if (book.tocUrl.isBlank()) {
                val detail = NovelRepository.detail(source, book.bookUrl)
                book = book.copy(
                    tocUrl = detail.tocUrl.ifBlank { book.bookUrl },
                    coverUrl = book.coverUrl.ifBlank { detail.coverUrl },
                    intro = book.intro.ifBlank { detail.intro },
                )
                updateBook(book)
            }
            val chapters = NovelRepository.toc(source, book.tocUrl)
            if (chapters.isEmpty()) error("目录为空，可能该源规则失效或站点限制了访问")
            readerChapters = chapters
            val index = book.chapterIndex.coerceIn(0, chapters.lastIndex)
            readerChapterIndex = index
            loadChapterContent(source, book, chapters, index)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            readerError = t.message ?: "加载失败"
            readerLoading = false
        }
    }

    private suspend fun loadChapterContent(
        source: BookSource,
        book: ShelfBook,
        chapters: List<Chapter>,
        index: Int,
    ) {
        readerLoading = true
        readerError = null
        val chapter = chapters[index]
        try {
            val content = NovelRepository.content(source, chapter.url)
            readerContent = content
            val updated = book.copy(chapterIndex = index, chapterTitle = chapter.title)
            readerBook = updated
            updateBook(updated)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            readerError = t.message ?: "正文加载失败"
        } finally {
            readerLoading = false
        }
    }

    fun openChapter(index: Int) {
        val book = readerBook ?: return
        val chapters = readerChapters
        if (index !in chapters.indices) return
        val source = findSource(book.sourceUrl)
        if (source == null) {
            readerError = "书源不存在"
            return
        }
        readerJob?.cancel()
        readerChapterIndex = index
        readerJob = scope.launch { loadChapterContent(source, book, chapters, index) }
    }

    fun previousChapter() = openChapter(readerChapterIndex - 1)

    fun nextChapter() = openChapter(readerChapterIndex + 1)

    fun retryReader() {
        val book = readerBook ?: return
        readerJob?.cancel()
        readerLoading = true
        readerError = null
        if (readerChapters.isEmpty()) {
            readerJob = scope.launch { loadReader(book) }
        } else {
            val source = findSource(book.sourceUrl)
            if (source == null) {
                readerError = "书源不存在"
                readerLoading = false
            } else {
                val index = readerChapterIndex.coerceIn(0, readerChapters.lastIndex)
                readerJob = scope.launch { loadChapterContent(source, book, readerChapters, index) }
            }
        }
    }

    fun closeReader() {
        readerJob?.cancel()
        screen = Screen.Library
        readerBook = null
        readerChapterIndex = 0
        readerContent = null
        readerChapters = emptyList()
        readerError = null
        readerLoading = false
    }

    fun increaseFont() {
        readerFontSize = (readerFontSize + 1f).coerceAtMost(28f)
    }

    fun decreaseFont() {
        readerFontSize = (readerFontSize - 1f).coerceAtLeast(14f)
    }

    // ---------------------------------------------------------------- music

    fun importMusicFolder(folder: File) {
        scope.launch {
            val scanned = withContext(Dispatchers.IO) { LocalMusicScanner.scanFolder(folder) }
            if (scanned.isEmpty()) {
                showToast("文件夹里没有找到支持的音频文件")
                return@launch
            }
            val existing = tracks.map { it.path }.toSet()
            val fresh = scanned.filter { it.path !in existing }
            tracks.addAll(fresh)
            persist()
            showToast(if (fresh.isEmpty()) "这些歌曲已经在曲库里了" else "已导入 ${fresh.size} 首歌曲")
        }
    }

    fun removeTrack(track: LocalTrack) {
        if (player.currentTrack?.path == track.path) player.stop()
        tracks.removeAll { it.path == track.path }
        persist()
        showToast("已从曲库移除《${track.title}》")
    }

    fun playOrToggle(track: LocalTrack) {
        val current = player.currentTrack
        if (current?.path == track.path && player.error == null) {
            player.togglePlay()
        } else {
            player.play(track)
        }
    }

    fun togglePlay() {
        if (player.currentTrack == null) {
            tracks.firstOrNull()?.let { player.play(it) }
        } else {
            player.togglePlay()
        }
    }

    fun nextTrack() {
        val list = tracks
        if (list.isEmpty()) {
            player.stop()
            return
        }
        val current = player.currentTrack
        val index = list.indexOfFirst { it.path == current?.path }
        val next = if (index < 0) list.first() else list[(index + 1) % list.size]
        player.play(next)
    }

    fun previousTrack() {
        val list = tracks
        if (list.isEmpty()) return
        val current = player.currentTrack
        val index = list.indexOfFirst { it.path == current?.path }
        val prev = if (index <= 0) list.last() else list[index - 1]
        player.play(prev)
    }

    fun dispose() {
        persist()
        player.stop()
    }
}