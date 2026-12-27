package com.yg.comic.ui.shelf

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yg.comic.anime.AnimeShelfEntry
import com.yg.comic.data.BookRepository
import com.yg.comic.data.SettingsStore
import com.yg.comic.engine.NaturalOrder
import com.yg.comic.model.*
import com.yg.comic.sr.SRModel
import com.yg.comic.sr.preload.BookRefsBuilder
import com.yg.comic.sr.preload.PreloadSrQueue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ShelfViewModel(
    private val repo: BookRepository,
    private val store: SettingsStore,
) : ViewModel() {

    private val _currentCollection = MutableStateFlow<Long?>(null)
    val currentCollection: StateFlow<Long?> = _currentCollection.asStateFlow()

    private val _path = MutableStateFlow<List<Pair<Long, String>>>(emptyList())
    val path: StateFlow<List<Pair<Long, String>>> = _path.asStateFlow()

    /** 书架网格滚动位置：进阅读器再返回时保留，避免布局回跳。切合集时重置。 */
    var gridIndex: Int = 0
    var gridOffset: Int = 0

    private val contentFilter = MutableStateFlow(SHELF_ALL_CONTENT)
    val filter = contentFilter.asStateFlow()
    val sort = store.sort.stateIn(viewModelScope, SharingStarted.Eagerly, SortMode.RECENT)

    /** 316：每个文件夹内部独立排序（folderId -> FolderSortMode）。 */
    val folderSorts = store.folderSorts.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    val collections = _currentCollection.flatMapLatest { repo.children(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList<com.yg.comic.model.ComicCollection>())

    val allBooks = _currentCollection.flatMapLatest { repo.booksIn(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** 全部书（跨合集），用于合集卡片取第一本作封面 */
    val globalBooks = repo.books
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** 全部进度，用于书名显示阅读进度 */
    val progressMap = repo.allProgress
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    /** 网络书 id 集合，用于卡片显示"网"角标 */
    val networkBookIds = repo.networkBookIds
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    val books = combine(
        combine(allBooks, progressMap) { list, progress -> list to progress },
        filter, sort, _currentCollection, folderSorts,
    ) { (list, progress), f, s, cur, folderSort ->
        // 顶层书架用全局排序；进入文件夹后改用该文件夹自己的排序（默认自然排序）。
        if (cur != null) {
            sortFolderBooks(
                if (f == SHELF_ALL_CONTENT) list else list.filter { it.mediaType.label == f },
                folderSort[cur] ?: FolderSortMode.NATURAL,
                progress,
            )
        } else {
            selectShelfBooks(list, f, s, progress)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun enter(id: Long, name: String) {
        _currentCollection.value = id
        _path.value = _path.value + (id to name)
        gridIndex = 0; gridOffset = 0
    }

    fun navigateTo(index: Int) {
        if (index < 0) {
            _currentCollection.value = null
            _path.value = emptyList()
        } else {
            val p = _path.value.take(index + 1)
            _path.value = p
            _currentCollection.value = p.lastOrNull()?.first
        }
        gridIndex = 0; gridOffset = 0
    }

    fun setFilter(v: String) { contentFilter.value = v }
    fun setSort(v: SortMode) = viewModelScope.launch { store.setSort(v) }
    /** 316：改某个文件夹的内部排序。 */
    fun setFolderSort(folderId: Long, mode: FolderSortMode) = viewModelScope.launch { store.setFolderSort(folderId, mode) }
    /** 316：打开书时记录 lastOpenedAt，供顶层「最近」排序。 */
    fun markOpened(id: Long) = viewModelScope.launch { repo.touchOpened(id) }
    /** 325：打开动作期间冻结书架顺序——延迟更新 lastOpenedAt，避免点开的瞬间列表重排、卡片跳位。 */
    fun markOpenedDeferred(id: Long) = viewModelScope.launch { kotlinx.coroutines.delay(450); repo.touchOpened(id) }
    fun toggleFavorite(id: Long, fav: Boolean) = viewModelScope.launch { repo.setFavorite(id, fav) }
    fun deleteBook(id: Long) = viewModelScope.launch { repo.deleteBook(id) }

    /** 重命名合集：同时修正当前路径里保存的名字 */
    fun renameCollection(id: Long, name: String) = viewModelScope.launch {
        repo.renameCollection(id, name)
        _path.value = _path.value.map { if (it.first == id) id to name else it }
    }

    /** 删除合集：书和子合集移到顶层；若当前正在该合集内则退回顶层 */
    fun deleteCollection(id: Long) = viewModelScope.launch {
        repo.deleteCollection(id)
        if (_currentCollection.value == id || _path.value.any { it.first == id }) {
            _currentCollection.value = null
            _path.value = emptyList()
        }
    }

    fun merge(sourceIds: List<Long>, title: String, onDone: (Long) -> Unit) = viewModelScope.launch {
        onDone(repo.mergeBooks(sourceIds, title))
    }

    /** 整本书一次入队做后台预超分。取图/构造 refs 在 IO，回结果给界面 Toast。 */
    fun preloadBook(bookId: Long, onResult: (String) -> Unit) = viewModelScope.launch {
        val result = withContext(Dispatchers.IO) {
            val refs = BookRefsBuilder.build(bookId, repo)
            if (refs.isEmpty()) {
                "这本书没有找到可超分的页面"
            } else {
                val model = SRModel.fromKey(store.srModelKey.first())
                val autoCrop = store.autoCropEnabled.first()
                PreloadSrQueue.enqueue(refs, model, autoCrop)
                "已将整本 ${refs.size} 页加入后台预超分"
            }
        }
        onResult(result)
    }
}

private val shelfNameOrder = compareBy<Book, String>(NaturalOrder) { it.title.lowercase() }

internal fun sortShelfBooks(books: List<Book>, mode: SortMode, progress: Map<Long, ReadProgress>): List<Book> = when (mode) {
    SortMode.NATURAL -> books.sortedWith(shelfNameOrder)
    SortMode.FILE_NAME -> books.sortedBy { it.title }
    SortMode.RECENT -> books.sortedWith(compareByDescending<Book> { progress[it.id]?.updatedAt?.coerceAtLeast(0L) ?: 0L }.then(shelfNameOrder))
}

internal const val SHELF_ALL_CONTENT = "全部"
internal const val SHELF_ANIME_CONTENT = "番剧"
internal const val SHELF_MUSIC_CONTENT = "音乐"

internal fun shelfContentTypes(books: List<Book>, showAnime: Boolean): List<String> = buildList {
    // 本地音乐在资源库里单独占一个标签，排在「全部」前面，不混进「全部」书籍网格。
    if (SHELF_MUSIC_CONTENT !in this) add(SHELF_MUSIC_CONTENT)
    add(SHELF_ALL_CONTENT)
    add(MediaType.NOVEL.label)
    add(MediaType.COMIC.label)
    if (showAnime) add(SHELF_ANIME_CONTENT)
    val existingTypes = books.mapTo(mutableSetOf()) { it.mediaType }
    MediaType.entries.filter { it != MediaType.NOVEL && it != MediaType.COMIC && it in existingTypes }
        .forEach { add(it.label) }
}

internal fun selectShelfBooks(books: List<Book>, filter: String, mode: SortMode, progress: Map<Long, ReadProgress>): List<Book> =
    sortShelfBooks(if (filter == SHELF_ALL_CONTENT) books else books.filter { it.mediaType.label == filter }, mode, progress)

/**
 * 316：一本书的「最近」时间——打开过/读过取较大者；从没动过则回落到加入时间（createdAt）。
 */
internal fun bookRecent(book: Book, progress: ReadProgress?): Long {
    val active = maxOf(book.lastOpenedAt, progress?.updatedAt ?: 0L)
    return if (active > 0L) active else book.createdAt
}

/** 316：文件夹内部独立排序（默认自然序）。RECENT=打开/阅读时间倒序，ADDED=加入时间倒序。 */
internal fun sortFolderBooks(
    books: List<Book>,
    mode: FolderSortMode,
    progress: Map<Long, ReadProgress>,
): List<Book> = when (mode) {
    FolderSortMode.RECENT -> books.sortedWith(compareByDescending<Book> { bookRecent(it, progress[it.id]) }.then(shelfNameOrder))
    FolderSortMode.ADDED -> books.sortedWith(compareByDescending<Book> { it.createdAt }.then(shelfNameOrder))
    FolderSortMode.NATURAL -> books.sortedWith(shelfNameOrder)
}

/**
 * 316：书架顶层网格的一个格子——文件夹 / 单本 / 番剧三种混在一张表里参与排序。
 * 文件夹的「最近」取它内部最近一次打开/阅读时间（内部为空时按 0，不单独置顶/置底）。
 */
internal sealed class ShelfSlot {
    abstract val key: String
    abstract val title: String
    abstract val recent: Long
    data class Folder(val collection: ComicCollection, override val recent: Long, val preview: List<Book>) : ShelfSlot() {
        override val key: String get() = "c${collection.id}"
        override val title: String get() = collection.name
    }
    data class BookSlot(val book: Book, override val recent: Long) : ShelfSlot() {
        override val key: String get() = "b${book.id}"
        override val title: String get() = book.title
    }
    data class Anime(val entry: AnimeShelfEntry, override val recent: Long) : ShelfSlot() {
        override val key: String get() = "anime:${entry.key}"
        override val title: String get() = entry.title
    }
}

/** 316：顶层混排。文件夹+单本+番剧统一按最近倒序（同时间用自然序），或全部按名称排。 */
internal fun orderShelfSlots(
    collections: List<ComicCollection>,
    books: List<Book>,
    anime: List<AnimeShelfEntry>,
    globalBooks: List<Book>,
    progress: Map<Long, ReadProgress>,
    sort: SortMode,
    folderSorts: Map<Long, FolderSortMode>,
): List<ShelfSlot> {
    val folders = collections.map { c ->
        val member = globalBooks.filter { it.collectionId == c.id }
        val recent = member.maxOfOrNull { bookRecent(it, progress[it.id]) } ?: 0L
        val preview = sortFolderBooks(member, folderSorts[c.id] ?: FolderSortMode.NATURAL, progress).take(3)
        ShelfSlot.Folder(c, recent, preview)
    }
    val bookSlots = books.map { ShelfSlot.BookSlot(it, bookRecent(it, progress[it.id])) }
    val animeSlots = anime.map { ShelfSlot.Anime(it, it.updatedAt) }
    val all = folders + bookSlots + animeSlots
    return when (sort) {
        SortMode.RECENT -> all.sortedWith(compareByDescending<ShelfSlot> { it.recent }.thenBy(NaturalOrder) { it.title.lowercase() })
        SortMode.NATURAL -> all.sortedWith(compareBy(NaturalOrder) { it.title.lowercase() })
        SortMode.FILE_NAME -> all.sortedBy { it.title }
    }
}
