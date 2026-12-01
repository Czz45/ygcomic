package com.yg.comic.anime

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class KazumiStoreTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun onlySuccessfulRuleMutationsPersistAndReload() {
        val prefs = File(temp.root, "rules.json")
        val engine = AnimeEngine { text ->
            val request = Json.parseToJsonElement(text).jsonObject
            when (request.getValue("op").jsonPrimitive.content) {
                "kazumi_download_plan" -> when (request.getValue("fetch").jsonObject.getValue("action").jsonPrimitive.content) {
                    "install" -> """{"data":{"url":"https://a.example/Demo.json","maxBytes":65536,"allowSystemProxy":false,"rule":true}}"""
                    "add" -> """{"data":{"url":"https://broken.example/index.json","maxBytes":524288,"allowSystemProxy":false,"rule":false}}"""
                    else -> error("Unexpected action")
                }
                "kazumi_consume_download" -> when (request.getValue("downloaded_url").jsonPrimitive.content) {
                    "https://a.example/Demo.json" -> {
                        assertEquals("rule content", request.getValue("body").jsonPrimitive.content)
                        """{"data":{"registry":{"version":1,"repositories":[],"installed":[{"name":"Demo"}]},"summary":{"repositories":[],"installed":[{"id":"demo","repository":"https://a.example/index.json","name":"Demo","version":"1.0","enabled":true}]}}}"""
                    }
                    "https://broken.example/index.json" -> """{"error":"kazumi_invalid_index"}"""
                    else -> error("Unexpected URL")
                }
                "kazumi_summary" -> {
                    assertEquals("Demo", request.getValue("registry").jsonObject.getValue("installed").toString().substringAfter("\"name\":\"").substringBefore('"'))
                    """{"data":{"repositories":[],"installed":[{"id":"demo","repository":"https://a.example/index.json","name":"Demo","version":"1.0","enabled":true}]}}"""
                }
                else -> error("Unexpected request")
            }
        }
        fun store() = KazumiStore(engine, { prefs.takeIf(File::exists)?.readText() }, { prefs.writeText(it) }, load = { plan ->
            if (plan.rule) "rule content" else "not an index"
        })
        assertNull(store().snapshot())
        val item = KazumiItem("Demo", "1.0")
        assertTrue(store().install("https://a.example/index.json", item).installed.single().enabled)
        val before = prefs.readText()
        val problem = runCatching { store().add("https://broken.example/index.json") }.exceptionOrNull()
        assertEquals("kazumi_invalid_index", (problem as AnimeEngineException).code)
        assertEquals(before, prefs.readText())
        assertEquals("demo", store().summary().installed.single().id)
    }

    @Test fun animeSearchSendsLegacyConfigAndIndependentRuleRegistry() {
        val config = AnimeConfig(Json.parseToJsonElement("""{"version":1,"sources":[{"kind":"peertube","id":"legacy"}]}""").jsonObject, 1)
        val registry = Json.parseToJsonElement("""{"version":1,"repositories":[],"installed":[]}""").jsonObject
        val engine = AnimeEngine { text ->
            val request = Json.parseToJsonElement(text).jsonObject
            assertEquals("search", request["op"]?.jsonPrimitive?.content)
            assertEquals(config.payload, request["config"])
            assertEquals(registry, request["registry"])
            """{"data":{"available_sources":["legacy","rule"],"problems":[],"shows":[]}}"""
        }
        assertEquals(listOf("legacy", "rule"), engine.search(config, "Demo", registry).availableSources)
    }
}
