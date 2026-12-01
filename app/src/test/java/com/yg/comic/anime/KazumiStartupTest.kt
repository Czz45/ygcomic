package com.yg.comic.anime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KazumiStartupTest {
    @Test fun defaultRepositoryIsVisibleBeforeNativeStartup() {
        val repository = KazumiUiState().summary.repositories.single()
        assertTrue(repository.official)
        assertEquals("https://raw.githubusercontent.com/Predidit/KazumiRules/main/index.json", repository.url)
    }

    @Test fun protocolFailuresAreDistinctFromRegistryRefusal() {
        val cases = listOf(
            "not-json" to "native_protocol",
            "{}" to "native_protocol",
            "{\"data\":true}" to "native_protocol",
            "{\"error\":\"kazumi_invalid_registry\"}" to "kazumi_invalid_registry",
            "{\"error\":\"native_failure\"}" to "native_execution",
        )
        for ((reply, expected) in cases) {
            val error = runCatching { AnimeEngine { reply }.kazumiSummary(null) }.exceptionOrNull()
            assertEquals(expected, (error as? AnimeEngineException)?.code)
        }
    }
}
