package com.yg.comic.anime

internal data class AnimeAttempt(val token: Long, val target: AnimeTarget)
internal data class AnimeCheckpoint(val episodeKey: String, val sourceId: String, val positionMs: Long)

/** Tracks the single Android player's callbacks. Rust still chooses the source and resume point. */
internal class AnimePlaybackSession {
    private var episodeKey: String? = null
    private var current: AnimeAttempt? = null
    private var nextToken = 0L
    private var frameRendered = false
    private var positionMs: Long? = null
    private val failed = linkedSetOf<String>()

    fun select(episodeKey: String?) {
        this.episodeKey = episodeKey
        current = null
        frameRendered = false
        positionMs = null
        failed.clear()
    }

    fun start(target: AnimeTarget): AnimeAttempt? {
        if (target.episodeKey != episodeKey) return null
        return AnimeAttempt(++nextToken, target).also {
            current = it
            frameRendered = false
            positionMs = target.positionMs
        }
    }

    fun options(manualSource: String? = null): AnimePlanOptions =
        AnimePlanOptions(manualSource, failed.toList(), positionMs)

    fun retry(): AnimePlanOptions {
        failed.clear()
        return options()
    }

    fun firstFrame(token: Long, playerPosition: Long): AnimeCheckpoint? {
        if (current?.token != token || frameRendered) return null
        frameRendered = true
        return checkpoint(token, playerPosition)
    }

    fun checkpoint(token: Long, playerPosition: Long): AnimeCheckpoint? {
        val attempt = current?.takeIf { it.token == token } ?: return null
        if (!frameRendered) return null
        if (playerPosition >= 0) positionMs = playerPosition
        return AnimeCheckpoint(attempt.target.episodeKey, attempt.target.sourceId, positionMs ?: 0)
    }

    fun fail(token: Long, playerPosition: Long): AnimePlanOptions? {
        val attempt = current?.takeIf { it.token == token } ?: return null
        checkpoint(token, playerPosition)
        failed += attempt.target.sourceId
        current = null
        frameRendered = false
        return options()
    }
}
