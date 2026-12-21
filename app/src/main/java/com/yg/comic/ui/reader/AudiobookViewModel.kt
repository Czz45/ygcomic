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
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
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
 * 与小说阅读器同源：同样从 network_books + 书源目录缓存拿目录（key=sourceJson|bookUrl），
 * 章节 content 返回的 text 就是音频 URL（mp3/m4a）。这里只负责「目录 + 每章音频 URL」，
 * 播放交给 App 级单例 MusicController（复用本地音乐那套 MediaPlayer + 前台服务）。
 */
class AudiobookViewModel(
    private val repo: BookRepository,
    private val store: SettingsStore,
    private val bookId: Long,
) : ViewModel() {

    private val originJson = Json { ignoreUnknownKeys = true }

    private val _title = MutableStateFlow("")
    val title: StateFlow<String> = _title.asStateFlow()

    private val _chapters = MutableStateFlow<List<AudioChapter>>(emptyList())
    val chapters: StateFlow<List<AudioChapter>> = _chapters.asStateFlow()

    private val _loaded = MutableStateFlow(false)
    val loaded: StateFlow<Boolean> = _loaded.asStateFlow()

    private val _status = MutableStateFlow("正在获取目录…")
    val status: StateFlow<String> = _status.asStateFlow()

    /** 当前章节（目录下标） */
    private val _currentChapter = MutableStateFlow(0)
    val currentChapter: StateFlow<Int> = _currentChapter.asStateFlow()

    /** 当前章节的音频 URL（空串=未解析/失败） */
    private val _currentAudioUrl = MutableStateFlow("")
    val currentAudioUrl: StateFlow<String> = _currentAudioUrl.asStateFlow()

    /** 封面（本地路径或 http URL；Coil 都吃）。空串=无封面，界面画一个占位块。 */
    private val _coverUrl = MutableStateFlow("")
    val coverUrl: StateFlow<String> = _coverUrl.asStateFlow()

    /** 作者（临时阅读时书源详情带的 author；上架书没存 author，回落到书源名） */
    private val _author = MutableStateFlow("")
    val author: StateFlow<String> = _author.asStateFlow()

    /** 每章已解析的音频 URL（内存缓存，避免来回重复请求 chapter content） */
    private val audioCache = HashMap<String, String>()

    /** 书源：主源 sourceJson（取 content 用） */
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
            _title.value = allBooks.firstOrNull { it.id == bookId }?.title ?: ""
            _coverUrl.value = allBooks.firstOrNull { it.id == bookId }?.coverPath ?: ""
            _author.value = allBooks.firstOrNull { it.id == bookId }?.sourceLabel ?: ""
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
        _chapters.value = list
        val idx = savedIndex.coerceIn(0, list.lastIndex)
        _currentChapter.value = idx
        _loaded.value = true
        _status.value = ""
        resolveAudio(idx, savedTime)
    }

    /** 切到某一章：更新当前章 + 解析该章音频 URL + 存进度。 */
    fun goChapter(index: Int) {
        val list = _chapters.value
        if (index !in list.indices) return
        _currentChapter.value = index
        _currentAudioUrl.value = ""
        resolveAudio(index)
        saveProgress(index)
    }

    /** 解析某章的音频 URL（先查内存缓存 → 磁盘正文缓存 → 联网 content） */
    fun resolveAudio(index: Int, seekToMs: Long = -1L) {
        val ch = _chapters.value.getOrNull(index) ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val cached = audioCache[ch.url]
            if (!cached.isNullOrBlank()) {
                _currentAudioUrl.value = cached
                return@launch
            }
            var url: String? = null
            val disk = runCatching { repo.cachedChapterContent(contentKey, ch.url) }.getOrNull()
            if (!disk.isNullOrBlank()) url = disk
            if (url.isNullOrBlank()) {
                val res = runCatching { SourceRepository.content(sourceJson, ch.url) }.getOrNull()
                val text = res?.getOrNull()?.text.orEmpty().trim()
                url = text
                if (text.isNotBlank()) {
                    runCatching { repo.saveChapterContent(contentKey, ch.url, text) }
                }
            }
            if (!url.isNullOrBlank()) {
                audioCache[ch.url] = url
                _currentAudioUrl.value = url
            } else {
                _status.value = "没拿到这一章的音频地址"
            }
        }
    }
}
