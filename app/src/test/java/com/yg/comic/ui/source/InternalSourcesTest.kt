package com.yg.comic.ui.source

import com.yg.comic.data.BookSourceEntity
import org.junit.Assert.*
import org.junit.Test

class InternalSourcesTest {
    @Test fun opensOnlyOnSeventhTap() {
        val gate = InternalSourceTapGate()
        repeat(6) { assertFalse(gate.tap(it * 150L, true)) }
        assertTrue(gate.tap(900, true))
        assertFalse(gate.tap(1050, true))
    }

    @Test fun longGapRestartsSequenceAndNoAssetsNeverOpens() {
        val gate = InternalSourceTapGate()
        repeat(6) { assertFalse(gate.tap(it * 100L, true)) }
        repeat(6) { assertFalse(gate.tap(2000 + it * 100L, true)) }
        assertTrue(gate.tap(2600L, true))
        repeat(7) { assertFalse(gate.tap(3000 + it * 100L, false)) }
        assertFalse(gate.tap(3800L, true))
    }

    @Test fun missingManifestOrAnyBundledExtensionHidesThatOption() {
        assertTrue(internalSourcePacks(emptySet()).isEmpty())
        val partial = setOf("premium_sources.json", "mihon_extensions.json")
        assertEquals(setOf(InternalSourcePack.PREMIUM), internalSourcePacks(partial))
        assertTrue(InternalSourcePack.MIHON in internalSourcePacks(InternalSourcePack.MIHON.assets))
    }

    @Test fun internalImportOnlyAddsPreviouslyAbsentSources() {
        fun source(url: String, origin: String, enabled: Boolean = true, id: Long = 0) =
            BookSourceEntity(id = id, name = url, url = url, json = "{}", enabled = enabled,
                createdAt = 0, originType = origin)
        val existing = listOf(source("site-a", "legado", false, 12), source("site-b", "mihon", false, 9))
        val incoming = listOf(source("site-a", "legado"), source("site-b", "yiciyuan"), source("site-b", "yiciyuan"))
        assertEquals(listOf(incoming[1]), newInternalSources(existing, incoming))
        assertFalse(existing[0].enabled)
        assertFalse(existing[1].enabled)
    }
}
