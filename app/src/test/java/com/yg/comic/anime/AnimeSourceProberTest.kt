package com.yg.comic.anime

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

private fun probeEpisode(key: String, source: String) = AnimeEpisode(
    key = key,
    showKey = "show-$source",
    showTitle = "Show $source",
    number = 1,
    variants = listOf(AnimeVariant("v-$source", source, "", "https://example.org/watch", null)),
)

private fun resolvedEpisode(ep: AnimeEpisode, url: String) = ep.copy(
    variants = listOf(ep.variants.first().copy(mediaUrl = url, pageUrl = null, mediaType = "hls")),
)

class AnimeSourceProberTest {

    /** 并发上限 + 每个候选用独立 sniffer 实例，互不复用。 */
    @Test
    fun probeCapsParallelismAndUsesASeparateSnifferPerCandidate() = runBlocking {
        // factory/resolve run on IO threads (parallelism=2): all shared helpers must be thread-safe.
        val created = java.util.Collections.synchronizedList(mutableListOf<Int>())
        val usedSniffers = java.util.Collections.synchronizedList(mutableListOf<Int>())
        val active = AtomicInteger(0)
        val peak = AtomicInteger(0)
        val nextId = AtomicInteger(0)
        val idBySniffer = java.util.Collections.synchronizedMap(java.util.IdentityHashMap<KazumiSniffer, Int>())
        val factory2 = AnimeSnifferFactory {
            val id = nextId.getAndIncrement()
            created += id
            object : KazumiSniffer {
                override fun sniff(pageUrl: String, useLegacyParser: Boolean): KazumiSniff.Media =
                    KazumiSniff.Media("https://cdn.example.org/$id.m3u8", "hls", 0)
                override fun cancel() {}
                override fun release() {}
            }.also { idBySniffer[it] = id }
        }
        val resolve: (AnimeEpisode, KazumiSniffer) -> AnimeEpisode = { ep, sniffer ->
            val now = active.incrementAndGet()
            peak.updateAndGet { maxOf(it, now) }
            usedSniffers += idBySniffer[sniffer]!!
            // let other coroutines overlap while we "sniff" (IO thread, not suspend)
            Thread.sleep(20)
            active.decrementAndGet()
            resolvedEpisode(ep, "https://cdn.example.org/${idBySniffer[sniffer]}.m3u8")
        }
        val prober = AnimeSourceProber(factory2, resolve, maxParallel = 2)
        val candidates = (1..6).map { AnimeProbeCandidate("s$it", probeEpisode("e$it", "s$it")) }
        val outcomes = prober.probe(candidates)

        assertEquals(6, outcomes.size)
        assertTrue("must actually overlap", peak.get() > 1)
        assertTrue("parallelism must be capped at 2, was ${peak.get()}", peak.get() <= 2)
        assertEquals(6, created.size)
        assertEquals(created.toSet().size, usedSniffers.toSet().size) // each candidate used a distinct instance
        assertTrue(outcomes.all { it.episode != null && !it.failed })
    }

    /** 部分源解析失败不影响其它源，结果按候选顺序返回。 */
    @Test
    fun probeKeepsOrderAndIsolatesFailures() = runBlocking {
        val factory = AnimeSnifferFactory {
            object : KazumiSniffer {
                override fun sniff(pageUrl: String, useLegacyParser: Boolean) = KazumiSniff.Media("x", "hls", 0)
                override fun cancel() {}
                override fun release() {}
            }
        }
        val resolve: (AnimeEpisode, KazumiSniffer) -> AnimeEpisode = { ep, _ ->
            if (ep.key == "e2") throw AnimeEngineException("kazumi_media_no_standard_tags")
            resolvedEpisode(ep, "https://cdn.example.org/${ep.key}.m3u8")
        }
        val prober = AnimeSourceProber(factory, resolve, maxParallel = 2)
        val candidates = (1..3).map { AnimeProbeCandidate("s$it", probeEpisode("e$it", "s$it")) }
        val outcomes = prober.probe(candidates)
        assertEquals(listOf("s1", "s2", "s3"), outcomes.map { it.sourceKey })
        assertNotNull(outcomes[0].episode)
        assertTrue(outcomes[1].failed)
        assertNull(outcomes[1].episode)
        assertNotNull(outcomes[2].episode)
    }

