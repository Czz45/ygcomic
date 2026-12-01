package com.yg.comic.anime

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AnimeShelfStoreTest {
    @get:Rule val temp = TemporaryFolder()

    private fun store(file: File) = AnimeShelfStore(
        read = { if (file.exists()) file.readText() else null },
        write = { file.writeText(it) },
    )

    @Test fun savedMembershipSurvivesReopenAndRemovePersists() {
        val data = File(temp.root, "shelf.json")
        val show = savedShow("id:studio:moon:s1", "Lunar Journey", 1)
        store(data).setSaved(show, value = true)
        val restarted = store(data)
        assertEquals(listOf(show.key), restarted.entries.value.map { it.key })
        assertEquals("Lunar Journey", restarted.entries.value.single().title)
        assertFalse(data.readText().contains("media_url"))
        restarted.setSaved(show, value = false)
        assertTrue(store(data).entries.value.isEmpty())
    }

    @Test fun aSecondSourceForTheSameSeasonDoesNotCreateAnotherCard() {
        val data = File(temp.root, "shelf.json")
        val key = "id:studio:moon:s1"
        store(data).setSaved(savedShow(key, "Lunar Journey", 1, "a"), value = true)
        val afterSecondSource = store(data)
        afterSecondSource.setSaved(savedShow(key, "Moon Journey (mirror)", 1, "b"), value = true)
        assertEquals(listOf(key), store(data).entries.value.map { it.key })
    }

    @Test fun differentSeasonsAndSourceLocalIdentitiesDoNotCollapseByTitle() {
        val data = File(temp.root, "shelf.json")
        val shelf = store(data)
        val keys = listOf("id:studio:moon:s1", "id:studio:moon:s2", "src:b:moon:s1")
        keys.forEachIndexed { index, key -> shelf.setSaved(savedShow(key, "Lunar Journey", if (index == 1) 2 else 1), value = true) }
        assertEquals(keys.toSet(), store(data).entries.value.map { it.key }.toSet())
    }

    /** 307：书架记住"看到哪一集/哪条源/第几秒"，重启后仍能拿到。 */
    @Test fun rememberStoresEpisodeSourceAndPositionAcrossRestart() {
        val data = File(temp.root, "shelf.json")
        val key = "anich:39419"
        val shelf = store(data)
        shelf.setSaved(savedShow(key, "学生会也有洞！", 1), value = true)
        shelf.remember(key, "$key:8", 8, "anich:8:2", 642_000L)
        val restarted = store(data).entries.value.single()
        assertEquals("$key:8", restarted.episodeKey)
        assertEquals(8, restarted.episodeNumber)
        assertEquals("anich:8:2", restarted.sourceId)
        assertEquals(642_000L, restarted.positionMs)
        assertTrue(restarted.updatedAt > 0)
    }

    /** 没加书架就不写记录，避免给未收藏的番凭空留下进度。 */
    @Test fun rememberIgnoresShowsThatAreNotOnTheShelf() {
        val data = File(temp.root, "shelf.json")
        store(data).remember("anich:39419", "anich:39419:8", 8, "anich:8:0", 1000L)
        assertTrue(!data.exists() || store(data).entries.value.isEmpty())
    }

    /** 重复点收藏不能把已记住的进度清零。 */
    @Test fun reAddingAnExistingShowKeepsRecordedProgress() {
        val data = File(temp.root, "shelf.json")
        val key = "anich:39419"
        val shelf = store(data)
        shelf.setSaved(savedShow(key, "学生会也有洞！", 1), value = true)
        shelf.remember(key, "$key:3", 3, "anich:3:1", 88_000L)
        shelf.setSaved(savedShow(key, "学生会也有洞！", 1), value = true)
        assertEquals("anich:3:1", store(data).entries.value.single().sourceId)
        assertEquals(88_000L, store(data).entries.value.single().positionMs)
    }

    private fun savedShow(key: String, title: String, season: Int, source: String = "a") = AnimeShow(
        key, title, season, listOf(source), listOf(AnimeEpisode(
            "$key/id:cut:three:e3", key, title, 3, null,
            listOf(AnimeVariant(source, source, "https://media.example/demo.mp4")),
        )),
    )
}
