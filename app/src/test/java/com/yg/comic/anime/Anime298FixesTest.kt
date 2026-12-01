package com.yg.comic.anime

import com.yg.comic.ui.anime.animePosterInitial
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private fun ep298(key: String, pageUrl: String? = "https://example.org/watch/$key") = AnimeEpisode(
    key = key,
    showKey = "show-s1",
    showTitle = "Show",
    number = 1,
    variants = listOf(AnimeVariant("v-s1", "源一", "", pageUrl, null)),
)

class Anime298FixesTest {

    // 改动2：封面占位抽标题首字，空标题回退"番"。
    @Test
    fun posterInitialUsesFirstCharacterAndFallsBack() {
        assertEquals("航", animePosterInitial("航海王"))
        assertEquals("F", animePosterInitial("FX战士"))
        assertEquals("番", animePosterInitial(null))
        assertEquals("番", animePosterInitial("   "))
    }

    // 改动4：探测用短超时，正式播放仍 15s（默认构造不改）。
    @Test
    fun probeSniffTimeoutIsShortWhileFormalStaysFifteen() {
        val t = AnimeProbePolicy.probeSniffTimeoutSeconds()
        assertTrue("probe timeout must be 5~6s, was $t", t in 5..6)
        assertEquals(15L, AnimeProbePolicy.FORMAL_SNIFF_TIMEOUT_SECONDS)
    }

    // 改动3：探测全失败时清空 pageUrl，prepareEpisode 走快路径直接判无可用源，不再二次嗅探。
    @Test
    fun probeFallbackClearsPageUrlWhenAllFailedSoNoReSniff() {
        val base = ep298("e1")
        val outcomes = listOf(AnimeProbeOutcome("s1", null, true))
        val fallback = AnimeSourceProber.probeFallbackEpisode(base, outcomes)
        assertTrue("all-failed fallback must not carry pageUrl (would re-sniff)",
            fallback.variants.all { it.pageUrl == null })
    }

    // 改动3 兼容：有可播直链时正常合并，不改变验证过的合并行为。
    @Test
    fun probeFallbackKeepsMergedDirectLinksWhenReachable() {
        val base = ep298("e1")
        val resolved = base.copy(variants = listOf(base.variants[0].copy(mediaUrl = "https://cdn/a.m3u8", pageUrl = null)))
        val outcomes = listOf(AnimeProbeOutcome("s1", resolved, false))
        val merged = AnimeSourceProber.probeFallbackEpisode(base, outcomes)
        assertEquals(1, merged.variants.size)
        assertEquals("https://cdn/a.m3u8", merged.variants[0].mediaUrl)
    }
}
