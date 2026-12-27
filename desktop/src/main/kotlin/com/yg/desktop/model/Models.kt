package com.yg.desktop.model

import kotlinx.serialization.Serializable

@Serializable
data class ShelfBook(
    val id: String,
    val title: String,
    val author: String = "",
    val intro: String = "",
    val coverUrl: String = "",
    val kind: String = "",
    val bookUrl: String,
    val tocUrl: String = "",
    val sourceUrl: String,
    val sourceName: String = "",
    val lastChapter: String = "",
    val chapterIndex: Int = 0,
    val chapterTitle: String = "",
    val addedAt: Long = 0L,
)

@Serializable
data class LocalTrack(
    val path: String,
    val title: String,
    val artist: String = "",
    val album: String = "",
)

@Serializable
data class LibraryData(
    val books: List<ShelfBook> = emptyList(),
    val tracks: List<LocalTrack> = emptyList(),
)

data class BookSource(
    val name: String,
    val url: String,
    val group: String,
    val rawJson: String,
)

data class SearchResult(
    val name: String,
    val author: String,
    val kind: String,
    val wordCount: String,
    val lastChapter: String,
    val intro: String,
    val coverUrl: String,
    val bookUrl: String,
    val sourceName: String,
    val sourceUrl: String,
)

data class BookDetail(
    val name: String,
    val author: String,
    val kind: String,
    val wordCount: String,
    val lastChapter: String,
    val intro: String,
    val coverUrl: String,
    val tocUrl: String,
)

data class Chapter(
    val title: String,
    val url: String,
    val isVip: Boolean = false,
    val isVolume: Boolean = false,
)

data class ChapterContent(
    val title: String,
    val text: String,
    val images: List<String> = emptyList(),
    val nextUrl: String = "",
)