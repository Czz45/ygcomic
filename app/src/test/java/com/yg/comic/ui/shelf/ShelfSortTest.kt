package com.yg.comic.ui.shelf

import com.yg.comic.anime.AnimeShelfEntry
import com.yg.comic.engine.NaturalOrder
import com.yg.comic.model.Book
import com.yg.comic.model.ComicCollection
import com.yg.comic.model.FolderSortMode
import com.yg.comic.model.MediaType
import com.yg.comic.model.ReadProgress
import com.yg.comic.model.SortMode
import org.junit.Assert.assertEquals
import org.junit.Test

class ShelfSortTest {

    private fun book(
        id: Long,
        title: String,
        createdAt: Long = 0,
        lastOpenedAt: Long = 0,
        collectionId: Long? = null,
    ) = Book(
        id = id, title = title, createdAt = createdAt, lastOpenedAt = lastOpenedAt,
        collectionId = collectionId, mediaType = MediaType.COMIC,
    )

    private fun progress(bookId: Long, updatedAt: Long) =
        ReadProgress(bookId = bookId, updatedAt = updatedAt)

    private fun anime(key: String, title: String, updatedAt: Long) =
        AnimeShelfEntry(key = key, title = title, season = 1, updatedAt = updatedAt)

    // ---- 自然排序（数字按数值）----
    @Test fun naturalOrder_treatsNumbersByValue() {
        val sorted = listOf("第10卷", "第2卷", "第1卷").sortedWith(NaturalOrder)
        assertEquals(listOf("第1卷", "第2卷", "第10卷"), sorted)
    }

    @Test fun naturalOrder_leadingZerosEqualValue() {
        // 第01话 与 第1话 数值相同，排序时视为同级（不应因前导零乱序）
        assertEquals(0, NaturalOrder.compare("第01话", "第1话"))
    }

    @Test fun naturalOrder_versionNumbers() {
        val sorted = listOf("Vol.10", "Vol.2", "Vol.1").sortedWith(NaturalOrder)
        assertEquals(listOf("Vol.1", "Vol.2", "Vol.10"), sorted)
    }

    // ---- 最近时间计算 ----
    @Test fun bookRecent_prefersOpenedOrRead() {
        val p = mapOf(1L to progress(1, 300))
        assertEquals(300L, bookRecent(book(1, "a", createdAt = 10, lastOpenedAt = 100), p[1]))
        // 打开比阅读更新时取打开
        assertEquals(500L, bookRecent(book(2, "b", lastOpenedAt = 500), p[1]))
    }

    @Test fun bookRecent_fallsBackToCreatedAt() {
        assertEquals(50L, bookRecent(book(3, "c", createdAt = 50), null))
    }

    // ---- 文件夹内部排序 ----
    @Test fun folderSort_recentDesc() {
        val books = listOf(
            book(1, "a", createdAt = 10, lastOpenedAt = 100),
            book(2, "b", createdAt = 20, lastOpenedAt = 900),
            book(3, "c", createdAt = 30, lastOpenedAt = 50),
        )
        val sorted = sortFolderBooks(books, FolderSortMode.RECENT, emptyMap())
        assertEquals(listOf(2L, 1L, 3L), sorted.map { it.id })
    }

    @Test fun folderSort_addedDesc() {
        val books = listOf(
            book(1, "a", createdAt = 10),
            book(2, "b", createdAt = 30),
            book(3, "c", createdAt = 20),
        )
        val sorted = sortFolderBooks(books, FolderSortMode.ADDED, emptyMap())
        assertEquals(listOf(2L, 3L, 1L), sorted.map { it.id })
    }

    @Test fun folderSort_naturalDefault() {
        val books = listOf(book(1, "第10话"), book(2, "第2话"), book(3, "第1话"))
        val sorted = sortFolderBooks(books, FolderSortMode.NATURAL, emptyMap())
        assertEquals(listOf("第1话", "第2话", "第10话"), sorted.map { it.title })
    }

