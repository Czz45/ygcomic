package com.yg.comic.anime

import org.junit.Assert.*
import org.junit.Test

class AnimeDetailSelectionTest {
    private fun site(key: String, problem: String? = null) = AnimeShow(key, key, 1, listOf(key), emptyList(), problem)
    private fun ep(key: String, source: AnimeShow, number: Int = 1) = AnimeEpisode(key, source.key, source.title, number, null, emptyList())
    private val a = site("a")
    private val b = site("b")
    private val c = site("c")

    @Test fun firstEligibleSourceLoadsWithoutStartingPlaybackAndLaterResultsDoNotReplaceIt() {
        val s = AnimeDetailSelection()
        s.open(30)
        assertNull(s.offer(30, listOf(site("restricted", "unsupported"))))
        assertNull(s.offer(30, listOf(a), enabled = false))
        val request = requireNotNull(s.offer(30, listOf(a)))
        assertEquals("a", request.sourceKey)
        assertNull(s.offer(30, listOf(b)))
        assertNull(s.current.episodeForPlayback("a-1"))
        assertTrue(s.ready(request, a.copy(episodes = listOf(ep("a-1", a)))))
        assertEquals("a-1", s.current.episodeForPlayback("a-1")?.key)
        assertNull(s.current.episodeForPlayback("b-1"))
    }

    @Test fun fastManualSwitchDropsStaleSuccessAndFailureAndDisarmsOldEpisode() {
        val s = AnimeDetailSelection()
        s.open(1)
        val old = requireNotNull(s.offer(1, listOf(a)))
        s.ready(old, a.copy(episodes = listOf(ep("a-1", a))))
        val next = requireNotNull(s.choose(1, b))
        assertNull(s.current.episodeForPlayback("a-1"))
        val last = requireNotNull(s.choose(1, c))
        assertFalse(s.ready(next, b.copy(episodes = listOf(ep("b-1", b)))))
        assertFalse(s.fail(old))
        assertNull(s.offer(1, listOf(b)))
        assertTrue(s.ready(last, c.copy(episodes = listOf(ep("c-1", c)))))
        assertEquals("c", s.current.selectedKey)
    }

    @Test fun failureRetriesSameSourceAndSameIdReopenKeepsOldRequestsInvalid() {
        val s = AnimeDetailSelection()
        s.open(7)
        val first = requireNotNull(s.choose(7, a))
        assertTrue(s.fail(first))
        assertTrue(s.current.failed)
        val retry = requireNotNull(s.retry(7))
        assertNotEquals(first, retry)
        s.close()
        assertFalse(s.fail(retry))
        assertNull(s.choose(7, b))
        s.open(8)
        assertFalse(s.ready(retry, a.copy(episodes = listOf(ep("a-1", a)))))
        s.open(7)
        val fresh = requireNotNull(s.choose(7, a))
        assertFalse(s.fail(retry))
        assertFalse(s.ready(retry, a.copy(episodes = listOf(ep("a-old", a)))))
        assertFalse(s.ready(fresh, b.copy(episodes = listOf(ep("b-1", b)))))
        assertTrue(s.ready(fresh, a.copy(episodes = listOf(ep("a-new", a)))))
        assertEquals("a-new", s.current.episodeForPlayback("a-new")?.key)
    }

    @Test fun automaticFailureTriesAlreadyAvailableAndLateCandidatesOnce() {
        val s = AnimeDetailSelection()
        s.open(1)
        val first = requireNotNull(s.offer(1, listOf(a, b)))
        assertTrue(s.fail(first))
        val second = requireNotNull(s.offer(1, listOf(a, b)))
        assertEquals("b", second.sourceKey)
        assertFalse(s.fail(first))
        assertTrue(s.fail(second))
        assertNull(s.offer(1, listOf(a, b, site("blocked", "unsupported"))))
        assertTrue(s.current.failed)
        assertNull(s.offer(2, listOf(c)))
        val third = requireNotNull(s.offer(1, listOf(c)))
        assertEquals("c", third.sourceKey)
        assertNull(s.current.episodeForPlayback("c-1"))
        assertTrue(s.ready(third, c.copy(episodes = listOf(ep("c-1", c)))))
        assertNull(s.offer(1, listOf(site("later"))))
    }

    @Test fun emptyAutomaticResultCountsAsFailureAndDoesNotExposeEpisodes() {
        val s = AnimeDetailSelection()
        s.open(2)
        val first = requireNotNull(s.offer(2, listOf(a)))
        assertTrue(s.ready(first, a))
        assertTrue(s.current.failed)
        assertNull(s.current.show)
        assertEquals("b", s.offer(2, listOf(a, b))?.sourceKey)
    }

    @Test fun tappingInFlightSourceAndRetryingAnAutomaticFailureBothBecomeManual() {
        val s = AnimeDetailSelection()
        s.open(3)
        val first = requireNotNull(s.offer(3, listOf(a)))
        assertNull(s.choose(3, a))
        assertTrue(s.fail(first))
        assertNull(s.offer(3, listOf(b)))
        val manualRetry = requireNotNull(s.retry(3))
        assertFalse(s.fail(first))
        assertTrue(s.fail(manualRetry))
        assertNull(s.offer(3, listOf(b)))
        s.close()
        s.open(3)
        val autoAgain = requireNotNull(s.offer(3, listOf(a)))
        assertTrue(s.fail(autoAgain))
        val manualAfterAuto = requireNotNull(s.retry(3))
        assertTrue(s.fail(manualAfterAuto))
        assertNull(s.offer(3, listOf(b)))
        assertEquals("a", s.current.selectedKey)
        assertNull(s.current.episodeForPlayback("a-1"))
    }

    @Test fun explicitPlayUsesOnlyAnUnambiguousFirstEpisode() {
        val s = AnimeDetailSelection()
        s.open(1)
        val ticket = requireNotNull(s.choose(1, a))
        val second = ep("a-2", a, 2)
        val firstRoad = ep("a-1", a).copy(roadIndex = 1)
        val otherRoad = ep("a-1-other", a).copy(roadIndex = 2)
        val unknown = ep("extra", a, 0)
        assertTrue(s.ready(ticket, a.copy(episodes = listOf(second, unknown, otherRoad, firstRoad))))
        assertEquals("a-1", s.current.firstEpisodeForPlayback(1)?.key)
        assertEquals("a-1-other", s.current.firstEpisodeForPlayback(2)?.key)
        val newer = requireNotNull(s.choose(1, b))
        assertTrue(s.ready(newer, b.copy(episodes = listOf(ep("extra", b, 0)))))
        assertNull(s.current.firstEpisodeForPlayback(null))
    }
}
