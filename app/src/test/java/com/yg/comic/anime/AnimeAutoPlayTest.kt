package com.yg.comic.anime

import org.junit.Assert.*
import org.junit.Test

class AnimeAutoPlayTest {
    private fun show(key: String, names: List<String>, problem: String? = null) =
        AnimeShow(key, key, 1, names, emptyList(), problem)

    // ① 高亮按“当前在播源名”判定，不再依赖 episode.showKey / current 标记
    @Test fun highlightFollowsPlayingSourceNameNotCurrentFlag() {
        val rows = listOf(
            AnimeSourceRow("s1", "源一", AnimeSourceStatus.AVAILABLE, show = show("s1", listOf("源一")), current = true),
            AnimeSourceRow("s2", "源二", AnimeSourceStatus.AVAILABLE, show = show("s2", listOf("源二")), current = false),
        )
        // current 还标在 s1，但真正在播的是源二 → 高亮 s2
        assertEquals("s2", highlightKeyForPlayingSource(rows, "源二"))
        assertNull(highlightKeyForPlayingSource(rows, "源三"))
        assertNull(highlightKeyForPlayingSource(rows, null))
    }

    @Test fun highlightDoesNotPickUnavailablePlayingSource() {
        val rows = listOf(
            AnimeSourceRow("bad", "坏源", AnimeSourceStatus.UNAVAILABLE, show = show("bad", listOf("坏源"))),
        )
        assertNull(highlightKeyForPlayingSource(rows, "坏源"))
    }

    // ③ 排序：在播源顶到最前，其余稳定保序
    @Test fun selectableSourcesPutsPlayingSourceFirstAndKeepsStableOrder() {
        val rows = listOf(
            AnimeSourceRow("s1", "源一", AnimeSourceStatus.AVAILABLE, show = show("s1", listOf("源一")), current = true),
            AnimeSourceRow("s2", "源二", AnimeSourceStatus.AVAILABLE, show = show("s2", listOf("源二"))),
            AnimeSourceRow("s3", "源三", AnimeSourceStatus.AVAILABLE, show = show("s3", listOf("源三"))),
        )
        assertEquals(listOf("s3", "s1", "s2"), selectableSources(rows, "源三").map { it.key })
        assertEquals(listOf("s1", "s2", "s3"), selectableSources(rows).map { it.key })
    }

    // ② 自动进播放：续播优先，否则第一条线路的第一集
    @Test fun autoEnterPrefersResumeThenFirstRoadFirstEpisode() {
        val ep1 = AnimeEpisode("e1", "s", "S", 1, null, emptyList(), roadIndex = 1)
        val ep2 = AnimeEpisode("e2", "s", "S", 2, null, emptyList(), roadIndex = 1)
        val epOther = AnimeEpisode("e3", "s", "S", 1, null, emptyList(), roadIndex = 2)
        val s = show("s", listOf("源")).copy(episodes = listOf(ep2, epOther, ep1))
        assertEquals("e1", autoEnterEpisodeKey(s, AnimeHistory()))
        val history = AnimeHistory(listOf(AnimeResume("e2", "s", "S", 2, "src", 0)))
        assertEquals("e2", autoEnterEpisodeKey(s, history))
        val stale = AnimeHistory(listOf(AnimeResume("gone", "s", "S", 1, "src", 0)))
        assertEquals("e1", autoEnterEpisodeKey(s, stale))
    }
}
