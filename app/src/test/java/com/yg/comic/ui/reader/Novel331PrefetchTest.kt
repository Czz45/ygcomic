package com.yg.comic.ui.reader

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 331：小说进书卡顿根因修复——后台预抓不再逐章 rebuildNetRaw。
 * 只有该章未加载（必须现抓）或 rawText 已被预抓弄脏时才需要重建一次；
 * 已加载且 rawText 最新时不得重建（否则每次切章都会重排当前章）。
 */
class Novel331PrefetchTest {

    @Test
    fun chapterNotLoaded_needsRebuild() {
        assertTrue(novelShouldRebuildOnChapterShown(loaded = false, rawDirty = false))
        assertTrue(novelShouldRebuildOnChapterShown(loaded = false, rawDirty = true))
    }

    @Test
    fun loadedAndDirty_needsRebuild() {
        assertTrue(novelShouldRebuildOnChapterShown(loaded = true, rawDirty = true))
    }

    @Test
    fun loadedAndClean_skipsRebuild() {
        assertFalse(novelShouldRebuildOnChapterShown(loaded = true, rawDirty = false))
    }
}