    /** 全失败时没有任何可用候选，触发降级。 */
    @Test
    fun allFailedProducesNoPlayableCandidate() = runBlocking {
        val factory = AnimeSnifferFactory {
            object : KazumiSniffer {
                override fun sniff(pageUrl: String, useLegacyParser: Boolean) = KazumiSniff.Media("x", "hls", 0)
                override fun cancel() {}
                override fun release() {}
            }
        }
        val resolve: (AnimeEpisode, KazumiSniffer) -> AnimeEpisode = { _, _ -> throw AnimeEngineException("kazumi_network_failed") }
        val prober = AnimeSourceProber(factory, resolve, maxParallel = 2)
        val candidates = listOf(AnimeProbeCandidate("s1", probeEpisode("e1", "s1")))
        val outcomes = prober.probe(candidates)
        assertFalse(AnimeSourceProber.hasPlayable(outcomes))
        assertNull(AnimeSourceProber.firstPlayable(outcomes))
    }

    /** 取第一个可用候选（按源顺序），供串行验首帧。 */
    @Test
    fun firstPlayableFollowsSourceOrder() {
        val ep1 = resolvedEpisode(probeEpisode("e1", "s1"), "u1")
        val ep3 = resolvedEpisode(probeEpisode("e3", "s3"), "u3")
        val outcomes = listOf(
            AnimeProbeOutcome("s1", null, true),
            AnimeProbeOutcome("s2", ep1, false),
            AnimeProbeOutcome("s3", ep3, false),
        )
        assertEquals("s2", AnimeSourceProber.firstPlayable(outcomes)?.sourceKey)
        assertTrue(AnimeSourceProber.hasPlayable(outcomes))
    }

    /** 串行验首帧：fail 后推进到下一个候选，末尾返回 null（降级回 294）。 */
    @Test
    fun playbackQueueAdvancesOneCandidateAtATimeThenExhausts() {
        val e1 = probeEpisode("e1", "s1")
        val e2 = probeEpisode("e2", "s2")
        val queue = AnimeProbePlayback(listOf(e1, e2))
        assertEquals("e1", queue.current?.key)
        val second = queue.next()
        assertNotNull(second)
        assertEquals("e2", second!!.current?.key)
        assertNull(second.next())
    }

    /** 多个源的直链合并进一个 episode 的 variants，交给现有 fail->plan 链路串行验首帧。 */
    @Test
    fun mergeMakesEveryReachableSourceAnAttemptVariant() {
        val base = probeEpisode("e1", "s1")
        val r1 = resolvedEpisode(base, "https://cdn/a.m3u8")
        val ep2 = probeEpisode("e1", "s2")
        val r2 = resolvedEpisode(ep2, "https://cdn/b.m3u8")
        val outcomes = listOf(
            AnimeProbeOutcome("s1", r1, false),
            AnimeProbeOutcome("s2", r2, false),
            AnimeProbeOutcome("s3", null, true),
        )
        val merged = AnimeSourceProber.mergeProbedEpisode(base, outcomes)
        assertEquals("e1", merged.key)
        assertEquals(2, merged.variants.size)
        assertEquals(listOf("v-s1", "v-s2"), merged.variants.map { it.sourceId })
        assertTrue(merged.variants.all { it.mediaUrl.isNotBlank() && it.pageUrl == null })
    }

    /** 全失败时合并回退到 base（仍带 pageUrl），让 294 原链路接管嗅探。 */
    @Test
    fun mergeFallsBackToBaseWhenNothingReachable() {
        val base = probeEpisode("e1", "s1")
        val outcomes = listOf(AnimeProbeOutcome("s1", null, true))
        val merged = AnimeSourceProber.mergeProbedEpisode(base, outcomes)
        assertEquals(base, merged)
    }

    /** 开关默认开；显式关闭可覆盖。 */
    @Test
    fun autoProbeDefaultsOnAndCanBeDisabled() {
        assertTrue(AnimeProbePolicy.autoProbeEnabled(null))
        assertTrue(AnimeProbePolicy.autoProbeEnabled("true"))
        assertFalse(AnimeProbePolicy.autoProbeEnabled("false"))
    }
}
