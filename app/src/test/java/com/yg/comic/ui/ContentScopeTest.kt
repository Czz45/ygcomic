package com.yg.comic.ui

import com.yg.comic.data.BookSourceEntity
import com.yg.comic.data.ORIGIN_LEGADO
import com.yg.comic.data.ORIGIN_YICIYUAN
import com.yg.comic.data.ORIGIN_MIHON
import com.yg.comic.model.Book
import com.yg.comic.model.MediaType
import com.yg.comic.model.ReadProgress
import com.yg.comic.model.SortMode
import com.yg.comic.ui.shelf.shelfContentTypes
import com.yg.comic.ui.shelf.selectShelfBooks
import com.yg.comic.ui.source.matchesSearchContent
import org.junit.Assert.assertEquals
import org.junit.Test

class ContentScopeTest {
    @Test fun novelSourcesDoNotInheritComicOriginOrAcceptOtherSourceTypes() {
        val sources = listOf(
            source(1, 0, ORIGIN_LEGADO), source(2, 0, ORIGIN_YICIYUAN),
            source(3, 2, ORIGIN_LEGADO), source(4, 2, ORIGIN_MIHON),
            source(5, 0, ""), source(6, 0, ORIGIN_LEGADO).copy(enabled = false),
        )
        assertEquals(listOf(1L, 5L), sources.filter { it.matchesSearchContent(0) }.map { it.id })
        assertEquals(listOf(3L, 4L), sources.filter { it.matchesSearchContent(2) }.map { it.id })
    }

    @Test fun shelfUsesContentTypesAndOnlyOffersExtraTypesWhenPresent() {
        assertEquals(listOf("全部", "小说", "漫画", "番剧"), shelfContentTypes(emptyList(), true))
        val music = Book(id = 5, title = "Track", mediaType = MediaType.AUDIO)
        assertEquals(listOf("全部", "小说", "漫画", "音乐"), shelfContentTypes(listOf(music), false))
    }

    @Test fun mixedFolderChildrenKeepExistingSortAndMembership() {
        val comic = Book(id = 1, title = "卷 2", collectionId = 9)
        val newer = Book(id = 2, title = "卷 10", collectionId = 9)
        val novel = Book(id = 3, title = "小说", mediaType = MediaType.NOVEL, collectionId = 9)
        val folder = listOf(comic, newer, novel)
        val progress = mapOf(2L to ReadProgress(2, updatedAt = 100L))
        assertEquals(listOf(2L, 1L, 3L), selectShelfBooks(folder, "全部", SortMode.RECENT, progress).map { it.id })
        assertEquals(listOf(1L, 2L), selectShelfBooks(folder, "漫画", SortMode.NATURAL, progress).map { it.id })
        assertEquals(listOf(novel), selectShelfBooks(folder, "小说", SortMode.RECENT, progress))
        assertEquals(listOf(9L, 9L, 9L), folder.map { it.collectionId })
    }

    private fun source(id: Long, type: Int, origin: String) =
        BookSourceEntity(id = id, name = "Fixture", url = "https://example.test", json = "{}", sourceType = type, originType = origin)
}
