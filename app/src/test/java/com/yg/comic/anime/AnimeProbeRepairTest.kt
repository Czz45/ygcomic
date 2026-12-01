package com.yg.comic.anime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 300：自动选源失败试到其它源 + 手动重试保留原始入口（两处高优先级 bug）。 */
class AnimeProbeRepairTest {
    private fun show(key: String, eps: List<AnimeEpisode>) =
        AnimeShow(key, key, 1, listOf(key), eps)

    private fun ep(key: String, number: Int, road: Int? = null, pageUrl: String? = null) =
        AnimeEpisode(
            key = key, showKey = key, showTitle = key, number = number, title = null,
            variants = listOf(AnimeVariant("src-$key", key, "", pageUrl, null)),
            roadIndex = road,
        )

    @Test
    fun sourceAFailsButSourceBHasSameEpisode_usesBAndRealCandidateCount() {
        val baseEp = ep("a-e1", 1, 1, "https://example.org/a/1")
        val base = AnimeProbeCandidate("A", baseEp)
        // A 源 locate 后仍无集；B 源有同一集；C 源只有第 2 集（不对集）。
        val sources = listOf(
            show("A", emptyList()),
            show("B", listOf(ep("b-e1", 1, 1, "https://example.org/b/1"))),
            show("C", listOf(ep("c-e2", 2, 1, "https://example.org/c/2"))),
        )
        val candidates = alignProbeCandidates(base, sources)
        assertEquals(listOf("A", "B"), candidates.map { it.sourceKey })
        assertEquals("b-e1", candidates[1].episode.key)
        assertTrue("候选数必须反映真实可试源数，不是恒定 1", candidates.size == 2)
    }

    @Test
    fun everySourceWithSameEpisodeBecomesACandidate() {
        val base = AnimeProbeCandidate("A", ep("a-e1", 1, 1, "https://example.org/a/1"))
        val sources = listOf(
            show("B", listOf(ep("b-e1", 1, 1))),
            show("C", listOf(ep("c-e1", 1, 1))),
        )
        assertEquals(listOf("A", "B", "C"), alignProbeCandidates(base, sources).map { it.sourceKey })
    }

    @Test
    fun roadMismatchIsSkippedButOtherSourceStillTried() {
        val base = AnimeProbeCandidate("A", ep("a-e1", 1, 1, "https://example.org/a/1"))
        val sources = listOf(
            show("B", listOf(ep("b-e1", 1, 2))), // B 只有 road 2，不对集
            show("C", listOf(ep("c-e1", 1, 1))), // C 对集
        )
        assertEquals(listOf("A", "C"), alignProbeCandidates(base, sources).map { it.sourceKey })
    }

    @Test
    fun retryUsesOriginalPageUrlEpisodeForReparsing() {
        val original = ep("e1", 1, 1, "https://example.org/watch/1")
        val cleared = original.copy(variants = original.variants.map { it.copy(pageUrl = null) })
        val picked = retryEpisodeForPlayback(cleared, original)
        assertEquals(original, picked)
        assertTrue("重试必须拿回带 pageUrl 的原始集，才能重新打开解析", picked.variants.any { it.pageUrl != null })
    }

    @Test
    fun retryFallsBackToCurrentWhenNoUsableOriginal() {
        val cleared = ep("e1", 1, 1, null)
        assertEquals(cleared, retryEpisodeForPlayback(cleared, null))
        val otherKey = ep("e2", 2, 1, "https://example.org/watch/2")
        assertEquals(cleared, retryEpisodeForPlayback(cleared, otherKey))
    }
}
