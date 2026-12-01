package com.yg.comic.anime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnimeWatchModelTest {
    private fun show(key: String, name: String, problem: String? = null) = AnimeShow(
        key = key, title = name, season = 1, sourceNames = listOf(name),
        episodes = emptyList(), playbackProblem = problem,
    )

    private fun report(shows: List<AnimeShow>, problems: List<AnimeSourceProblem> = emptyList()) =
        AnimeResult(
            availableSources = shows.filter { it.playbackProblem == null }.flatMap { it.sourceNames },
            problems = problems, shows = shows,
        )

    private fun ep(key: String, number: Int) = AnimeEpisode(
        key = key, showKey = "s", showTitle = "Show", number = number, variants = emptyList(),
    )

    @Test fun mapsThreeStatesMarksCurrentAndLabelsFailures() {
        val current = show("s1", "当前源")
        val other = show("s2", "备用源")
        val noPlayer = show("s3", "仅搜索源", problem = "kazumi_unsupported_player")
        val sites = mapOf(
            "r1" to report(listOf(current, other)),
            "r2" to report(listOf(noPlayer)),
            "r3" to report(emptyList(), listOf(AnimeSourceProblem("失败源", "kazumi_timeout"))),
        )
        val rows = animeWatchSources(sites, setOf("r4"), false, "s1")

        assertEquals(5, rows.size)
        val cur = rows.first { it.key == "s1" }
        assertEquals(AnimeSourceStatus.AVAILABLE, cur.status)
        assertTrue(cur.current)
        assertNotNull(cur.show)

        val backup = rows.first { it.key == "s2" }
        assertEquals(AnimeSourceStatus.AVAILABLE, backup.status)
        assertFalse(backup.current)
        assertNotNull(backup.show)

        val noPlay = rows.first { it.key == "s3" }
        assertEquals(AnimeSourceStatus.UNAVAILABLE, noPlay.status)
        assertEquals("kazumi_unsupported_player", noPlay.problemCode)
        assertNull(noPlay.show)

        val failed = rows.first { it.label == "失败源" }
        assertEquals(AnimeSourceStatus.UNAVAILABLE, failed.status)
        assertEquals("kazumi_timeout", failed.problemCode)

        val checking = rows.first { it.key == "r4" }
        assertEquals(AnimeSourceStatus.CHECKING, checking.status)
    }

    @Test fun searchingWithoutResultsShowsSingleCheckingRow() {
        val rows = animeWatchSources(emptyMap(), emptySet(), true, null)
        assertEquals(1, rows.size)
        assertEquals(AnimeSourceStatus.CHECKING, rows.single().status)
    }

    @Test fun duplicateShowKeysCollapseToOneRow() {
        val shared = show("s1", "同源")
        val sites = mapOf(
            "r1" to report(listOf(shared)),
            "r2" to report(listOf(shared)),
        )
        val rows = animeWatchSources(sites, emptySet(), false, null)
        assertEquals(1, rows.size)
        assertEquals("s1", rows.single().key)
    }

    @Test fun expansionTogglesAreMutuallyExclusive() {
        val initial = AnimeWatchExpansion()
        assertFalse(initial.sourcesExpanded)
        assertFalse(initial.roadsExpanded)
        assertFalse(initial.episodesExpanded)

        val sources = initial.toggleSources()
        assertTrue(sources.sourcesExpanded)
        assertFalse(sources.roadsExpanded)

        val episodes = sources.toggleEpisodes()
        assertTrue(episodes.episodesExpanded)
        assertFalse(episodes.sourcesExpanded)

        val roads = episodes.toggleRoads()
        assertTrue(roads.roadsExpanded)
        assertFalse(roads.episodesExpanded)
        assertFalse(roads.sourcesExpanded)

        assertFalse(roads.toggleSources().toggleSources().sourcesExpanded)
    }

    @Test fun episodeStripKeepsAllRowsWithStableCurrentIndexAndDropdown() {
        val episodes = (1..12).map { ep("e$it", it) }
        val strip = animeEpisodeStrip(episodes, "e3")
        assertEquals(episodes, strip.chips)
        assertEquals(2, strip.currentIndex)
        assertTrue(strip.showDropdown)

        val missing = animeEpisodeStrip(episodes, "none")
        assertEquals(-1, missing.currentIndex)

        val short = animeEpisodeStrip(listOf(ep("only", 1)), "only")
        assertEquals(0, short.currentIndex)
        assertEquals(7, AnimeWatchModel.EPISODE_CHIPS_PER_ROW)
        assertEquals(5, AnimeWatchModel.EPISODE_GRID_COLUMNS)
    }

    @Test fun episodeChipInsideMarginKeepsTwoDigitsVisible() {
        // 305 红灯：真机"01 变 0"根因是窄 chip + Button 默认偏大内边距把第二位裁掉。
        // 一屏 7 个 chip，典型宽度约 45dp；新内边距 2dp 时必须容得下两位集号。
        val narrowChipWidth = 45f
        assertTrue(
            "收紧内边距后两位集号必须完整显示（45dp chip）",
            animeEpisodeChipTextFits(narrowChipWidth),
        )
        // 旧行为：Miuix Button 默认水平 insideMargin 远大于 2dp（约 16dp+），45dp chip 放不下两位数字。
        assertFalse(
            "旧默认内边距在 45dp chip 上应放不下两位集号（复现 01→0）",
            animeEpisodeChipTextFits(narrowChipWidth, insideMarginHorizontalDp = 16f),
        )
        // 更窄的 chip（40dp）修复后仍要能显示两位集号。
        assertTrue("40dp chip 仍须显示两位集号", animeEpisodeChipTextFits(40f))
        // 两位数字标签本身要补零。
        assertEquals("01", animeEpisodeNumberLabel(1))
        assertEquals("12", animeEpisodeNumberLabel(12))
    }

    @Test fun highlightedSourceKeyIsTheOnlyCurrentPlayableSource() {
        val current = show("s1", "当前源")
        val other = show("s2", "备用源")
        val noPlayer = show("s3", "当前但不能播", problem = "kazumi_unsupported_player")
        val sites = mapOf("r1" to report(listOf(current, other, noPlayer)))
        val rows = animeWatchSources(sites, emptySet(), false, "s1")

        assertEquals("s1", highlightedSourceKey(rows))

        // 异常数据里只有不可播的源被标 current 时，绝不能高亮它
        val onlyBadCurrent = rows.map {
            when (it.key) {
                "s1" -> it.copy(current = false)
                "s3" -> it.copy(current = true)
                else -> it
            }
        }
        assertNull(highlightedSourceKey(onlyBadCurrent))
        assertNull(highlightedSourceKey(rows.map { it.copy(current = false) }))
    }

    @Test fun sheetOpenDismissAndMutualExclusion() {
        val initial = AnimeWatchExpansion()
        val roads = initial.openRoads()
        assertTrue(roads.roadsExpanded)
        assertFalse(roads.sourcesExpanded)

        val sources = roads.openSources()
        assertTrue(sources.sourcesExpanded)
        assertFalse(sources.roadsExpanded)

        val dismissed = sources.dismissSources()
        assertFalse(dismissed.sourcesExpanded)
        assertFalse(dismissed.roadsExpanded)

        val roadsAgain = dismissed.openRoads()
        assertTrue(roadsAgain.roadsExpanded)
        assertFalse(roadsAgain.dismissRoads().roadsExpanded)
    }

    private fun epRoad(key: String, roadIndex: Int, number: Int = 1) = AnimeEpisode(
        key = key, showKey = "s", showTitle = "Show", number = number,
        variants = emptyList(), roadIndex = roadIndex,
    )

    @Test fun selectableSourcesDropsUnavailableAndCheckingKeepsCurrentPlayable() {
        val current = show("s1", "当前")
        val backup = show("s2", "备用")
        val noPlay = show("s3", "不能播", problem = "kazumi_unsupported_player")
        val sites = mapOf(
            "r1" to report(listOf(current, backup, noPlay)),
            "r2" to report(emptyList(), listOf(AnimeSourceProblem("失败源", "kazumi_timeout"))),
        )
        val rows = animeWatchSources(sites, setOf("r3"), true, "s1")
        val selectable = selectableSources(rows)

        assertEquals(2, selectable.size)
        assertEquals(listOf("s1", "s2"), selectable.map { it.key })
        assertTrue(selectable.all { it.status == AnimeSourceStatus.AVAILABLE })
        assertEquals("s1", highlightedSourceKey(selectable))
    }

    @Test fun animeWatchRoadsMergesSortsByIndexAndDeduplicates() {
        val current = epRoad("e1", 2)
        val alt1 = epRoad("a1", 1)
        val alt3 = epRoad("a3", 3)
        val roads = animeWatchRoads(current, listOf(alt1, alt3, current))

        assertEquals(listOf("a1", "e1", "a3"), roads.map { it.key })
        assertEquals(2, roads[1].roadIndex)
        assertEquals("e1", roads[1].key)
    }

    @Test fun episodeNumberLabelIsShortTwoDigitNumberForNarrowChips() {
        // 集数 chip 一屏约 7 个、宽约 45dp，必须显示纯数字（参考图 01/02/03），
        // 不能再塞 episodeTitle 长文本（"第N集|标题"会被 maxLines=1+Ellipsis 裁光）。
        assertEquals("01", animeEpisodeNumberLabel(1))
        assertEquals("02", animeEpisodeNumberLabel(2))
        assertEquals("09", animeEpisodeNumberLabel(9))
        assertEquals("12", animeEpisodeNumberLabel(12))
        assertEquals("100", animeEpisodeNumberLabel(100))
        assertEquals("?", animeEpisodeNumberLabel(0))
        assertEquals("?", animeEpisodeNumberLabel(-3))
    }
}
