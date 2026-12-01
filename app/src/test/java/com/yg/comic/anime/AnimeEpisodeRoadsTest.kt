package com.yg.comic.anime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnimeEpisodeRoadsTest {
    private fun ep(key: String, number: Int, road: Int? = null, show: String = "show") =
        AnimeEpisode(key, show, "Show", number, variants = emptyList(), roadIndex = road)

    @Test fun preservesPageOrderWithinEachRoad() {
        val current = ep("a1", 1, 1)
        val a2 = ep("a2", 2, 1)
        val b1 = ep("b1", 1, 2)
        val rows = listOf(a2, current, b1)
        assertEquals(listOf(a2, current), rows.onEpisodeRoad(current))
        assertEquals(listOf(b1), rows.onEpisodeRoad(b1))
    }

    @Test fun onlyOffersUnambiguousSameEpisodesOnOtherRoads() {
        val current = ep("a1", 1, 1)
        val b1 = ep("b1", 1, 2)
        val rows = listOf(current, ep("a2", 2, 1), ep("bonus", 0, 1), b1,
            ep("c1", 1, 3), ep("c1-alt", 1, 3), ep("another-show", 1, 4, "other"))
        assertEquals(listOf(b1), rows.alternativeEpisodeRoads(current))
        assertTrue(rows.alternativeEpisodeRoads(rows[2]).isEmpty())
        assertTrue((rows + ep("a1-alt", 1, 1)).alternativeEpisodeRoads(current).isEmpty())
        assertTrue(rows.alternativeEpisodeRoads(ep("old", 1)).isEmpty())
    }

    private fun site(vararg episodes: AnimeEpisode, season: Int = 2) =
        AnimeShow("target", "Show", season, listOf("Fixture"), episodes.toList())

    @Test fun crossSiteClassifiesMissingUniqueAndUnknownEpisodes() {
        val first = ep("t1", 1, 1, "target")
        val show = site(first)
        assertEquals(AnimeSwitchMatch.UnknownNumber, show.matchSwitchEpisode(0, 2))
        assertEquals(AnimeSwitchMatch.Missing, show.matchSwitchEpisode(2, 2))
        assertEquals(AnimeSwitchMatch.SeasonMismatch, show.matchSwitchEpisode(1, 1))
        assertEquals(AnimeSwitchMatch.Unique(first), show.matchSwitchEpisode(1, 2))
    }

    @Test fun crossSiteOnlyOffersUniqueRowsPerExplicitRoadWithoutAutoplay() {
        val a = ep("a", 2, 1, "target")
        val b = ep("b", 2, 2, "target")
        val c = ep("c", 2, 3, "target")
        val duplicate = c.copy(key = "c-duplicate")
        val wrong = ep("wrong", 1, 2, "target")
        assertEquals(AnimeSwitchMatch.ChooseRoad(listOf(a, b)),
            site(a, b, c, duplicate, wrong).matchSwitchEpisode(2, 2))
        assertEquals(AnimeSwitchMatch.Ambiguous, site(c, duplicate).matchSwitchEpisode(2, 2))
        assertEquals(AnimeSwitchMatch.ChooseRoad(listOf(a)), site(a, c, duplicate).matchSwitchEpisode(2, 2))
    }

    @Test fun choosingARoadRejectsStaleEpochOtherEpisodeAndNonCandidate() {
        val before = ep("from", 2, 1)
        val target = ep("t", 2, 2, "target")
        val pending = AnimePendingSiteSwitch(3, before.key, site(target), listOf(target), "trace")
        assertEquals(target, pending.choose(3, before.key, target.key))
        assertNull(pending.choose(4, before.key, target.key))
        assertNull(pending.choose(3, "another", target.key))
        assertNull(pending.choose(3, before.key, "not-an-option"))
    }

    @Test fun crossSiteMatchNeverGuessesUnknownOrMultipleEpisodes() {
        val b1 = ep("b1", 1, 2)
        val rows = listOf(b1, ep("extra", 0, 2))
        assertEquals(b1, rows.uniqueEpisode(1))
        assertNull(rows.uniqueEpisode(0))
        assertNull((rows + ep("b1-alt", 1, 3)).uniqueEpisode(1))
    }
}
