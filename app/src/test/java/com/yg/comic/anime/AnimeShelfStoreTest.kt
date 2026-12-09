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
        store(data).setSaved(show, true)
        val restarted = store(data)
        assertEquals(listOf(show.key), restarted.entries.value.map { it.key })
        assertEquals("Lunar Journey", restarted.entries.value.single().title)
        assertFalse(data.readText().contains("media_url"))
        restarted.setSaved(show, false)
        assertTrue(store(data).entries.value.isEmpty())
    }

    @Test fun aSecondSourceForTheSameSeasonDoesNotCreateAnotherCard() {
        val data = File(temp.root, "shelf.json")
        val key = "id:studio:moon:s1"
        store(data).setSaved(savedShow(key, "Lunar Journey", 1, "a"), true)
        val afterSecondSource = store(data)
        afterSecondSource.setSaved(savedShow(key, "Moon Journey (mirror)", 1, "b"), true)
        assertEquals(listOf(key), store(data).entries.value.map { it.key })
    }

    @Test fun differentSeasonsAndSourceLocalIdentitiesDoNotCollapseByTitle() {
        val data = File(temp.root, "shelf.json")
        val shelf = store(data)
        val keys = listOf("id:studio:moon:s1", "id:studio:moon:s2", "src:b:moon:s1")
        keys.forEachIndexed { index, key -> shelf.setSaved(savedShow(key, "Lunar Journey", if (index == 1) 2 else 1), true) }
        assertEquals(keys.toSet(), store(data).entries.value.map { it.key }.toSet())
    }

    private fun savedShow(key: String, title: String, season: Int, source: String = "a") = AnimeShow(
        key, title, season, listOf(source), listOf(AnimeEpisode(
            "$key/id:cut:three:e3", key, title, 3, null,
            listOf(AnimeVariant(source, source, "https://media.example/demo.mp4")),
        )),
    )
}
