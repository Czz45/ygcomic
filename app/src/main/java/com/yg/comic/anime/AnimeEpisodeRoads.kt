package com.yg.comic.anime

internal fun List<AnimeEpisode>.uniqueEpisode(number: Int): AnimeEpisode? =
    if (number > 0) singleOrNull { it.number == number } else null

internal sealed interface AnimeSwitchMatch {
    data object UnknownNumber : AnimeSwitchMatch
    data object SeasonMismatch : AnimeSwitchMatch
    data object Missing : AnimeSwitchMatch
    data object Ambiguous : AnimeSwitchMatch
    data class Unique(val episode: AnimeEpisode) : AnimeSwitchMatch
    data class ChooseRoad(val episodes: List<AnimeEpisode>) : AnimeSwitchMatch
}

internal fun AnimeShow.matchSwitchEpisode(number: Int, previousSeason: Int): AnimeSwitchMatch {
    if (number <= 0) return AnimeSwitchMatch.UnknownNumber
    if (previousSeason <= 0 || season != previousSeason) return AnimeSwitchMatch.SeasonMismatch
    val matches = episodes.filter { it.showKey == key && it.number == number }.distinctBy { it.key }
    if (matches.isEmpty()) return AnimeSwitchMatch.Missing
    matches.singleOrNull()?.let { return AnimeSwitchMatch.Unique(it) }
    val selectable = matches.groupBy { it.roadIndex }.mapNotNull { (road, rows) ->
        if (road == null) null else rows.singleOrNull()
    }
    return if (selectable.isEmpty()) AnimeSwitchMatch.Ambiguous else AnimeSwitchMatch.ChooseRoad(selectable)
}

internal data class AnimePendingSiteSwitch(
    val generation: Long,
    val previousKey: String,
    val show: AnimeShow,
    val choices: List<AnimeEpisode>,
    val trace: String,
) {
    fun choose(activeGeneration: Long, activeEpisodeKey: String?, key: String): AnimeEpisode? =
        if (activeGeneration == generation && activeEpisodeKey == previousKey) choices.singleOrNull { it.key == key }
        else null
}

internal fun List<AnimeEpisode>.onEpisodeRoad(episode: AnimeEpisode): List<AnimeEpisode> =
    filter { it.showKey == episode.showKey && it.roadIndex == episode.roadIndex }

internal fun List<AnimeEpisode>.alternativeEpisodeRoads(episode: AnimeEpisode): List<AnimeEpisode> {
    val road = episode.roadIndex ?: return emptyList()
    if (onEpisodeRoad(episode).uniqueEpisode(episode.number)?.key != episode.key) return emptyList()
    return filter { it.showKey == episode.showKey && it.roadIndex != null && it.roadIndex != road }
        .groupBy { it.roadIndex }.values.mapNotNull { it.uniqueEpisode(episode.number) }
}
