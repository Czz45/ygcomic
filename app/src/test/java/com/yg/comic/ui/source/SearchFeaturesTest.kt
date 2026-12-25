package com.yg.comic.ui.source

import com.yg.comic.data.BookSourceEntity
import com.yg.comic.shared.AggBookIn
import com.yg.comic.shared.AggOrigin
import com.yg.comic.shared.SearchAggregator
import com.yg.comic.source.SearchBook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchFeaturesTest {
    @Test fun skipsLegacyPremiumFanqieRuleButKeepsProviderRuleAndOtherPacks() {
        val legacy = """{"bookSourceName":"番茄小说","bookSourceUrl":"https://fanqienovel.com"}"""
        val native = """{"bookSourceName":"番茄小说","bookSourceUrl":"https://fanqienovel.com","provider":"fanqie"}"""
        val other = """{"bookSourceName":"其他站","bookSourceUrl":"https://example.com"}"""
        assertTrue(shouldSkipPackRule(InternalSourcePack.PREMIUM, legacy))
        assertFalse(shouldSkipPackRule(InternalSourcePack.PREMIUM, native))
        assertFalse(shouldSkipPackRule(InternalSourcePack.PREMIUM, other))
        assertFalse(shouldSkipPackRule(InternalSourcePack.FANQIE, legacy))
    }

    @Test fun dropsRawJsonBookFromBrokenRuleSource() {
        val broken = SearchBook(
            name = """{"code":0,"data":{"search_book_data_list":[{"author":"闹闹曹"}]}}""",
            author = """{"code":0,"data":{"search_book_data_list":[]}}""",
        )
        val normal = SearchBook(name = "深渊降临：今天我暴露了吗？", author = "闹闹曹")
        assertTrue(isBrokenSearchBook(broken))
        assertTrue(isBrokenSearchBook(SearchBook(name = "[]")))
        assertTrue(isBrokenSearchBook(SearchBook(name = "   ")))
        assertFalse(isBrokenSearchBook(normal))
    }

    @Test fun detectsNativeFanqieSourceOnly() {
        val fanqie = BookSourceEntity(
            id = 1, name = "番茄小说", url = "https://fanqienovel.com", json = """{"provider":"fanqie"}""",
            enabled = true, createdAt = 0, originType = "fanqie", subscribeUrl = "builtin://fanqie",
        )
        val audio = BookSourceEntity(
            id = 2, name = "番茄听书", url = "https://fanqienovel.com", json = """{"provider":"fanqieaudio"}""",
            enabled = true, createdAt = 0, originType = "fanqieaudio", subscribeUrl = "builtin://fanqieaudio",
        )
        val legacy = BookSourceEntity(
            id = 3, name = "番茄小说", url = "https://fanqienovel.com", json = """{"bookSourceName":"番茄小说"}""",
            enabled = true, createdAt = 0, originType = "legado", subscribeUrl = "builtin://premium",
        )
        assertTrue(isFanqieNativeSource(fanqie))
        assertFalse(isFanqieNativeSource(audio))
        assertFalse(isFanqieNativeSource(legacy))
    }

    @Test fun aggregatorPrefersFanqieWithinSameRank() {
        val otherOrigin = AggOrigin(1, "{}", "其他源", "https://other.test/book/1", "")
        val fanqieOrigin = AggOrigin(2, """{"provider":"fanqie"}""", "番茄小说", "fy:1", "")
        val other = AggBookIn(
            name = "测试书甲", author = "作者一", kind = "", sourceId = 1, sourceJson = "{}",
            sourceName = "其他源", bookUrl = "https://other.test/book/1",
            origins = listOf(otherOrigin, AggOrigin(3, "{}", "第三源", "https://third.test/b/1", "")),
            preferred = false,
        )
        val fanqie = AggBookIn(
            name = "测试书乙", author = "作者二", kind = "", sourceId = 2, sourceJson = """{"provider":"fanqie"}""",
            sourceName = "番茄小说", bookUrl = "fy:1", origins = listOf(fanqieOrigin), preferred = true,
        )
        val out = SearchAggregator.aggregate(listOf(other, fanqie), "测试书")
        assertEquals("测试书乙", out.first().name)
        assertEquals("番茄小说", out.first().sourceName)
    }

    @Test fun aggregatorMergesSameBookAndShowsFanqieAsMainOrigin() {
        val other = AggBookIn(
            name = "同一本书", author = "同一作者", kind = "", sourceId = 1, sourceJson = "{}",
            sourceName = "其他源", bookUrl = "https://other.test/book/1",
            origins = listOf(AggOrigin(1, "{}", "其他源", "https://other.test/book/1", "")),
            preferred = false,
        )
        val fanqie = AggBookIn(
            name = "同一本书", author = "同一作者", kind = "", sourceId = 2, sourceJson = """{"provider":"fanqie"}""",
            sourceName = "番茄小说", bookUrl = "fy:9",
            origins = listOf(AggOrigin(2, """{"provider":"fanqie"}""", "番茄小说", "fy:9", "")),
            preferred = true,
        )
        val out = SearchAggregator.aggregate(listOf(other, fanqie), "同一本书")
        assertEquals(1, out.size)
        assertEquals("番茄小说", out.first().sourceName)
        assertEquals("fy:9", out.first().bookUrl)
        assertEquals(2, out.first().origins.size)
    }
}