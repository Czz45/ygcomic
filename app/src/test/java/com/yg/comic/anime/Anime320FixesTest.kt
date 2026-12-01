package com.yg.comic.anime

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 320：验证"退出露老详情页"的根因修复——AniCh 条目在播放态/退出瞬间都强制落回目录页，
 * 老详情页（AnimeSubjectPane，选集/播放来源/复制诊断那套）对 AniCh 条目不可达。
 */
class Anime320FixesTest {

    @Test
    fun playingAlwaysUsesCatalogUnderShell_regardlessOfSubjectKind() {
        // 播放态底层不画（单层壳），目标锁目录；两种 kind 都为 true。
        assertTrue(animeForceCatalogUnderPlayer(watching = true, subjectIsAniCh = false))
        assertTrue(animeForceCatalogUnderPlayer(watching = true, subjectIsAniCh = true))
    }

    @Test
    fun aniChNeverFallsBackToLegacyDetailPage() {
        // 退出/加载失败时 watching=false 但 subject 还是 AniCh —— 必须落目录，不能落老详情页。
        assertTrue(animeForceCatalogUnderPlayer(watching = false, subjectIsAniCh = true))
    }

    @Test
    fun kazumiKeepsItsOwnDetailPage() {
        // 非 AniCh（Kazumi）且非播放态：保持原详情页行为（返回 false = 显示 subject 详情）。
        assertFalse(animeForceCatalogUnderPlayer(watching = false, subjectIsAniCh = false))
    }
}