    // ---- 顶层混排：文件夹与单本、番剧一起按最近 ----
    @Test fun orderSlots_recentMixesFoldersBooksAnime() {
        val folderMembers = listOf(
            book(11, "合集内A", lastOpenedAt = 500, collectionId = 1),
            book(12, "合集内B", createdAt = 5, collectionId = 1),
        )
        val collections = listOf(ComicCollection(id = 1, name = "合集一"))
        val books = listOf(
            book(1, "书一", lastOpenedAt = 100),
            book(2, "书二", lastOpenedAt = 300),
            book(3, "书三", createdAt = 50),
        )
        val anime = listOf(anime("a1", "番一", updatedAt = 200))
        val progress = emptyMap<Long, ReadProgress>()

        val slots = orderShelfSlots(
            collections = collections,
            books = books,
            anime = anime,
            globalBooks = folderMembers,
            progress = progress,
            sort = SortMode.RECENT,
            folderSorts = emptyMap(),
        )
        // 期望：文件夹(500) > 书二(300) > 番一(200) > 书一(100) > 书三(50)
        assertEquals(
            listOf("c1", "b2", "anime:a1", "b1", "b3"),
            slots.map { it.key },
        )
    }

    @Test fun orderSlots_folderRecentUsesNewestMember() {
        val collections = listOf(ComicCollection(id = 7, name = "老合集"))
        val members = listOf(
            book(70, "m1", lastOpenedAt = 10, collectionId = 7),
            book(71, "m2", lastOpenedAt = 999, collectionId = 7),
        )
        val slots = orderShelfSlots(
            collections = collections, books = emptyList(), anime = emptyList(),
            globalBooks = members, progress = emptyMap(), sort = SortMode.RECENT, folderSorts = emptyMap(),
        )
        assertEquals(999L, slots.first().recent)
    }

    @Test fun orderSlots_emptyFolderNotPinnedToTop() {
        val collections = listOf(ComicCollection(id = 9, name = "空合集"))
        val books = listOf(book(1, "有书", lastOpenedAt = 100))
        val slots = orderShelfSlots(
            collections = collections, books = books, anime = emptyList(),
            globalBooks = emptyList(), progress = emptyMap(), sort = SortMode.RECENT, folderSorts = emptyMap(),
        )
        // 空文件夹 recent=0，应排在最近打开的书(100)之后
        assertEquals(listOf("b1", "c9"), slots.map { it.key })
    }

    @Test fun orderSlots_naturalSortsAllByName() {
        val collections = listOf(ComicCollection(id = 1, name = "第10卷"))
        val books = listOf(book(2, "第2卷"))
        val anime = listOf(anime("a", "第1卷", updatedAt = 0))
        val slots = orderShelfSlots(
            collections = collections, books = books, anime = anime,
            globalBooks = emptyList(), progress = emptyMap(), sort = SortMode.NATURAL, folderSorts = emptyMap(),
        )
        assertEquals(listOf("anime:a", "b2", "c1"), slots.map { it.key })
    }

    @Test fun orderSlots_folderPreviewHonorsFolderSort() {
        val collections = listOf(ComicCollection(id = 3, name = "合集"))
        val members = listOf(
            book(31, "x", createdAt = 1, lastOpenedAt = 5, collectionId = 3),
            book(32, "y", createdAt = 2, lastOpenedAt = 90, collectionId = 3),
            book(33, "z", createdAt = 3, lastOpenedAt = 40, collectionId = 3),
        )
        // 文件夹设为「最近」，预览取最近的前 3 本 → y(90), z(40), x(5)
        val slots = orderShelfSlots(
            collections = collections, books = emptyList(), anime = emptyList(),
            globalBooks = members, progress = emptyMap(), sort = SortMode.NATURAL,
            folderSorts = mapOf(3L to FolderSortMode.RECENT),
        )
        val folder = slots.first() as ShelfSlot.Folder
        assertEquals(listOf(32L, 33L, 31L), folder.preview.map { it.id })
    }
}
