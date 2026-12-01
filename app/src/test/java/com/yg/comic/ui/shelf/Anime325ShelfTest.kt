package com.yg.comic.ui.shelf

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 325：书架分类回归——顶层必须出现「番剧」入口；进入文件夹（非顶层）时列表不带番剧分类。
 * 对应"书架番剧分类入口恢复"的验收点。
 */
class Anime325ShelfTest {

    @Test
    fun shelfContentTypes_showsAnimeAtTopLevel() {
        val types = shelfContentTypes(emptyList(), showAnime = true)
        assertTrue("顶层应包含全部", types.contains(SHELF_ALL_CONTENT))
        assertTrue("顶层应包含番剧入口", types.contains(SHELF_ANIME_CONTENT))
    }

    @Test
    fun shelfContentTypes_hidesAnimeInsideFolder() {
        val types = shelfContentTypes(emptyList(), showAnime = false)
        assertFalse("文件夹内不应有番剧分类", types.contains(SHELF_ANIME_CONTENT))
    }
}
