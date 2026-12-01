package com.yg.comic.source.mihon

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MihonRepositoryCatalogTest {
    private val index = "https://catalog.example.test/repo/index.json"
    private val item = MihonStoreItem("Fixture", "org.example.fixture", "https://catalog.example.test/repo/apk/fixture.apk",
        "", "1", "1", "", "", listOf(MihonStoreSource("1", "Fixture", "en", "")))

    @Test fun addPublishesImmediatelyStaysSavedAndReopens() = runBlocking {
        var saved = emptySet<String>()
        val catalog = MihonRepositoryCatalog({ saved }, { saved = it }, { listOf(item) })
        assertEquals(MihonRepoAdd.Added, catalog.add("  https://CATALOG.example.test:443/repo/index.pb#view  "))
        assertEquals(setOf(index), saved)
        assertEquals(listOf(item), catalog.items)
        val reopened = MihonRepositoryCatalog({ saved }, { saved = it }, { url ->
            assertEquals(index, url)
            listOf(item)
        })
        assertTrue(reopened.loadSaved().isEmpty())
        assertEquals(listOf(item), reopened.items)
    }

    @Test fun duplicatesDoNotFetchOrSaveAgain() = runBlocking {
        var calls = 0
        var writes = 0
        val catalog = MihonRepositoryCatalog({ emptySet() }, { writes++ }, { calls++; listOf(item) })
        assertEquals(MihonRepoAdd.Added, catalog.add(index))
        assertEquals(MihonRepoAdd.AlreadyAdded, catalog.add("https://CATALOG.example.test/repo/index.pb"))
        assertEquals(1, calls)
        assertEquals(1, writes)
    }

    @Test fun previewAndFailedAddNeverReplaceTheSavedStore() = runBlocking {
        var saved = emptySet<String>()
        val bad = "https://catalog.example.test/bad/index.json"
        val empty = "https://catalog.example.test/empty/index.json"
        val preview = "https://preview.example.test/index.json"
        val catalog = MihonRepositoryCatalog({ saved }, { saved = it }, {
            when (it) {
                bad -> throw IOException()
                empty -> emptyList()
                else -> listOf(item)
            }
        })
        assertEquals(listOf(item), catalog.preview(preview))
        assertTrue(saved.isEmpty())
        assertTrue(catalog.items.isEmpty())
        assertEquals(MihonRepoAdd.Added, catalog.add(index))
        for ((link, problem) in listOf(bad to MihonRepoProblem.Fetch, empty to MihonRepoProblem.Empty,
            "not-a-url" to MihonRepoProblem.Address)) {
            val failure = assertThrows(MihonRepoException::class.java) { runBlocking { catalog.add(link) } }
            assertEquals(problem, failure.problem)
            assertEquals(setOf(index), saved)
            assertEquals(listOf(item), catalog.items)
        }
    }

    @Test fun nativeIndexResolvesLinksAndSeparatesMalformedFromEmpty() {
        val raw = """[{"name":"Fixture","pkg":"org.example.fixture","apk":"fixture.apk","version":"1","code":1,"lang":"en","sources":[{"id":1,"name":"Fixture"}]}]"""
        val parsed = parseMihonRepoIndex(raw, index).single()
        assertEquals(item.apkUrl, parsed.apkUrl)
        assertEquals("https://catalog.example.test/repo/icon/org.example.fixture.png", parsed.iconUrl)
        assertEquals("1", parsed.versionName)
        assertEquals("en", parsed.sources.single().language)
        assertTrue(parseMihonRepoIndex("{\"extensions\":[]}", index).isEmpty())
        assertEquals(MihonRepoProblem.Format, assertThrows(MihonRepoException::class.java) {
            parseMihonRepoIndex("<html>not an index</html>", index)
        }.problem)
    }

    @Test fun manyLanguagesStillFilterByPluginWithoutDuplicates() {
        val languages = (1..120).map { item.sources.single().copy(language = "lang-$it") }
        val multi = item.copy(sources = languages + languages.last())
        val other = item.copy(packageName = "org.example.other")
        val catalog = listOf(multi, other)
        assertEquals(121, mihonStoreLanguages(catalog).size)
        assertEquals(listOf(multi), filterMihonStoreLanguage(catalog, "lang-120"))
        assertEquals(catalog, filterMihonStoreLanguage(catalog, ""))
    }
}
