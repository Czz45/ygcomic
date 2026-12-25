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
        val sub = "builtin://premium"
        fun source(url: String, enabled: Boolean = true, id: Long = 0) =
            BookSourceEntity(id = id, name = url, url = url, json = "{}", enabled = enabled,
                createdAt = 0, originType = "legado", subscribeUrl = sub)
        // 已有的 site-a（用户关掉了）→ 保留 enabled=false / id=12；site-old 已不在新包 → 删；
        // site-new 是新身份 → 追加；incoming 里重复的 site-new 只插一条。
        val existing = listOf(source("site-a", false, 12), source("site-old", false, 9))
        val incoming = listOf(source("site-a"), source("site-new"), source("site-new"))
        val plan = planInternalSync(existing, incoming, setOf(sub))
        assertEquals(listOf("site-new"), plan.inserts.map { it.url })
        assertEquals(listOf(9L), plan.deleteIds)
        assertFalse(existing[0].enabled)
        assertTrue(plan.updates.all { it.id == 12L && !it.enabled })
    }

    @Test fun pluginUninstallCleanupKeepsHostOwnedAndUserSources() {
        fun row(url: String, sub: String, id: Long) =
            BookSourceEntity(id = id, name = url, url = url, json = "{}", enabled = true,
                createdAt = 0, originType = "legado", subscribeUrl = sub)
        val rows = listOf(
            row("https://plugin.example", "builtin://premium", 1),
            row("https://mihon.example", "mihon://builtin", 2),
            row("https://community.example", "builtin://community", 3),
            row("https://fanqie.example", "builtin://fanqie", 5),
            row("https://fanqieaudio.example", "builtin://fanqieaudio", 6),
            row("https://qimao.example", "builtin://qimao", 7),
            row("https://user.example", "https://user.example", 4),
        )
        assertEquals(listOf(1L, 2L), bundleManagedSourceIds(rows))
    }
}
