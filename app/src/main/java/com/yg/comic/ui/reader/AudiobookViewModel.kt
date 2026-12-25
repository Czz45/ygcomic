package com.yg.comic.ui.reader

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yg.comic.data.BookRepository
import com.yg.comic.data.SettingsStore
import com.yg.comic.model.ReadProgress
import com.yg.comic.source.SourceOrigin
import com.yg.comic.source.SourceRepository
import com.yg.comic.ui.detail.SharedTempRead
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

/** 听书目录项：章名 + 章节 URL（取音频直链用） */
data class AudioChapter(
    val title: String,
    val url: String,
    val isVolume: Boolean = false,
)

/**
 * 听书播放器 ViewModel（听书源 bookSourceType=1 的 AUDIOBOOK 书）。
 *
 * 只负责目录加载、进度存取和提前预取；真正的按章解析/下载/切章交给
 * AudiobookPlayback + MusicController，避免"切章时地址还没解析完就去播放"的竞态。
 */
class AudiobookViewModel(
    private val repo: BookRepository,
    private val store: SettingsStore,
    private val bookId: Long,
) : ViewModel() {

    val queueTag: String
        get() = if (bookId >= 0L) AudiobookPlayback.queueTag(bookId)
        else "audiobook:temp:${bookUrl.hashCode()}"

    private val originJson = Json { ignoreUnknownKeys = true }

    private val _title = MutableStateFlow("")
    val title: StateFlow<String> = _title.asStateFlow()

    private val _chapters = MutableStateFlow<List<AudioChapter>>(emptyList())
    val chapters: StateFlow<List<AudioChapter>> = _chapters.asStateFlow()

    private val _loaded = MutableStateFlow(false)
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()

    private val _status = MutableStateFlow("正在获取目录…")
    val status: StateFlow<String> = _status.asStateFlow()

    /** 当前章节（目录下标）；实际播放中会跟随 MusicController.index 同步 */
    private val _currentChapter = MutableStateFlow(0)
    val currentChapter: StateFlow<Int> = _currentChapter.asStateFlow()

    /** 上次听到的章内进度（毫秒），首次装队列时用来恢复播放位置 */
    private val _startPositionMs = MutableStateFlow(0L)
    val startPositionMs: StateFlow<Long> = _startPositionMs.asStateFlow()

    /** 封面（本地路径或 http URL；Coil 都吃）。空串=无封面，界面画一个占位块。 */
    private val _coverUrl = MutableStateFlow("")
    val coverUrl: StateFlow<String> = _coverUrl.asStateFlow()

    /** 作者（临时阅读时书源详情带的 author；上架书没存 author，回落到书源名） */
    private val _author = MutableStateFlow("")
    val author: StateFlow<String> = _author.asStateFlow()

    private var sourceJson: String = ""
    private var bookUrl: String = ""
    private var contentKey: String = ""
    private var origins: List<SourceOrigin> = emptyList()

    /** 进度落库（只在 bookId>=0 时写） */
    fun saveProgress(chapterIndex: Int, positionMs: Long = 0L) {
        if (bookId < 0L) return
        val p = ReadProgress(
            bookId = bookId,
            pageIndex = chapterIndex.coerceAtLeast(0),
            chapterOffset = 0,
            mediaTimeMs = positionMs.coerceAtLeast(0),
            extra = "audiobook",
        )
        viewModelScope.launch(Dispatchers.IO) { runCatching { repo.saveProgress(p) } }
    }

    init {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                load()
            } catch (e: Exception) {
                _status.value = "加载失败：${e.message}"
                _loaded.value = true
            }
        }
    }

    private suspend fun load() {
        var srcJson: String
        var tocUrl: String
        var bUrl: String
        var srcName: String
        var savedIndex = 0
        var savedTime = 0L

        if (bookId < 0L) {
            val t = SharedTempRead.current ?: run { _status.value = "没有临时书籍数据"; _loaded.value = true; return }
            _title.value = t.title
            _coverUrl.value = t.coverUrl
            _author.value = t.author
            srcJson = t.sourceJson
            tocUrl = t.tocUrl
            bUrl = t.bookUrl
            srcName = t.sourceName
            origins = runCatching {
                if (t.originsJson.isBlank()) emptyList()
                else originJson.decodeFromString<List<SourceOrigin>>(t.originsJson)
            }.getOrDefault(emptyList()).ifEmpty {
                listOf(SourceOrigin(t.sourceId, t.sourceJson, t.sourceName, t.bookUrl, t.tocUrl))
            }
            savedIndex = t.initialChapterIndex.coerceAtLeast(0)
        } else {
            val allBooks = repo.books.firstOrNull().orEmpty()
            val book = allBooks.firstOrNull { it.id == bookId }
            _title.value = book?.title ?: ""
            _coverUrl.value = book?.coverPath ?: ""
            _author.value = book?.sourceLabel ?: ""
            val net = runCatching { repo.networkBook(bookId) }.getOrNull()
                ?: run { _status.value = "这本书没有书源信息"; _loaded.value = true; return }
            srcJson = net.sourceJson
            tocUrl = net.tocUrl
            bUrl = net.bookUrl
            srcName = net.sourceName
            origins = runCatching {
                if (net.originsJson.isBlank()) emptyList()
                else originJson.decodeFromString<List<SourceOrigin>>(net.originsJson)
            }.getOrDefault(emptyList()).ifEmpty {
                listOf(SourceOrigin(net.sourceId, net.sourceJson, net.sourceName, net.bookUrl, net.tocUrl))
            }
            val saved = runCatching { repo.progress(bookId).firstOrNull() }.getOrNull()
            if (saved != null && saved.extra == "audiobook") {
                savedIndex = saved.pageIndex.coerceAtLeast(0)
                savedTime = saved.mediaTimeMs
            } else if (saved != null) {
                savedIndex = saved.pageIndex.coerceAtLeast(0)
            }
        }
        sourceJson = srcJson
        bookUrl = bUrl
        contentKey = repo.chapterCacheKey(srcJson, bUrl)
        AudiobookPlayback.register(
            queueTag,
            AudiobookPlayback.BookContext(repo, sourceJson, contentKey, bookUrl),
        )

        // 目录：先读详情页已落库的缓存，没命中再联网
        var list = runCatching { repo.chaptersFor(contentKey) }.getOrNull().orEmpty()
            .map { AudioChapter(it.title, it.url, it.isVolume) }
        if (list.isEmpty()) {
            _status.value = "正在获取目录…"
            val fetched = SourceRepository.toc(srcJson, tocUrl).getOrElse {
                _status.value = "目录加载失败：${it.message}"
                _loaded.value = true
                return
            }
            val norm = SourceRepository.orderAscending(SourceRepository.normalizeToc(fetched))
            list = norm.map { AudioChapter(runCatching { repo.purifyTitle(it.title.trim(), srcName) }.getOrDefault(it.title), it.url, it.isVolume) }
            runCatching {
                repo.saveChapters(contentKey, norm.mapIndexed { i, ch ->
                    com.yg.comic.data.ChapterEntity(
                        cacheKey = contentKey, url = ch.url, title = list[i].title,
                        isVip = ch.isVip, isVolume = ch.isVolume, orderIndex = i,
                    )
                })
            }
        }
        if (list.isEmpty()) { _status.value = "目录为空"; _loaded.value = true; return }
        val idx = savedIndex.coerceIn(0, list.lastIndex)
        _chapters.value = list
        _currentChapter.value = idx
        _startPositionMs.value = savedTime
        _loaded.value = true
        _status.value = ""
        prefetchAround(idx)
    }

    /** 用户点目录/上下章：只记当前章并落进度，播放动作由页面调 MusicController。 */
    fun selectChapter(index: Int) {
        if (index !in _chapters.value.indices) return
        _currentChapter.value = index
        saveProgress(index)
    }

    /** 自动连播/通知栏切章后，把页面当前章同步到实际播放章。 */
    fun syncFromPlayback(index: Int) {
        if (index !in _chapters.value.indices) return
        if (_currentChapter.value != index) _currentChapter.value = index
    }

    /** 后台预取当前章与下一章音频；失败静默（真正播到时会再解析并展示错误）。 */
    fun prefetchAround(index: Int) {
        val list = _chapters.value
        for (i in listOf(index, index + 1)) {
            val ch = list.getOrNull(i) ?: continue
            viewModelScope.launch(Dispatchers.IO) {
                runCatching { AudiobookPlayback.resolve(queueTag, ch.url) }
            }
        }
    }
}