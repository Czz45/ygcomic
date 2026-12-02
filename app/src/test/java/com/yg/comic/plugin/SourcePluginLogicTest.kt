package com.yg.comic.plugin

import com.yg.comic.ui.source.InternalSourcePack
import com.yg.comic.ui.source.internalSourcePacks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SourcePluginLogicTest {

    @Test
    fun asset_whitelist_accepts_known_files() {
        assertTrue(isSafeSourceAssetPath("premium_sources.json"))
        assertTrue(isSafeSourceAssetPath("yiciyuan_sources.json"))
        assertTrue(isSafeSourceAssetPath("mihon_extensions.json"))
        assertTrue(isSafeSourceAssetPath("mihon_builtin/dm5-v1.6.4.apk"))
    }

    @Test
    fun asset_whitelist_rejects_traversal_and_unknown() {
        assertFalse(isSafeSourceAssetPath(""))
        assertFalse(isSafeSourceAssetPath("../premium_sources.json"))
        assertFalse(isSafeSourceAssetPath("mihon_builtin/../../etc/passwd"))
        assertFalse(isSafeSourceAssetPath("evil.json"))
        assertFalse(isSafeSourceAssetPath("/data/local/x.apk"))
        assertFalse(isSafeSourceAssetPath("mihon_builtin/sub/deep.apk"))
    }

    @Test
    fun packs_detected_from_present_assets() {
        val premium = internalSourcePacks(setOf("premium_sources.json"))
        assertEquals(setOf(InternalSourcePack.PREMIUM), premium)

        val mihon = internalSourcePacks(
            setOf(
                "mihon_extensions.json",
                "mihon_builtin/baozimhorg-v1.6.39.apk",
                "mihon_builtin/dm5-v1.6.4.apk",
                "mihon_builtin/kaobeimanhua-v1.6.1.apk",
                "mihon_builtin/manhuagui.apk",
            )
        )
        assertEquals(setOf(InternalSourcePack.MIHON), mihon)

        // 公开无资产包：任何包都检测不到
        assertTrue(internalSourcePacks(emptySet()).isEmpty())
    }
}
