package com.yg.comic.anime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AnimePlaybackSessionTest {
    private val episode = "id:series:abc:s1/id:episode:3:3"
    private val otherEpisode = "id:series:abc:s1/id:episode:4:4"
    private val session = AnimePlaybackSession()

    @Test
    fun startupFailureDoesNotOverwriteTheSavedResumePoint() {
        session.select(episode)
        val attempt = requireNotNull(session.start(AnimeTarget(episode, "a", "甲", "https://a.example/a.mp4", 24_000)))
        assertNull(session.checkpoint(attempt.token, 0))

        val options = requireNotNull(session.fail(attempt.token, 0))
        assertEquals(24_000L, options.positionMs)
        assertEquals(listOf("a"), options.failedSources)
        assertNull(options.manualSource)
        assertNull(session.fail(attempt.token, 0))
    }

    @Test
    fun firstVideoFrameEnablesCheckpointsAndManualSwitchKeepsPlayhead() {
        session.select(episode)
        val attempt = requireNotNull(session.start(AnimeTarget(episode, "a", "甲", "https://a.example/a.mp4", 0)))
        assertNull(session.checkpoint(attempt.token, 9_500))
        assertEquals(AnimeCheckpoint(episode, "a", 10_000), session.firstFrame(attempt.token, 10_000))
        assertEquals(AnimeCheckpoint(episode, "a", 32_500), session.checkpoint(attempt.token, 32_500))
        assertEquals(AnimePlanOptions(manualSource = "b", positionMs = 32_500), session.options("b"))

        val next = requireNotNull(session.start(AnimeTarget(episode, "b", "乙", "https://b.example/b.mp4", 32_500)))
        assertNotEquals(attempt.token, next.token)
        assertNull(session.firstFrame(attempt.token, 33_000))
        assertEquals(AnimeCheckpoint(episode, "b", 32_550), session.firstFrame(next.token, 32_550))
    }

    @Test
    fun fallbackAccumulatesFailuresButChangingEpisodesClearsAttempts() {
        session.select(episode)
        val a = requireNotNull(session.start(AnimeTarget(episode, "a", "甲", "https://a.example/a.mp4", 15_000)))
        assertNotNull(session.firstFrame(a.token, 15_020))
        assertEquals(18_400L, session.fail(a.token, 18_400)?.positionMs)
        val b = requireNotNull(session.start(AnimeTarget(episode, "b", "乙", "https://b.example/b.mp4", 18_400)))
        assertEquals(AnimePlanOptions(failedSources = listOf("a", "b"), positionMs = 18_400), session.fail(b.token, 0))

        session.select(otherEpisode)
        assertEquals(AnimePlanOptions(), session.options())
        assertNull(session.start(AnimeTarget(episode, "a", "甲", "https://a.example/a.mp4", 18_400)))
        assertNull(session.checkpoint(b.token, 18_400))
    }

    @Test
    fun explicitSeekBackAndEndAreNotOverwrittenByOlderPosition() {
        session.select(episode)
        val a = requireNotNull(session.start(AnimeTarget(episode, "a", "甲", "https://a.example/a.mp4", 12_000)))
        session.firstFrame(a.token, 12_050)
        assertEquals(AnimeCheckpoint(episode, "a", 4_000), session.checkpoint(a.token, 4_000))
        assertEquals(AnimeCheckpoint(episode, "a", 0), session.checkpoint(a.token, 0))
        assertEquals(0L, session.options().positionMs)
    }
}
