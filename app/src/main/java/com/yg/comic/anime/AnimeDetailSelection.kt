package com.yg.comic.anime

internal data class AnimeDetailRequest(val subjectId: Int, val sourceKey: String, val generation: Long)

internal data class AnimeDetailChapters(
    val request: AnimeDetailRequest? = null,
    val show: AnimeShow? = null,
    val loading: Boolean = false,
    val failed: Boolean = false,
    val automatic: Boolean = false,
) {
    val selectedKey get() = request?.sourceKey
    fun episodeForPlayback(key: String) = show?.episodes?.firstOrNull { it.key == key }

    fun firstEpisodeForPlayback(roadIndex: Int?): AnimeEpisode? =
        show?.episodes?.singleOrNull { it.roadIndex == roadIndex && it.number == 1 }
}

internal class AnimeDetailSelection {
    private var subject: Int? = null
    private var generation = 0L
    private val autoTried = mutableSetOf<String>()
    // 346：每部番详情页选中的线路（roadIndex），换集/返回不重置。
    private val roadPrefs = mutableMapOf<String, Int>()
    var current = AnimeDetailChapters()
        private set

    fun rememberRoad(showKey: String, road: Int) { roadPrefs[showKey] = road }
    fun preferredRoad(showKey: String): Int? = roadPrefs[showKey]

    fun open(id: Int) { close(); subject = id }

    fun close() {
        subject = null
        current = AnimeDetailChapters()
        autoTried.clear()
    }

    fun offer(id: Int, candidates: List<AnimeShow>, enabled: Boolean = true): AnimeDetailRequest? {
        if (!enabled || id != subject || (current.request != null && (!current.automatic || !current.failed))) return null
        val candidate = candidates.firstOrNull { it.playbackProblem == null && it.key !in autoTried } ?: return null
        autoTried += candidate.key
        return start(id, candidate.key, automatic = true)
    }

    fun choose(id: Int, source: AnimeShow): AnimeDetailRequest? {
        if (id != subject || source.playbackProblem != null) return null
        if (current.selectedKey == source.key) {
            current = current.copy(automatic = false)
            return null
        }
        return start(id, source.key)
    }

    fun retry(id: Int): AnimeDetailRequest? {
        if (id != subject || !current.failed) return null
        return current.selectedKey?.let { start(id, it) }
    }

    private fun start(id: Int, key: String, automatic: Boolean = false): AnimeDetailRequest {
        val request = AnimeDetailRequest(id, key, ++generation)
        current = AnimeDetailChapters(request = request, loading = true, automatic = automatic)
        return request
    }

    fun accepts(request: AnimeDetailRequest) = subject == request.subjectId && current.request == request && current.loading

    fun ready(request: AnimeDetailRequest, show: AnimeShow): Boolean {
        if (!accepts(request) || show.key != request.sourceKey) return false
        if (show.episodes.isEmpty()) return fail(request)
        current = AnimeDetailChapters(request, show = show)
        return true
    }

    fun fail(request: AnimeDetailRequest): Boolean {
        if (!accepts(request)) return false
        current = current.copy(loading = false, failed = true)
        return true
    }
}

/**
 * 点番剧"自动进播放"时选哪一集：有该 show 的续播记录且集数还在就接着播，
 * 否则取第一条线路（roadIndex 最小）的第一集；再兜底取第一集。
 * 纯函数，不碰导航/播放状态，便于单测锁定续播优先语义。
 */
internal fun autoEnterEpisodeKey(show: AnimeShow, history: AnimeHistory): String? {
    val resumeKey = history.entries.firstOrNull { it.showKey == show.key }?.episodeKey
    if (resumeKey != null && show.episodes.any { it.key == resumeKey }) return resumeKey
    val firstRoad = show.episodes.mapNotNull { it.roadIndex }.minOrNull()
    return show.episodes
        .filter { if (firstRoad == null) it.roadIndex == null else it.roadIndex == firstRoad }
        .firstOrNull { it.number == 1 }?.key
        ?: show.episodes.firstOrNull()?.key
}
